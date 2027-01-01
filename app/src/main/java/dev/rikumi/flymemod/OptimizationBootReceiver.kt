package dev.rikumi.flymemod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean

private const val OPT_PERSIST_PREFS = "flyme_opt_persist"
private const val PREF_LAST_SYNCED_SS_PID = "opt_persist_last_ss_pid"
private const val PREF_THIRD_PARTY_REPAIRED_V1 = "opt_removed_third_party_repaired_v1"

private const val LEGACY_BAT_AGG_WAKELOCK = "bat_persist_agg_wakelock"
private const val LEGACY_BAT_AGG_DOZE = "bat_persist_agg_doze"
private const val LEGACY_BAT_AGG_BG = "bat_persist_agg_bg"
private const val LEGACY_PRIV_APPLIST = "priv_persist_commercial_applist"
private const val LEGACY_PRIV_LAN = "priv_persist_commercial_lan"
private const val LEGACY_PRIV_SENSOR = "priv_persist_motion_sensor"
private const val LEGACY_PRIV_CLIPBOARD = "priv_persist_global_clipboard"

private val LEGACY_COMMERCIAL_PACKAGES = listOf(
    "com.tencent.mm",
    "com.tencent.mobileqq",
    "com.tencent.wework",
    "com.taobao.taobao",
    "com.taobao.idlefish",
    "com.eg.android.AlipayGphone",
    "com.netease.cloudmusic",
    "com.xingin.xhs",
    "com.ss.android.ugc.aweme",
    "com.jingdong.app.mall",
    "com.xunmeng.pinduoduo",
    "com.sankuai.meituan",
)

private val flymeRepairInFlight = AtomicBoolean(false)

internal fun optPersistPrefs(ctx: Context): SharedPreferences =
    ctx.applicationContext.getSharedPreferences(OPT_PERSIST_PREFS, Context.MODE_PRIVATE)

internal fun runOptRoot(command: String): String? {
    fun exec(vararg args: String): String? = runCatching {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { w ->
            w.write(command)
            if (!command.endsWith("\n")) w.newLine()
            w.flush()
        }
        val out = p.inputStream.bufferedReader().use { it.readText() }
        if (p.waitFor() == 0) out else null
    }.getOrNull()
    return exec("su", "-M", "-c", "sh") ?: exec("su", "-c", "sh")
}

internal fun repairRemovedThirdPartyOpsSync(ctx: Context) {
    val appCtx = ctx.applicationContext
    val prefs = optPersistPrefs(appCtx)
    val hasLegacy = prefs.getBoolean(LEGACY_BAT_AGG_WAKELOCK, false) ||
        prefs.getBoolean(LEGACY_BAT_AGG_DOZE, false) ||
        prefs.getBoolean(LEGACY_BAT_AGG_BG, false) ||
        prefs.getBoolean(LEGACY_PRIV_APPLIST, false) ||
        prefs.getBoolean(LEGACY_PRIV_LAN, false) ||
        prefs.getBoolean(LEGACY_PRIV_SENSOR, false) ||
        prefs.getBoolean(LEGACY_PRIV_CLIPBOARD, false)
    if (prefs.getBoolean(PREF_THIRD_PARTY_REPAIRED_V1, false) && !hasLegacy) return
    if (!flymeRepairInFlight.compareAndSet(false, true)) return
    try {
        val cmds = mutableListOf<String>()
        cmds += """
            for p in $(pm list packages -3 2>/dev/null | sed 's/^package://'); do
              cur=$(cmd appops get "${'$'}p" READ_CLIPBOARD 2>/dev/null | tr '\n' ' ')
              if echo "${'$'}cur" | grep -qE 'default|ignore|deny'; then
                cmd appops set "${'$'}p" READ_CLIPBOARD allow 2>/dev/null || true
                cmd appops set --uid "${'$'}p" READ_CLIPBOARD allow 2>/dev/null || true
              fi
            done
        """.trimIndent()
        if (prefs.getBoolean(LEGACY_BAT_AGG_WAKELOCK, false)) {
            cmds += "for p in \$(pm list packages -3 2>/dev/null | sed 's/^package://'); do cmd appops set \"\$p\" WAKE_LOCK allow 2>/dev/null || true; cmd appops set --uid \"\$p\" WAKE_LOCK allow 2>/dev/null || true; done"
        }
        if (prefs.getBoolean(LEGACY_BAT_AGG_BG, false)) {
            cmds += "for p in \$(pm list packages -3 2>/dev/null | sed 's/^package://'); do cmd appops set \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; cmd appops set --uid \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; done"
        }
        val commercialList = LEGACY_COMMERCIAL_PACKAGES.joinToString(" ")
        if (prefs.getBoolean(LEGACY_PRIV_APPLIST, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && settings put secure \"\${p}_op_56\" 4 2>/dev/null || true; done"
        }
        if (prefs.getBoolean(LEGACY_PRIV_LAN, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && settings put secure \"\${p}_op_112\" 4 2>/dev/null || true; done"
        }
        if (prefs.getBoolean(LEGACY_PRIV_SENSOR, false)) {
            cmds += "for p in $commercialList; do pm path \"\$p\" >/dev/null 2>&1 && { settings put secure \"\${p}_op_78\" 4 2>/dev/null || true; cmd appops set \"\$p\" ACTIVITY_RECOGNITION allow 2>/dev/null || true; }; done"
        }
        cmds += "exit 0"
        if (runOptRoot(cmds.joinToString("\n")) != null) {
            prefs.edit()
                .remove(LEGACY_BAT_AGG_WAKELOCK)
                .remove(LEGACY_BAT_AGG_DOZE)
                .remove(LEGACY_BAT_AGG_BG)
                .remove(LEGACY_PRIV_APPLIST)
                .remove(LEGACY_PRIV_LAN)
                .remove(LEGACY_PRIV_SENSOR)
                .remove(LEGACY_PRIV_CLIPBOARD)
                .putBoolean(PREF_THIRD_PARTY_REPAIRED_V1, true)
                .apply()
        }
    } finally {
        flymeRepairInFlight.set(false)
    }
}

internal fun repairRemovedThirdPartyOpsAsync(ctx: Context) {
    val appCtx = ctx.applicationContext
    Thread { repairRemovedThirdPartyOpsSync(appCtx) }.start()
}

internal fun reapplyPersistedOptimizations(ctx: Context, scheduleDelayed: Boolean = false) {
    repairRemovedThirdPartyOpsSync(ctx)
    val immediate = buildString {
        val bat = buildPersistedBatteryShell(ctx, delayedOnly = false)
        if (bat.isNotBlank()) appendLine(bat)
        val priv = buildPersistedPrivacyShell(ctx, delayedOnly = false)
        if (priv.isNotBlank()) appendLine(priv)
    }.trim()
    if (immediate.isNotBlank()) {
        runOptRoot(immediate)
    }
    if (scheduleDelayed) {
        val delayed = buildString {
            val bat = buildPersistedBatteryShell(ctx, delayedOnly = true)
            if (bat.isNotBlank()) appendLine(bat)
            val priv = buildPersistedPrivacyShell(ctx, delayedOnly = true)
            if (priv.isNotBlank()) appendLine(priv)
        }.trim()
        if (delayed.isNotBlank()) {
            val script = """
                (
                  sleep 15
                  $delayed
                  sleep 30
                  $delayed
                ) >/dev/null 2>&1 &
            """.trimIndent()
            runOptRoot(script)
        }
    }
    val ssPid = runOptRoot("pidof system_server 2>/dev/null")?.trim().orEmpty()
    if (ssPid.isNotEmpty()) {
        optPersistPrefs(ctx).edit().putString(PREF_LAST_SYNCED_SS_PID, ssPid).apply()
    }
}

internal fun ensurePersistedOptimizationsForCurrentSystemServer(ctx: Context) {
    repairRemovedThirdPartyOpsSync(ctx)
    val immediate = buildString {
        val bat = buildPersistedBatteryShell(ctx, delayedOnly = false)
        if (bat.isNotBlank()) appendLine(bat)
        val priv = buildPersistedPrivacyShell(ctx, delayedOnly = false)
        if (priv.isNotBlank()) appendLine(priv)
    }.trim()
    if (immediate.isBlank()) return
    val currentPid = runOptRoot("pidof system_server 2>/dev/null")?.trim().orEmpty()
    if (currentPid.isEmpty()) return
    val lastPid = optPersistPrefs(ctx).getString(PREF_LAST_SYNCED_SS_PID, null)
    if (lastPid == currentPid) return
    reapplyPersistedOptimizations(ctx, scheduleDelayed = true)
}

class OptimizationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val appCtx = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    repairRemovedThirdPartyOpsSync(appCtx)
                } else {
                    reapplyPersistedOptimizations(appCtx, scheduleDelayed = true)
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
