package com.blockmind

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// =====================================================================
//  PART 1: UI  (black + warm cream theme)
// =====================================================================

private val Black = Color(0xFF0B0A09)
private val Card = Color(0xFF171513)
private val Cream = Color(0xFFF4EAD5)
private val CreamDim = Color(0xFFB9AE98)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Cream, onPrimary = Black,
                    background = Black, onBackground = Cream,
                    surface = Card, onSurface = Cream
                )
            ) { BlockMindScreen() }
        }
    }
}

@Composable
fun BlockMindScreen() {
    val ctx = LocalContext.current
    val running by BlockVpnService.running.collectAsState()
    val blocked by BlockVpnService.blockedCount.collectAsState()
    val last by BlockVpnService.lastBlocked.collectAsState()
    var domains by remember { mutableStateOf(Blocklist.load(ctx).toList().sorted()) }
    var input by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) BlockVpnService.start(ctx)
    }

    // Android 13+: ask notification permission (we explain why on screen below)
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    fun toggle() {
        if (running) {
            BlockVpnService.stop(ctx)
        } else {
            val intent = VpnService.prepare(ctx)        // null = already allowed
            if (intent != null) vpnLauncher.launch(intent) else BlockVpnService.start(ctx)
        }
    }

    fun addDomain() {
        val d = Blocklist.normalize(input)
        if (d == null) { inputError = true; return }
        val updated = (domains + d).toSortedSet()
        Blocklist.save(ctx, updated)
        domains = updated.toList()
        input = ""; inputError = false
    }

    fun removeDomain(d: String) {
        val updated = domains.filter { it != d }
        Blocklist.save(ctx, updated.toSet())
        domains = updated
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("BLOCKMIND", color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
        Text("VPN engine test", color = CreamDim, fontSize = 13.sp)
        Spacer(Modifier.height(24.dp))

        var crash by remember { mutableStateOf(CrashLog.read(ctx)) }
        crash?.let { text ->
            Card2 {
                Text("Last error (screenshot this)", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(text, color = CreamDim, fontSize = 9.sp)
                TextButton(onClick = { CrashLog.clear(ctx); crash = null }) { Text("Clear", color = CreamDim) }
            }
            Spacer(Modifier.height(16.dp))
        }

        ShieldPulse(active = running)

        Spacer(Modifier.height(16.dp))
        Text(
            if (running) "Protection is ACTIVE" else "Protection is OFF",
            color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(20.dp))

        if (running) {
            OutlinedButton(
                onClick = { toggle() },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, Cream),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream)
            ) { Text("Stop protection", fontSize = 16.sp) }
        } else {
            Button(
                onClick = { toggle() },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Black)
            ) { Text("Start protection", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }

        Spacer(Modifier.height(20.dp))
        Card2 {
            Text("Blocked this session: $blocked", color = Cream, fontSize = 16.sp)
            Text("Last blocked: ${last ?: "—"}", color = CreamDim, fontSize = 14.sp)
        }

        Spacer(Modifier.height(16.dp))
        Card2 {
            Text("Blocklist", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("A domain also blocks all its subdomains.", color = CreamDim, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; inputError = false },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    isError = inputError,
                    placeholder = { Text("example.com", color = CreamDim) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Cream, unfocusedTextColor = Cream,
                        focusedBorderColor = Cream, unfocusedBorderColor = CreamDim,
                        cursorColor = Cream
                    )
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { addDomain() },
                    colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Black)
                ) { Text("Add") }
            }
            domains.forEach { d ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(d, color = Cream, modifier = Modifier.weight(1f))
                    TextButton(onClick = { removeDomain(d) }) { Text("Remove", color = CreamDim) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Notifications are used only to tell you when a blocked domain was attempted. " +
                "Everything runs on this phone; nothing is sent anywhere.",
            color = CreamDim, fontSize = 12.sp, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun Card2(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Card, RoundedCornerShape(20.dp)).padding(16.dp),
        content = content
    )
}

/** Animated shield: rings pulse outward while protection is active, fade to dim when off. */
@Composable
private fun ShieldPulse(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val p by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "p"
    )
    val ring by animateColorAsState(
        if (active) Cream else CreamDim.copy(alpha = 0.35f), tween(600), label = "ring"
    )
    Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val base = size.minDimension / 2 * 0.55f
            val max = size.minDimension / 2
            if (active) {
                for (k in 0..1) {
                    val q = (p + k * 0.5f) % 1f
                    drawCircle(
                        Cream.copy(alpha = (1f - q) * 0.35f),
                        radius = base + (max - base) * q,
                        style = Stroke(2.dp.toPx())
                    )
                }
            }
            drawCircle(ring.copy(alpha = 0.12f), radius = base)
            drawCircle(ring, radius = base, style = Stroke(4.dp.toPx()))
        }
        Text(if (active) "ON" else "OFF", color = ring, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    }
}

// =====================================================================
//  PART 2: VPN service (DNS filtering, blocking, alerts, revocation)
//
//  How it works:
//  1. We create a fake VPN with a fake DNS server address (10.111.222.2).
//  2. Android sends ONLY DNS queries (to that address) into our VPN.
//  3. Blocked domain -> reply NXDOMAIN (domain does not exist).
//     Allowed domain -> forward to a real DNS server, return its answer.
//  No browsing history is stored. Only in-memory counters.
// =====================================================================

class BlockVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.blockmind.START"
        const val ACTION_STOP = "com.blockmind.STOP"

        private const val VPN_ADDRESS = "10.111.222.1"
        private const val FAKE_DNS = "10.111.222.2"
        private const val UPSTREAM_DNS = "8.8.8.8" // later you can use a family-filter DNS here too

        private const val CH_STATUS = "status"
        private const val CH_ALERT = "alert"
        private const val ID_STATUS = 1
        private const val ID_ALERT = 2
        private const val TAG = "BlockMind"

        // Live state for the UI (memory only, nothing saved to disk)
        val running = MutableStateFlow(false)
        val blockedCount = MutableStateFlow(0)
        val lastBlocked = MutableStateFlow<String?>(null)

        fun start(ctx: Context) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, BlockVpnService::class.java).setAction(ACTION_START)
        )

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, BlockVpnService::class.java).setAction(ACTION_STOP))
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    private var pool: ExecutorService? = null
    private val lastNotified = HashMap<String, Long>()
    private val debug by lazy { (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }
        startVpn()
        return START_STICKY
    }

    /** Called by Android when the user turns the VPN off in Settings or another VPN app takes over. */
    override fun onRevoke() {
        postAlert(
            "Protection stopped",
            "VPN was turned off or replaced by another VPN. Tap to turn protection back on.",
            ID_STATUS + 100
        )
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun startVpn() {
        if (running.value) return
        createChannels()
        ServiceCompat.startForeground(
            this, ID_STATUS, statusNotification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0
        )

        val pfd = Builder()
            .setSession("BlockMind")
            .setMtu(1500)
            .addAddress(VPN_ADDRESS, 24)
            .addDnsServer(FAKE_DNS)
            .addRoute(FAKE_DNS, 32)   // only DNS traffic enters the VPN
            .setBlocking(true)
            .establish()

        if (pfd == null) { // VPN permission not granted
            postAlert("Permission needed", "Open BlockMind and allow the VPN connection.", ID_STATUS + 101)
            stopSelf()
            return
        }

        tun = pfd
        pool = Executors.newFixedThreadPool(8)
        running.value = true
        worker = Thread({ runLoop(pfd) }, "blockmind-dns").also { it.start() }
    }

    private fun stopVpn() {
        running.value = false
        worker?.interrupt(); worker = null
        pool?.shutdownNow(); pool = null
        try { tun?.close() } catch (_: IOException) {}
        tun = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    // ---------------------------------------------------------------- packet loop

    private fun runLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buf = ByteArray(32767)
        try {
            while (!Thread.currentThread().isInterrupted) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) handlePacket(buf, n, output)
            }
        } catch (e: IOException) {
            if (debug) Log.d(TAG, "loop ended: ${e.message}")
        } catch (e: Throwable) {
            CrashLog.record(this, e)
        }
    }

    private fun handlePacket(pkt: ByteArray, len: Int, out: FileOutputStream) {
        if (len < 28) return
        if ((pkt[0].toInt() shr 4) != 4) return            // IPv4 only
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if ((pkt[9].toInt() and 0xFF) != 17) return        // UDP only
        if (len < ihl + 8) return
        if (Net.u16(pkt, ihl + 2) != 53) return            // DNS port only

        val srcIp = pkt.copyOfRange(12, 16)
        val dstIp = pkt.copyOfRange(16, 20)
        val srcPort = Net.u16(pkt, ihl)
        val udpLen = Net.u16(pkt, ihl + 4)
        val dnsStart = ihl + 8
        val dnsEnd = minOf(len, ihl + udpLen)
        if (dnsEnd <= dnsStart) return
        val query = pkt.copyOfRange(dnsStart, dnsEnd)      // copy: buffer is reused

        val name = Dns.parseName(query)?.first
        val blocked = name != null && Blocklist.isBlocked(this, name)
        if (debug) Log.d(TAG, "query=$name blocked=$blocked")

        if (blocked && name != null) onBlocked(name)

        pool?.execute {
            val reply = if (blocked) Dns.nxdomain(query) else forward(query)
            if (reply != null) {
                // swap addresses/ports for the reply
                val packet = Net.buildUdp(dstIp, srcIp, 53, srcPort, reply)
                try { synchronized(out) { out.write(packet) } } catch (_: IOException) {}
            }
        }
    }

    /** Send an allowed query to the real DNS server. protect() keeps this socket OUTSIDE our VPN (no loop). */
    private fun forward(query: ByteArray): ByteArray? {
        var s: DatagramSocket? = null
        return try {
            s = DatagramSocket()
            protect(s)
            s.soTimeout = 4000
            s.connect(InetSocketAddress(UPSTREAM_DNS, 53))
            s.send(DatagramPacket(query, query.size))
            val buf = ByteArray(4096)
            val resp = DatagramPacket(buf, buf.size)
            s.receive(resp)
            buf.copyOf(resp.length)
        } catch (_: Exception) {
            null
        } finally {
            s?.close()
        }
    }

    // ---------------------------------------------------------------- alerts

    private fun onBlocked(domain: String) {
        blockedCount.value = blockedCount.value + 1
        lastBlocked.value = domain
        val now = System.currentTimeMillis()
        synchronized(lastNotified) {
            if (now - (lastNotified[domain] ?: 0L) < 10_000) return  // max 1 alert / 10s / domain
            lastNotified[domain] = now
        }
        postAlert(
            "Blocked: $domain",
            "You made a commitment. Take a breath — you've got this.",
            ID_ALERT
        )
    }

    private fun postAlert(title: String, text: String, id: Int) {
        createChannels()
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        // If POST_NOTIFICATIONS is denied, Android simply does not show it.
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(id, n)
    }

    private fun statusNotification() = NotificationCompat.Builder(this, CH_STATUS)
        .setSmallIcon(android.R.drawable.ic_lock_lock)
        .setContentTitle("BlockMind protection active")
        .setContentText("Blocking is running locally on your phone.")
        .setContentIntent(openAppIntent())
        .setOngoing(true)
        .build()

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Protection status", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Blocked attempts", NotificationManager.IMPORTANCE_DEFAULT))
    }
}

// =====================================================================
//  PART 3: Helpers (blocklist storage, DNS parsing, IP/UDP packets)
// =====================================================================

object Blocklist {
    private const val PREFS = "blockmind"
    private const val KEY = "domains"
    private val DEFAULT = setOf("example.com")

    fun load(ctx: Context): Set<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, DEFAULT) ?: DEFAULT

    fun save(ctx: Context, domains: Set<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, HashSet(domains)).apply()
    }

    /** "https://www.Example.com/abc" -> "example.com" (null if it doesn't look like a domain) */
    fun normalize(input: String): String? {
        var d = input.trim().lowercase()
        d = d.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        d = d.substringBefore('/').substringBefore('?').substringBefore(':').trim('.')
        return if (d.contains('.') && d.all { it.isLetterOrDigit() || it == '.' || it == '-' }) d else null
    }

    /** example.com blocks example.com AND any subdomain (a.b.example.com). */
    fun isBlocked(ctx: Context, name: String): Boolean {
        val list = load(ctx)
        var d = name
        while (true) {
            if (d in list) return true
            val dot = d.indexOf('.')
            if (dot < 0) return false
            d = d.substring(dot + 1)
        }
    }
}

object Dns {
    /** Returns (domain name, offset where the question section ends) or null. */
    fun parseName(q: ByteArray): Pair<String, Int>? {
        if (q.size < 17 || Net.u16(q, 4) < 1) return null
        var i = 12
        val sb = StringBuilder()
        while (true) {
            if (i >= q.size) return null
            val l = q[i].toInt() and 0xFF
            if (l == 0) { i++; break }
            if ((l and 0xC0) != 0) return null            // compression pointers are not used in questions
            if (i + 1 + l > q.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(q, i + 1, l, Charsets.US_ASCII).lowercase())
            i += 1 + l
        }
        if (i + 4 > q.size) return null                    // QTYPE + QCLASS
        return sb.toString() to (i + 4)
    }

    /** Builds an "NXDOMAIN" (domain does not exist) reply from the query. */
    fun nxdomain(q: ByteArray): ByteArray? {
        val end = parseName(q)?.second ?: return null
        val r = q.copyOfRange(0, end)
        r[2] = (0x80 or (q[2].toInt() and 0x01)).toByte()  // QR=1 (response), keep RD bit
        r[3] = 0x83.toByte()                               // RA=1, RCODE=3 (NXDOMAIN)
        for (k in 6..11) r[k] = 0                          // no answer/authority/extra records
        return r
    }
}

object Net {
    fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun put16(b: ByteArray, o: Int, v: Int) {
        b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte()
    }

    private fun checksum(d: ByteArray, off: Int, len: Int, initial: Long = 0): Int {
        var sum = initial
        var i = off
        val end = off + len
        while (i + 1 < end) { sum += u16(d, i); i += 2 }
        if (i < end) sum += (d[i].toInt() and 0xFF) shl 8
        while ((sum shr 16) != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    fun buildUdp(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val total = 20 + udpLen
        val p = ByteArray(total)
        p[0] = 0x45                       // IPv4, header 20 bytes
        put16(p, 2, total)
        put16(p, 6, 0x4000)               // Don't Fragment
        p[8] = 64                         // TTL
        p[9] = 17                         // UDP
        System.arraycopy(srcIp, 0, p, 12, 4)
        System.arraycopy(dstIp, 0, p, 16, 4)
        put16(p, 10, checksum(p, 0, 20))
        put16(p, 20, srcPort); put16(p, 22, dstPort); put16(p, 24, udpLen)
        System.arraycopy(payload, 0, p, 28, payload.size)
        val pseudo = u16(p, 12).toLong() + u16(p, 14) + u16(p, 16) + u16(p, 18) + 17 + udpLen
        var c = checksum(p, 20, udpLen, pseudo)
        if (c == 0) c = 0xFFFF
        put16(p, 26, c)
        return p
    }
}

// =====================================================================
//  PART 4: Crash recorder (saves the last error so the app can show it)
// =====================================================================

object CrashLog {
    private const val PREFS = "blockmind"
    private const val KEY = "last_error"
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            record(app, e)
            old?.uncaughtException(t, e)
        }
    }

    fun record(ctx: Context, e: Throwable) {
        val text = Log.getStackTraceString(e).take(1500)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, text).commit()
    }

    fun read(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
