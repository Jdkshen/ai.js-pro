// SPDX-License-Identifier: Apache-2.0
// Pairing transcript/SPAKE2/HKDF/AEAD adapted from RikkaApps/Shizuku at
// b844bc491f1790c72328e1a8e5b2349f8978f0ea (manager/src/main/jni/adb_pairing.cpp).
// TLS and bounded ADB shell_v2 transport are local additions. No Android hidden APIs.
#include <jni.h>
#include <openssl/aead.h>
#include <openssl/bn.h>
#include <openssl/curve25519.h>
#include <openssl/evp.h>
#include <openssl/hkdf.h>
#include <openssl/mem.h>
#include <openssl/rsa.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <arpa/inet.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include "shell_decoder.h"

namespace {
using Bytes = std::vector<uint8_t>;
constexpr size_t kPayloadLimit = 1024 * 1024;
[[noreturn]] void fail(const char* code) { throw std::runtime_error(code); }
int64_t nowMs() { timespec t{}; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000LL + t.tv_nsec / 1000000; }
struct Secret : Bytes {
    explicit Secret(Bytes&& value) : Bytes(std::move(value)) {}
    ~Secret() { if (!empty()) OPENSSL_cleanse(data(), size()); }
};
Bytes fromJava(JNIEnv* env, jbyteArray value) {
    if (!value) fail("INVALID_NATIVE_ARGUMENT");
    jsize size = env->GetArrayLength(value);
    if (size < 1 || size > 16384) fail("INVALID_NATIVE_ARGUMENT");
    Bytes result(size);
    env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck()) fail("INVALID_NATIVE_ARGUMENT");
    return result;
}
std::string hostFromJava(JNIEnv* env, jstring value) {
    if (!value) fail("INVALID_HOST");
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) fail("INVALID_HOST");
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}
uint32_t le32(const uint8_t* p) { return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24; }
void put32(Bytes& bytes, uint32_t value) { for (int i = 0; i != 4; ++i) bytes.push_back(static_cast<uint8_t>(value >> (8 * i))); }

struct Channel {
    int fd = -1;
    int64_t deadline;
    bssl::UniquePtr<SSL_CTX> ctx;
    bssl::UniquePtr<SSL> ssl;
    Channel(const std::string& host, int port, int timeout) : deadline(nowMs() + timeout) {
        if (port < 1 || port > 65535 || timeout < 500 || timeout > 120000) fail("INVALID_NATIVE_ARGUMENT");
        sockaddr_storage address{};
        socklen_t length;
        auto* ipv4 = reinterpret_cast<sockaddr_in*>(&address);
        auto* ipv6 = reinterpret_cast<sockaddr_in6*>(&address);
        int family;
        if (inet_pton(AF_INET, host.c_str(), &ipv4->sin_addr) == 1) {
            family = AF_INET; ipv4->sin_family = AF_INET; ipv4->sin_port = htons(port); length = sizeof(*ipv4);
        } else if (inet_pton(AF_INET6, host.c_str(), &ipv6->sin6_addr) == 1) {
            family = AF_INET6; ipv6->sin6_family = AF_INET6; ipv6->sin6_port = htons(port); length = sizeof(*ipv6);
        } else fail("INVALID_HOST");
        fd = socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd < 0) fail("ADB_SOCKET_ERROR");
        try {
            int noDelay = 1;
            if (setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &noDelay, sizeof(noDelay)) != 0) fail("ADB_SOCKET_ERROR");
            if (fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) | O_NONBLOCK) != 0) fail("ADB_SOCKET_ERROR");
            if (connect(fd, reinterpret_cast<sockaddr*>(&address), length) != 0) {
                if (errno != EINPROGRESS) fail("ADB_CONNECT_FAILED");
                wait(POLLOUT);
                int error = 0; socklen_t errorLength = sizeof(error);
                if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &errorLength) != 0 || error != 0) fail("ADB_CONNECT_FAILED");
            }
        } catch (...) { close(fd); fd = -1; throw; }
    }
    ~Channel() { ssl.reset(); ctx.reset(); if (fd >= 0) close(fd); }
    void wait(short events) {
        for (;;) {
            int64_t remaining = deadline - nowMs();
            if (remaining <= 0) fail("ADB_TIMEOUT");
            pollfd p{fd, events, 0};
            int result = poll(&p, 1, static_cast<int>(remaining));
            if (result < 0 && errno == EINTR) continue;
            if (result == 0) fail("ADB_TIMEOUT");
            if (result < 0) fail("ADB_SOCKET_ERROR");
            if (p.revents & events) return;
            fail("ADB_CONNECTION_CLOSED");
        }
    }
    void tls(const Bytes& privateKey) {
        const uint8_t* pointer = privateKey.data();
        bssl::UniquePtr<EVP_PKEY> key(d2i_AutoPrivateKey(nullptr, &pointer, privateKey.size()));
        if (!key || pointer != privateKey.data() + privateKey.size()) fail("IDENTITY_INVALID");
        bssl::UniquePtr<X509> certificate(X509_new());
        if (!certificate || !X509_set_version(certificate.get(), 2)
                || !ASN1_INTEGER_set(X509_get_serialNumber(certificate.get()), 1)
                || !X509_gmtime_adj(X509_get_notBefore(certificate.get()), -86400)
                || !X509_gmtime_adj(X509_get_notAfter(certificate.get()), 315360000L)
                || !X509_set_pubkey(certificate.get(), key.get())) fail("IDENTITY_CERTIFICATE_ERROR");
        X509_NAME* name = X509_get_subject_name(certificate.get());
        if (!X509_NAME_add_entry_by_txt(name, "CN", MBSTRING_ASC,
                reinterpret_cast<const unsigned char*>("AI.js Pro ADB"), -1, -1, 0)
                || !X509_set_issuer_name(certificate.get(), name)
                || !X509_sign(certificate.get(), key.get(), EVP_sha256())) fail("IDENTITY_CERTIFICATE_ERROR");
        ctx.reset(SSL_CTX_new(TLS_method()));
        if (!ctx || !SSL_CTX_set_min_proto_version(ctx.get(), TLS1_3_VERSION)
                || !SSL_CTX_set_max_proto_version(ctx.get(), TLS1_3_VERSION)
                || !SSL_CTX_use_PrivateKey(ctx.get(), key.get())
                || !SSL_CTX_use_certificate(ctx.get(), certificate.get())) fail("ADB_TLS_ERROR");
        // Wireless adbd uses self-signed certificates. Trust is established with SPAKE2 pairing,
        // then adbd checks our persisted RSA public identity; it is not web PKI authentication.
        SSL_CTX_set_verify(ctx.get(), SSL_VERIFY_NONE, nullptr);
        ssl.reset(SSL_new(ctx.get()));
        if (!ssl || !SSL_set_fd(ssl.get(), fd)) fail("ADB_TLS_ERROR");
        for (;;) {
            if (nowMs() >= deadline) fail("ADB_TIMEOUT");
            int result = SSL_connect(ssl.get());
            if (result == 1) break;
            sslWait(result);
        }
    }
    void sslWait(int result) {
        int error = SSL_get_error(ssl.get(), result);
        if (error == SSL_ERROR_WANT_READ) wait(POLLIN);
        else if (error == SSL_ERROR_WANT_WRITE) wait(POLLOUT);
        else fail("ADB_TLS_ERROR");
    }
    void io(uint8_t* bytes, size_t size, bool writing) {
        size_t offset = 0;
        while (offset < size) {
            if (nowMs() >= deadline) fail("ADB_TIMEOUT");
            int result;
            if (ssl) {
                result = writing ? SSL_write(ssl.get(), bytes + offset, static_cast<int>(size - offset))
                                 : SSL_read(ssl.get(), bytes + offset, static_cast<int>(size - offset));
                if (result <= 0) { sslWait(result); continue; }
            } else {
                result = static_cast<int>(writing ? send(fd, bytes + offset, size - offset, MSG_NOSIGNAL)
                                                  : recv(fd, bytes + offset, size - offset, 0));
                if (result < 0 && errno == EINTR) continue;
                if (result < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) { wait(writing ? POLLOUT : POLLIN); continue; }
                if (result <= 0) fail("ADB_CONNECTION_CLOSED");
            }
            offset += result;
        }
    }
    void write(const Bytes& bytes) { if (!bytes.empty()) io(const_cast<uint8_t*>(bytes.data()), bytes.size(), true); }
    Bytes read(size_t size) { Bytes bytes(size); if (size) io(bytes.data(), size, false); return bytes; }
};

Bytes adbPublic(const Bytes& privateKey) {
    const uint8_t* pointer = privateKey.data();
    bssl::UniquePtr<EVP_PKEY> key(d2i_AutoPrivateKey(nullptr, &pointer, privateKey.size()));
    if (!key || EVP_PKEY_id(key.get()) != EVP_PKEY_RSA) fail("IDENTITY_INVALID");
    const RSA* rsa = EVP_PKEY_get0_RSA(key.get());
    const BIGNUM *n, *e;
    RSA_get0_key(rsa, &n, &e, nullptr);
    if (BN_num_bits(n) != 2048 || BN_get_word(e) != 65537) fail("IDENTITY_INVALID");
    bssl::UniquePtr<BN_CTX> context(BN_CTX_new());
    bssl::UniquePtr<BIGNUM> r32(BN_new()), n0(BN_new()), inverse(BN_new()), r(BN_new()), rr(BN_new());
    if (!context || !r32 || !n0 || !inverse || !r || !rr || !BN_set_bit(r32.get(), 32)
            || !BN_mod(n0.get(), n, r32.get(), context.get())
            || !BN_mod_inverse(inverse.get(), n0.get(), r32.get(), context.get())
            || !BN_set_bit(r.get(), 4096) || !BN_mod(rr.get(), r.get(), n, context.get())) fail("IDENTITY_INVALID");
    Bytes encoded; encoded.reserve(524); put32(encoded, 64); put32(encoded, 0u - static_cast<uint32_t>(BN_get_word(inverse.get())));
    uint8_t buffer[256];
    if (!BN_bn2le_padded(buffer, sizeof(buffer), n)) fail("IDENTITY_INVALID");
    encoded.insert(encoded.end(), buffer, buffer + sizeof(buffer));
    if (!BN_bn2le_padded(buffer, sizeof(buffer), rr.get())) fail("IDENTITY_INVALID");
    encoded.insert(encoded.end(), buffer, buffer + sizeof(buffer)); put32(encoded, 65537);
    Bytes result(4 * ((encoded.size() + 2) / 3) + 1);
    int length = EVP_EncodeBlock(result.data(), encoded.data(), encoded.size());
    result.resize(length);
    const char suffix[] = " aijspro@android";
    result.insert(result.end(), suffix, suffix + sizeof(suffix));
    return result;
}
void pairingPacket(Channel& channel, uint8_t type, const Bytes& payload) {
    if (payload.empty() || payload.size() > 16384) fail("ADB_PAIRING_PROTOCOL_ERROR");
    uint32_t size = payload.size();
    Bytes header{1, type, uint8_t(size >> 24), uint8_t(size >> 16), uint8_t(size >> 8), uint8_t(size)};
    channel.write(header); channel.write(payload);
}
Bytes readPairingPacket(Channel& channel, uint8_t type) {
    Bytes header = channel.read(6);
    uint32_t size = uint32_t(header[2]) << 24 | uint32_t(header[3]) << 16 | uint32_t(header[4]) << 8 | header[5];
    if (header[0] != 1 || header[1] != type || size == 0 || size > 16384) fail("ADB_PAIRING_PROTOCOL_ERROR");
    return channel.read(size);
}
void pair(Channel& channel, const Bytes& code, const Bytes& key) {
    channel.tls(key);
    const char label[] = "adb-label";
    Secret password{Bytes(code.size() + 64)};
    std::copy(code.begin(), code.end(), password.begin());
    if (!SSL_export_keying_material(channel.ssl.get(), password.data() + code.size(), 64,
            label, sizeof(label), nullptr, 0, 0)) fail("ADB_TLS_EXPORTER_ERROR");
    const uint8_t client[] = "adb pair client", server[] = "adb pair server";
    bssl::UniquePtr<SPAKE2_CTX> spake(SPAKE2_CTX_new(spake2_role_alice, client, sizeof(client), server, sizeof(server)));
    Bytes message(SPAKE2_MAX_MSG_SIZE); size_t size;
    if (!spake || !SPAKE2_generate_msg(spake.get(), message.data(), &size, message.size(), password.data(), password.size()))
        fail("ADB_PAIRING_CRYPTO_ERROR");
    message.resize(size); pairingPacket(channel, 0, message);
    Bytes theirs = readPairingPacket(channel, 0);
    Secret material{Bytes(SPAKE2_MAX_KEY_SIZE)};
    if (theirs.size() > SPAKE2_MAX_MSG_SIZE || !SPAKE2_process_msg(spake.get(), material.data(), &size,
            material.size(), theirs.data(), theirs.size())) fail("ADB_PAIRING_REJECTED");
    const uint8_t info[] = "adb pairing_auth aes-128-gcm key";
    Secret aesKey{Bytes(16)};
    if (!HKDF(aesKey.data(), aesKey.size(), EVP_sha256(), material.data(), size, nullptr, 0, info, sizeof(info) - 1))
        fail("ADB_PAIRING_CRYPTO_ERROR");
    bssl::UniquePtr<EVP_AEAD_CTX> aes(EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), aesKey.data(), aesKey.size(), EVP_AEAD_DEFAULT_TAG_LENGTH));
    if (!aes) fail("ADB_PAIRING_CRYPTO_ERROR");
    Bytes peer(8192, 0), publicKey = adbPublic(key);
    if (publicKey.size() > peer.size() - 1) fail("IDENTITY_INVALID");
    std::copy(publicKey.begin(), publicKey.end(), peer.begin() + 1);
    uint8_t nonce[12]{};
    Bytes encrypted(peer.size() + EVP_AEAD_max_overhead(EVP_aead_aes_128_gcm()));
    if (!EVP_AEAD_CTX_seal(aes.get(), encrypted.data(), &size, encrypted.size(), nonce, sizeof(nonce), peer.data(), peer.size(), nullptr, 0))
        fail("ADB_PAIRING_CRYPTO_ERROR");
    encrypted.resize(size); pairingPacket(channel, 1, encrypted);
    theirs = readPairingPacket(channel, 1); Bytes plain(theirs.size());
    if (!EVP_AEAD_CTX_open(aes.get(), plain.data(), &size, plain.size(), nonce, sizeof(nonce), theirs.data(), theirs.size(), nullptr, 0))
        fail("ADB_PAIRING_REJECTED");
    if (size != 8192) fail("ADB_PAIRING_PROTOCOL_ERROR");
}

constexpr uint32_t tag(char a, char b, char c, char d) { return uint32_t(a) | uint32_t(b) << 8 | uint32_t(c) << 16 | uint32_t(d) << 24; }
constexpr uint32_t CNXN = tag('C','N','X','N'), STLS = tag('S','T','L','S'), AUTH = tag('A','U','T','H');
constexpr uint32_t OPEN = tag('O','P','E','N'), OKAY = tag('O','K','A','Y'), WRTE = tag('W','R','T','E'), CLSE = tag('C','L','S','E');
struct Packet { uint32_t command, arg0, arg1; Bytes data; };
uint32_t checksum(const Bytes& data) { uint32_t result = 0; for (auto b : data) result += b; return result; }
void sendPacket(Channel& channel, uint32_t command, uint32_t arg0, uint32_t arg1, const Bytes& payload = {}) {
    Bytes header; put32(header, command); put32(header, arg0); put32(header, arg1); put32(header, payload.size());
    put32(header, checksum(payload)); put32(header, command ^ 0xffffffff); channel.write(header); channel.write(payload);
}
Bytes terminated(const std::string& value) { Bytes bytes(value.begin(), value.end()); bytes.push_back(0); return bytes; }
Packet readPacket(Channel& channel) {
    Bytes header = channel.read(24);
    Packet packet{le32(header.data()), le32(header.data() + 4), le32(header.data() + 8), {}};
    uint32_t size = le32(header.data() + 12), sum = le32(header.data() + 16), magic = le32(header.data() + 20);
    if (size > kPayloadLimit || magic != (packet.command ^ 0xffffffff)) fail("ADB_PROTOCOL_ERROR");
    packet.data = channel.read(size);
    if (sum != 0 && sum != checksum(packet.data)) fail("ADB_PROTOCOL_ERROR");
    return packet;
}
using ShellResult = aijspro::ShellDecoder;
ShellResult shell(Channel& channel, const Bytes& command, const Bytes& key) {
    sendPacket(channel, CNXN, 0x01000001, kPayloadLimit, terminated("host::features=shell_v2,cmd"));
    Packet message = readPacket(channel);
    if (message.command != STLS) fail(message.command == AUTH ? "ADB_PAIRING_REQUIRED" : "ADB_TLS_REQUIRED");
    sendPacket(channel, STLS, 0x01000000, 0);
    channel.tls(key);
    message = readPacket(channel);
    if (message.command != CNXN) fail("ADB_PAIRING_REQUIRED");
    std::string banner(message.data.begin(), message.data.end());
    if (banner.find("shell_v2") == std::string::npos) fail("ADB_SHELL_V2_UNAVAILABLE");
    Bytes service = terminated("shell,v2,raw:" + std::string(command.begin(), command.end()));
    if (service.size() > message.arg1) fail("ADB_COMMAND_LIMIT");
    sendPacket(channel, OPEN, 1, 0, service);
    message = readPacket(channel);
    if (message.command != OKAY || message.arg1 != 1) fail("ADB_SHELL_OPEN_FAILED");
    uint32_t remote = message.arg0;
    // No stdin is supplied. shell_v2 CLOSE_STDIN prevents commands waiting forever on input.
    sendPacket(channel, WRTE, 1, remote, Bytes{4,0,0,0,0});
    ShellResult result;
    for (;;) {
        message = readPacket(channel);
        if (message.arg0 != remote || message.arg1 != 1) fail("ADB_PROTOCOL_ERROR");
        if (message.command == OKAY) continue;
        if (message.command == CLSE) { sendPacket(channel, CLSE, 1, remote); break; }
        if (message.command != WRTE) fail("ADB_PROTOCOL_ERROR");
        result.feed(message.data);
        sendPacket(channel, OKAY, 1, remote);
    }
    result.finish();
    return result;
}
void report(JNIEnv* env, const char* code) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), code);
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_jdkshen_aijspro_privilege_component_AdbComponent_protocolVersionNative(JNIEnv*, jclass) { return 1; }

extern "C" JNIEXPORT void JNICALL
Java_com_jdkshen_aijspro_privilege_component_AdbComponent_pairNative(JNIEnv* env, jclass, jstring host,
        jint port, jbyteArray password, jbyteArray privateKey, jint timeout) {
    try {
        Secret key(fromJava(env, privateKey)), code(fromJava(env, password));
        Channel channel(hostFromJava(env, host), port, timeout);
        pair(channel, code, key);
    } catch (const std::runtime_error& error) { report(env, error.what()); }
      catch (...) { report(env, "ADB_COMPONENT_ERROR"); }
}
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_jdkshen_aijspro_privilege_component_AdbComponent_shellNative(JNIEnv* env, jclass, jstring host,
        jint port, jbyteArray command, jbyteArray privateKey, jint timeout) {
    try {
        Secret key(fromJava(env, privateKey));
        Bytes commandBytes = fromJava(env, command);
        Channel channel(hostFromJava(env, host), port, timeout);
        ShellResult result = shell(channel, commandBytes, key);
        jobjectArray output = env->NewObjectArray(3, env->FindClass("[B"), nullptr);
        if (!output) return nullptr;
        Bytes exit{static_cast<uint8_t>(result.exit)};
        const Bytes* values[] = {&result.out, &result.err, &exit};
        for (int i = 0; i < 3; ++i) {
            jbyteArray bytes = env->NewByteArray(values[i]->size());
            if (!bytes) return nullptr;
            if (!values[i]->empty())
                env->SetByteArrayRegion(bytes, 0, values[i]->size(), reinterpret_cast<const jbyte*>(values[i]->data()));
            env->SetObjectArrayElement(output, i, bytes); env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) return nullptr;
        }
        return output;
    } catch (const std::runtime_error& error) { report(env, error.what()); }
      catch (...) { report(env, "ADB_COMPONENT_ERROR"); }
    return nullptr;
}
