package com.greeeatt.prank.adb

import android.content.Context
import com.greeeatt.prank.model.DeviceEndpoint
import com.tananaev.adblib.AdbConnection
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class AdbConnectionManager(context: Context) {
    private val keys = RsaKeyManager(context.applicationContext)

    data class OpenedConnection(
        val connection: AdbConnection,
        val localAddress: InetAddress
    )

    fun fingerprint(): String = keys.fingerprintForClassicDialog()

    fun connect(endpoint: DeviceEndpoint, timeoutMillis: Long = 90_000L): OpenedConnection {
        require(endpoint.isClassicAdb) {
            "Этот адрес обнаружен как ADB TLS. Версия 1.0.0 поддерживает классический ADB TCP/RSA."
        }
        val socket = Socket()
        var adb: AdbConnection? = null
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(endpoint.host, endpoint.port), 8_000)
            val localAddress = socket.localAddress
            adb = AdbConnection.create(socket, keys.loadOrCreate())
            val connected = adb.connect(timeoutMillis, TimeUnit.MILLISECONDS, false)
            if (!connected) throw IOException("Истекло время ожидания ADB/RSA-авторизации.")
            return OpenedConnection(adb, localAddress)
        } catch (error: Exception) {
            runCatching { adb?.close() }
            runCatching { socket.close() }
            throw error
        }
    }

    fun executeShell(connection: AdbConnection, command: String): String {
        val stream = connection.open("shell:$command")
        val output = ByteArrayOutputStream()
        try {
            while (output.size() < 64 * 1024) {
                val chunk = stream.read()
                val remaining = 64 * 1024 - output.size()
                output.write(chunk, 0, minOf(chunk.size, remaining))
            }
        } catch (_: IOException) {
            // The remote shell normally closes the stream after writing its output.
        } finally {
            runCatching { stream.close() }
        }
        return output.toString(StandardCharsets.UTF_8.name())
    }

    fun close(connection: AdbConnection?) {
        if (connection != null) runCatching { connection.close() }
    }

    companion object {
        fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\\''") + "'"
    }
}
