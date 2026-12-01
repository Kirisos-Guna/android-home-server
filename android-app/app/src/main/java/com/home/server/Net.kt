package com.home.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

enum class Link { WIFI, VPN, CELLULAR, NONE, OTHER }

object Net {
    const val DEFAULT_PORT = 8080

    /** Android 17 (API 37) blocks LAN connections unless this runtime permission is granted. */
    const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun needsLocalNetworkPermission(ctx: Context): Boolean =
        android.os.Build.VERSION.SDK_INT >= 37 &&
            ctx.checkSelfPermission(LOCAL_NETWORK_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED

    fun openAppSettings(ctx: Context) {
        ctx.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:${ctx.packageName}"))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Accepts "192.168.1.10", "192.168.1.10:8080", "http://host/" ... and returns http://host:port */
    fun normalize(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        val u = try { URL(s) } catch (e: MalformedURLException) { return s }
        val port = if (u.port == -1 && u.protocol == "http") DEFAULT_PORT else u.port
        return if (port == -1) "${u.protocol}://${u.host}" else "${u.protocol}://${u.host}:$port"
    }

    fun link(ctx: Context): Link {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return Link.NONE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Link.VPN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Link.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Link.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Link.CELLULAR
            else -> Link.OTHER
        }
    }

    /** The phone's own IPv4 address on Wi-Fi, e.g. 192.168.1.23 */
    fun wifiIp(ctx: Context): String? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.let { return it.hostAddress }
        }
        return null
    }

    /** Human explanation for a failed connection. */
    fun explain(ctx: Context, e: Throwable, url: String): String {
        val l = link(ctx)
        val where = url.removePrefix("http://").removePrefix("https://")
        return when {
            needsLocalNetworkPermission(ctx) ->
                "Home Server isn't allowed to reach devices on your Wi-Fi. Tap \"Allow local network access\" below."
            l == Link.NONE -> "No internet connection. Turn on Wi-Fi."
            l == Link.CELLULAR ->
                "You're on mobile data. Connect to your home Wi-Fi, or turn on Tailscale to reach the server from outside."
            e is MalformedURLException -> "That address doesn't look right. Example: 192.168.1.10:8080"
            e is UnknownHostException -> "Can't find \"$where\". Check the address."
            e is SocketTimeoutException || e is NoRouteToHostException ->
                "No answer from $where. Make sure this phone is on the same Wi-Fi as the server, or tap \"Find server\"."
            e is ConnectException ->
                "$where refused the connection. Is the server running? Try \"Find server\"."
            else -> "Can't reach $where (${e.javaClass.simpleName}). Tap \"Find server\"."
        }
    }

    /** Is there a Home Server hub at this base URL? Returns its name or null. */
    fun probe(base: String, timeoutMs: Int): String? = try {
        val c = URL("$base/api/me").openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                .takeIf { it.has("authed") }?.optString("name", "Home Server")
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    /**
     * Scan the phone's /24 Wi-Fi subnet for a hub on port 8080.
     * Tries the last-known address first so the common case is instant.
     */
    suspend fun discover(ctx: Context, lastKnown: String?): String? = withContext(Dispatchers.IO) {
        lastKnown?.let { if (probe(it, 1500) != null) return@withContext it }
        // the app may be running on the server phone itself
        "http://127.0.0.1:$DEFAULT_PORT".let { if (probe(it, 500) != null) return@withContext it }
        val ip = wifiIp(ctx) ?: return@withContext null
        val prefix = ip.substringBeforeLast('.')
        val gate = Semaphore(48)
        coroutineScope {
            (1..254).map { i ->
                async {
                    gate.withPermit {
                        val base = "http://$prefix.$i:$DEFAULT_PORT"
                        if (probe(base, 700) != null) base else null
                    }
                }
            }.awaitAll().firstOrNull { it != null }
        }
    }
}
