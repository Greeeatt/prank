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
import com.tananaev.adblib.AdbConnection
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class PrankForegroundService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val monitor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private lateinit var connectionManager: AdbConnectionManager
    private lateinit var endpointStore: EndpointStore

    @Volatile private var adbConnection: AdbConnection? = null
    @Volatile private var viewerPackage: String? = null
    @Volatile private var starting = false
    @Volatile private var running = false
    @Volatile private var foregroundStarted = false
    @Volatile private var missedForegroundChecks = 0

    override fun onCreate() {
        super.onCreate()
        connectionManager = AdbConnectionManager(this)
        endpointStore = EndpointStore(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                worker.execute { endSession("Сессия остановлена", returnToViewer = true) }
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
            else -> {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startSession(endpoint: DeviceEndpoint) {
        try {
            if (!endpoint.isClassicAdb) {
                throw IllegalStateException(
                    "Обнаружен ADB TLS. Эта версия использует классический ADB TCP/RSA; TLS pairing не поддерживается."
                )
            }

            publishState("Подключение к ADB. При первом подключении подтвердите RSA на телевизоре…", false)
            val opened = connectionManager.connect(endpoint, 90_000L)
            adbConnection = opened.connection

            publishState("Проверка установленного автономного TV Viewer…", false)
            val packagePath = connectionManager.executeShell(
                opened.connection,
                "pm path $VIEWER_PACKAGE"
            ).trim()
            if (!packagePath.lineSequence().any { it.startsWith("package:") }) {
                throw IllegalStateException(
                    "TV Viewer не установлен. Скачайте tvviewer-release.apk, перенесите его на телевизор через USB " +
                        "и установите через файловый менеджер. После установки значка в главном меню не будет."
                )
            }

            publishState("Запуск встроенной страницы TV Viewer…", false)
            val output = connectionManager.executeShell(
                opened.connection,
                "am start -W -n $VIEWER_PACKAGE/.ViewerActivity"
            )
            val lower = output.lowercase()
            if (lower.contains("error:") ||
                lower.contains("exception") ||
                lower.contains("unable to resolve") ||
                lower.contains("does not exist")
            ) {
                throw IllegalStateException(
                    "Android TV не запустил TV Viewer. Ответ ADB: " + output.trim().take(500)
                )
            }

            viewerPackage = VIEWER_PACKAGE
            missedForegroundChecks = 0
            starting = false
            running = true
            endpointStore.saveSessionState(true, "Пранк активен")
            publishState("Пранк активен", true)
            updateNotification("TV Viewer запущен на " + endpoint.name)
            startForegroundMonitor()
        } catch (error: Exception) {
            starting = false
            val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            endSession("Ошибка: $reason", returnToViewer = false)
        }
    }

    private fun startForegroundMonitor() {
        monitor.scheduleAtFixedRate({
            val connection = adbConnection
            if (!running || connection == null) return@scheduleAtFixedRate
            try {
                val current = queryForegroundPackage(connection)
                if (current == VIEWER_PACKAGE) {
                    missedForegroundChecks = 0
                } else {
                    missedForegroundChecks++
                    if (missedForegroundChecks >= 4) {
                        worker.execute {
                            if (running) {
                                endSession("TV Viewer закрыт или пользователь вышел на главный экран", returnToViewer = false)
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                worker.execute {
                    if (running) {
                        endSession("Потеряно ADB-соединение: " + (error.message ?: "ошибка сети"), returnToViewer = false)
                    }
                }
            }
        }, 15, 15, TimeUnit.SECONDS)
    }

    private fun endSession(message: String, returnToViewer: Boolean) {
        if (!starting && !running && adbConnection == null) {
            endpointStore.saveSessionState(false, message)
            publishState(message, false)
            stopForegroundAndSelf()
            return
        }

        running = false
        starting = false
        val connection = adbConnection
        val launchedPackage = viewerPackage

        // Send Back only if our own Viewer Activity is still on top.
        // No browser, launcher, system or other app is force-stopped.
        if (returnToViewer && connection != null && launchedPackage == VIEWER_PACKAGE) {
            runCatching {
                if (queryForegroundPackage(connection) == VIEWER_PACKAGE) {
                    connectionManager.executeShell(connection, "input keyevent 4")
                }
            }
        }

        connectionManager.close(connection)
        adbConnection = null
        viewerPackage = null

        endpointStore.saveSessionState(false, message)
        publishState(message, false)
        updateNotification(message)
        stopForegroundAndSelf()
    }

    private fun queryForegroundPackage(connection: AdbConnection): String? {
        val output = connectionManager.executeShell(connection, "dumpsys activity activities")
        val markerLine = output.lineSequence().firstOrNull {
            it.contains("topResumedActivity") || it.contains("mResumedActivity") ||
                it.contains("ResumedActivity")
        } ?: return null
        return Regex("([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+")
            .find(markerLine)?.groupValues?.getOrNull(1)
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
                description = "Состояние активного ADB-подключения к телевизору"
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
            .addAction(android.R.drawable.ic_media_pause, "ОСТАНОВИТЬ", stopIntent)
            .build()
    }

    private fun updateNotification(message: String) {
        if (!foregroundStarted) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(message))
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
        private const val VIEWER_PACKAGE = "com.greeeatt.tvviewer"
        private const val CHANNEL_ID = "tv_update_session"
        private const val NOTIFICATION_ID = 47
    }
}
