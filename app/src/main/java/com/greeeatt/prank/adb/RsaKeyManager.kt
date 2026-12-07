package com.greeeatt.prank.adb

import android.content.Context
import android.util.Base64
import com.tananaev.adblib.AdbBase64
import com.tananaev.adblib.AdbCrypto
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class RsaKeyManager(context: Context) {
    private val privateKeyFile = File(context.filesDir, "adbkey")
    private val publicKeyFile = File(context.filesDir, "adbkey.pub")

    private val base64Encoder = object : AdbBase64 {
        override fun encodeToString(data: ByteArray): String =
            Base64.encodeToString(data, Base64.NO_WRAP)
    }

    @Synchronized
    fun loadOrCreate(): AdbCrypto {
        if (privateKeyFile.exists() && publicKeyFile.exists() &&
            privateKeyFile.length() > 0 && publicKeyFile.length() > 0
        ) {
            return AdbCrypto.loadAdbKeyPair(base64Encoder, privateKeyFile, publicKeyFile)
        }

        privateKeyFile.delete()
        publicKeyFile.delete()
        val crypto = AdbCrypto.generateAdbKeyPair(base64Encoder)
        crypto.saveAdbKeyPair(privateKeyFile, publicKeyFile)
        return crypto
    }

    @Synchronized
    fun fingerprintForClassicDialog(): String {
        val payload = loadOrCreate().adbPublicKeyPayload
        val encoded = String(payload, StandardCharsets.UTF_8).substringBefore(' ')
        val adbPublicKey = Base64.decode(encoded, Base64.DEFAULT)
        val digest = MessageDigest.getInstance("MD5").digest(adbPublicKey)
        return digest.joinToString(":") { byte ->
            "%02X".format(byte.toInt() and 0xff)
        }
    }
}
