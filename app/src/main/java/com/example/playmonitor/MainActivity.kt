package com.example.playmonitor

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

private val dayFmt = SimpleDateFormat("EEE d MMM", Locale.getDefault())
private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
private fun dur(ms: Long): String {
    val s = ms / 1000
    return "%dh %02dm %02ds".format(s / 3600, (s % 3600) / 60, s % 60)
}

private fun hasUsageAccess(c: Context): Boolean {
    val ops = c.getSystemService(AppOpsManager::class.java)
    return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) ==
        AppOpsManager.MODE_ALLOWED
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var unlocked by remember { mutableStateOf(false) }
    if (!unlocked) {
        PinScreen(isNew = !Cfg.hasPin(ctx)) { pin ->
            if (!Cfg.hasPin(ctx)) { Cfg.setPin(ctx, pin); unlocked = true; true }
            else if (Cfg.checkPin(ctx, pin)) { unlocked = true; true }
            else false
        }
    } else Home()
}

@Composable
fun PinScreen(isNew: Boolean, onSubmit: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center) {
        Text(if (isNew) "Parent setup: choose a PIN" else "Parent PIN", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(8); error = false },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            isError = error, label = { Text("4-8 digits") }, singleLine = true
        )
        if (error) Text("Wrong PIN", color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
        Button(onClick = { error = !onSubmit(pin) }, enabled = pin.length >= 4) { Text("Continue") }
    }
}

@Composable
fun Home() {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(bottomBar = {
        NavigationBar {
            listOf("Usage", "Games", "Setup").forEachIndexed { i, t ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i },
                    icon = { Text(listOf("📊", "🎮", "⚙️")[i]) }, label = { Text(t) })
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) { 0 -> UsageTab(); 1 -> GamesTab(); else -> SetupTab() }
        }
    }
}

@Composable
fun UsageTab() {
    val ctx = LocalContext.current
    val dao = remember { Db.get(ctx).dao() }
    val sessions by dao.sessions().collectAsState(emptyList())
    if (sessions.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text("No game sessions recorded yet")
        }
        return
    }
    val now = System.currentTimeMillis()
    val byDay = sessions.groupBy { dayFmt.format(Date(it.start)) }
    LazyColumn(Modifier.fillMaxSize()) {
        byDay.forEach { (day, list) ->
            item {
                val total = list.sumOf { (it.end ?: now) - it.start }
                val perGame = list.groupBy { it.label }.map { (g, l) -> "$g ${dur(l.sumOf { (it.end ?: now) - it.start })}" }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("$day · total ${dur(total)}", style = MaterialTheme.typography.titleMedium)
                    Text(perGame.joinToString("  |  "), fontSize = 12.sp)
                }
            }
            items(list, key = { it.id }) { SessionRow(it) }
        }
    }
}

@Composable
fun SessionRow(s: Session) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clickable { open = !open }) {
        Column(Modifier.padding(12.dp)) {
            Text(s.label, style = MaterialTheme.typography.titleSmall)
            val end = s.end
            Text("${timeFmt.format(Date(s.start))} – ${end?.let { timeFmt.format(Date(it)) } ?: "playing now"} · " +
                dur((end ?: System.currentTimeMillis()) - s.start), fontSize = 13.sp)
            if (open) {
                val shots by remember(s.id) { Db.get(ctx).dao().shots(s.id) }.collectAsState(emptyList())
                Spacer(Modifier.height(8.dp))
                if (shots.isEmpty()) Text("No photos", fontSize = 12.sp)
                LazyRow {
                    items(shots, key = { it.id }) { sh ->
                        Column(Modifier.padding(end = 6.dp)) {
                            AsyncImage(model = File(sh.path), contentDescription = null,
                                modifier = Modifier.size(110.dp), contentScale = ContentScale.Crop)
                            Text("${timeFmt.format(Date(sh.time))} ${if (sh.face) "face" else "no face"}", fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GamesTab() {
    val ctx = LocalContext.current
    val apps = remember {
        val pm = ctx.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != ctx.packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
    }
    var selected by remember { mutableStateOf(Cfg.games(ctx)) }
    Column {
        Text("Choose the games to monitor", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        LazyColumn {
            items(apps, key = { it.first }) { (pkg, label) ->
                Row(Modifier.fillMaxWidth().clickable {
                    selected = if (pkg in selected) selected - pkg else selected + pkg
                    Cfg.setGames(ctx, selected)
                }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = pkg in selected, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text(label)
                }
            }
        }
    }
}

@Composable
fun SetupTab() {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val cam = remember(refresh) { ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    val usage = remember(refresh) { hasUsageAccess(ctx) }
    val overlay = remember(refresh) { Settings.canDrawOverlays(ctx) }
    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var interval by remember { mutableFloatStateOf(Cfg.interval(ctx).toFloat()) }
    var retention by remember { mutableFloatStateOf(Cfg.retention(ctx).toFloat()) }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("1. Permissions", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { camLauncher.launch(Manifest.permission.CAMERA) }, enabled = !cam) {
                    Text(if (cam) "Camera ✓" else "Allow camera")
                }
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }, enabled = !usage) {
                    Text(if (usage) "Usage access ✓" else "Usage access")
                }
            }
            Button(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }, enabled = !overlay) { Text(if (overlay) "Display over apps ✓" else "Allow display over apps") }
            if (Build.VERSION.SDK_INT >= 33) {
                TextButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
            }
        }
        item {
            Text("2. Photo every ${interval.toInt()} seconds", style = MaterialTheme.typography.titleMedium)
            Slider(value = interval, onValueChange = { interval = it }, valueRange = 15f..180f,
                onValueChangeFinished = { Cfg.setInterval(ctx, interval.toInt()) })
            Text("Keep photos for ${retention.toInt()} days (default 7)", style = MaterialTheme.typography.titleMedium)
            Slider(value = retention, onValueChange = { retention = it }, valueRange = 1f..30f,
                onValueChangeFinished = { Cfg.setRetention(ctx, retention.toInt()) })
        }
        item {
            Text("3. Monitoring", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { MonitorService.start(ctx) }, enabled = cam && usage) { Text("Start") }
                OutlinedButton(onClick = { MonitorService.stop(ctx) }) { Text("Stop") }
            }
            Spacer(Modifier.height(8.dp))
            Text("Tap Start once. It then runs in the background, restarts after a reboot, and begins " +
                "recording automatically whenever a selected game opens. \"Display over apps\" is what lets " +
                "Android allow the camera to start in the background; without it only play time is logged. " +
                "A notification and the camera indicator always show while it runs.", fontSize = 12.sp)
        }
    }
}
