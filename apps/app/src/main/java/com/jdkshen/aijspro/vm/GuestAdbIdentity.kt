package com.jdkshen.aijspro.vm

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec

internal object GuestAdbIdentity {
    @Synchronized
    fun load(context: Context, fileName: String): KeyPair {
        val keyFile = AtomicFile(File(context.noBackupFilesDir, fileName))
        val stored = try {
            keyFile.readFully()
        } catch (_: FileNotFoundException) {
            null
        }
        if (stored != null) {
            val factory = KeyFactory.getInstance("RSA")
            val key = factory.generatePrivate(PKCS8EncodedKeySpec(stored)) as RSAPrivateCrtKey
            val publicKey = factory.generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent))
            return KeyPair(publicKey, key)
        }

        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val output = keyFile.startWrite()
        try {
            output.write(keys.private.encoded)
            keyFile.finishWrite(output)
        } catch (failure: IOException) {
            keyFile.failWrite(output)
            throw failure
        }
        return keys
    }
}
