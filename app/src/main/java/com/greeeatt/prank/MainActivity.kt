package com.greeeatt.prank

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.greeeatt.prank.adb.AdbConnectionManager
import com.greeeatt.prank.adb.AdbDiscoveryManager
import com.greeeatt.prank.data.EndpointStore
import com.greeeatt.prank.model.DeviceEndpoint
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var endpointStore: EndpointStore
    private lateinit var adbManager: AdbConnectionManager
    private lateinit var discoveryManager: AdbDiscoveryManager
    private val background = Executors.newSingleThreadExecutor()

    private lateinit var statusView: TextView
    private lateinit var fingerprintView: TextView
    private lateinit var foundContainer: LinearLayout
    private lateinit var trustedContainer: LinearLayout
    private lateinit var findButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var hostInput: EditText
    private lateinit var portInput: EditText
    private var selectedEndpoint: DeviceEndpoint? = null
    private var foundDevices: List<DeviceEndpoint> = emptyList()
    private var receiverRegistered = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra(PrankForegroundService.EXTRA_STATUS) ?: return
            setStatus(message)
            val active = intent.getBooleanExtra(PrankForegroundService.EXTRA_ACTIVE, false)
            startButton.isEnabled = !active && selectedEndpoint != null
            stopButton.isEnabled = active
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        endpointStore = EndpointStore(this)
        adbManager = AdbConnectionManager(this)
        discoveryManager = AdbDiscoveryManager(this)
        selectedEndpoint = endpointStore.lastDevice()
        buildUi()
        renderTrustedDevices()
        setStatus(endpointStore.sessionStatus())
        updateSessionButtons(endpointStore.isSessionActive())
        requestNotificationPermission()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(13, 17, 23))
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(32))
        }
        scroll.addView(content, ViewGroup.LayoutParams(-1, -2))

        content.addView(label("TV UPDATE REMOTE", 27, Color.WHITE, true))
        content.addView(label("Управление визуальной страницей Android TV через ADB", 14, 0xFF9BA8B7.toInt(), false).also {
            it.setPadding(0, dp(7), 0, dp(22))
        })

        statusView = label("Готов к поиску", 15, 0xFFB7D0F5.toInt(), true)
        statusView.background = rounded(0xFF172435.toInt(), 14)
        statusView.setPadding(dp(15), dp(13), dp(15), dp(13))
        content.addView(statusView, marginParams(-1, -2, 0, 0, 0, dp(18)))

        findButton = actionButton("FIND SERVER AUTOMATICALLY", 0xFF2563EB.toInt())
        content.addView(findButton, marginParams(-1, dp(58), 0, 0, 0, dp(22)))
        findButton.setOnClickListener {
            selectedEndpoint = selectedEndpoint ?: endpointStore.lastDevice()
            setStatus("Поиск телевизоров через NSD и mDNS…")
            findButton.isEnabled = false
            discoveryManager.start { devices, done, message ->
                foundDevices = devices
                renderFoundDevices()
                setStatus(message)
                if (done) findButton.isEnabled = true
            }
        }

        content.addView(sectionTitle("Найденные устройства"))
        foundContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(foundContainer, marginParams(-1, -2, 0, 0, 0, dp(18)))
        renderFoundDevices()

        content.addView(sectionTitle("Ручное подключение"))
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hostInput = EditText(this).apply {
            hint = "IP-адрес телевизора"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF7F8B99.toInt())
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xFF151C25.toInt(), 12)
        }
        fields.addView(hostInput, LinearLayout.LayoutParams(0, dp(52), 1f))
        portInput = EditText(this).apply {
            hint = "5555"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF7F8B99.toInt())
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xFF151C25.toInt(), 12)
        }
        fields.addView(portInput, LinearLayout.LayoutParams(dp(92), dp(52)).apply {
            leftMargin = dp(8)
        })
        content.addView(fields, marginParams(-1, -2, 0, 0, 0, dp(10)))
        val manualButton = actionButton("ДОБАВИТЬ АДРЕС", 0xFF334155.toInt())
        content.addView(manualButton, marginParams(-1, dp(50), 0, 0, 0, dp(24)))
        manualButton.setOnClickListener { addManualEndpoint() }

        content.addView(sectionTitle("Ранее авторизованные телевизоры"))
        trustedContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(trustedContainer, marginParams(-1, -2, 0, 0, 0, dp(18)))

        content.addView(sectionTitle("RSA-отпечаток"))
        fingerprintView = label(
            "Будет показан перед подключением. Сверьте его с системным запросом на телевизоре.",
            13, 0xFF9BA8B7.toInt(), false
        )
        fingerprintView.background = rounded(0xFF151C25.toInt(), 12)
        fingerprintView.setPadding(dp(14), dp(13), dp(14), dp(13))
        content.addView(fingerprintView, marginParams(-1, -2, 0, 0, 0, dp(22)))

        content.addView(sectionTitle("Управление сессией"))
        startButton = actionButton("СТАРТ ПРАНКА", 0xFF2563EB.toInt())
        content.addView(startButton, marginParams(-1, dp(56), 0, 0, 0, dp(10)))
        stopButton = actionButton("ОТМЕНА / ОСТАНОВИТЬ", 0xFF9F3434.toInt())
        content.addView(stopButton, marginParams(-1, dp(56), 0, 0, 0, dp(18)))
        startButton.setOnClickListener { startSession() }
        stopButton.setOnClickListener { stopSession() }

        content.addView(label(
            "Требуется включённый классический ADB TCP/IP на телевизоре. TLS Wireless Debugging обнаруживается отдельно и не выдаётся за подключённое устройство.",
            12, 0xFF7F8B99.toInt(), false
        ))
        setContentView(scroll)
    }

    private fun addManualEndpoint() {
        val host = hostInput.text.toString().trim()
        val port = portInput.text.toString().trim().ifBlank { "5555" }.toIntOrNull()
        if (!isValidIpv4(host) || port == null || port !in 1..65535) {
            setStatus("Введите корректный IPv4-адрес и порт от 1 до 65535.")
            return
        }
        val endpoint = DeviceEndpoint("Android TV (вручную)", host, port, "manual")
        hideKeyboard()
        connectTo(endpoint)
    }

    private fun isValidIpv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isBlank() || !part.all(Char::isDigit)) {
                false
            } else {
                val octet = part.toIntOrNull()
                octet != null && octet in 0..255
            }
        }
    }

    private fun connectTo(endpoint: DeviceEndpoint) {
        if (!endpoint.isClassicAdb) {
            setStatus("Найден ADB TLS. Этот протокол требует отдельного TLS pairing и не поддерживается версией 1.0.0.")
            return
        }
        selectedEndpoint = endpoint
        startButton.isEnabled = false
        val fingerprint = runCatching { adbManager.fingerprint() }.getOrElse {
            setStatus("Не удалось создать RSA-ключ: " + (it.message ?: "ошибка"))
            return
        }
        fingerprintView.text = "MD5 (отпечаток классического ADB):\n$fingerprint"
        setStatus("Подключение к ADB. Подтвердите системный RSA-запрос на телевизоре, если он появится…")
        background.execute {
            try {
                val opened = adbManager.connect(endpoint, 90_000L)
                adbManager.close(opened.connection)
                endpointStore.saveTrusted(endpoint)
                runOnUiThread {
                    setStatus("Телевизор авторизован: " + endpoint.host + ":" + endpoint.port)
                    startButton.isEnabled = true
                    renderTrustedDevices()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    setStatus("Ошибка соединения: " + (error.message ?: error.javaClass.simpleName))
                    startButton.isEnabled = false
                }
            }
        }
    }

    private fun renderFoundDevices() {
        if (!::foundContainer.isInitialized) return
        foundContainer.removeAllViews()
        if (foundDevices.isEmpty()) {
            foundContainer.addView(label("Пока ничего не найдено.", 13, 0xFF7F8B99.toInt(), false))
            return
        }
        foundDevices.forEach { endpoint -> addEndpointCard(foundContainer, endpoint) }
    }

    private fun renderTrustedDevices() {
        if (!::trustedContainer.isInitialized) return
        trustedContainer.removeAllViews()
        val devices = endpointStore.trustedDevices()
        if (devices.isEmpty()) {
            trustedContainer.addView(label("Список появится после успешной RSA-авторизации.", 13, 0xFF7F8B99.toInt(), false))
            return
        }
        devices.forEach { endpoint -> addEndpointCard(trustedContainer, endpoint) }
    }

    private fun addEndpointCard(parent: LinearLayout, endpoint: DeviceEndpoint) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF151C25.toInt(), 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        card.addView(label(endpoint.name, 15, Color.WHITE, true))
        card.addView(label(
            endpoint.host + ":" + endpoint.port + "  •  " + endpoint.displayType(),
            12, 0xFF9BA8B7.toInt(), false
        ).also { it.setPadding(0, dp(5), 0, dp(10)) })
        val button = actionButton(
            if (endpoint.isTls) "TLS — НУЖЕН PAIRING" else "ПОДКЛЮЧИТЬСЯ",
            if (endpoint.isTls) 0xFF475569.toInt() else 0xFF334155.toInt()
        )
        button.isEnabled = !endpoint.isTls
        button.alpha = if (endpoint.isTls) 0.65f else 1f
        button.setOnClickListener { connectTo(endpoint) }
        card.addView(button, LinearLayout.LayoutParams(-1, dp(44)))
        parent.addView(card, marginParams(-1, -2, 0, 0, 0, dp(9)))
    }

    private fun startSession() {
        val endpoint = selectedEndpoint ?: endpointStore.lastDevice()
        if (endpoint == null) {
            setStatus("Сначала найдите телевизор и подключитесь к нему.")
            return
        }
        if (!endpoint.isClassicAdb) {
            setStatus("Этот телевизор обнаружен только через ADB TLS; классический TCP/RSA недоступен.")
            return
        }
        selectedEndpoint = endpoint
        val intent = Intent(this, PrankForegroundService::class.java)
            .setAction(PrankForegroundService.ACTION_START)
            .putExtra(PrankForegroundService.EXTRA_HOST, endpoint.host)
            .putExtra(PrankForegroundService.EXTRA_PORT, endpoint.port)
            .putExtra(PrankForegroundService.EXTRA_NAME, endpoint.name)
            .putExtra(PrankForegroundService.EXTRA_SERVICE, endpoint.serviceType)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            setStatus("Подготовка страницы и подключение к телевизору…")
            startButton.isEnabled = false
            stopButton.isEnabled = true
        } catch (error: Exception) {
            setStatus("Не удалось запустить фоновую сессию: " + (error.message ?: "ошибка"))
        }
    }

    private fun stopSession() {
        try {
            startService(
                Intent(this, PrankForegroundService::class.java)
                    .setAction(PrankForegroundService.ACTION_STOP)
            )
            setStatus("Остановка сессии…")
        } catch (error: Exception) {
            setStatus("Ошибка остановки: " + (error.message ?: "ошибка"))
        }
    }

    private fun updateSessionButtons(active: Boolean) {
        startButton.isEnabled = !active && selectedEndpoint != null
        stopButton.isEnabled = active
    }

    private fun setStatus(message: String) {
        if (::statusView.isInitialized) statusView.text = message
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 47)
        }
    }

    private fun hideKeyboard() {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        manager.hideSoftInputFromWindow(hostInput.windowToken, 0)
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter(PrankForegroundService.ACTION_STATE)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(stateReceiver, filter)
            }
            receiverRegistered = true
        }
        setStatus(endpointStore.sessionStatus())
        updateSessionButtons(endpointStore.isSessionActive())
        renderTrustedDevices()
    }

    override fun onPause() {
        if (receiverRegistered) {
            unregisterReceiver(stateReceiver)
            receiverRegistered = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        discoveryManager.stop()
        background.shutdownNow()
        super.onDestroy()
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun sectionTitle(text: String): TextView =
        label(text, 16, Color.WHITE, true).apply {
            setPadding(0, dp(3), 0, dp(10))
        }

    private fun actionButton(text: String, color: Int): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            background = rounded(color, 12)
            minHeight = dp(46)
            stateListAnimator = null
        }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun marginParams(
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) = LinearLayout.LayoutParams(width, height).apply {
        setMargins(left, top, right, bottom)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
