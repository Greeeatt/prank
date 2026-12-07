package com.greeeatt.prank.data

import android.content.Context
import com.greeeatt.prank.model.DeviceEndpoint
import org.json.JSONArray
import org.json.JSONObject

class EndpointStore(context: Context) {
    private val prefs = context.getSharedPreferences("tv_settings", Context.MODE_PRIVATE)

    fun saveTrusted(endpoint: DeviceEndpoint) {
        val existing = trustedDevices().filterNot {
            it.host == endpoint.host && it.port == endpoint.port
        }
        val updated = (listOf(endpoint) + existing).take(20)
        val array = JSONArray()
        updated.forEach { device ->
            array.put(JSONObject()
                .put("name", device.name)
                .put("host", device.host)
                .put("port", device.port)
                .put("service", device.serviceType))
        }
        prefs.edit()
            .putString("trusted_devices", array.toString())
            .putString("last_host", endpoint.host)
            .putInt("last_port", endpoint.port)
            .putString("last_name", endpoint.name)
            .putString("last_service", endpoint.serviceType)
            .apply()
    }

    fun trustedDevices(): List<DeviceEndpoint> {
        val raw = prefs.getString("trusted_devices", "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(
                        DeviceEndpoint(
                            item.optString("name", "Android TV"),
                            item.getString("host"),
                            item.getInt("port"),
                            item.optString("service", "manual")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun lastDevice(): DeviceEndpoint? {
        val host = prefs.getString("last_host", null) ?: return null
        val port = prefs.getInt("last_port", 5555)
        return DeviceEndpoint(
            prefs.getString("last_name", "Android TV") ?: "Android TV",
            host,
            port,
            prefs.getString("last_service", "manual") ?: "manual"
        )
    }

    fun saveSessionState(active: Boolean, status: String) {
        prefs.edit()
            .putBoolean("session_active", active)
            .putString("session_status", status)
            .apply()
    }

    fun isSessionActive(): Boolean = prefs.getBoolean("session_active", false)
    fun sessionStatus(): String = prefs.getString("session_status", "Готов к поиску") ?: "Готов к поиску"
}
