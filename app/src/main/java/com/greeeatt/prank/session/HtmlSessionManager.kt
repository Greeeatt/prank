package com.greeeatt.prank.session

import android.content.Context
import java.net.InetAddress

class HtmlSessionManager(
    context: Context,
    onHeartbeat: () -> Unit
) {
    private val appContext = context.applicationContext
    private val heartbeatCallback = onHeartbeat

    data class SessionPage(
        val url: String,
        val server: HttpSessionServer
    )

    fun start(localIpv4: InetAddress): SessionPage {
        val page = appContext.assets.open("update.html").use { it.readBytes() }
        val server = HttpSessionServer(localIpv4, page, heartbeatCallback)
        return SessionPage(server.url, server)
    }
}
