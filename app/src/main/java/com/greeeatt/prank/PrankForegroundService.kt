package com.greeeatt.prank

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.greeeatt.prank.adb.AdbConnectionManager
import com.greeeatt.prank.data.EndpointStore
import com.greeeatt.prank.model.DeviceEndpoint
import com.greeeatt.prank.session.HtmlSessionManager
import com.greeeatt.prank.session.HttpSessionServer
import com.tananaev.adblib.AdbConnection
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class PrankForegroundService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val monitor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private lateinit var connectionManager: AdbConnectionManager
    private lateinit var endpointStore: EndpointStore

    @Volatile private var adbConnection: AdbConnection? = null
    @Volatile private var httpServer: HttpSessionServer? = null
    @Volatile private var browserPackage: String? = null
    @Volatile private var starting = false
    @Volatile private var running = false
    @Volatile private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        connectionManager = AdbConnectionManager(this)
        endpointStore = EndpointStore(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (!starting && !running && adbConnection == null && httpServer == null) {
                    stopSelf(startId)
                } else {
                    worker.execute { endSession("Сессия остановлена", returnToBrowser = true) }
                }
            }
            ACTION_START -> {
                if (!foregroundStarted) {
                    startForegroundCompat(buildNotification("Подключение к Android TV"))
                    foregroundStarted = true
                }
                if (!starting && !running) {
                    val endpoint = DeviceEndpoint(
                        intent.getStringExtra(EXTRA_NAME) ?: "Android TV",
                        intent.getStringExtra(EXTRA_HOST) ?: "",
                        intent.getIntExtra(EXTRA_PORT, 5555),
                        intent.getStringExtra(EXTRA_SERVICE) ?: "manual"
                    )
                    starting = true
                    publishState("Подключение к ADB…", false)
                    worker.execute { startSession(endpoint) }
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startSession(endpoint: DeviceEndpoint) {
        try {
            if (!endpoint.isClassicAdb) {
                throw IllegalStateException(
                    "Обнаружен ADB TLS. Версия 1.0.0 поддерживает классический ADB TCP/RSA, но не TLS pairing."
                )
            }

            publishState("Подключение к ADB. При первом подключении подтвердите RSA на телевизоре…", false)
            val opened = connectionManager.connect(endpoint, 90_000L)
            adbConnection = opened.connection
            val localAddress = opened.localAddress as? Inet4Address
                ?: throw IllegalStateException("Сетевой интерфейс не выдал IPv4-адрес. Подключите телефон и ТВ к IPv4 Wi-Fi.")

            publishState("Подготовка страницы…", false)
            val html = HtmlSessionManager(this) { }.start(localAddress)
            httpServer = html.server

            publishState("Запуск страницы в браузере телевизора…", false)
            val command = "am start -W -f 0x10000000 " +
                "-a android.intent.action.VIEW " +
                "-c android.intent.category.BROWSABLE " +
                "-d " + AdbConnectionManager.shellQuote(html.url)
            val output = connectionManager.executeShell(opened.connection, command)
            val lower = output.lowercase()
            if (lower.contains("unable to resolve") ||
                lower.contains("no activity found") ||
                lower.contains("error: activity not started") ||
                lower.contains("exception")
            ) {
                throw IllegalStateException(
                    "На телевизоре не найден обработчик HTTP-ссылок (браузер или HTML-просмотрщик). " +
                        output.trim().take(500)
                )
            }

            browserPackage = extractPackage(output) ?: queryForegroundPackage(opened.connection)
            running = true
            starting = false
            endpointStore.saveSessionState(true, "Пранк активен")
            publishState("Пранк активен", true)
            updateNotification("Пранк активен на " + endpoint.name)
            startHeartbeatMonitor()
        } catch (error: Exception) {
            starting = false
            val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            endSession("Ошибка: $reason", returnToBrowser = false)
        }
    }

    private fun startHeartbeatMonitor() {
        monitor.scheduleAtFixedRate({
            val server = httpServer
            if (running && server != null) {
                val idle = System.currentTimeMillis() - server.lastHeartbeatAt
                // Browser page heartbeats every 30 seconds; five minutes without one means
                // the page was likely closed or the TV/network is no longer reachable.
                if (idle > 5 * 60 * 1000L) {
                    worker.execute {
                        if (running) endSession("Страница закрыта или соединение потеряно", returnToBrowser = false)
                    }
                }
            }
        }, 30, 30, TimeUnit.SECONDS)
    }

    private fun endSession(message: String, returnToBrowser: Boolean) {
        if (!starting && !running && adbConnection == null && httpServer == null) {
            endpointStore.saveSessionState(false, message)
            publishState(message, false)
            stopForegroundAndSelf()
            return
        }

        running = false
        starting = false
        val connection = adbConnection
        val server = httpServer
        val knownBrowser = browserPackage

        if (returnToBrowser && connection != null && knownBrowser != null && server != null) {
            runCatching {
                val current = queryForegroundPackage(connection)
                if (current == knownBrowser) {
                    connectionManager.executeShell(connection, "input keyevent 4")
                }
            }
        }

        // Close only this session's local HTTP listener and ADB socket. Never force-stop a TV app.
        runCatching { server?.close() }
        httpServer = null
        connectionManager.close(connection)
        adbConnection = null
        browserPackage = null

        endpointStore.saveSessionState(false, message)
        publishState(message, false)
        updateNotification(message)
        stopForegroundAndSelf()
    }

    private fun queryForegroundPackage(connection: AdbConnection): String? {
        val output = connectionManager.executeShell(connection, "dumpsys activity activities")
        val markerLine = output.lineSequence().firstOrNull {
            it.contains("topResumedActivity") || it.contains("mResumedActivity")
        } ?: return null
        return Regex("([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+")
            .find(markerLine)?.groupValues?.getOrNull(1)
    }

    private fun extractPackage(output: String): String? {
        val activityLine = output.lineSequence().firstOrNull { it.trim().startsWith("Activity:") }
        val text = activityLine ?: output
        return Regex("(?:Activity:\\s*)?([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+")
            .find(text)?.groupValues?.getOrNull(1)
    }

    private fun publishState(message: String, active: Boolean) {
        endpointStore.saveSessionState(active, message)
        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_STATUS, message)
                .putExtra(EXTRA_ACTIVE, active)
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Android TV session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Состояние активного ADB/HTML-подключения"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1001,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        val stopIntent = PendingIntent.getService(
            this,
            1002,
            Intent(this, PrankForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("TV Update Remote")
            .setContentText(message)
            .setContentIntent(openIntent)
            .setOngoing(running || starting || foregroundStarted)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "ОСТАНОВИТЬ ПРАНК", stopIntent)
            .build()
    }

    private fun updateNotification(message: String) {
        if (!foregroundStarted) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun immutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

    private fun stopForegroundAndSelf() {
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        starting = false
        runCatching { httpServer?.close() }
        httpServer = null
        connectionManager.close(adbConnection)
        adbConnection = null
        monitor.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.greeeatt.prank.action.START"
        const val ACTION_STOP = "com.greeeatt.prank.action.STOP"
        const val ACTION_STATE = "com.greeeatt.prank.action.STATE"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_NAME = "name"
        const val EXTRA_SERVICE = "service"
        const val EXTRA_STATUS = "status"
        const val EXTRA_ACTIVE = "active"
        private const val CHANNEL_ID = "tv_update_session"
        private const val NOTIFICATION_ID = 47
    }
}
