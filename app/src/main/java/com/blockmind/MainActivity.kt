package com.blockmind

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

// =====================================================================
//  PART 1: UI  (black + warm cream theme)
// =====================================================================

private val Black = Color(0xFF0B0A09)
private val Card = Color(0xFF171513)
private val Cream = Color(0xFFF4EAD5)
private val CreamDim = Color(0xFFB9AE98)
private val Warn = Color(0xFFE59A8A)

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

    // ticks every second: drives countdowns and lock state
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    var domains by remember { mutableStateOf(Blocklist.load(ctx).toList().sorted()) }
    var input by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf(false) }
    var crash by remember { mutableStateOf(CrashLog.read(ctx)) }
    var vib by remember { mutableIntStateOf(Haptics.level(ctx)) }
    var smart by remember { mutableStateOf(Prefs.smart(ctx)) }
    var selectedDays by remember { mutableIntStateOf(30) }
    var customOn by remember { mutableStateOf(false) }
    var customText by remember { mutableStateOf("") }
    var confirmDays by remember { mutableStateOf<Int?>(null) }
    var pendingDays by remember { mutableStateOf<Int?>(null) }
    var codeToShow by remember { mutableStateOf<String?>(null) }
    var showEmergency by remember { mutableStateOf(false) }

    val locked = Commitment.isActive(ctx, now)
    val daysChoice: Int? = if (customOn) customText.toIntOrNull()?.coerceIn(1, 365) else selectedDays

    fun commit(days: Int) {
        codeToShow = Commitment.begin(ctx, days)
        BlockVpnService.start(ctx)
        now = System.currentTimeMillis()
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = pendingDays
        pendingDays = null
        if (r.resultCode == Activity.RESULT_OK) {
            if (d != null) commit(d) else BlockVpnService.start(ctx)
        }
    }

    /** Ask VPN consent if needed, then start (and begin a commitment if days != null). */
    fun ensureVpnThen(days: Int?) {
        val intent = VpnService.prepare(ctx)
        if (intent != null) {
            pendingDays = days
            vpnLauncher.launch(intent)
        } else if (days != null) commit(days) else BlockVpnService.start(ctx)
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // During a commitment, protection must be running: bring it back when the app is opened.
    LaunchedEffect(locked, running) {
        if (locked && !running) ensureVpnThen(null)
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
        if (Commitment.isActive(ctx)) return   // locked: add-only during a commitment
        val updated = domains.filter { it != d }
        Blocklist.save(ctx, updated.toSet())
        domains = updated
    }

    val remaining = Commitment.end(ctx) - now
    val total = (Commitment.end(ctx) - Commitment.start(ctx)).coerceAtLeast(1L)
    val progress = if (locked) ((now - Commitment.start(ctx)).toFloat() / total).coerceIn(0f, 1f) else 0f
    val ringLabel = when {
        locked -> "${(remaining + 86_399_999L) / 86_400_000L}d"
        running -> "ON"
        else -> "OFF"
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
        Text("Decide now. Not in the moment.", color = CreamDim, fontSize = 13.sp)
        Spacer(Modifier.height(20.dp))

        crash?.let { text ->
            Card2 {
                Text("Last error (screenshot this)", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(text, color = CreamDim, fontSize = 9.sp)
                TextButton(onClick = { CrashLog.clear(ctx); crash = null }) { Text("Clear", color = CreamDim) }
            }
            Spacer(Modifier.height(16.dp))
        }

        ShieldPulse(active = running, progress = progress, label = ringLabel)
        Spacer(Modifier.height(12.dp))

        if (locked) {
            Text("Locked · ${fmt(remaining)} left", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("Ends ${dateStr(Commitment.end(ctx))}", color = CreamDim, fontSize = 13.sp)
        } else {
            Text(
                if (running) "Protection is ACTIVE" else "Protection is OFF",
                color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(20.dp))

        // ---------------------------------------------------------- commitment
        if (locked) {
            Card2 {
                Text("Your commitment", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("Started ${dateStr(Commitment.start(ctx))}", color = CreamDim, fontSize = 13.sp)
                Text("Ends ${dateStr(Commitment.end(ctx))}", color = CreamDim, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Protection can't be stopped and sites can't be removed until then. " +
                        "Other VPN apps won't work during this time.",
                    color = CreamDim, fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                OutlineButton("Emergency unlock") { showEmergency = true }
            }
        } else {
            Card2 {
                Text("Make a commitment", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("Choose while you're thinking clearly.", color = CreamDim, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(7, 14, 30, 60, 90, 180).forEach { d ->
                        Chip("$d days", !customOn && selectedDays == d) { customOn = false; selectedDays = d }
                    }
                    Chip("Custom", customOn) { customOn = true }
                }
                if (customOn) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { customText = it.filter(Char::isDigit).take(3) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        placeholder = { Text("Days (1–365)", color = CreamDim) },
                        colors = fieldColors()
                    )
                }
                Spacer(Modifier.height(12.dp))
                CreamButton(
                    text = if (daysChoice != null) "Start commitment · $daysChoice days" else "Enter number of days",
                    enabled = daysChoice != null
                ) { confirmDays = daysChoice }
            }
            Spacer(Modifier.height(8.dp))
            if (running) {
                OutlineButton("Stop protection") { BlockVpnService.stop(ctx) }
            } else {
                TextButton(onClick = { ensureVpnThen(null) }) {
                    Text("Start without a commitment (testing)", color = CreamDim)
                }
            }
        }

        // ---------------------------------------------------------- stats
        Spacer(Modifier.height(16.dp))
        Card2 {
            Text("Blocked this session: $blocked", color = Cream, fontSize = 16.sp)
            Text("Last blocked: ${last ?: "—"}", color = CreamDim, fontSize = 14.sp)
        }

        // ---------------------------------------------------------- vibration
        Spacer(Modifier.height(16.dp))
        Card2 {
            Text("Vibration on a blocked attempt", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("Your phone buzzes first, before anything else.", color = CreamDim, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Off", "Low", "Medium", "Strong").forEachIndexed { i, label ->
                    Chip(label, vib == i) {
                        vib = i
                        Haptics.setLevel(ctx, i)
                        Haptics.buzz(ctx, i)
                    }
                }
            }
        }

        // ---------------------------------------------------------- smart filter
        Spacer(Modifier.height(16.dp))
        Card2 {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Smart filter", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Also uses Cloudflare Family DNS to catch adult sites that aren't in your list.",
                        color = CreamDim, fontSize = 12.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = smart || locked,
                    enabled = !locked,
                    onCheckedChange = { smart = it; Prefs.setSmart(ctx, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Black, checkedTrackColor = Cream,
                        uncheckedThumbColor = CreamDim, uncheckedTrackColor = Black,
                        disabledCheckedThumbColor = Black, disabledCheckedTrackColor = CreamDim
                    )
                )
            }
        }

        // ---------------------------------------------------------- blocklist
        Spacer(Modifier.height(16.dp))
        Card2 {
            Text("Blocklist", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (locked) "Locked: you can add sites, not remove them." else "A domain also blocks all its subdomains.",
                color = CreamDim, fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; inputError = false },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    isError = inputError,
                    placeholder = { Text("example.com", color = CreamDim) },
                    colors = fieldColors()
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
                    if (!locked) TextButton(onClick = { removeDomain(d) }) { Text("Remove", color = CreamDim) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Everything runs on this phone. Browsing history is never saved or sent anywhere. " +
                "Notifications only tell you when a blocked site was attempted.",
            color = CreamDim, fontSize = 12.sp, textAlign = TextAlign.Center
        )
    }

    // ---------------------------------------------------------- dialogs
    confirmDays?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDays = null },
            containerColor = Card, titleContentColor = Cream, textContentColor = CreamDim,
            title = { Text("Lock in $d days?") },
            text = {
                Text(
                    "Until ${dateStr(System.currentTimeMillis() + d * 86_400_000L)} you won't be able to stop " +
                        "protection or remove blocked sites. Other VPN apps won't work either.\n\n" +
                        "If you truly need out, Emergency unlock needs a partner code or a 24-hour wait."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDays = null; ensureVpnThen(d) }) {
                    Text("Lock it in", color = Cream, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDays = null }) { Text("Not yet", color = CreamDim) } }
        )
    }

    codeToShow?.let { code ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = Card, titleContentColor = Cream, textContentColor = CreamDim,
            title = { Text("Your partner code") },
            text = {
                Column {
                    Text(code, color = Cream, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Give this to someone you trust and ask them to keep it. " +
                            "It's shown only once and is the fastest way out in a real emergency. " +
                            "Then delete it from your own chats."
                    )
                }
            },
            confirmButton = { TextButton(onClick = { codeToShow = null }) { Text("Done", color = Cream, fontWeight = FontWeight.Bold) } },
            dismissButton = {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(
                        Intent.EXTRA_TEXT,
                        "My BlockMind unlock code: $code\nPlease keep it safe and only give it back for a real emergency."
                    )
                    ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Share", color = CreamDim) }
            }
        )
    }

    if (showEmergency) {
        EmergencyDialog(now = now) { showEmergency = false }
    }
}

@Composable
private fun EmergencyDialog(now: Long, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val req = Commitment.unlockRequestedAt(ctx)
    val left = if (req == 0L) -1L else Commitment.COOLDOWN_MS - (now - req)

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card, titleContentColor = Cream, textContentColor = CreamDim,
        title = { Text("Emergency unlock") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("This ends your commitment and its lock. Blocking stays on until you stop it yourself.")
                Spacer(Modifier.height(14.dp))
                Text("1. Partner code", color = Cream, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it; wrong = false },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = wrong,
                    placeholder = { Text("XXXX-XXXX", color = CreamDim) },
                    colors = fieldColors()
                )
                if (wrong) Text("That code is not right.", color = Warn, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                CreamButton("Unlock with code") {
                    if (Commitment.tryCode(ctx, code)) onClose() else wrong = true
                }
                Spacer(Modifier.height(16.dp))
                Text("2. Wait 24 hours", color = Cream, fontWeight = FontWeight.SemiBold)
                when {
                    req == 0L -> {
                        Text("Start a 24-hour wait. You can cancel it any time.", fontSize = 13.sp)
                        Spacer(Modifier.height(6.dp))
                        OutlineButton("Start 24h wait") { Commitment.requestUnlock(ctx) }
                    }
                    left > 0 -> {
                        Text("Unlock available in ${fmt(left)}", color = Cream)
                        TextButton(onClick = { Commitment.cancelUnlock(ctx) }) { Text("Cancel wait", color = CreamDim) }
                    }
                    else -> {
                        Text("The wait is over.", color = Cream)
                        Spacer(Modifier.height(6.dp))
                        CreamButton("Unlock now") { Commitment.unlockIfCooldownDone(ctx); onClose() }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close", color = Cream) } }
    )
}

private fun fmt(ms: Long): String {
    val s = maxOf(ms, 0L) / 1000
    val d = s / 86400
    val h = s % 86400 / 3600
    val m = s % 3600 / 60
    return if (d > 0) "${d}d ${h}h ${m}m" else "${h}h ${m}m ${s % 60}s"
}

private fun dateStr(ms: Long): String =
    SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date(ms))

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Cream, unfocusedTextColor = Cream,
    focusedBorderColor = Cream, unfocusedBorderColor = CreamDim,
    cursorColor = Cream
)

@Composable
private fun Card2(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Card, RoundedCornerShape(20.dp)).padding(16.dp),
        content = content
    )
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) Cream else Black)
            .border(1.dp, if (selected) Cream else CreamDim, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) { Text(text, color = if (selected) Black else Cream, fontSize = 14.sp) }
}

@Composable
private fun CreamButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Cream, contentColor = Black,
            disabledContainerColor = CreamDim.copy(alpha = 0.3f), disabledContentColor = Black.copy(alpha = 0.5f)
        )
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun OutlineButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, Cream),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream)
    ) { Text(text, fontSize = 15.sp) }
}

/** Shield: rings pulse while protection is active; a cream arc fills as the commitment progresses. */
@Composable
private fun ShieldPulse(active: Boolean, progress: Float, label: String) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val p by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "p"
    )
    val ring by animateColorAsState(
        if (active) Cream else CreamDim.copy(alpha = 0.35f), tween(600), label = "ring"
    )
    val sweep by animateFloatAsState(progress, tween(800), label = "sweep")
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
            if (sweep > 0f) {
                drawArc(
                    color = Cream, startAngle = -90f, sweepAngle = 360f * sweep, useCenter = false,
                    topLeft = Offset(center.x - base, center.y - base),
                    size = Size(base * 2, base * 2),
                    style = Stroke(7.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Text(label, color = ring, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    }
}

// =====================================================================
//  PART 2: VPN service
//
//  1. Fake VPN with a fake DNS server (10.111.222.2). Only DNS traffic enters it.
//  2. Each DNS query: our rules say BLOCK -> NXDOMAIN + vibrate + notify.
//     Otherwise forward to a family-filter DNS; if it answers 0.0.0.0
//     (its way of blocking) we count that as a block too.
//  3. During a commitment: Stop is ignored, revocation is repaired, reboot restarts.
//  No browsing history is stored. Only in-memory counters.
// =====================================================================

class BlockVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.blockmind.START"
        const val ACTION_STOP = "com.blockmind.STOP"

        private const val VPN_ADDRESS = "10.111.222.1"
        private const val FAKE_DNS = "10.111.222.2"

        private const val CH_STATUS = "status"
        private const val CH_ALERT = "alert"
        private const val ID_STATUS = 1
        private const val ID_ALERT = 2
        private const val TAG = "BlockMind"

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
    private val handler = Handler(Looper.getMainLooper())
    private val lastEvent = HashMap<String, Long>()
    private val lastNotified = HashMap<String, Long>()
    private val revokes = ArrayList<Long>()
    private val debug by lazy { (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (Commitment.isActive(this)) return START_STICKY   // locked: Stop is ignored
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }
        startVpn()
        return START_STICKY
    }

    /** Android calls this when the user disconnects the VPN in Settings or another VPN app takes over. */
    override fun onRevoke() {
        teardown()
        val now = System.currentTimeMillis()
        revokes.removeAll { now - it > 60_000 }
        revokes.add(now)
        if (Commitment.isActive(this) && revokes.size <= 5) {
            postAlert(
                "Protection was switched off",
                "Your commitment is active, so BlockMind is restoring protection.",
                ID_STATUS + 100
            )
            handler.postDelayed({ if (Commitment.isActive(this)) startVpn() }, 1500)
        } else {
            postAlert(
                "Protection stopped",
                "VPN was turned off or replaced by another VPN. Tap to turn protection back on.",
                ID_STATUS + 100
            )
            stopVpn()
            super.onRevoke()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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

    /** Close the tunnel and threads (keeps the service itself alive). */
    private fun teardown() {
        running.value = false
        worker?.interrupt(); worker = null
        pool?.shutdownNow(); pool = null
        try { tun?.close() } catch (_: IOException) {}
        tun = null
    }

    private fun stopVpn() {
        teardown()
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
        val verdict = if (name == null) Verdict.ALLOW else Blocklist.check(this, name)
        if (debug) Log.d(TAG, "query=$name verdict=$verdict")

        if (verdict == Verdict.BLOCK && name != null) onBlocked(name)

        try {
            pool?.execute {
                val reply = if (verdict != Verdict.ALLOW) Dns.nxdomain(query) else forward(query)
                // the family-filter DNS blocks by answering 0.0.0.0: count that as a block too
                if (verdict == Verdict.ALLOW && name != null && reply != null && Dns.isSinkhole(reply)) onBlocked(name)
                if (reply != null) {
                    val packet = Net.buildUdp(dstIp, srcIp, 53, srcPort, reply)   // swap addresses/ports
                    try { synchronized(out) { out.write(packet) } } catch (_: IOException) {}
                }
            }
        } catch (_: RejectedExecutionException) {
            // service is stopping
        }
    }

    private fun upstreams(): List<String> =
        if (Commitment.isActive(this) || Prefs.smart(this)) listOf("1.1.1.3", "1.0.0.3")   // Cloudflare Family
        else listOf("1.1.1.1", "8.8.8.8")

    private fun forward(query: ByteArray): ByteArray? {
        for (host in upstreams()) {
            val r = forwardTo(host, query)
            if (r != null) return r
        }
        return null
    }

    /** protect() keeps this socket OUTSIDE our VPN (no loop). */
    private fun forwardTo(host: String, query: ByteArray): ByteArray? {
        var s: DatagramSocket? = null
        return try {
            s = DatagramSocket()
            protect(s)
            s.soTimeout = 3000
            s.connect(InetSocketAddress(host, 53))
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

    /** Order matters: 1) vibrate immediately, 2) update counters, 3) notification. */
    private fun onBlocked(domain: String) {
        val now = System.currentTimeMillis()
        synchronized(lastEvent) {
            // browsers send several queries per attempt (A, AAAA, HTTPS): count once per 3s
            if (now - (lastEvent[domain] ?: 0L) < 3_000) return
            lastEvent[domain] = now
        }
        Haptics.buzz(this)
        blockedCount.update { it + 1 }
        lastBlocked.value = domain
        synchronized(lastNotified) {
            if (now - (lastNotified[domain] ?: 0L) < 10_000) return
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

/** After a reboot, bring protection back if a commitment is still running. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            if (Commitment.isActive(context) && VpnService.prepare(context) == null) {
                BlockVpnService.start(context)
            }
        } catch (e: Throwable) {
            CrashLog.record(context, e)
        }
    }
}

// =====================================================================
//  PART 3: Commitment, settings, vibration
// =====================================================================

object Commitment {
    const val COOLDOWN_MS = 24L * 60 * 60 * 1000
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"   // no look-alike characters

    private fun p(ctx: Context) = ctx.getSharedPreferences("blockmind", Context.MODE_PRIVATE)

    fun start(ctx: Context) = p(ctx).getLong("c_start", 0L)
    fun end(ctx: Context) = p(ctx).getLong("c_end", 0L)
    fun isActive(ctx: Context, now: Long = System.currentTimeMillis()) = end(ctx) > now
    fun unlockRequestedAt(ctx: Context) = p(ctx).getLong("c_unlock_req", 0L)

    /** Starts a commitment. Returns the partner code (shown once); only its salted hash is stored. */
    fun begin(ctx: Context, days: Int): String {
        val now = System.currentTimeMillis()
        val code = randomCode()
        val salt = randomCode()
        p(ctx).edit()
            .putLong("c_start", now)
            .putLong("c_end", now + days * 86_400_000L)
            .putInt("c_days", days)
            .putString("c_salt", salt)
            .putString("c_hash", hash(salt, code))
            .putLong("c_unlock_req", 0L)
            .commit()
        return code.chunked(4).joinToString("-")
    }

    /** Correct partner code ends the commitment immediately. */
    fun tryCode(ctx: Context, input: String): Boolean {
        val code = input.uppercase().filter { it.isLetterOrDigit() }
        val salt = p(ctx).getString("c_salt", null) ?: return false
        val saved = p(ctx).getString("c_hash", null) ?: return false
        if (code.isEmpty() || hash(salt, code) != saved) return false
        release(ctx)
        return true
    }

    fun requestUnlock(ctx: Context) {
        if (unlockRequestedAt(ctx) == 0L) p(ctx).edit().putLong("c_unlock_req", System.currentTimeMillis()).commit()
    }

    fun cancelUnlock(ctx: Context) {
        p(ctx).edit().putLong("c_unlock_req", 0L).commit()
    }

    fun unlockIfCooldownDone(ctx: Context): Boolean {
        val req = unlockRequestedAt(ctx)
        if (req != 0L && System.currentTimeMillis() - req >= COOLDOWN_MS) {
            release(ctx)
            return true
        }
        return false
    }

    private fun release(ctx: Context) {
        p(ctx).edit().putLong("c_end", 0L).putLong("c_unlock_req", 0L).remove("c_hash").remove("c_salt").commit()
    }

    private fun randomCode(): String {
        val r = SecureRandom()
        return (1..8).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
    }

    private fun hash(salt: String, code: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + code).toByteArray())
            .joinToString("") { "%02x".format(it) }
}

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("blockmind", Context.MODE_PRIVATE)
    fun smart(ctx: Context) = p(ctx).getBoolean("smart", true)
    fun setSmart(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("smart", v).apply() }
}

object Haptics {
    private const val KEY = "vib"   // 0 off, 1 low, 2 medium, 3 strong

    fun level(ctx: Context) = ctx.getSharedPreferences("blockmind", Context.MODE_PRIVATE).getInt(KEY, 2)
    fun setLevel(ctx: Context, v: Int) {
        ctx.getSharedPreferences("blockmind", Context.MODE_PRIVATE).edit().putInt(KEY, v).apply()
    }

    fun buzz(ctx: Context, lvl: Int = level(ctx)) {
        if (lvl <= 0) return
        val v = vibrator(ctx) ?: return
        if (!v.hasVibrator()) return
        val effect = when (lvl) {
            1 -> VibrationEffect.createOneShot(70, 80)
            2 -> VibrationEffect.createOneShot(220, 160)
            else -> VibrationEffect.createWaveform(longArrayOf(0, 350, 120, 350), intArrayOf(0, 255, 0, 255), -1)
        }
        v.vibrate(effect)
    }

    @Suppress("DEPRECATION")
    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31)
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
}

// =====================================================================
//  PART 4: Blocking rules, DNS parsing, IP/UDP packets
// =====================================================================

enum class Verdict { ALLOW, BLOCK, SILENT }   // SILENT = block without alerts (bypass routes)

object Blocklist {
    private const val PREFS = "blockmind"
    private const val KEY = "domains"
    private val DEFAULT = setOf("example.com")

    /** Whole top-level domains that exist only for adult content. */
    private val ADULT_TLDS = setOf("xxx", "porn", "adult", "sex")

    /** Unambiguous words; matched inside the domain name. */
    private val KEYWORDS = listOf("porn", "xnxx", "xvideos", "xhamster", "hentai")

    /** Encrypted-DNS servers and the Firefox "canary": blocked quietly so browsers fall back to our DNS. */
    private val BYPASS = setOf(
        "use-application-dns.net", "dns.google", "cloudflare-dns.com", "dns.quad9.net",
        "doh.opendns.com", "dns.nextdns.io", "doh.cleanbrowsing.org"
    )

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

    fun check(ctx: Context, name: String): Verdict {
        if (inSet(name, BYPASS)) return Verdict.SILENT
        if (name.substringAfterLast('.') in ADULT_TLDS) return Verdict.BLOCK
        if (inSet(name, load(ctx))) return Verdict.BLOCK
        if (KEYWORDS.any { name.contains(it) }) return Verdict.BLOCK
        return Verdict.ALLOW
    }

    /** "example.com" in the set matches example.com AND any subdomain (a.b.example.com). */
    private fun inSet(name: String, set: Set<String>): Boolean {
        var d = name
        while (true) {
            if (d in set) return true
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

    /** True if the reply contains an A/AAAA record of all zeros (how family-filter DNS says "blocked"). */
    fun isSinkhole(r: ByteArray): Boolean {
        val q = parseName(r) ?: return false
        var i = q.second
        val answers = Net.u16(r, 6)
        repeat(answers) {
            while (true) {                                 // skip the record name
                if (i >= r.size) return false
                val l = r[i].toInt() and 0xFF
                if (l == 0) { i++; break }
                if ((l and 0xC0) == 0xC0) { i += 2; break }
                i += 1 + l
            }
            if (i + 10 > r.size) return false
            val type = Net.u16(r, i)
            val rdlen = Net.u16(r, i + 8)
            i += 10
            if (i + rdlen > r.size) return false
            if ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16)) {
                var zero = true
                for (k in 0 until rdlen) if (r[i + k].toInt() != 0) zero = false
                if (zero) return true
            }
            i += rdlen
        }
        return false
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
//  PART 5: Crash recorder (saves the last error so the app can show it)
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
