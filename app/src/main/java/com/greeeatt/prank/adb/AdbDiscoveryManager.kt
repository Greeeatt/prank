package com.greeeatt.prank.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import com.greeeatt.prank.model.DeviceEndpoint
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class AdbDiscoveryManager(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val serviceTypes = listOf(
        "_adb._tcp.",
        "_adb-tls-connect._tcp.",
        "_adb-tls-pairing._tcp."
    )

    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val devices = LinkedHashMap<String, DeviceEndpoint>()
    private var callback: ((List<DeviceEndpoint>, Boolean, String) -> Unit)? = null
    private var timeout: Runnable? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var stopped = true
    @Volatile private var scanExecutor: java.util.concurrent.ExecutorService? = null

    fun start(onUpdate: (List<DeviceEndpoint>, Boolean, String) -> Unit) {
        stop()
        synchronized(devices) { devices.clear() }
        callback = onUpdate
        stopped = false

        try {
            multicastLock = wifiManager.createMulticastLock("tv-update-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            multicastLock = null
        }

        serviceTypes.forEach { serviceType ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, errorCode: Int) {
                    runCatching { nsdManager.stopServiceDiscovery(this) }
                }
                override fun onStopDiscoveryFailed(type: String, errorCode: Int) {
                    runCatching { nsdManager.stopServiceDiscovery(this) }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (stopped) return
                    val resolveListener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            if (stopped) return
                            val address = info.host?.hostAddress ?: return
                            val displayName = info.attributes["product_model"]
                                ?.let { String(it, StandardCharsets.UTF_8) }
                                ?.takeIf { it.isNotBlank() }
                                ?: info.serviceName
                            val endpoint = DeviceEndpoint(displayName, address, info.port, serviceType)
                            synchronized(devices) {
                                devices[endpoint.id] = endpoint
                            }
                            publish(false, "Найден сервис " + endpoint.displayType())
                        }
                    }
                    // Older Android releases support only one outstanding resolve at a time.
                    synchronized(listeners) {
                        runCatching { nsdManager.resolveService(serviceInfo, resolveListener) }
                    }
                }
            }
            listeners.add(listener)
            runCatching {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                listeners.remove(listener)
            }
        }

        timeout = Runnable {
            stopNsd()
            val current = synchronized(devices) { devices.values.toList() }
            if (current.isEmpty()) startFallbackScan() else finish("Обнаружение завершено")
        }
        mainHandler.postDelayed(timeout!!, 9_000L)
        publish(false, "Поиск телевизоров через mDNS...")
    }

    fun stop() {
        stopped = true
        timeout?.let(mainHandler::removeCallbacks)
        timeout = null
        stopNsd()
        scanExecutor?.shutdownNow()
        scanExecutor = null
        synchronized(listeners) { listeners.clear() }
    }

    private fun stopNsd() {
        synchronized(listeners) {
            listeners.toList().forEach { listener ->
                runCatching { nsdManager.stopServiceDiscovery(listener) }
            }
            listeners.clear()
        }
        try {
            multicastLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun startFallbackScan() {
        if (stopped) return
        publish(false, "mDNS не обнаружил сервисы. Ограниченный поиск TCP/5555 в локальном сегменте...")
        val wifi = runCatching { wifiManager.dhcpInfo }.getOrNull()
        val ip = wifi?.ipAddress ?: 0
        if (ip == 0) {
            finish("Не удалось определить Wi-Fi подсеть. Введите IP и порт вручную.")
            return
        }
        val ownAddress = intToIpv4(ip)
        val prefix = ownAddress.substringBeforeLast('.')
        val hosts = (1..254).map { "$prefix.$it" }.filterNot { it == ownAddress }
        val pool = Executors.newFixedThreadPool(32)
        scanExecutor = pool
        val remaining = AtomicInteger(hosts.size)

        hosts.forEach { host ->
            pool.execute {
                if (!stopped) {
                    try {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(host, 5555), 300)
                            val found = DeviceEndpoint("ADB TCP 5555 candidate", host, 5555, "tcp-scan")
                            synchronized(devices) { devices[found.id] = found }
                            publish(false, "Найден открытый порт 5555: $host")
                        }
                    } catch (_: Exception) {
                    }
                }
                if (remaining.decrementAndGet() == 0 && !stopped) {
                    pool.shutdown()
                    finish("Поиск завершён")
                }
            }
        }
    }

    private fun finish(message: String) {
        if (stopped) return
        stopped = true
        val result = synchronized(devices) { devices.values.toList() }
        publish(true, if (result.isEmpty()) "Устройства не найдены. Проверьте Wi-Fi или введите IP вручную." else message)
    }

    private fun publish(done: Boolean, message: String) {
        val current = synchronized(devices) { devices.values.toList() }
        mainHandler.post {
            if (!stopped || done) callback?.invoke(current, done, message)
        }
    }

    private fun intToIpv4(value: Int): String =
        listOf(
            value and 0xff,
            value ushr 8 and 0xff,
            value ushr 16 and 0xff,
            value ushr 24 and 0xff
        ).joinToString(".")
}
