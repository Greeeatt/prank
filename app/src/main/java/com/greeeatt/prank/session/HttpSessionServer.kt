package com.greeeatt.prank.session

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class HttpSessionServer(
    bindAddress: InetAddress,
    private val pageBytes: ByteArray,
    private val onHeartbeat: () -> Unit
) : Closeable {
    private val serverSocket = ServerSocket()
    private val workers = Executors.newFixedThreadPool(2)
    private val running = java.util.concurrent.atomic.AtomicBoolean(true)
    private val lastHeartbeat = AtomicLong(System.currentTimeMillis())
    private val token = createToken()
    private val address = bindAddress

    val url: String
    val lastHeartbeatAt: Long
        get() = lastHeartbeat.get()

    init {
        require(bindAddress.address.size == 4) {
            "Для временного HTTP-сервера требуется IPv4-адрес Wi-Fi."
        }
        serverSocket.reuseAddress = false
        serverSocket.bind(InetSocketAddress(bindAddress, 0), 8)
        url = "http://" + bindAddress.hostAddress + ":" + serverSocket.localPort + "/" + token + "/"
        Thread({ acceptLoop() }, "tv-update-http").apply {
            isDaemon = true
            start()
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            try {
                val client = serverSocket.accept()
                client.soTimeout = 3_000
                workers.execute { handle(client) }
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            try {
                val input = socket.getInputStream()
                val request = ByteArrayOutputStream()
                var matched = 0
                val terminator = byteArrayOf(13, 10, 13, 10)
                while (request.size() < 8 * 1024) {
                    val value = input.read()
                    if (value < 0) break
                    request.write(value)
                    if (value == terminator[matched].toInt()) {
                        matched++
                        if (matched == terminator.size) break
                    } else {
                        matched = if (value == 13) 1 else 0
                    }
                }

                val firstLine = request.toString(StandardCharsets.US_ASCII.name())
                    .lineSequence().firstOrNull().orEmpty()
                val parts = firstLine.split(' ')
                if (parts.size < 2 || parts[0] != "GET") {
                    respond(socket, 405, "Method Not Allowed", "text/plain", "Method not allowed".toByteArray())
                    return
                }

                val path = parts[1].substringBefore('?')
                val pagePath = "/" + token + "/"
                when (path) {
                    pagePath, pagePath.dropLast(1) -> {
                        respond(socket, 200, "OK", "text/html; charset=utf-8", pageBytes)
                    }
                    pagePath + "heartbeat" -> {
                        lastHeartbeat.set(System.currentTimeMillis())
                        onHeartbeat()
                        respond(socket, 204, "No Content", "text/plain", ByteArray(0))
                    }
                    else -> respond(socket, 404, "Not Found", "text/plain", "Not found".toByteArray())
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun respond(
        socket: Socket,
        code: Int,
        label: String,
        contentType: String,
        body: ByteArray
    ) {
        val headers = "HTTP/1.1 $code $label\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: " + body.size + "\r\n" +
            "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "Connection: close\r\n\r\n"
        val output = socket.getOutputStream()
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket.close() }
        workers.shutdownNow()
    }

    private fun createToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
}
