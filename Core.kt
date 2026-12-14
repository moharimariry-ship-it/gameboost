package com.gameboost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import rikka.shizuku.Shizuku

fun Context.prefs() = getSharedPreferences("gameboost", Context.MODE_PRIVATE)
fun Context.getSet(k: String): Set<String> = prefs().getStringSet(k, emptySet())!!.toSet()
fun Context.putSet(k: String, v: Set<String>) = prefs().edit().putStringSet(k, v).apply()

object Booster {
    const val SHIZUKU = "moe.shizuku.privileged.api"

    fun binderUp(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }

    fun ready(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    @Suppress("DEPRECATION")
    fun sh(cmd: String): String = try {
        val p = Shizuku.newProcess(arrayOf("sh", "-c", "{ $cmd; } 2>&1"), null, null)
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out
    } catch (e: Throwable) { "" }

    fun imePkg(c: Context): String? =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    private fun protectedPkgs(c: Context): Set<String> {
        val s = mutableSetOf(c.packageName, SHIZUKU, "com.android.systemui")
        c.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        )?.activityInfo?.packageName?.let { s.add(it) }
        imePkg(c)?.let { s.add(it) }
        try { c.getSystemService(TelecomManager::class.java).defaultDialerPackage?.let { s.add(it) } } catch (_: Throwable) {}
        try { Telephony.Sms.getDefaultSmsPackage(c)?.let { s.add(it) } } catch (_: Throwable) {}
        return s
    }

    private fun denied(p: String) =
        p == "android" || p.startsWith("com.android.") || p.startsWith("com.google.android.gms") ||
            p.startsWith("com.google.android.gsf") || p.startsWith("com.google.android.inputmethod") ||
            p.startsWith("com.google.android.apps.nexuslauncher")

    private fun runningPkgs(): Set<String>? {
        val out = sh("ps -A -o NAME")
        if (out.isBlank()) return null
        return out.lineSequence().map { it.trim().substringBefore(':') }.filter { it.contains('.') }.toSet()
    }

    /** Force-stop semua app pengguna yang sedang berjalan, kecuali yang dilindungi. Pulangkan senarai yang ditutup. */
    fun boost(c: Context, keep: Set<String>): List<String> {
        if (!ready()) return emptyList()
        val inclUpd = c.prefs().getBoolean("incl_upd", false)
        val skip = c.getSet("excluded") + keep + protectedPkgs(c)
        val running = runningPkgs()
        val targets = c.packageManager.getInstalledApplications(0).filter { a ->
            val sys = (a.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val upd = (a.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val typeOk = !sys || (inclUpd && upd)
            typeOk && a.packageName !in skip && !denied(a.packageName) &&
                (running == null || a.packageName in running)
        }.map { it.packageName }
        if (targets.isEmpty()) return emptyList()
        sh(targets.joinToString("; ") { "am force-stop $it" })
        return targets
    }
}

class GameService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var lastCheck = 0L
    private var active = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("svc", "Game Boost aktif", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("done", "Game tamat", NotificationManager.IMPORTANCE_DEFAULT))
        val n = Notification.Builder(this, "svc")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Game Boost aktif")
            .setContentText("Menunggu game dibuka")
            .build()
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
        lastCheck = System.currentTimeMillis() - 60000
        active = false
        h.removeCallbacksAndMessages(null)
        h.post(tick)
        return START_STICKY
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            try { poll() } catch (_: Throwable) {}
            h.postDelayed(this, 1500)
        }
    }

    private fun poll() {
        val now = System.currentTimeMillis()
        val usm = getSystemService(UsageStatsManager::class.java)
        val ev = usm.queryEvents(lastCheck - 1000, now)
        lastCheck = now
        val e = UsageEvents.Event()
        var fg: String? = null
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            @Suppress("DEPRECATION")
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) fg = e.packageName
        }
        if (fg == null) return
        val games = getSet("games")
        if (fg in games) {
            if (!active) {
                active = true
                Thread {
                    val r = Booster.boost(this, games)
                    putSet("stopped", r.toSet())
                }.start()
            }
        } else if (active) {
            if (fg == "com.android.systemui" || fg == Booster.imePkg(this)) return
            active = false
            endSession()
        }
    }

    private fun endSession() {
        val n = getSet("stopped").size
        if (n == 0) return
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra("tab", 3)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        getSystemService(NotificationManager::class.java).notify(
            2,
            Notification.Builder(this, "done")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Game tamat")
                .setContentText("$n app ditutup tadi. Tekan untuk buka semula.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
        )
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
