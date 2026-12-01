package com.home.server

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class AuthException : Exception("Login required")

data class Battery(val pct: Int?, val status: String?, val temp: Double?, val health: String?)

data class Stats(
    val host: String,
    val ip: String,
    val uptime: Double?,
    val hubUptime: Double?,
    val cpu: Double?,
    val cores: List<Int>,
    val ramUsed: Long,
    val ramTotal: Long,
    val swapUsed: Long,
    val diskUsed: Long,
    val diskTotal: Long,
    val diskFree: Long,
    val temp: Double?,
    val battery: Battery,
    val cpuHist: List<Double?>,
    val ramHist: List<Double?>,
    val tempHist: List<Double?>,
)

data class Service(
    val id: String,
    val name: String,
    val desc: String,
    val icon: String,
    val port: Int?,
    val web: Boolean,
    val path: String,
    val locked: Boolean,
    val state: String,
    val since: Long?,
)

/** Talks to the hub API on the phone server. Session cookie is kept in SharedPreferences. */
class Api(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString("url", "http://192.168.1.10:8080")!!
        set(v) = prefs.edit().putString("url", v.trim().trimEnd('/')).apply()

    private var cookie: String?
        get() = prefs.getString("cookie", null)
        set(v) = prefs.edit().putString("cookie", v).apply()

    val hasSession get() = cookie != null

    fun logout() { cookie = null }

    private suspend fun call(path: String, method: String = "GET", body: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val c = URL(baseUrl + path).openConnection() as HttpURLConnection
            try {
                c.requestMethod = method
                c.connectTimeout = 6000
                c.readTimeout = 15000
                cookie?.let { c.setRequestProperty("Cookie", it) }
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                c.getHeaderField("Set-Cookie")?.let { sc ->
                    val kv = sc.substringBefore(';')
                    if (kv.startsWith("hub=") && kv.length > 4) cookie = kv
                }
                val stream = if (code >= 400) c.errorStream else c.inputStream
                code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
            } finally {
                c.disconnect()
            }
        }

    private suspend fun authed(path: String, method: String = "GET"): String {
        val (code, text) = call(path, method)
        if (code == 401) { cookie = null; throw AuthException() }
        if (code >= 400) throw Exception("HTTP $code")
        return text
    }

    suspend fun login(password: String): Boolean {
        val (code, _) = call("/api/login", "POST", JSONObject().put("password", password).toString())
        return code == 200 && cookie != null
    }

    suspend fun stats(): Stats {
        val o = JSONObject(authed("/api/stats"))
        val ram = o.getJSONObject("ram")
        val disk = o.optJSONObject("storage") ?: JSONObject()
        val b = o.optJSONObject("battery") ?: JSONObject()
        val h = o.optJSONObject("history") ?: JSONObject()
        return Stats(
            host = o.optString("host", "Home Server"),
            ip = o.optString("ip", ""),
            uptime = o.optDoubleOrNull("uptime"),
            hubUptime = o.optDoubleOrNull("hub_uptime"),
            cpu = o.optDoubleOrNull("cpu"),
            cores = o.optJSONArray("cores")?.let { a -> List(a.length()) { a.optInt(it) } } ?: emptyList(),
            ramUsed = ram.optLong("used"), ramTotal = ram.optLong("total", 1),
            swapUsed = ram.optLong("swap_used"),
            diskUsed = disk.optLong("used"), diskTotal = disk.optLong("total", 1), diskFree = disk.optLong("free"),
            temp = o.optDoubleOrNull("temp"),
            battery = Battery(
                b.optIntOrNull("pct"), b.optStringOrNull("status"),
                b.optDoubleOrNull("temp"), b.optStringOrNull("health"),
            ),
            cpuHist = h.optJSONArray("cpu").toDoubles(),
            ramHist = h.optJSONArray("ram").toDoubles(),
            tempHist = h.optJSONArray("temp").toDoubles(),
        )
    }

    suspend fun services(): List<Service> {
        val a = JSONArray(authed("/api/services"))
        return List(a.length()) { i ->
            val s = a.getJSONObject(i)
            Service(
                id = s.getString("id"), name = s.optString("name"), desc = s.optString("desc"),
                icon = s.optString("icon", "default"),
                port = s.optIntOrNull("port"), web = s.optBoolean("web"), path = s.optString("path", ""),
                locked = s.optBoolean("locked"), state = s.optString("state", "unknown"),
                since = if (s.has("since")) s.optLong("since") else null,
            )
        }
    }

    suspend fun action(id: String, op: String): Boolean {
        val (code, _) = call("/api/services/$id/$op", "POST")
        if (code == 401) { cookie = null; throw AuthException() }
        return code == 200
    }

    suspend fun log(id: String): String = JSONObject(authed("/api/services/$id/log")).optString("log")

    fun serviceUrl(s: Service): String? {
        if (!s.web || s.port == null) return null
        val host = URL(baseUrl).host
        return "http://$host:${s.port}${s.path}"
    }
}

private fun JSONObject.optDoubleOrNull(k: String) = if (isNull(k) || !has(k)) null else optDouble(k).takeIf { !it.isNaN() }
private fun JSONObject.optIntOrNull(k: String) = if (isNull(k) || !has(k)) null else optInt(k)
private fun JSONObject.optStringOrNull(k: String) = if (isNull(k) || !has(k)) null else optString(k)
private fun JSONArray?.toDoubles(): List<Double?> =
    if (this == null) emptyList() else List(length()) { if (isNull(it)) null else optDouble(it) }
