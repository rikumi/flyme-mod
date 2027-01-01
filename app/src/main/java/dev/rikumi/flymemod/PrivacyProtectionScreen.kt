package dev.rikumi.flymemod

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val PRIVACY_HOSTS_MODULE_ID = "flymemod_privacy_hosts"
private const val PRIVACY_HOSTS_MODDIR = "/data/adb/modules/$PRIVACY_HOSTS_MODULE_ID"
private const val PRIVACY_HOSTS_FALLBACK_DIR = "/data/adb/$PRIVACY_HOSTS_MODULE_ID"
private val PRIVACY_HOSTS_ASSET_FILES = listOf(
    "module.prop",
    "common.sh",
    "hosts.rules",
    "post-fs-data.sh",
    "service.sh",
    "late-load.sh",
    "action.sh",
    "uninstall.sh",
)

private const val PREF_PRIV_VENDOR_BG = "priv_persist_vendor_bg"
private const val PREF_PRIV_SYS_TELEM = "priv_persist_sys_telem"
private const val PREF_PRIV_BG_LOC = "priv_persist_bg_location"
private const val PREF_SAVED_LOC_IGN_WL = "priv_saved_loc_ignore_wl"

private val CARRIER_TELEMETRY_PACKAGES = listOf(
    "com.meizu.regservice",
    "com.flyme.telecom.usagedata.service",
)

private val VENDOR_TELEMETRY_PACKAGES = listOf(
    "com.meizu.commdiagnostic",
    "com.meizu.logreport",
    "com.meizu.dataservice",
    "com.meizu.feedback",
    "com.meizu.suggestion",
    "com.meizu.flyme.update",
    "com.qti.qcc",
    "com.qualcomm.qti.devicestatisticsservice",
    "com.qualcomm.qti.workloadclassifier",
)

// 带 PERSISTENT 标志的系统诊断包，仅用户级卸载无法立刻停掉已在运行的进程，需一并 disable 并结束残余进程。
private val PERSISTENT_TELEMETRY_PACKAGES = listOf(
    "com.meizu.commdiagnostic",
)

private val VENDOR_BG_SUPPRESS_PACKAGES = listOf(
    "com.meizu.alphame",
    "com.meizu.pps",
    "com.meizu.mstore",
    "com.meizu.mzsyncservice",
    "com.meizu.location",
)

private val VENDOR_AD_TRACKER_COMPONENTS = listOf(
    "com.meizu.cloud/.ad.AdService",
    "com.meizu.cloud/.tracker.PushTrackerService",
    "com.android.settings/com.meizu.settings.utils.burypoint.services.BuryPointServices",
    "com.android.permissioncontroller/com.meizu.safe.newpermission.ReportJobService",
)

private enum class PrivacyQuickFix {
    NONE,
    DISABLE_CARRIER_TELEMETRY,
    DISABLE_VENDOR_TELEMETRY,
    SUPPRESS_VENDOR_BG,
    DISABLE_SYSTEM_TELEMETRY,
    ENABLE_PRIVACY_HOSTS,
}

private data class PrivacyScanItem(
    val title: String,
    val subtitle: String,
    val severity: OptScanSeverity,
    val quickFix: PrivacyQuickFix = PrivacyQuickFix.NONE,
)

private data class PrivacySnapshot(
    val hasRoot: Boolean,
    val carrierInstalledCount: Int,
    val carrierActiveCount: Int,
    val vendorActiveCount: Int,
    val vendorBgAllowCount: Int,
    val vendorAdComponentEnabledCount: Int,
    val systemTelemetryOpenCount: Int,
    val hostsModuleInstalled: Boolean,
    val hostsActive: Boolean,
    val privateDnsHostname: Boolean,
    val bgLocationTightened: Boolean,
) {
    val carrierDisabled: Boolean get() = carrierActiveCount == 0
    val vendorDisabled: Boolean get() = vendorActiveCount == 0
    val vendorBgSuppressed: Boolean get() = vendorBgAllowCount == 0 && vendorAdComponentEnabledCount == 0
    val systemTelemetryDisabled: Boolean get() = systemTelemetryOpenCount == 0
    val allBasicEnabled: Boolean
        get() = carrierDisabled && vendorDisabled && vendorBgSuppressed && systemTelemetryDisabled
}

private fun setPrivacyPersistFlag(ctx: Context, key: String, value: Boolean) {
    optPersistPrefs(ctx).edit().putBoolean(key, value).apply()
}

private fun scanPrivacySnapshot(ctx: Context): PrivacySnapshot {
    ensurePersistedOptimizationsForCurrentSystemServer(ctx)
    val carrierList = CARRIER_TELEMETRY_PACKAGES.joinToString(" ")
    val vendorList = VENDOR_TELEMETRY_PACKAGES.joinToString(" ")
    val vendorBgList = VENDOR_BG_SUPPRESS_PACKAGES.joinToString(" ")
    val adCompList = VENDOR_AD_TRACKER_COMPONENTS.joinToString(" ")
    val script = """
        echo "UID=$(id -u)"
        enabled_pkgs=$(pm list packages -e --user 0 2>/dev/null)
        all_pkgs=$(pm list packages -u 2>/dev/null)

        c_inst=0; c_act=0
        for p in $carrierList; do
          echo "${'$'}all_pkgs" | grep -qx "package:${'$'}p" && c_inst=$((c_inst + 1))
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p" || pidof "${'$'}p" >/dev/null 2>&1; then
            c_act=$((c_act + 1))
          fi
        done
        echo "CARRIER_INST=${'$'}c_inst"
        echo "CARRIER_ACT=${'$'}c_act"

        v_act=0
        for p in $vendorList; do
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p" || pidof "${'$'}p" >/dev/null 2>&1; then
            v_act=$((v_act + 1))
          fi
        done
        echo "VENDOR_ACT=${'$'}v_act"

        vbg_allow=0
        for p in $vendorBgList; do
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}p"; then
            op=$(cmd appops get "${'$'}p" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr '\n' ' ')
            echo "${'$'}op" | grep -qE 'ignore|deny' || vbg_allow=$((vbg_allow + 1))
          fi
        done
        echo "VBG_ALLOW=${'$'}vbg_allow"

        ad_on=0
        for c in $adCompList; do
          pkg="${'$'}{c%%/*}"
          comp="${'$'}{c#*/}"
          short="${'$'}{comp#.}"
          if echo "${'$'}enabled_pkgs" | grep -qx "package:${'$'}pkg"; then
            dis=$(dumpsys package "${'$'}pkg" 2>/dev/null | sed -n '/disabledComponents:/,/enabledComponents:/p')
            if ! echo "${'$'}dis" | grep -qF "${'$'}short"; then
              ad_on=$((ad_on + 1))
            fi
          fi
        done
        echo "AD_COMP_ON=${'$'}ad_on"

        t_open=0
        [ "$(settings get system meizu_data_collection 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system meizu_log_collection 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system desktop_app_recommend 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system isSmartUpdateOn 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get system meizu_perf_config_update 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get global send_action_app_error 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get global activity_starts_logging_enabled 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        [ "$(settings get global upload_apk_enable 2>/dev/null)" = "1" ] && t_open=$((t_open + 1))
        pv=$(settings get global package_verifier_user_consent 2>/dev/null)
        [ "${'$'}pv" != "-1" ] && [ "${'$'}pv" != "0" ] && [ "${'$'}pv" != "null" ] && [ -n "${'$'}pv" ] && t_open=$((t_open + 1))
        echo "TELEM_OPEN=${'$'}t_open"

        hosts_mod=0
        hosts_ok=0
        for d in "$PRIVACY_HOSTS_MODDIR" "$PRIVACY_HOSTS_FALLBACK_DIR"; do
          if [ -d "${'$'}d" ]; then
            hosts_mod=1
            break
          fi
        done
        if grep -qE 'flymemod_privacy_hosts|uxip\.meizu\.com' /etc/hosts 2>/dev/null; then
          hosts_ok=1
        fi
        echo "HOSTS_MOD=${'$'}hosts_mod"
        echo "HOSTS_OK=${'$'}hosts_ok"
        echo "PDNS_MODE=$(settings get global private_dns_mode 2>/dev/null)"

        loc_ok=1
        loc_wl=$(settings get global location_background_throttle_package_whitelist 2>/dev/null)
        loc_ign=$(settings get global location_ignore_settings_package_whitelist 2>/dev/null)
        paired_loc=$(settings get global obtain_paired_device_location 2>/dev/null)
        find_on=$(settings get system isFindPhoneOn 2>/dev/null)
        [ -n "${'$'}loc_wl" ] && [ "${'$'}loc_wl" != "null" ] && loc_ok=0
        [ -n "${'$'}loc_ign" ] && [ "${'$'}loc_ign" != "null" ] && loc_ok=0
        [ "${'$'}paired_loc" != "0" ] && loc_ok=0
        [ "${'$'}find_on" = "1" ] && loc_ok=0
        echo "LOC_OK=${'$'}loc_ok"
    """.trimIndent()

    val out = runOptRoot(script)
    if (out == null) {
        return PrivacySnapshot(
            hasRoot = false, carrierInstalledCount = 0, carrierActiveCount = 0,
            vendorActiveCount = 0, vendorBgAllowCount = 0, vendorAdComponentEnabledCount = 0,
            systemTelemetryOpenCount = 0, hostsModuleInstalled = false, hostsActive = false,
            privateDnsHostname = false, bgLocationTightened = false,
        )
    }

    val kv = mutableMapOf<String, String>()
    out.lineSequence().forEach { line ->
        val idx = line.indexOf('=')
        if (idx > 0) kv[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
    }
    return PrivacySnapshot(
        hasRoot = kv["UID"] == "0",
        carrierInstalledCount = kv["CARRIER_INST"]?.toIntOrNull() ?: 0,
        carrierActiveCount = kv["CARRIER_ACT"]?.toIntOrNull() ?: 0,
        vendorActiveCount = kv["VENDOR_ACT"]?.toIntOrNull() ?: 0,
        vendorBgAllowCount = kv["VBG_ALLOW"]?.toIntOrNull() ?: 0,
        vendorAdComponentEnabledCount = kv["AD_COMP_ON"]?.toIntOrNull() ?: 0,
        systemTelemetryOpenCount = kv["TELEM_OPEN"]?.toIntOrNull() ?: 0,
        hostsModuleInstalled = kv["HOSTS_MOD"] == "1",
        hostsActive = kv["HOSTS_OK"] == "1",
        privateDnsHostname = kv["PDNS_MODE"] == "hostname",
        bgLocationTightened = kv["LOC_OK"] == "1",
    )
}

private fun buildPrivacyScanItems(s: PrivacySnapshot): List<PrivacyScanItem> {
    if (!s.hasRoot) {
        return listOf(
            PrivacyScanItem(
                title = "Root 权限状态",
                subtitle = "未获取 Root，无法执行隐私扫描与加固",
                severity = OptScanSeverity.WARN,
            ),
        )
    }
    val items = mutableListOf<PrivacyScanItem>()
    if (s.carrierInstalledCount > 0) {
        items += if (s.carrierActiveCount == 0) {
            PrivacyScanItem(
                title = "运营商自注册与遥测包",
                subtitle = "运营商自注册与网络统计包已移除且无残余进程",
                severity = OptScanSeverity.OK,
            )
        } else {
            PrivacyScanItem(
                title = "运营商自注册与遥测包",
                subtitle = "${s.carrierActiveCount} 个运营商遥测包处于启用或运行状态",
                severity = OptScanSeverity.WARN,
                quickFix = PrivacyQuickFix.DISABLE_CARRIER_TELEMETRY,
            )
        }
    }

    items += if (s.vendorDisabled) {
        PrivacyScanItem(
            title = "系统统计与诊断组件",
            subtitle = "统计、诊断抓包与更新组件均已移除且已停用",
            severity = OptScanSeverity.OK,
        )
    } else {
        PrivacyScanItem(
            title = "系统统计与诊断组件",
            subtitle = "${s.vendorActiveCount} 个系统统计或诊断组件仍启用/运行",
            severity = OptScanSeverity.WARN,
            quickFix = PrivacyQuickFix.DISABLE_VENDOR_TELEMETRY,
        )
    }

    items += if (s.vendorBgSuppressed) {
        PrivacyScanItem(
            title = "厂商常驻与云广告服务",
            subtitle = "厂商内置服务已限后台，云广告与埋点已停用",
            severity = OptScanSeverity.OK,
        )
    } else {
        val total = s.vendorBgAllowCount + s.vendorAdComponentEnabledCount
        PrivacyScanItem(
            title = "厂商常驻与云广告服务",
            subtitle = "$total 项厂商常驻或云广告埋点仍未受限",
            severity = OptScanSeverity.WARN,
            quickFix = PrivacyQuickFix.SUPPRESS_VENDOR_BG,
        )
    }

    items += if (s.systemTelemetryDisabled) {
        PrivacyScanItem(
            title = "系统遥测、云控与崩溃上报",
            subtitle = "体验收集、云控更新、日志与崩溃上报已关闭",
            severity = OptScanSeverity.OK,
        )
    } else {
        PrivacyScanItem(
            title = "系统遥测、云控与崩溃上报",
            subtitle = "${s.systemTelemetryOpenCount} 项系统遥测、云控或上报开关仍开启",
            severity = OptScanSeverity.WARN,
            quickFix = PrivacyQuickFix.DISABLE_SYSTEM_TELEMETRY,
        )
    }

    items += if (s.hostsActive || s.privateDnsHostname) {
        val sub = when {
            s.hostsActive && s.privateDnsHostname -> "Hosts 覆盖与私人 DNS 均已启用"
            s.hostsActive -> "隐私 Hosts 覆盖模块已生效"
            else -> "系统私人 DNS 加密过滤已启用"
        }
        PrivacyScanItem(
            title = "隐私域名拦截防护",
            subtitle = sub,
            severity = OptScanSeverity.OK,
        )
    } else {
        PrivacyScanItem(
            title = "隐私域名拦截防护",
            subtitle = if (s.hostsModuleInstalled) {
                "隐私 Hosts 模块未启用，点击挂载"
            } else {
                "未检测到隐私 Hosts 或私人 DNS"
            },
            severity = OptScanSeverity.WARN,
            quickFix = PrivacyQuickFix.ENABLE_PRIVACY_HOSTS,
        )
    }
    return items
}

private fun buildPackageDisableCmd(packages: List<String>, disable: Boolean): String {
    val list = packages.joinToString(" ")
    val persistentList = PERSISTENT_TELEMETRY_PACKAGES.filter { it in packages }.joinToString(" ")
    return if (disable) {
        val persistentBlock = if (persistentList.isNotEmpty()) {
            """
            for p in $persistentList; do
              pm disable "${'$'}p" >/dev/null 2>&1 || true
              for pid in $(pidof "${'$'}p" 2>/dev/null); do
                kill -9 "${'$'}pid" 2>/dev/null || true
              done
            done
            """.trimIndent()
        } else {
            ""
        }
        """
        for p in $list; do
          if pm list packages -e --user 0 2>/dev/null | grep -qx "package:${'$'}p"; then
            pm uninstall --user 0 "${'$'}p" >/dev/null 2>&1 || pm disable-user --user 0 "${'$'}p" >/dev/null 2>&1 || true
          fi
          am force-stop "${'$'}p" >/dev/null 2>&1 || true
        done
        $persistentBlock
        true
        """.trimIndent()
    } else {
        """
        for p in $list; do
          if pm list packages -u 2>/dev/null | grep -qx "package:${'$'}p"; then
            pm install-existing --user 0 "${'$'}p" >/dev/null 2>&1 || true
            pm enable --user 0 "${'$'}p" >/dev/null 2>&1 || pm enable "${'$'}p" >/dev/null 2>&1 || true
          fi
        done
        true
        """.trimIndent()
    }
}

private fun buildVendorBgSuppressCmd(suppress: Boolean): String {
    val mode = if (suppress) "ignore" else "allow"
    val compAction = if (suppress) "disable" else "enable"
    val pkgs = VENDOR_BG_SUPPRESS_PACKAGES.joinToString(" ")
    val comps = VENDOR_AD_TRACKER_COMPONENTS.joinToString(" ")
    return """
        for p in $pkgs; do
          if pm path "${'$'}p" >/dev/null 2>&1; then
            cmd appops set "${'$'}p" RUN_IN_BACKGROUND $mode 2>/dev/null || true
            cmd appops set "${'$'}p" RUN_ANY_IN_BACKGROUND $mode 2>/dev/null || true
          fi
        done
        for c in $comps; do
          pm $compAction "${'$'}c" >/dev/null 2>&1 || true
        done
    """.trimIndent()
}

private fun buildSystemTelemetryDisabledCmd(disable: Boolean): String = if (disable) {
    """
    settings put system meizu_data_collection 0
    settings put system meizu_log_collection 0
    settings put system desktop_app_recommend 0
    settings put system isSmartUpdateOn 0
    settings put system meizu_perf_config_update 0
    settings put global send_action_app_error 0
    settings put global activity_starts_logging_enabled 0
    settings put global upload_apk_enable 0
    settings put global package_verifier_user_consent -1
    """.trimIndent()
} else {
    """
    settings put system meizu_data_collection 1
    settings put system meizu_log_collection 1
    settings put system desktop_app_recommend 1
    settings put system isSmartUpdateOn 1
    settings put system meizu_perf_config_update 1
    settings put global send_action_app_error 1
    settings put global activity_starts_logging_enabled 1
    settings put global upload_apk_enable 1
    settings put global package_verifier_user_consent 1
    """.trimIndent()
}

private fun applyBgLocationTightened(ctx: Context, tighten: Boolean): Boolean {
    val prefs = optPersistPrefs(ctx)
    val cmd = if (tighten) {
        val origIgn = runOptRoot("settings get global location_ignore_settings_package_whitelist 2>/dev/null")?.trim().orEmpty()
        if (origIgn.isNotEmpty() && origIgn != "null") {
            prefs.edit().putString(PREF_SAVED_LOC_IGN_WL, origIgn).apply()
        }
        buildBgLocationTightenedCmd(true)
    } else {
        val savedIgn = prefs.getString(PREF_SAVED_LOC_IGN_WL, null)
        val restoreIgn = if (!savedIgn.isNullOrEmpty()) {
            "settings put global location_ignore_settings_package_whitelist '$savedIgn'"
        } else {
            "settings delete global location_ignore_settings_package_whitelist 2>/dev/null || true"
        }
        """
        $restoreIgn
        settings delete global location_background_throttle_package_whitelist 2>/dev/null || true
        settings put global obtain_paired_device_location 1
        settings put system isFindPhoneOn 1
        if pm path com.meizu.flyme.service.find >/dev/null 2>&1; then
          cmd appops set com.meizu.flyme.service.find RUN_IN_BACKGROUND allow 2>/dev/null || true
          cmd appops set com.meizu.flyme.service.find RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
        fi
        true
        """.trimIndent()
    }
    val ok = runOptRoot(cmd) != null
    if (ok) {
        setPrivacyPersistFlag(ctx, PREF_PRIV_BG_LOC, tighten)
        if (!tighten) prefs.edit().remove(PREF_SAVED_LOC_IGN_WL).apply()
    }
    return ok
}

private fun buildBgLocationTightenedCmd(tighten: Boolean): String = if (tighten) {
    """
    settings put global location_background_throttle_package_whitelist ""
    settings put global location_ignore_settings_package_whitelist ""
    settings put global obtain_paired_device_location 0
    settings put system isFindPhoneOn 0
    settings put system com.meizu.flyme.FindPhone 0
    if pm path com.meizu.flyme.service.find >/dev/null 2>&1; then
      cmd appops set com.meizu.flyme.service.find RUN_IN_BACKGROUND ignore 2>/dev/null || true
      cmd appops set com.meizu.flyme.service.find RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true
      am force-stop com.meizu.flyme.service.find 2>/dev/null || true
    fi
    true
    """.trimIndent()
} else {
    """
    settings delete global location_background_throttle_package_whitelist 2>/dev/null || true
    settings delete global location_ignore_settings_package_whitelist 2>/dev/null || true
    settings put global obtain_paired_device_location 1
    settings put system isFindPhoneOn 1
    if pm path com.meizu.flyme.service.find >/dev/null 2>&1; then
      cmd appops set com.meizu.flyme.service.find RUN_IN_BACKGROUND allow 2>/dev/null || true
      cmd appops set com.meizu.flyme.service.find RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
    fi
    """.trimIndent()
}

private fun applyPrivacyHosts(ctx: Context, enable: Boolean): Boolean {
    if (!enable) {
        val script = """
            for TARGET in "$PRIVACY_HOSTS_MODDIR" "$PRIVACY_HOSTS_FALLBACK_DIR"; do
              if [ -f "${'$'}TARGET/uninstall.sh" ]; then
                sh "${'$'}TARGET/uninstall.sh" >/dev/null 2>&1 || true
              fi
              rm -rf "${'$'}TARGET" 2>/dev/null || true
            done
            umount /system/etc/hosts 2>/dev/null || umount -l /system/etc/hosts 2>/dev/null || umount /etc/hosts 2>/dev/null || true
            exit 0
        """.trimIndent()
        return runOptRoot(script) != null
    }

    val stageDir = File(ctx.cacheDir, "privacy_hosts_stage")
    runCatching {
        stageDir.deleteRecursively()
        stageDir.mkdirs()
        for (name in PRIVACY_HOSTS_ASSET_FILES) {
            ctx.assets.open("privacy_hosts/$name").use { input ->
                File(stageDir, name).outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
    }.onFailure { return false }

    val stagePath = stageDir.absolutePath
    val script = """
        if [ -d /data/adb/modules ]; then
          TARGET="$PRIVACY_HOSTS_MODDIR"
          OLD="$PRIVACY_HOSTS_FALLBACK_DIR"
        else
          TARGET="$PRIVACY_HOSTS_FALLBACK_DIR"
          OLD="$PRIVACY_HOSTS_MODDIR"
        fi
        umount /system/etc/hosts 2>/dev/null || umount -l /system/etc/hosts 2>/dev/null || umount /etc/hosts 2>/dev/null || true
        if [ -d "${'$'}OLD" ]; then
          [ -f "${'$'}OLD/uninstall.sh" ] && sh "${'$'}OLD/uninstall.sh" >/dev/null 2>&1 || true
          rm -rf "${'$'}OLD" 2>/dev/null || true
        fi
        mkdir -p "${'$'}TARGET" || exit 1
        cp -f "$stagePath"/* "${'$'}TARGET"/ || exit 1
        touch "${'$'}TARGET/skip_mount"
        chmod 0755 "${'$'}TARGET"/*.sh 2>/dev/null || true
        chmod 0644 "${'$'}TARGET/module.prop" "${'$'}TARGET/hosts.rules" "${'$'}TARGET/skip_mount" 2>/dev/null || true
        rm -f "${'$'}TARGET/disable" "${'$'}TARGET/remove" 2>/dev/null || true
        sh "${'$'}TARGET/service.sh"
    """.trimIndent()
    val ok = runOptRoot(script) != null
    runCatching { stageDir.deleteRecursively() }
    return ok
}

internal fun buildPersistedPrivacyShell(ctx: Context, delayedOnly: Boolean = false): String {
    val prefs = optPersistPrefs(ctx)
    val cmds = mutableListOf<String>()
    if (!delayedOnly) {
        if (prefs.getBoolean(PREF_PRIV_SYS_TELEM, false)) cmds += buildSystemTelemetryDisabledCmd(true)
    }
    if (prefs.getBoolean(PREF_PRIV_VENDOR_BG, false)) cmds += buildVendorBgSuppressCmd(true)
    if (prefs.getBoolean(PREF_PRIV_BG_LOC, false)) cmds += buildBgLocationTightenedCmd(true)
    return cmds.joinToString("\n")
}

@Composable
internal fun PrivacyProtectionScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberScrollState()
    val overscrollOffset = remember { mutableFloatStateOf(0f) }

    var snapshot by remember { mutableStateOf<PrivacySnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }

    fun rescan(clearOld: Boolean = false) {
        scope.launch {
            if (clearOld) snapshot = null
            scanning = true
            val res = withContext(Dispatchers.IO) { scanPrivacySnapshot(ctx) }
            snapshot = res
            scanning = false
        }
    }

    fun runAction(key: String, block: () -> Boolean) {
        if (busyKey != null || scanning) return
        scope.launch {
            busyKey = key
            val ok = withContext(Dispatchers.IO) { block() }
            if (!ok) {
                Toast.makeText(ctx, "操作失败，请检查 Root 权限", Toast.LENGTH_SHORT).show()
            }
            val res = withContext(Dispatchers.IO) { scanPrivacySnapshot(ctx) }
            snapshot = res
            busyKey = null
        }
    }

    LaunchedEffect(Unit) { rescan() }

    val current = snapshot
    val scanItems = remember(current) { current?.let { buildPrivacyScanItems(it) }.orEmpty() }
    val warnCount = scanItems.count { it.severity == OptScanSeverity.WARN }
    val interactive = current != null && current.hasRoot && busyKey == null && !scanning
    val scanHeader = when {
        scanning && current == null -> "正在扫描隐私风险…"
        current == null || !current.hasRoot -> "隐私风险扫描"
        warnCount == 0 -> "隐私风险扫描 · 暂无可优化项"
        else -> "隐私风险扫描 · $warnCount 项可加固"
    }

    Scaffold(
        topBar = {
            FluixTopAppBar(
                title = "隐私防护",
                titleTag = "BETA",
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = MiuixIcons.Back,
                            contentDescription = "返回",
                            tint = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.size(FLUIX_BACK_ICON),
                        )
                    }
                },
                actions = { RestartMenu() },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .fluixOverscroll(listState, overscrollOffset)
                .verticalScroll(listState),
        ) {
            FluixSmallTitleWithAction(
                text = scanHeader,
                actionText = if (scanning) "扫描中…" else "重新扫描",
                actionEnabled = !scanning && busyKey == null,
                onActionClick = { rescan(clearOld = true) },
            )
            FluixCard {
                if (current == null) {
                    OptScanResultRow(
                        title = "正在扫描隐私暴露面",
                        subtitle = "检测运营商遥测、系统上报与域名拦截",
                        severity = OptScanSeverity.INFO,
                    )
                } else {
                    scanItems.forEachIndexed { idx, item ->
                        if (idx > 0) FluixItemDivider()
                        val actionLabel = if (item.quickFix != PrivacyQuickFix.NONE) "修复" else null
                        OptScanResultRow(
                            title = item.title,
                            subtitle = item.subtitle,
                            severity = item.severity,
                            actionLabel = actionLabel,
                            actionEnabled = interactive,
                            onActionClick = if (item.quickFix != PrivacyQuickFix.NONE) {
                                {
                                    when (item.quickFix) {
                                        PrivacyQuickFix.DISABLE_CARRIER_TELEMETRY -> runAction("carrier") {
                                            runOptRoot(buildPackageDisableCmd(CARRIER_TELEMETRY_PACKAGES, true)) != null
                                        }
                                        PrivacyQuickFix.DISABLE_VENDOR_TELEMETRY -> runAction("vendor") {
                                            runOptRoot(buildPackageDisableCmd(VENDOR_TELEMETRY_PACKAGES, true)) != null
                                        }
                                        PrivacyQuickFix.SUPPRESS_VENDOR_BG -> runAction("vendor_bg") {
                                            val ok = runOptRoot(buildVendorBgSuppressCmd(true)) != null
                                            if (ok) setPrivacyPersistFlag(ctx, PREF_PRIV_VENDOR_BG, true)
                                            ok
                                        }
                                        PrivacyQuickFix.DISABLE_SYSTEM_TELEMETRY -> runAction("sys_telem") {
                                            val ok = runOptRoot(buildSystemTelemetryDisabledCmd(true)) != null
                                            if (ok) setPrivacyPersistFlag(ctx, PREF_PRIV_SYS_TELEM, true)
                                            ok
                                        }
                                        PrivacyQuickFix.ENABLE_PRIVACY_HOSTS -> runAction("hosts") {
                                            applyPrivacyHosts(ctx, true)
                                        }
                                        PrivacyQuickFix.NONE -> Unit
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }

            FluixSmallTitle(text = "常规隐私防护")
            FluixCard {
                FluixSwitchPreference(
                    checked = current?.allBasicEnabled == true,
                    onCheckedChange = { enable ->
                        runAction("all_basic") {
                            val cmds = listOf(
                                buildPackageDisableCmd(CARRIER_TELEMETRY_PACKAGES, enable),
                                buildPackageDisableCmd(VENDOR_TELEMETRY_PACKAGES, enable),
                                buildVendorBgSuppressCmd(enable),
                                buildSystemTelemetryDisabledCmd(enable),
                            ).joinToString("\n")
                            val ok = runOptRoot(cmds) != null
                            if (ok) {
                                setPrivacyPersistFlag(ctx, PREF_PRIV_VENDOR_BG, enable)
                                setPrivacyPersistFlag(ctx, PREF_PRIV_SYS_TELEM, enable)
                            }
                            ok
                        }
                    },
                    title = "一键启用全部常规防护",
                    subtitle = "不含强力隐私保护分组",
                    enabled = interactive,
                )
                if (current == null || current.carrierInstalledCount > 0) {
                    FluixItemDivider()
                    FluixSwitchPreference(
                        checked = current?.carrierDisabled == true,
                        onCheckedChange = { enable ->
                            runAction("carrier") {
                                runOptRoot(buildPackageDisableCmd(CARRIER_TELEMETRY_PACKAGES, enable)) != null
                            }
                        },
                        title = "卸载运营商自注册与统计组件",
                        enabled = interactive,
                    )
                }
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.vendorDisabled == true,
                    onCheckedChange = { enable ->
                        runAction("vendor") {
                            runOptRoot(buildPackageDisableCmd(VENDOR_TELEMETRY_PACKAGES, enable)) != null
                        }
                    },
                    title = "停用系统统计、诊断与更新组件",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.vendorBgSuppressed == true,
                    onCheckedChange = { enable ->
                        runAction("vendor_bg") {
                            val ok = runOptRoot(buildVendorBgSuppressCmd(enable)) != null
                            if (ok) setPrivacyPersistFlag(ctx, PREF_PRIV_VENDOR_BG, enable)
                            ok
                        }
                    },
                    title = "限制厂商后台常驻并停用云广告",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.systemTelemetryDisabled == true,
                    onCheckedChange = { enable ->
                        runAction("sys_telem") {
                            val ok = runOptRoot(buildSystemTelemetryDisabledCmd(enable)) != null
                            if (ok) setPrivacyPersistFlag(ctx, PREF_PRIV_SYS_TELEM, enable)
                            ok
                        }
                    },
                    title = "关闭系统遥测、云控与崩溃上报",
                    subtitle = "含体验收集、智能更新、性能云控与崩溃上报",
                    enabled = interactive,
                )
            }

            FluixSmallTitle(text = "强力隐私保护")
            FluixCard {
                FluixSwitchPreference(
                    checked = current?.hostsActive == true,
                    onCheckedChange = { enable ->
                        runAction("hosts") { applyPrivacyHosts(ctx, enable) }
                    },
                    title = "启用隐私 Hosts 覆盖",
                    subtitle = "挂载 Flyme Mod Privacy Hosts 拦截系统遥测与广告域名",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.bgLocationTightened == true,
                    onCheckedChange = { enable ->
                        runAction("bg_loc") { applyBgLocationTightened(ctx, enable) }
                    },
                    title = "禁用后台定位与离线查找",
                    subtitle = "可能影响查找手机定位时效",
                    enabled = interactive,
                )
            }

            Box(Modifier.height(24.dp))
        }
    }
}
