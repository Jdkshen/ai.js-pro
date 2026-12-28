package com.stardust.autojs.components;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One pinned artifact, one mirror at a time. The caller holds the artifact lock, binds
 * the contiguous prefix to the manifest, and verifies the final digest before publication.
 * Lengths of append-only fragments are the checkpoints, including partial responses.
 * Only the coordinator appends to the prefix, so a crash never leaves a sparse "complete" file.
 */
public final class SegmentedTransfer {
    private static final int MIB = 1024 * 1024;
    private static final int WORKERS = 6;
    private static final long MAX_SIZE = 64L * 1024 * MIB;
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HASH = Pattern.compile("(?i)(?:sha256:)?[0-9a-f]{64}");
    private static final Pattern OWNED = Pattern.compile("identity|[0-9]{1,12}\\.chunk");
    private static final AtomicInteger THREAD_ID = new AtomicInteger();

    public interface Progress {
        void onProgress(long bytes, long total);
    }

    public static final class HttpFailure extends IOException {
        public final int code;
        HttpFailure(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    public static final class SizeFailure extends IOException {
        SizeFailure() { super("下载文件总长度与清单不符"); }
    }

    public static int parallelism() { return WORKERS; }

    public static boolean eligible(long size, String digest) {
        return size >= 2 * MIB && size <= MAX_SIZE && digest != null && HASH.matcher(digest).matches();
    }

    public static long download(File part, String url, long size, String sha256,
                                int connectMs, int readMs, boolean hasMirror, Progress progress) throws IOException {
        if (size <= 0 || size > MAX_SIZE || sha256 == null || !HASH.matcher(sha256).matches()) {
            throw new IOException("分段下载需要有效的文件长度与 SHA-256");
        }
        return new SegmentedTransfer(part, size, connectMs, readMs, hasMirror, true, progress)
                .receive(checked(new URL(url)), sha256.toLowerCase(Locale.ROOT).replace("sha256:", ""));
    }

    /** Local-only components must not follow a LAN host to an arbitrary second origin. */
    public static long downloadLocal(File part, String url, long size, String digest, Progress progress)
            throws IOException {
        if (size <= 0 || size > MAX_SIZE || digest == null || !HASH.matcher(digest).matches()) {
            throw new IOException("无效的本地组件清单");
        }
        return new SegmentedTransfer(part, size, 7000, 30000, false, false, progress)
                .receive(checked(new URL(url)), digest.toLowerCase(Locale.ROOT).replace("sha256:", ""));
    }

    private final Path prefix;
    private final Path directory;
    private final long size;
    private final int connectMs;
    private final int readMs;
    private final boolean hasMirror;
    private final boolean followRedirects;
    private final Progress progress;
    private final Set<HttpURLConnection> open = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicLong received = new AtomicLong();
    private volatile boolean stopped;
    private long reported = -1;

    private SegmentedTransfer(File part, long size, int connectMs, int readMs, boolean hasMirror,
                              boolean followRedirects, Progress progress) {
        this.prefix = part.toPath();
        this.directory = directory(part);
        this.size = size;
        this.connectMs = connectMs > 0 ? connectMs : ComponentTransfer.CONNECT_MS;
        this.readMs = readMs > 0 ? readMs : ComponentTransfer.READ_MS;
        this.hasMirror = hasMirror;
        this.followRedirects = followRedirects;
        this.progress = progress;
    }

    private static Path directory(File part) { return new File(part.getPath() + ".ranges").toPath(); }

    private static long length(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return 0;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("下载临时路径不是普通文件");
        return Files.size(path);
    }

    /** Never walk subdirectories or follow links. Only the downloader's private files are removed. */
    public static void clear(File part) throws IOException {
        Path dir = directory(part);
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("分段缓存路径异常");
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path child : entries) {
                if (!OWNED.matcher(child.getFileName().toString()).matches()
                        || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("分段缓存中存在非下载文件");
                }
                Files.delete(child);
            }
        }
        Files.delete(dir);
    }

    private void prepare(String hash) throws IOException {
        Path id = directory.resolve("identity");
        String expected = hash + "|" + size;
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("分段缓存路径异常");
            if (length(id) == expected.length()
                    && expected.equals(new String(Files.readAllBytes(id), StandardCharsets.US_ASCII))) return;
            clear(prefix.toFile());
            Files.deleteIfExists(prefix);
        }
        Files.createDirectory(directory);
        Files.write(id, expected.getBytes(StandardCharsets.US_ASCII), StandardOpenOption.CREATE_NEW);
    }

    private static final class Piece {
        final Path path;
        final long start;
        final long end;
        final long offset;
        Piece(Path dir, long start, long end) throws IOException {
            this.start = start;
            this.end = end;
            path = dir.resolve(start + ".chunk");
            long cached = length(path);
            if (cached > end - start) throw new IOException("分段断点超过文件范围");
            offset = start + cached;
        }
    }

    private void report() {
        check();
        long current = received.get();
        if (progress != null && current != reported) progress.onProgress(current, size);
        reported = current;
        check();
    }

    private void check() {
        if (stopped || Thread.currentThread().isInterrupted()) throw new CancellationException("下载已暂停");
    }

    private long receive(URL source, String hash) throws IOException {
        check();
        length(prefix);
        prepare(hash);
        long initial = length(prefix);
        if (initial > size) throw new SizeFailure();
        ArrayDeque<Piece> pending = new ArrayDeque<>();
        long cached = initial;
        for (long start = initial; start < size;) {
            long end = size < 2 * MIB ? size : Math.min(size, (start / MIB + 1) * MIB);
            Piece piece = new Piece(directory, start, end);
            cached += piece.offset - start;
            if (piece.offset < end) pending.add(piece);
            start = end;
        }
        received.set(cached);
        report();
        long downloaded = size - cached;
        if (!pending.isEmpty()) {
            Piece first = pending.remove();
            boolean split = size >= 2 * MIB;
            String interval = split ? header(first) : first.offset > 0 ? "bytes=" + first.offset + "-" : null;
            HttpURLConnection probe = connect(source, interval);
            try {
                if (probe.getResponseCode() == 200) {
                    // A mirror ignoring Range supplied the whole object. Never append it to old bytes.
                    if (probe.getContentLengthLong() >= 0 && probe.getContentLengthLong() != size) throw new SizeFailure();
                    clear(prefix.toFile());
                    received.set(0);
                    copy(probe, prefix, size, false);
                    report();
                    return size;
                }
                validate(probe, first);
                runWorkers(probe, first, pending);
            } finally {
                close(probe);
            }
        }
        check();
        merge(Collections.emptySet());
        if (length(prefix) != size) throw new SizeFailure();
        clear(prefix.toFile());
        report();
        return downloaded;
    }

    private static String header(Piece piece) {
        return "bytes=" + piece.offset + "-" + (piece.end - 1);
    }

    /** First 206 also supplies the redirected asset URL. Reuse it for this attempt only. */
    private void runWorkers(HttpURLConnection probe, Piece first, ArrayDeque<Piece> pending) throws IOException {
        URL asset = probe.getURL();
        int count = Math.min(WORKERS, 1 + pending.size());
        ExecutorService pool = Executors.newFixedThreadPool(count, r -> {
            Thread t = new Thread(r, "aijs-range-" + THREAD_ID.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        ExecutorCompletionService<Piece> results = new ExecutorCompletionService<>(pool);
        Set<Long> active = new HashSet<>();
        ComponentTransfer speed = hasMirror ? new ComponentTransfer() : null;
        long sample = received.get();
        try {
            pending.addFirst(first);
            int running = 0;
            while (!pending.isEmpty() || running > 0) {
                report();
                while (running < count && !pending.isEmpty()) {
                    Piece piece = pending.remove();
                    active.add(piece.start);
                    results.submit(() -> {
                        check();
                        HttpURLConnection c = piece == first ? probe : connect(asset, header(piece));
                        try {
                            if (piece != first) validate(c, piece);
                            copy(c, piece.path, piece.end - piece.offset, true);
                        } finally {
                            close(c);
                        }
                        return piece;
                    });
                    running++;
                }
                Future<Piece> finished = results.poll(100, TimeUnit.MILLISECONDS);
                report();
                if (speed != null) {
                    long current = received.get();
                    speed.progress((int) Math.min(Integer.MAX_VALUE, current - sample), size - current);
                    sample = current;
                }
                if (finished == null) continue;
                active.remove(finished.get().start);
                running--;
                merge(active);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("下载已暂停");
        } catch (ExecutionException failed) {
            Throwable error = failed.getCause();
            if (error instanceof IOException) throw (IOException) error;
            if (error instanceof RuntimeException) throw (RuntimeException) error;
            if (error instanceof Error) throw (Error) error;
            throw new IOException(error);
        } finally {
            stopped = true;
            pool.shutdownNow();
            for (HttpURLConnection c : open) close(c);
            boolean interrupted = Thread.interrupted();
            while (!pool.isTerminated()) {
                try { pool.awaitTermination(200, TimeUnit.MILLISECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
            stopped = false;
        }
    }

    /** Only append complete contiguous pieces. On interruption a valid prefix can always be resumed. */
    private void merge(Set<Long> active) throws IOException {
        long start = length(prefix);
        if (start == size) return;
        byte[] buffer = null;
        while (start < size) {
            check();
            if (active.contains(start)) return;
            long end = size < 2 * MIB ? size : Math.min(size, (start / MIB + 1) * MIB);
            Path chunk = directory.resolve(start + ".chunk");
            if (length(chunk) != end - start) return;
            if (buffer == null) buffer = new byte[64 * 1024];
            try (InputStream in = Files.newInputStream(chunk, LinkOption.NOFOLLOW_LINKS);
                 OutputStream out = writer(prefix, true)) {
                while (start < end) {
                    int n = in.read(buffer, 0, (int) Math.min(buffer.length, end - start));
                    if (n < 0) throw new IOException("分段写入不完整");
                    out.write(buffer, 0, n);
                    start += n;
                }
            }
            Files.delete(chunk);
        }
    }

    private static OutputStream writer(Path path, boolean append) throws IOException {
        return Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
    }

    private void copy(HttpURLConnection c, Path dest, long expected, boolean append) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        ComponentTransfer speed = !append && hasMirror ? new ComponentTransfer() : null;
        long written = 0;
        try (InputStream in = c.getInputStream(); OutputStream out = writer(dest, append)) {
            while (written < expected) {
                check();
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, expected - written));
                if (n < 0) throw new IOException("下载连接提前结束，保留断点");
                check();
                out.write(buffer, 0, n);
                written += n;
                long current = received.addAndGet(n);
                if (speed != null) speed.progress(n, size - current);
                if (!append && (current - reported >= 128 * 1024 || written == expected)) report();
            }
            if (in.read() != -1) throw new SizeFailure();
        }
    }

    private void validate(HttpURLConnection c, Piece piece) throws IOException {
        String value = c.getHeaderField("Content-Range");
        Matcher m = RANGE.matcher(value == null ? "" : value.trim());
        try {
            if (c.getResponseCode() != 206 || !m.matches() || Long.parseLong(m.group(1)) != piece.offset
                    || Long.parseLong(m.group(2)) != piece.end - 1) {
                throw new IOException("服务器返回了错误的下载区间");
            }
            if (Long.parseLong(m.group(3)) != size) throw new SizeFailure();
        } catch (NumberFormatException e) {
            throw new IOException("无效的 Content-Range", e);
        }
        long bytes = c.getContentLengthLong();
        if (bytes >= 0 && bytes != piece.end - piece.offset) throw new IOException("分段响应长度与请求不符");
    }

    private static URL checked(URL url) throws IOException {
        if (!("https".equalsIgnoreCase(url.getProtocol()) || "http".equalsIgnoreCase(url.getProtocol()))
                || url.getHost().isEmpty() || url.getUserInfo() != null || url.toString().length() > 8192) {
            throw new IOException("无效下载地址");
        }
        return url;
    }

    private void close(HttpURLConnection c) {
        if (open.remove(c)) c.disconnect();
    }

    private HttpURLConnection connect(URL url, String range) throws IOException {
        for (int hop = 0; hop <= 5; hop++) {
            check();
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            open.add(c);
            boolean keep = false;
            try {
                check();
                c.setUseCaches(false);
                c.setConnectTimeout(connectMs);
                c.setReadTimeout(readMs);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Accept-Encoding", "identity");
                c.setRequestProperty("User-Agent", "AI.js-Pro/Android");
                if (range != null) c.setRequestProperty("Range", range);
                int status = c.getResponseCode();
                if (status == 200 || status == 206) {
                    String encoding = c.getContentEncoding();
                    if (encoding != null && !"identity".equalsIgnoreCase(encoding)) {
                        throw new IOException("分段下载无法使用压缩传输");
                    }
                    keep = true;
                    return c;
                }
                if (!followRedirects || status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                    throw new HttpFailure(status);
                }
                String location = c.getHeaderField("Location");
                if (location == null || location.isEmpty()) throw new IOException("下载重定向缺少地址");
                URL next = checked(new URL(url, location));
                if ("https".equalsIgnoreCase(url.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol())) {
                    throw new IOException("拒绝不安全的下载重定向");
                }
                url = next;
            } finally {
                if (!keep) close(c);
            }
        }
        throw new IOException("下载重定向次数过多");
    }
}
