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
            ACTION_STOP -> worker.execute {
                endSession("Сессия остановлена", returnToViewer = true)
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
                    "Обнаружен ADB TLS. Эта версия использует классический ADB TCP/RSA; TLS pairing не поддерживается."
                )
            }

            publishState("Подключение к ADB. При первом подключении подтвердите RSA на телевизоре…", false)
            val opened = connectionManager.connect(endpoint, 90_000L)
            adbConnection = opened.connection
            val connection = opened.connection

            publishState("Проверка TV Viewer и его состояния в Android…", false)
            val packagePath = connectionManager.executeShell(
                connection,
                "pm path $VIEWER_PACKAGE"
            ).trim()
            if (!packagePath.lineSequence().any { it.startsWith("package:") }) {
                throw IllegalStateException(
                    "Пакет TV Viewer не найден. Установите новый tvviewer-release.apk на телевизор через USB."
                )
            }

            // ADB TV can disable installed packages. Re-enable only our own TV Viewer package.
            val userId = connectionManager.executeShell(connection, "am get-current-user")
                .trim().toIntOrNull() ?: 0
            val disabledPackages = connectionManager.executeShell(
                connection,
                "pm list packages -d --user $userId"
            )
            if (disabledPackages.lineSequence().any {
                    it.trim() == "package:$VIEWER_PACKAGE"
                }
            ) {
                publishState("TV Viewer отключён в настройках пакетов. Включаю только TV Viewer…", false)
                val enableOutput = connectionManager.executeShell(
                    connection,
                    "pm enable --user $userId $VIEWER_PACKAGE"
                )
                val disabledAfter = connectionManager.executeShell(
                    connection,
                    "pm list packages -d --user $userId"
                )
                if (disabledAfter.lineSequence().any {
                        it.trim() == "package:$VIEWER_PACKAGE"
                    }
                ) {
                    throw IllegalStateException(
                        "Android TV TV Viewer отключён и не разрешил включить его. Ответ: " +
                            enableOutput.trim().take(500)
                    )
                }
            }

            publishState("Запуск как обработчика стандартной веб-ссылки Android…", false)
            val browserStyleUri = "https://tvviewer.invalid/session"
            val command = "am start -W " +
                "-a android.intent.action.VIEW " +
                "-c android.intent.category.BROWSABLE " +
                "-d " + AdbConnectionManager.shellQuote(browserStyleUri) +
                " -p $VIEWER_PACKAGE --ez reset_progress true"
            val launchOutput = connectionManager.executeShell(connection, command)
            val lower = launchOutput.lowercase()
            if (lower.contains("error:") ||
                lower.contains("exception") ||
                lower.contains("unable to resolve") ||
                lower.contains("does not exist") ||
                lower.contains("no activity found")
            ) {
                throw IllegalStateException(
                    "Android TV не принял ACTION_VIEW для TV Viewer. Ответ: " +
                        launchOutput.trim().take(700) + collectDiagnostics(connection)
                )
            }

            // Verify that the activity really reached foreground, not just that
            // ActivityManager accepted the start request.
            var foreground: Boolean? = null
            var attempt = 0
            while (attempt < 5 && foreground != true) {
                Thread.sleep(450L)
                foreground = isViewerForeground(connection)
                attempt++
            }

            val pid = connectionManager.executeShell(
                connection,
                "pidof $VIEWER_PACKAGE"
            ).trim()
            val processList = if (pid.isBlank()) {
                connectionManager.executeShell(connection, "ps -A")
            } else {
                ""
            }
            val processAlive = pid.isNotBlank() || processList.contains(VIEWER_PACKAGE)

            if (!processAlive || foreground == false) {
                throw IllegalStateException(
                    "Android принял запуск, но TV Viewer не остался на переднем плане. " +
                        "Процесс запущен: $processAlive; PID: " +
                        (if (pid.isBlank()) "не определён" else pid) +
                        collectDiagnostics(connection)
                )
            }

            viewerPackage = VIEWER_PACKAGE
            missedForegroundChecks = 0
            starting = false
            running = true
            endpointStore.saveSessionState(true, "Пранк активен")
            publishState("Пранк активен — TV Viewer открыт через ACTION_VIEW", true)
            updateNotification("TV Viewer запущен на " + endpoint.name)
            startForegroundMonitor()
        } catch (error: Exception) {
            starting = false
            val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            endSession("Ошибка: $reason", returnToViewer = false)
        }
    }

    private fun collectDiagnostics(connection: AdbConnection): String {
        val packageState = runCatching {
            connectionManager.executeShell(connection, "dumpsys package $VIEWER_PACKAGE")
                .lineSequence()
                .filter {
                    it.contains("enabled=") || it.contains("suspended=") ||
                        it.contains("hidden=") || it.contains("stopped=") ||
                        it.contains("installed=")
                }
                .take(8)
                .joinToString("\n")
                .take(700)
        }.getOrDefault("")

        val focusedActivity = runCatching {
            connectionManager.executeShell(connection, "dumpsys activity activities")
                .lineSequence()
                .filter {
                    it.contains("topResumedActivity") ||
                        it.contains("mResumedActivity") ||
                        it.contains("ResumedActivity")
                }
                .take(5)
                .joinToString("\n")
                .take(700)
        }.getOrDefault("")

        val focusedWindow = runCatching {
            connectionManager.executeShell(connection, "dumpsys window windows")
                .lineSequence()
                .filter { it.contains("mCurrentFocus") || it.contains("mFocusedApp") }
                .take(3)
                .joinToString("\n")
                .take(400)
        }.getOrDefault("")

        val crashLog = runCatching {
            connectionManager.executeShell(
                connection,
                "logcat -d -t 100 -s AndroidRuntime:E ActivityTaskManager:E"
            ).trim().takeLast(1200)
        }.getOrDefault("")

        return buildString {
            if (packageState.isNotBlank()) append("\nСостояние пакета:\n").append(packageState)
            if (focusedActivity.isNotBlank()) append("\nАктивность на переднем плане:\n").append(focusedActivity)
            if (focusedWindow.isNotBlank()) append("\nФокус окна:\n").append(focusedWindow)
            if (crashLog.isNotBlank()) append("\nЖурнал Android:\n").append(crashLog)
        }
    }

    private fun startForegroundMonitor() {
        monitor.scheduleAtFixedRate({
            val connection = adbConnection
            if (!running || connection == null) return@scheduleAtFixedRate
            try {
                val pid = connectionManager.executeShell(
                    connection,
                    "pidof $VIEWER_PACKAGE"
                ).trim()
                val processAlive = pid.isNotBlank() ||
                    connectionManager.executeShell(connection, "ps -A").contains(VIEWER_PACKAGE)
                if (!processAlive) {
                    worker.execute {
                        if (running) endSession("Процесс TV Viewer завершился", returnToViewer = false)
                    }
                    return@scheduleAtFixedRate
                }

                val foreground = isViewerForeground(connection)
                if (foreground == true || foreground == null) {
                    missedForegroundChecks = 0
                } else {
                    missedForegroundChecks++
                    if (missedForegroundChecks >= 4) {
                        worker.execute {
                            if (running) {
                                endSession("TV Viewer больше не на переднем плане", returnToViewer = false)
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

    private fun isViewerForeground(connection: AdbConnection): Boolean? {
        val activityDump = connectionManager.executeShell(connection, "dumpsys activity activities")
        val activityLine = activityDump.lineSequence().firstOrNull {
            it.contains("topResumedActivity") ||
                it.contains("mResumedActivity") ||
                it.contains("ResumedActivity")
        }
        if (activityLine?.contains(VIEWER_PACKAGE) == true) return true

        val windowDump = connectionManager.executeShell(connection, "dumpsys window windows")
        val focusLine = windowDump.lineSequence().firstOrNull {
            it.contains("mCurrentFocus") || it.contains("mFocusedApp")
        }
        if (focusLine?.contains(VIEWER_PACKAGE) == true) return true

        return if (activityLine != null || focusLine != null) false else null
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

        // Send Back only if our own native Viewer Activity is still on top.
        // Never force-stop any package or touch the system launcher.
        if (returnToViewer && connection != null && launchedPackage == VIEWER_PACKAGE) {
            runCatching {
                if (isViewerForeground(connection) == true) {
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
