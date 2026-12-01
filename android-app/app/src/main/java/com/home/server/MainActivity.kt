package com.home.server

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- AMOLED palette -------------------------------------------------------
private val Black = Color(0xFF000000)
private val Panel = Color(0xFF070707)
private val Panel2 = Color(0xFF101010)
private val Line = Color(0xFF1C1C1C)
private val TextC = Color(0xFFF2F2F2)
private val Muted = Color(0xFF8A8A8A)
private val Green = Color(0xFF3DDC84)
private val Blue = Color(0xFF4DA3FF)
private val Amber = Color(0xFFFFB020)
private val Red = Color(0xFFFF5C5C)

private val Amoled = darkColorScheme(
    primary = Green, onPrimary = Black, secondary = Blue, background = Black, onBackground = TextC,
    surface = Panel, onSurface = TextC, surfaceVariant = Panel2, onSurfaceVariant = Muted,
    outline = Line, error = Red,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val api = Api(applicationContext)
        setContent {
            MaterialTheme(colorScheme = Amoled) {
                Surface(Modifier.fillMaxSize(), color = Black) {
                    var loggedIn by remember { mutableStateOf(api.hasSession) }
                    if (loggedIn) Dashboard(api) { api.logout(); loggedIn = false }
                    else Login(api) { loggedIn = true }
                }
            }
        }
    }
}

// ---- Login -----------------------------------------------------------------
@Composable
private fun Login(api: Api, onDone: () -> Unit) {
    var url by remember { mutableStateOf(api.baseUrl) }
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Logo()
        Spacer(Modifier.height(18.dp))
        Text("Home Server", fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Text("Connect to your OPPO A3s server", color = Muted)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            url, { url = it }, label = { Text("Server address") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            pw, { pw = it }, label = { Text("Dashboard password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        )
        Text(err ?: "", color = Red, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp).height(20.dp))
        Button(
            onClick = {
                busy = true; err = null
                scope.launch {
                    api.baseUrl = url
                    err = try {
                        if (api.login(pw)) { onDone(); null } else "Wrong password"
                    } catch (e: Exception) {
                        "Can't reach server: ${e.message ?: e.javaClass.simpleName}"
                    }
                    busy = false
                }
            },
            enabled = !busy && pw.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(12.dp),
        ) { Text(if (busy) "Connecting…" else "Sign in", fontWeight = FontWeight.SemiBold) }
        Spacer(Modifier.height(14.dp))
        Text(
            "Away from home? Turn on Tailscale and use the server's 100.x.x.x address.",
            color = Muted, fontSize = 12.sp,
        )
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Green, unfocusedBorderColor = Line,
    focusedContainerColor = Panel, unfocusedContainerColor = Panel,
)

@Composable
private fun Logo(size: Int = 44) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(Green, Blue))),
        contentAlignment = Alignment.Center,
    ) { Text("HS", color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size / 2.6).sp) }
}

// ---- Dashboard -------------------------------------------------------------
@Composable
private fun Dashboard(api: Api, onLogout: () -> Unit) {
    var stats by remember { mutableStateOf<Stats?>(null) }
    var services by remember { mutableStateOf<List<Service>>(emptyList()) }
    var online by remember { mutableStateOf(true) }
    var tick by remember { mutableIntStateOf(0) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        try {
            stats = api.stats(); services = api.services(); online = true
        } catch (e: AuthException) {
            onLogout()
        } catch (e: Exception) {
            online = false
        }
    }
    LaunchedEffect(tick) {
        while (true) { load(); delay(5000) }
    }

    Scaffold(
        containerColor = Black,
        snackbarHost = { SnackbarHost(snack) },
        modifier = Modifier.systemBarsPadding(),
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Header(stats, online, onRefresh = { tick++ }, onLogout = onLogout) }
            stats?.let { s ->
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("CPU", s.cpu?.let { "%.0f".format(it) } ?: "–", "%", Modifier.weight(1f),
                            sub = s.cores.takeIf { it.isNotEmpty() }?.let { "${it.size} cores · ${it.max()} MHz" },
                            hist = s.cpuHist, histColor = Blue, max = 100.0)
                        val rp = 100.0 * s.ramUsed / s.ramTotal
                        StatCard("Memory", "%.0f".format(rp), "%", Modifier.weight(1f),
                            sub = "${fmtB(s.ramUsed)} / ${fmtB(s.ramTotal)}", bar = rp, hist = s.ramHist, histColor = Green, max = 100.0)
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val dp = 100.0 * s.diskUsed / s.diskTotal
                        StatCard("Storage", "%.0f".format(dp), "%", Modifier.weight(1f),
                            sub = "${fmtB(s.diskFree)} free", bar = dp)
                        val b = s.battery
                        StatCard("Battery", b.pct?.toString() ?: "–", "%", Modifier.weight(1f),
                            sub = listOfNotNull(b.status?.lowercase(), s.temp?.let { "CPU %.0f°C".format(it) }).joinToString(" · "),
                            bar = b.pct?.toDouble(), barColor = if ((b.pct ?: 100) < 20) Red else Green,
                            hist = s.tempHist, histColor = Amber)
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                    Text("Services", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("${services.count { it.state == "up" }} of ${services.size} running", color = Muted, fontSize = 13.sp)
                }
            }
            items(services, key = { it.id }) { svc ->
                ServiceCard(api, svc) { op ->
                    scope.launch {
                        val ok = try { api.action(svc.id, op) } catch (e: AuthException) { onLogout(); false } catch (e: Exception) { false }
                        snack.showSnackbar(if (ok) "${svc.name}: $op sent" else "${svc.name}: $op failed")
                        delay(1200); load()
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun Header(s: Stats?, online: Boolean, onRefresh: () -> Unit, onLogout: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
        Logo(40)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s?.host ?: "Home Server", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (online) Green else Red)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (online) "Live · up ${fmtT(s?.uptime)} · ${s?.ip ?: ""}" else "Offline – retrying",
                    color = Muted, fontSize = 12.sp,
                )
            }
        }
        Box {
            TextButton(onClick = { menu = true }) { Text("•••", color = Muted) }
            DropdownMenu(menu, { menu = false }, containerColor = Panel2) {
                DropdownMenuItem(text = { Text("Refresh") }, onClick = { menu = false; onRefresh() })
                DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; onLogout() })
            }
        }
    }
}

@Composable
private fun Dot(c: Color) = Box(Modifier.size(8.dp).clip(CircleShape).background(c))

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Panel)
            .border(1.dp, Line, RoundedCornerShape(16.dp)).padding(14.dp),
        content = content,
    )
}

@Composable
private fun StatCard(
    title: String, value: String, unit: String, modifier: Modifier,
    sub: String? = null, bar: Double? = null, barColor: Color? = null,
    hist: List<Double?> = emptyList(), histColor: Color = Green, max: Double? = null,
) {
    Card(modifier) {
        Text(title.uppercase(), color = Muted, fontSize = 11.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Text(unit, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(start = 2.dp, bottom = 5.dp))
        }
        if (!sub.isNullOrBlank()) Text(sub, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (bar != null) {
            val p by animateFloatAsState((bar / 100).toFloat().coerceIn(0f, 1f), label = "bar")
            val c = barColor ?: when { bar >= 90 -> Red; bar >= 75 -> Amber; else -> Green }
            Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp)).background(Panel2)) {
                Box(Modifier.fillMaxWidth(p).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(c))
            }
        }
        if (hist.count { it != null } >= 2) Spark(hist, histColor, max, Modifier.padding(top = 10.dp).fillMaxWidth().height(36.dp))
    }
}

@Composable
private fun Spark(data: List<Double?>, color: Color, max: Double?, modifier: Modifier) {
    Canvas(modifier) {
        val pts = data.filterNotNull()
        val hi = max ?: (pts.max() * 1.15)
        val lo = if (max != null) 0.0 else pts.min() * 0.9
        val range = (hi - lo).takeIf { it > 0 } ?: 1.0
        val n = data.size
        val line = Path(); val fill = Path()
        var started = false
        var lastX = 0f
        data.forEachIndexed { i, v ->
            if (v == null) return@forEachIndexed
            val x = if (n > 1) i / (n - 1f) * size.width else 0f
            val y = size.height - 2f - ((v - lo) / range).toFloat() * (size.height - 4f)
            if (!started) { line.moveTo(x, y); fill.moveTo(x, size.height); fill.lineTo(x, y); started = true }
            else { line.lineTo(x, y); fill.lineTo(x, y) }
            lastX = x
        }
        fill.lineTo(lastX, size.height); fill.close()
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = .35f), Color.Transparent)))
        drawPath(line, color, style = Stroke(width = 2.dp.toPx()))
        drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height))
    }
}

private val ICONS = mapOf("hub" to "🏠", "ssh" to "🔐", "files" to "📁", "n8n" to "⚙️", "python" to "🐍", "db" to "🗄️")

@Composable
private fun ServiceCard(api: Api, s: Service, onAction: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf<String?>(null) }
    val up = s.state == "up"
    Card(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Panel2), contentAlignment = Alignment.Center) {
                Text(ICONS[s.icon] ?: "📦", fontSize = 18.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, fontWeight = FontWeight.SemiBold)
                Text(s.desc, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            StatusPill(s)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!s.locked) {
                Chip("Start", enabled = !up) { onAction("start") }
                Chip("Stop", enabled = up) { onAction("stop") }
                Chip("Restart", enabled = up) { onAction("restart") }
            }
            Chip(if (log == null) "Logs" else "Hide logs") {
                if (log != null) log = null
                else scope.launch { log = try { api.log(s.id).ifBlank { "(no log output yet)" } } catch (e: Exception) { "Couldn't load log" } }
            }
            val url = api.serviceUrl(s)
            if (url != null && up) Chip("Open ↗", accent = true) {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } else if (s.port != null) Text("port ${s.port}", color = Muted, fontSize = 12.sp)
        }
        log?.let {
            Text(
                it.lines().takeLast(40).joinToString("\n"),
                fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = Muted, lineHeight = 15.sp,
                modifier = Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(Black).border(1.dp, Line, RoundedCornerShape(10.dp)).padding(10.dp),
            )
        }
    }
}

@Composable
private fun StatusPill(s: Service) {
    val (c, label) = when (s.state) {
        "up" -> Green to ("Running" + (s.since?.let { " · " + fmtT(it.toDouble()) } ?: ""))
        "down" -> Muted to "Stopped"
        "missing" -> Red to "Not installed"
        else -> Amber to "Unknown"
    }
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(Panel2).border(1.dp, Line, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(c); Spacer(Modifier.width(6.dp)); Text(label, fontSize = 11.sp, color = Muted)
    }
}

@Composable
private fun Chip(text: String, enabled: Boolean = true, accent: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        color = when { !enabled -> Muted.copy(alpha = .5f); accent -> Blue; else -> TextC },
        fontSize = 13.sp,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Panel2)
            .border(1.dp, if (accent) Blue.copy(alpha = .4f) else Line, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

// ---- formatting ------------------------------------------------------------
private fun fmtB(b: Long): String {
    var v = b.toDouble(); val u = listOf("B", "KB", "MB", "GB", "TB"); var i = 0
    while (v >= 1024 && i < 4) { v /= 1024; i++ }
    return if (i > 2) "%.1f %s".format(v, u[i]) else "%.0f %s".format(v, u[i])
}

private fun fmtT(sec: Double?): String {
    if (sec == null) return "–"
    val s = sec.toLong(); val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
    return when { d > 0 -> "${d}d ${h}h"; h > 0 -> "${h}h ${m}m"; else -> "${m}m" }
}
