package com.gameboost

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import rikka.shizuku.Shizuku

data class AppItem(val pkg: String, val label: String, val user: Boolean)

fun loadApps(c: Context): List<AppItem> {
    val pm = c.packageManager
    val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(q, 0)
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != c.packageName }
        .map { AppItem(it.packageName, it.loadLabel(pm).toString(), (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0) }
        .sortedBy { it.label.lowercase() }
}

fun hasUsage(c: Context): Boolean {
    val ops = c.getSystemService(AppOpsManager::class.java)
    @Suppress("DEPRECATION")
    val m = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
    return m == AppOpsManager.MODE_ALLOWED
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33)
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        val tab = intent?.getIntExtra("tab", 0) ?: 0
        setContent { MaterialTheme { Screen(tab) } }
    }
}

@Composable
fun Screen(startTab: Int) {
    val c = LocalContext.current
    var tab by remember { mutableStateOf(startTab) }
    val apps = remember { loadApps(c) }
    val titles = listOf("Mula", "Game", "Kecuali", "Ditutup")
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> StartTab(c)
            1 -> PickTab(apps.filter { it.user }, "games", "Pilih game anda")
            2 -> PickTab(apps, "excluded", "App yang TIDAK akan ditutup (penggera, bank, dll.)")
            else -> StoppedTab(c, apps)
        }
    }
}

@Composable
fun StartTab(c: Context) {
    var tick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val shUp = remember(tick) { Booster.binderUp() }
    val shOk = remember(tick) { Booster.ready() }
    val usage = remember(tick) { hasUsage(c) }
    var running by remember { mutableStateOf(c.prefs().getBoolean("running", false)) }
    var incl by remember { mutableStateOf(c.prefs().getBoolean("incl_upd", false)) }
    var msg by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Shizuku: " + when { shOk -> "berjalan & dibenarkan ✅"; shUp -> "berjalan, belum dibenarkan ⚠️"; else -> "tidak berjalan ❌" })
        Text("Akses penggunaan app: " + if (usage) "dibenarkan ✅" else "belum ❌")
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = {
            val i = c.packageManager.getLaunchIntentForPackage(Booster.SHIZUKU)
            if (i == null) msg = "Shizuku belum dipasang (pasang dari Play Store)." else c.startActivity(i)
        }, modifier = Modifier.fillMaxWidth()) { Text("1. Buka Shizuku (hidupkan di sana)") }
        OutlinedButton(onClick = {
            try { Shizuku.requestPermission(1) } catch (e: Throwable) { msg = "Hidupkan Shizuku dahulu." }
        }, modifier = Modifier.fillMaxWidth()) { Text("2. Beri kebenaran Shizuku") }
        OutlinedButton(onClick = {
            c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, modifier = Modifier.fillMaxWidth()) { Text("3. Beri akses penggunaan app") }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = incl, onCheckedChange = { incl = it; c.prefs().edit().putBoolean("incl_upd", it).apply() })
            Spacer(Modifier.width(8.dp))
            Text("Tutup juga app sistem yang dikemas kini (Chrome, YouTube)")
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            if (!running) {
                ContextCompat.startForegroundService(c, Intent(c, GameService::class.java))
                running = true
            } else {
                c.stopService(Intent(c, GameService::class.java))
                running = false
            }
            c.prefs().edit().putBoolean("running", running).apply()
        }, modifier = Modifier.fillMaxWidth()) { Text(if (running) "⏹ HENTI" else "▶ MULA") }
        OutlinedButton(onClick = {
            msg = "Menutup app…"
            Thread {
                val r = Booster.boost(c, c.getSet("games"))
                c.putSet("stopped", r.toSet())
                Handler(Looper.getMainLooper()).post { msg = "${r.size} app ditutup. Lihat tab Ditutup." }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) { Text("Uji: tutup app sekarang") }
        Spacer(Modifier.height(8.dp))
        Text(msg)
    }
}

@Composable
fun PickTab(list: List<AppItem>, key: String, title: String) {
    val c = LocalContext.current
    var sel by remember { mutableStateOf(c.getSet(key)) }
    Column(Modifier.fillMaxSize()) {
        Text(title, Modifier.padding(16.dp))
        LazyColumn {
            items(list, key = { it.pkg }) { a ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        sel = if (a.pkg in sel) sel - a.pkg else sel + a.pkg
                        c.putSet(key, sel)
                    }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = a.pkg in sel, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text(a.label)
                }
            }
        }
    }
}

@Composable
fun StoppedTab(c: Context, apps: List<AppItem>) {
    var stopped by remember { mutableStateOf(c.getSet("stopped")) }
    val labels = remember { apps.associate { it.pkg to it.label } }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("App yang ditutup tadi", Modifier.weight(1f))
            TextButton(onClick = { c.putSet("stopped", emptySet()); stopped = emptySet() }) { Text("Kosongkan") }
        }
        LazyColumn {
            items(stopped.toList().sortedBy { labels[it] ?: it }, key = { it }) { p ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(labels[p] ?: p, Modifier.weight(1f))
                    Button(onClick = {
                        c.packageManager.getLaunchIntentForPackage(p)?.let {
                            c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }) { Text("Buka") }
                }
            }
        }
    }
}
