package com.greeeatt.prank.model

data class DeviceEndpoint(
    val name: String,
    val host: String,
    val port: Int,
    val serviceType: String
) {
    val isClassicAdb: Boolean
        get() = serviceType == "_adb._tcp." || serviceType == "_adb._tcp" ||
            serviceType == "manual" || serviceType == "tcp-scan"

    val isTls: Boolean
        get() = serviceType.contains("adb-tls", ignoreCase = true)

    val id: String
        get() = "$host:$port:$serviceType"

    fun displayType(): String = when {
        isClassicAdb && serviceType == "tcp-scan" -> "TCP/5555 открыт — ADB проверится при подключении"
        isClassicAdb -> "Классический ADB TCP"
        serviceType.contains("pairing", ignoreCase = true) -> "ADB TLS pairing"
        isTls -> "ADB TLS connect"
        else -> serviceType
    }
}
