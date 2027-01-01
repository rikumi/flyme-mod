package dev.rikumi.flymemod

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class OptScanSeverity { OK, WARN, INFO }

private enum class BatteryQuickFix {
    NONE,
    DISABLE_ADB_WIFI,
    FIX_AOD,
    FIX_SCAN_AND_WAKEUP,
    FIX_MOBILE_DATA,
    FIX_FREEZER_AND_NETREC,
    FIX_GMS_BLOAT,
    FIX_DOZE_TRIM,
    FIX_VERBOSE_LOGS,
}

private data class BatteryScanItem(
    val title: String,
    val subtitle: String,
    val severity: OptScanSeverity,
    val quickFix: BatteryQuickFix = BatteryQuickFix.NONE,
)

private data class BatterySnapshot(
    val hasRoot: Boolean,
    val adbWifiEnabled: Boolean,
    val multicastLockCount: Int,
    val dozeAlwaysOn: Boolean,
    val aodDisplayMode: Int, // 0=全天, 1=定时(默认), 2=轻触, 3=轻点
    val wifiScanAlways: Boolean,
    val bleScanAlways: Boolean,
    val wifiWakeupOn: Boolean,
    val mobileDataAlwaysOn: Boolean,
    val cachedAppsFreezer: Boolean,
    val networkRecDisabled: Boolean,
    val gmsInstalled: Boolean,
    val gmsRunningBloatCount: Int,
    val gmsDisabledBloatCount: Int,
    val dozeSystemBloatCount: Int,
    val logSpamUnsilencedCount: Int,
    val raiseWakeupOn: Boolean,
    val flipWakeupOn: Boolean,
    val aggressiveDozeEnabled: Boolean,
    val forcedAppStandbyEnabled: Boolean,
) {
    val scanAndWakeupOptimized: Boolean get() = !wifiScanAlways && !bleScanAlways && !wifiWakeupOn
    val aodPowerSaving: Boolean get() = !dozeAlwaysOn || aodDisplayMode == 2 || aodDisplayMode == 3
    val mobileDataOptimized: Boolean get() = !mobileDataAlwaysOn
    val gmsOptimized: Boolean
        get() = if (gmsInstalled) {
            gmsRunningBloatCount == 0 && gmsDisabledBloatCount >= 12 && networkRecDisabled
        } else {
            networkRecDisabled
        }
    val dozeOptimized: Boolean get() = dozeSystemBloatCount == 0
    val logsOptimized: Boolean get() = logSpamUnsilencedCount == 0
    val raiseFlipDisabled: Boolean get() = !raiseWakeupOn && !flipWakeupOn
    val allBasicEnabled: Boolean
        get() = scanAndWakeupOptimized && aodPowerSaving && mobileDataOptimized &&
            cachedAppsFreezer && gmsOptimized && dozeOptimized && logsOptimized
}

private const val PREF_BAT_SCAN = "bat_persist_scan"
private const val PREF_BAT_AOD = "bat_persist_aod"
private const val PREF_BAT_MOBILE_DATA = "bat_persist_mobile_data"
private const val PREF_BAT_FREEZER = "bat_persist_freezer"
private const val PREF_BAT_GMS = "bat_persist_gms"
private const val PREF_BAT_DOZE_TRIM = "bat_persist_doze_trim"
private const val PREF_BAT_LOGS = "bat_persist_logs"
private const val PREF_BAT_RAISE_FLIP = "bat_persist_raise_flip"
private const val PREF_BAT_AGG_DOZE = "bat_persist_agg_deep_doze"
private const val PREF_BAT_AGG_STANDBY = "bat_persist_agg_forced_standby"

private const val AGGRESSIVE_DOZE_CONSTANTS =
    "inactive_to=60000,sensing_to=0,locating_to=0,location_accuracy=20.0," +
        "motion_inactive_to=0,idle_after_inactive_to=0,idle_pending_to=60000," +
        "max_idle_pending_to=120000,idle_to=3600000,max_idle_to=21600000," +
        "light_after_inactive_to=60000,light_pre_idle_to=60000,light_idle_to=300000"

// 魅族 22 / Flyme 12 实测存在且可安全停用的 GMS 冗余常驻与统计服务（不影响 FCM 推送与 Play 商店）。
private val GMS_BLOAT_SERVICES = listOf(
    "com.google.android.gms/.remotegestures.api.RemoteGesturesService",
    "com.google.android.gms/.thunderbird.EmergencyPersistentService",
    "com.google.android.gms/.personalsafety.service.PSAService",
    "com.google.android.gms/.personalsafety.service.PersonalSafetyService",
    "com.google.android.gms/.personalsafety.service.SndDetectionService",
    "com.google.android.gms/.crisisalerts.init.CrisisAlertsPersistentService",
    "com.google.android.gms/.dtdi.lifecycle.LifecycleService",
    "com.google.android.gms/.homegraph.PersistentListenerService",
    "com.google.android.gms/.bankscamwarning.services.InCallProtectionPersistentService",
    "com.google.android.gms/.advancedprotection.service.AdvancedProtectionSyncService",
    "com.google.android.gms/.clearcut.uploader.QosUploaderService",
    "com.google.android.gms/.clearcut.debug.ClearcutDebugDumpService",
    "com.google.android.gms/.common.stats.GmsCoreStatsService",
    "com.google.android.gms/.ads.social.GcmSchedulerWakeupService",
    "com.google.android.gms/.nearby.presence.service.LifeCycleService",
    "com.google.android.gms/.findmydevice.spot.bleadvertising.OfflineBeaconService_Persistent",
    "com.google.android.gms/.home.wifipresence.WifiPresencePersistentService",
    "com.google.android.gms/com.google.android.contextmanager.service.ContextManagerService",
    "com.google.android.gms/.cast.devicesuggestions.SuggestionsProviderChimeraService",
    "com.google.android.gms/.magictether.service.TetherService",
    "com.google.android.gms/.magictether.wifisync.WifiSyncService",
)

private val GMS_BLOAT_MATCH_KEYS = listOf(
    "RemoteGesturesService",
    "EmergencyPersistentService",
    "PSAService",
    "PersonalSafetyService",
    "SndDetectionService",
    "CrisisAlertsPersistentService",
    "dtdi.lifecycle.LifecycleService",
    "homegraph.PersistentListenerService",
    "InCallProtectionPersistentService",
    "AdvancedProtectionSyncService",
    "QosUploaderService",
    "ClearcutDebugDumpService",
    "GmsCoreStatsService",
    "GcmSchedulerWakeupService",
    "nearby.presence.service.LifeCycleService",
    "OfflineBeaconService_Persistent",
    "WifiPresencePersistentService",
    "ContextManagerService",
    "SuggestionsProviderChimeraService",
    "TetherService",
    "WifiSyncService",
)

private val DOZE_TRIM_PACKAGES = listOf(
    "com.meizu.pps",
    "com.meizu.cloud",
    "com.meizu.account",
    "com.meizu.location",
    "com.meizu.netcontactservice",
    "com.flyme.aicymanager",
    "com.flyme.linkUnion",
    "com.qualcomm.qti.workloadclassifier",
    "com.google.android.gms",
    "com.android.vending",
)

private val HIGH_FREQ_LOG_TAGS = listOf(
    "CommDiagService",
    "NetInstantDiag",
    "ReportRecorder",
    "TeleDiagReaderService",
    "TcpSocketTracker",
    "EmsOverHeatMonitor",
    "ReportLogProvider",
    "WifiHAL",
    "WifiStaIfaceAidlImpl",
    "CNSS",
    "IntentFirewall",
    "vendor.qti.bluetooth@1.0-ibs_handler",
    "vendor.qti.hardware.servicetrackeraidl-service",
)

private val OPT_GREEN = Color(0xFF28B463)
private val OPT_WARN = Color(0xFFF59E0B)
private val OPT_INFO = Color(0xFF9CA3AF)

@Composable
internal fun OptStatusBadge(severity: OptScanSeverity, modifier: Modifier = Modifier) {
    val bg = when (severity) {
        OptScanSeverity.OK -> OPT_GREEN
        OptScanSeverity.WARN -> OPT_WARN
        OptScanSeverity.INFO -> OPT_INFO
    }
    Canvas(modifier = modifier.size(22.dp)) {
        val r = size.minDimension / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = bg, radius = r, center = c)
        val stroke = size.minDimension * 0.10f
        when (severity) {
            OptScanSeverity.OK -> {
                val p1 = Offset(size.width * 0.30f, size.height * 0.51f)
                val p2 = Offset(size.width * 0.44f, size.height * 0.65f)
                val p3 = Offset(size.width * 0.70f, size.height * 0.37f)
                drawLine(Color.White, p1, p2, strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(Color.White, p2, p3, strokeWidth = stroke, cap = StrokeCap.Round)
            }
            OptScanSeverity.WARN -> {
                drawLine(
                    Color.White,
                    Offset(size.width * 0.5f, size.height * 0.29f),
                    Offset(size.width * 0.5f, size.height * 0.56f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(Color.White, radius = stroke * 0.58f, center = Offset(size.width * 0.5f, size.height * 0.71f))
            }
            OptScanSeverity.INFO -> {
                drawLine(
                    Color.White,
                    Offset(size.width * 0.34f, size.height * 0.5f),
                    Offset(size.width * 0.66f, size.height * 0.5f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
internal fun OptScanResultRow(
    title: String,
    subtitle: String,
    severity: OptScanSeverity,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onActionClick: (() -> Unit)? = null,
) {
    val clickable = actionLabel != null && onActionClick != null && actionEnabled
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (clickable) Modifier.clickable(onClick = onActionClick!!) else Modifier)
            .heightIn(min = FLUIX_ROW_MIN_HEIGHT)
            .padding(horizontal = FLUIX_ROW_HPADDING, vertical = FLUIX_ROW_VPADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OptStatusBadge(severity = severity)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = title,
                style = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                text = subtitle,
                style = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurfaceVariantSummary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (actionLabel != null && onActionClick != null) {
            Spacer(Modifier.width(10.dp))
            val primary = MiuixTheme.colorScheme.primary
            BasicText(
                text = actionLabel,
                style = TextStyle(
                    color = if (actionEnabled) primary else primary.copy(alpha = 0.38f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}

private fun setBatteryPersistFlag(ctx: Context, key: String, value: Boolean) {
    optPersistPrefs(ctx).edit().putBoolean(key, value).apply()
}

private fun scanBatterySnapshot(ctx: Context): BatterySnapshot {
    ensurePersistedOptimizationsForCurrentSystemServer(ctx)
    val gmsPattern = GMS_BLOAT_MATCH_KEYS.joinToString("|")
    val dozeList = DOZE_TRIM_PACKAGES.joinToString(" ")
    val logTags = HIGH_FREQ_LOG_TAGS.joinToString(" ")
    val script = """
        echo "UID=$(id -u)"
        echo "ADB_WIFI=$(settings get global adb_wifi_enabled 2>/dev/null)"
        echo "MCAST=$(dumpsys wifi 2>/dev/null | grep -c 'Multicaster{')"
        echo "DOZE_AO=$(settings get secure doze_always_on 2>/dev/null)"
        echo "AOD_MODE=$(settings get system aod_display_mode 2>/dev/null)"
        echo "WIFI_SCAN=$(settings get global wifi_scan_always_enabled 2>/dev/null)"
        echo "BLE_SCAN=$(settings get global ble_scan_always_enabled 2>/dev/null)"
        echo "WIFI_WAKEUP=$(settings get global wifi_wakeup_enabled 2>/dev/null)"
        echo "MOBILE_ON=$(settings get global mobile_data_always_on 2>/dev/null)"
        echo "FREEZER=$(settings get global cached_apps_freezer 2>/dev/null)"
        echo "NET_REC=$(settings get global network_recommendations_enabled 2>/dev/null)"
        echo "RAISE_WAKE=$(settings get system raisewakeup_switch 2>/dev/null)"
        echo "FLIP_WAKE=$(settings get system flipwakeup_switch 2>/dev/null)"
        echo "DOZE_CONST=$(settings get global device_idle_constants 2>/dev/null)"
        echo "FORCED_STANDBY=$(settings get global forced_app_standby_enabled 2>/dev/null)"

        if pm path com.google.android.gms >/dev/null 2>&1; then
          echo "GMS_INST=1"
          echo "GMS_RUN=$(dumpsys activity services com.google.android.gms 2>/dev/null | grep 'ServiceRecord{' | grep -cE '$gmsPattern')"
          echo "GMS_DIS=$(dumpsys package com.google.android.gms 2>/dev/null | sed -n '/disabledComponents:/,/enabledComponents:/p' | grep -cE '$gmsPattern')"
        else
          echo "GMS_INST=0"
          echo "GMS_RUN=0"
          echo "GMS_DIS=0"
        fi

        wl=$(dumpsys deviceidle whitelist 2>/dev/null)
        d_cnt=0
        for p in $dozeList; do
          if echo "${'$'}wl" | grep -qE "^(system|user),${'$'}p,"; then
            d_cnt=$((d_cnt + 1))
          fi
        done
        echo "DOZE_BLOAT=${'$'}d_cnt"

        l_cnt=0
        for t in $logTags; do
          v=$(getprop "persist.log.tag.${'$'}t" 2>/dev/null)
          [ "${'$'}v" != "S" ] && [ "${'$'}v" != "SUPPRESS" ] && l_cnt=$((l_cnt + 1))
        done
        echo "LOG_UNSILENCED=${'$'}l_cnt"
    """.trimIndent()

    val out = runOptRoot(script)
    if (out == null) {
        return BatterySnapshot(
            hasRoot = false, adbWifiEnabled = false, multicastLockCount = 0,
            dozeAlwaysOn = false, aodDisplayMode = 2, wifiScanAlways = false,
            bleScanAlways = false, wifiWakeupOn = false, mobileDataAlwaysOn = false,
            cachedAppsFreezer = false, networkRecDisabled = false, gmsInstalled = false,
            gmsRunningBloatCount = 0, gmsDisabledBloatCount = 0, dozeSystemBloatCount = 0,
            logSpamUnsilencedCount = 0, raiseWakeupOn = false, flipWakeupOn = false,
            aggressiveDozeEnabled = false, forcedAppStandbyEnabled = false,
        )
    }

    val kv = mutableMapOf<String, String>()
    out.lineSequence().forEach { line ->
        val idx = line.indexOf('=')
        if (idx > 0) kv[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
    }
    val dozeConst = kv["DOZE_CONST"].orEmpty()
    return BatterySnapshot(
        hasRoot = kv["UID"] == "0",
        adbWifiEnabled = kv["ADB_WIFI"] == "1",
        multicastLockCount = kv["MCAST"]?.toIntOrNull() ?: 0,
        dozeAlwaysOn = kv["DOZE_AO"] == "1",
        aodDisplayMode = kv["AOD_MODE"]?.toIntOrNull() ?: 1,
        wifiScanAlways = kv["WIFI_SCAN"] != "0",
        bleScanAlways = kv["BLE_SCAN"] != "0",
        wifiWakeupOn = kv["WIFI_WAKEUP"] == "1",
        mobileDataAlwaysOn = kv["MOBILE_ON"] == "1",
        cachedAppsFreezer = kv["FREEZER"] == "enabled",
        networkRecDisabled = kv["NET_REC"] == "-1",
        gmsInstalled = kv["GMS_INST"] == "1",
        gmsRunningBloatCount = kv["GMS_RUN"]?.toIntOrNull() ?: 0,
        gmsDisabledBloatCount = kv["GMS_DIS"]?.toIntOrNull() ?: 0,
        dozeSystemBloatCount = kv["DOZE_BLOAT"]?.toIntOrNull() ?: 0,
        logSpamUnsilencedCount = kv["LOG_UNSILENCED"]?.toIntOrNull() ?: 0,
        raiseWakeupOn = kv["RAISE_WAKE"] == "1",
        flipWakeupOn = kv["FLIP_WAKE"] == "1",
        aggressiveDozeEnabled = dozeConst.contains("sensing_to=0") && dozeConst.contains("inactive_to=60000"),
        forcedAppStandbyEnabled = kv["FORCED_STANDBY"] == "1",
    )
}

private fun buildBatteryScanItems(s: BatterySnapshot): List<BatteryScanItem> {
    if (!s.hasRoot) {
        return listOf(
            BatteryScanItem(
                title = "Root 权限状态",
                subtitle = "未获取 Root，无法执行系统扫描与优化",
                severity = OptScanSeverity.WARN,
            ),
        )
    }
    val items = mutableListOf<BatteryScanItem>()
    items += if (!s.adbWifiEnabled && s.multicastLockCount == 0) {
        BatteryScanItem(
            title = "无线调试与组播锁",
            subtitle = "无线调试已关闭，无异常组播持锁",
            severity = OptScanSeverity.OK,
        )
    } else {
        BatteryScanItem(
            title = "无线调试与组播锁",
            subtitle = if (s.adbWifiEnabled) {
                "无线调试已开启，非调试时建议关闭"
            } else {
                "检测到 ${s.multicastLockCount} 个 Wi-Fi 组播持锁者"
            },
            severity = OptScanSeverity.WARN,
            quickFix = if (s.adbWifiEnabled) BatteryQuickFix.DISABLE_ADB_WIFI else BatteryQuickFix.NONE,
        )
    }

    items += if (s.aodPowerSaving) {
        BatteryScanItem(
            title = "息屏显示模式",
            subtitle = if (!s.dozeAlwaysOn) "息屏显示已关闭" else "已设为轻触省电模式，保留原有样式",
            severity = OptScanSeverity.OK,
        )
    } else {
        val modeLabel = if (s.aodDisplayMode == 0) "全天显示" else "定时显示"
        BatteryScanItem(
            title = "息屏显示模式",
            subtitle = "当前处于$modeLabel，建议改为轻触省电",
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_AOD,
        )
    }

    items += if (s.scanAndWakeupOptimized) {
        BatteryScanItem(
            title = "后台扫描与 Wi-Fi 自动唤醒",
            subtitle = "WLAN/蓝牙随时扫描及自动唤醒均已关闭",
            severity = OptScanSeverity.OK,
        )
    } else {
        val reason = when {
            (s.wifiScanAlways || s.bleScanAlways) && s.wifiWakeupOn ->
                "随时扫描与 Wi-Fi 自动唤醒仍开启"
            s.wifiWakeupOn ->
                "关闭 WLAN 后仍会扫描并自动唤醒 Wi-Fi"
            else ->
                "WLAN 或蓝牙后台随时扫描仍开启"
        }
        BatteryScanItem(
            title = "后台扫描与 Wi-Fi 自动唤醒",
            subtitle = reason,
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_SCAN_AND_WAKEUP,
        )
    }

    items += if (s.mobileDataOptimized) {
        BatteryScanItem(
            title = "Wi-Fi 下移动数据保活",
            subtitle = "已关闭保活，连接 Wi-Fi 时基带自动休眠",
            severity = OptScanSeverity.OK,
        )
    } else {
        BatteryScanItem(
            title = "Wi-Fi 下移动数据保活",
            subtitle = "连接 Wi-Fi 时仍保持移动数据激活",
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_MOBILE_DATA,
        )
    }

    items += if (s.cachedAppsFreezer && s.networkRecDisabled) {
        BatteryScanItem(
            title = "缓存冻结与网络评分",
            subtitle = "后台缓存冻结已启用，网络评分推荐已禁用",
            severity = OptScanSeverity.OK,
        )
    } else {
        val reason = when {
            !s.cachedAppsFreezer && !s.networkRecDisabled -> "缓存冻结未启用且网络评分推荐开启"
            !s.cachedAppsFreezer -> "原生后台缓存应用冻结器尚未启用"
            else -> "GMS 网络评分推荐仍开启，会触发后台唤醒"
        }
        BatteryScanItem(
            title = "缓存冻结与网络评分",
            subtitle = reason,
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_FREEZER_AND_NETREC,
        )
    }

    if (s.gmsInstalled) {
        items += if (s.gmsRunningBloatCount == 0 && s.gmsDisabledBloatCount >= 12) {
            BatteryScanItem(
                title = "冗余 GMS 常驻服务",
                subtitle = "非核心统计、紧急安全与跨设备服务已停用",
                severity = OptScanSeverity.OK,
            )
        } else {
            val detail = if (s.gmsRunningBloatCount > 0) {
                "检测到 ${s.gmsRunningBloatCount} 项冗余 GMS 常驻服务运行"
            } else {
                "部分 GMS 冗余后台服务尚未停用"
            }
            BatteryScanItem(
                title = "冗余 GMS 常驻服务",
                subtitle = detail,
                severity = OptScanSeverity.WARN,
                quickFix = BatteryQuickFix.FIX_GMS_BLOAT,
            )
        }
    }

    items += if (s.dozeOptimized) {
        BatteryScanItem(
            title = "Doze 系统白名单",
            subtitle = "非核心系统服务均已移出白名单",
            severity = OptScanSeverity.OK,
        )
    } else {
        BatteryScanItem(
            title = "Doze 系统白名单",
            subtitle = "白名单存在 ${s.dozeSystemBloatCount} 项非核心服务",
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_DOZE_TRIM,
        )
    }

    items += if (s.logsOptimized) {
        BatteryScanItem(
            title = "高频系统调试日志",
            subtitle = "CommDiag 与射频高频调试日志已静音",
            severity = OptScanSeverity.OK,
        )
    } else {
        BatteryScanItem(
            title = "高频系统调试日志",
            subtitle = "存在 ${s.logSpamUnsilencedCount} 个高频调试日志未静音",
            severity = OptScanSeverity.WARN,
            quickFix = BatteryQuickFix.FIX_VERBOSE_LOGS,
        )
    }
    return items
}

private fun buildScanAndWakeupDisableCmd(enable: Boolean): String = if (enable) {
    """
    settings put global wifi_scan_always_enabled 0
    settings put global ble_scan_always_enabled 0
    settings put global wifi_wakeup_enabled 0
    """.trimIndent()
} else {
    """
    settings put global wifi_scan_always_enabled 1
    settings put global ble_scan_always_enabled 1
    settings put global wifi_wakeup_enabled 1
    """.trimIndent()
}

private fun buildAodPowerSavingCmd(enable: Boolean): String = if (enable) {
    "settings put system aod_display_mode 2"
} else {
    "settings put system aod_display_mode 1"
}

private fun buildMobileDataAlwaysOnCmd(enable: Boolean): String = if (enable) {
    "settings put global mobile_data_always_on 0"
} else {
    "settings put global mobile_data_always_on 1"
}

private fun buildFreezerCmd(enable: Boolean): String = if (enable) {
    "settings put global cached_apps_freezer enabled"
} else {
    "settings put global cached_apps_freezer default"
}

private fun buildNetRecCmd(disable: Boolean): String =
    "settings put global network_recommendations_enabled ${if (disable) -1 else 0}"

private fun buildGmsBloatCmd(disable: Boolean): String {
    val action = if (disable) "disable" else "enable"
    val svcs = GMS_BLOAT_SERVICES.joinToString(" ")
    return """
        ${buildNetRecCmd(disable)}
        if pm path com.google.android.gms >/dev/null 2>&1; then
          for s in $svcs; do
            pm $action "${'$'}s" >/dev/null 2>&1 || true
          done
        fi
    """.trimIndent()
}

private fun buildDozeTrimCmd(trim: Boolean): String {
    val op = if (trim) "-" else "+"
    val pkgs = DOZE_TRIM_PACKAGES.joinToString(" ")
    return """
        for p in $pkgs; do
          dumpsys deviceidle whitelist ${op}"${'$'}p" >/dev/null 2>&1 || true
          cmd deviceidle sys-whitelist ${op}"${'$'}p" >/dev/null 2>&1 || true
        done
    """.trimIndent()
}

private fun buildLogSilenceCmd(silence: Boolean): String {
    val valStr = if (silence) "S" else "I"
    val tags = HIGH_FREQ_LOG_TAGS.joinToString(" ")
    return """
        for t in $tags; do
          setprop "persist.log.tag.${'$'}t" $valStr 2>/dev/null || true
          setprop "log.tag.${'$'}t" $valStr 2>/dev/null || true
        done
    """.trimIndent()
}

private fun buildRaiseFlipDisableCmd(disable: Boolean): String {
    val v = if (disable) "0" else "1"
    return "settings put system raisewakeup_switch $v; settings put system flipwakeup_switch $v"
}

private fun buildAggressiveDozeCmd(enable: Boolean): String = if (enable) {
    "settings put global device_idle_constants '$AGGRESSIVE_DOZE_CONSTANTS'"
} else {
    "settings delete global device_idle_constants"
}

private fun buildForcedStandbyCmd(enable: Boolean): String {
    val v = if (enable) 1 else 0
    return "settings put global forced_app_standby_enabled $v; settings put global forced_app_standby_for_small_battery_enabled $v"
}

internal fun buildPersistedBatteryShell(ctx: Context, delayedOnly: Boolean = false): String {
    val prefs = optPersistPrefs(ctx)
    val cmds = mutableListOf<String>()
    if (!delayedOnly) {
        if (prefs.getBoolean(PREF_BAT_SCAN, false)) cmds += buildScanAndWakeupDisableCmd(true)
        if (prefs.getBoolean(PREF_BAT_AOD, false)) cmds += buildAodPowerSavingCmd(true)
        if (prefs.getBoolean(PREF_BAT_MOBILE_DATA, false)) cmds += buildMobileDataAlwaysOnCmd(true)
        if (prefs.getBoolean(PREF_BAT_FREEZER, false)) cmds += buildFreezerCmd(true)
        if (prefs.getBoolean(PREF_BAT_LOGS, false)) cmds += buildLogSilenceCmd(true)
        if (prefs.getBoolean(PREF_BAT_RAISE_FLIP, false)) cmds += buildRaiseFlipDisableCmd(true)
        if (prefs.getBoolean(PREF_BAT_AGG_DOZE, false)) cmds += buildAggressiveDozeCmd(true)
        if (prefs.getBoolean(PREF_BAT_AGG_STANDBY, false)) cmds += buildForcedStandbyCmd(true)
    }
    if (prefs.getBoolean(PREF_BAT_GMS, false)) cmds += buildGmsBloatCmd(true)
    if (prefs.getBoolean(PREF_BAT_DOZE_TRIM, false)) cmds += buildDozeTrimCmd(true)
    return cmds.joinToString("\n")
}

@Composable
internal fun BatteryOptimizationScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberScrollState()
    val overscrollOffset = remember { mutableFloatStateOf(0f) }

    var snapshot by remember { mutableStateOf<BatterySnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }

    fun rescan(clearOld: Boolean = false) {
        scope.launch {
            if (clearOld) snapshot = null
            scanning = true
            val res = withContext(Dispatchers.IO) { scanBatterySnapshot(ctx) }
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
            val res = withContext(Dispatchers.IO) { scanBatterySnapshot(ctx) }
            snapshot = res
            busyKey = null
        }
    }

    LaunchedEffect(Unit) { rescan() }

    val current = snapshot
    val scanItems = remember(current) { current?.let { buildBatteryScanItems(it) }.orEmpty() }
    val warnCount = scanItems.count { it.severity == OptScanSeverity.WARN }
    val interactive = current != null && current.hasRoot && busyKey == null && !scanning
    val scanHeader = when {
        scanning && current == null -> "正在扫描耗电项…"
        current == null || !current.hasRoot -> "耗电问题扫描"
        warnCount == 0 -> "耗电问题扫描 · 状态良好"
        else -> "耗电问题扫描 · $warnCount 项可优化"
    }

    Scaffold(
        topBar = {
            FluixTopAppBar(
                title = "耗电优化",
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
                        title = "正在扫描系统状态",
                        subtitle = "检测息屏显示、后台扫描、白名单与冗余服务",
                        severity = OptScanSeverity.INFO,
                    )
                } else {
                    scanItems.forEachIndexed { idx, item ->
                        if (idx > 0) FluixItemDivider()
                        val actionLabel = when (item.quickFix) {
                            BatteryQuickFix.NONE -> null
                            BatteryQuickFix.DISABLE_ADB_WIFI -> "关闭"
                            else -> "修复"
                        }
                        OptScanResultRow(
                            title = item.title,
                            subtitle = item.subtitle,
                            severity = item.severity,
                            actionLabel = actionLabel,
                            actionEnabled = interactive,
                            onActionClick = if (item.quickFix != BatteryQuickFix.NONE) {
                                {
                                    when (item.quickFix) {
                                        BatteryQuickFix.DISABLE_ADB_WIFI -> runAction("adb_wifi") {
                                            runOptRoot("settings put global adb_wifi_enabled 0") != null
                                        }
                                        BatteryQuickFix.FIX_AOD -> runAction("aod") {
                                            val ok = runOptRoot(buildAodPowerSavingCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_AOD, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_SCAN_AND_WAKEUP -> runAction("scan") {
                                            val ok = runOptRoot(buildScanAndWakeupDisableCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_SCAN, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_MOBILE_DATA -> runAction("mobile_data") {
                                            val ok = runOptRoot(buildMobileDataAlwaysOnCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_MOBILE_DATA, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_FREEZER_AND_NETREC -> runAction("freezer_netrec") {
                                            val ok = runOptRoot(
                                                buildFreezerCmd(true) + "\n" + buildNetRecCmd(true),
                                            ) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_FREEZER, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_GMS_BLOAT -> runAction("gms") {
                                            val ok = runOptRoot(buildGmsBloatCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_GMS, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_DOZE_TRIM -> runAction("doze") {
                                            val ok = runOptRoot(buildDozeTrimCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_DOZE_TRIM, true)
                                            ok
                                        }
                                        BatteryQuickFix.FIX_VERBOSE_LOGS -> runAction("logs") {
                                            val ok = runOptRoot(buildLogSilenceCmd(true)) != null
                                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_LOGS, true)
                                            ok
                                        }
                                        BatteryQuickFix.NONE -> Unit
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }

            FluixSmallTitle(text = "常规耗电优化")
            FluixCard {
                FluixSwitchPreference(
                    checked = current?.allBasicEnabled == true,
                    onCheckedChange = { enable ->
                        runAction("all_basic") {
                            val cmds = listOf(
                                buildScanAndWakeupDisableCmd(enable),
                                buildAodPowerSavingCmd(enable),
                                buildMobileDataAlwaysOnCmd(enable),
                                buildFreezerCmd(enable),
                                buildGmsBloatCmd(enable),
                                buildDozeTrimCmd(enable),
                                buildLogSilenceCmd(enable),
                            ).joinToString("\n")
                            val ok = runOptRoot(cmds) != null
                            if (ok) {
                                listOf(
                                    PREF_BAT_SCAN, PREF_BAT_AOD, PREF_BAT_MOBILE_DATA,
                                    PREF_BAT_FREEZER, PREF_BAT_GMS, PREF_BAT_DOZE_TRIM,
                                    PREF_BAT_LOGS,
                                ).forEach { setBatteryPersistFlag(ctx, it, enable) }
                            }
                            ok
                        }
                    },
                    title = "一键启用全部常规优化",
                    subtitle = "不影响后台加锁应用接收通知",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.aodPowerSaving == true,
                    onCheckedChange = { enable ->
                        runAction("aod") {
                            val ok = runOptRoot(buildAodPowerSavingCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_AOD, enable)
                            ok
                        }
                    },
                    title = "息屏显示改为轻触省电模式",
                    subtitle = "保留原有息屏样式，仅改为轻触显示",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.scanAndWakeupOptimized == true,
                    onCheckedChange = { enable ->
                        runAction("scan") {
                            val ok = runOptRoot(buildScanAndWakeupDisableCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_SCAN, enable)
                            ok
                        }
                    },
                    title = "关闭 WLAN/蓝牙扫描与 Wi-Fi 自动唤醒",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.mobileDataOptimized == true,
                    onCheckedChange = { enable ->
                        runAction("mobile_data") {
                            val ok = runOptRoot(buildMobileDataAlwaysOnCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_MOBILE_DATA, enable)
                            ok
                        }
                    },
                    title = "关闭 Wi-Fi 下保持移动数据激活",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.cachedAppsFreezer == true,
                    onCheckedChange = { enable ->
                        runAction("freezer") {
                            val ok = runOptRoot(buildFreezerCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_FREEZER, enable)
                            ok
                        }
                    },
                    title = "启用后台缓存应用自动冻结",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.gmsOptimized == true,
                    onCheckedChange = { enable ->
                        runAction("gms") {
                            val ok = runOptRoot(buildGmsBloatCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_GMS, enable)
                            ok
                        }
                    },
                    title = if (current?.gmsInstalled == false) {
                        "停用系统网络评分推荐"
                    } else {
                        "停用 GMS 冗余常驻服务与网络评分"
                    },
                    subtitle = if (current?.gmsInstalled == false) {
                        null
                    } else {
                        "保留 FCM 推送与 Play 商店，停用统计/信标/紧急安全"
                    },
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.dozeOptimized == true,
                    onCheckedChange = { enable ->
                        runAction("doze") {
                            val ok = runOptRoot(buildDozeTrimCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_DOZE_TRIM, enable)
                            ok
                        }
                    },
                    title = "精简系统 Doze 电池白名单",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.logsOptimized == true,
                    onCheckedChange = { enable ->
                        runAction("logs") {
                            val ok = runOptRoot(buildLogSilenceCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_LOGS, enable)
                            ok
                        }
                    },
                    title = "静音高频系统调试日志",
                    enabled = interactive,
                )
            }

            FluixSmallTitle(text = "强力省电方案（慎用）")
            FluixCard {
                FluixSwitchPreference(
                    checked = current?.aggressiveDozeEnabled == true,
                    onCheckedChange = { enable ->
                        runAction("agg_doze") {
                            val ok = runOptRoot(buildAggressiveDozeCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_AGG_DOZE, enable)
                            ok
                        }
                    },
                    title = "息屏极速深度休眠",
                    subtitle = "息屏 1 分钟跳过检测直入深度 Doze",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.forcedAppStandbyEnabled == true,
                    onCheckedChange = { enable ->
                        runAction("agg_standby") {
                            val ok = runOptRoot(buildForcedStandbyCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_AGG_STANDBY, enable)
                            ok
                        }
                    },
                    title = "启用强制应用待机模式",
                    subtitle = "强力压低非前台应用待机调度权重",
                    enabled = interactive,
                )
                FluixItemDivider()
                FluixSwitchPreference(
                    checked = current?.raiseFlipDisabled == true,
                    onCheckedChange = { enable ->
                        runAction("raise_flip") {
                            val ok = runOptRoot(buildRaiseFlipDisableCmd(enable)) != null
                            if (ok) setBatteryPersistFlag(ctx, PREF_BAT_RAISE_FLIP, enable)
                            ok
                        }
                    },
                    title = "关闭抬起与翻转亮屏传感器监听",
                    subtitle = "注销锁屏 raise/flip 硬件唤醒传感器以降低息屏耗电",
                    enabled = interactive,
                )
            }

            Box(Modifier.height(24.dp))
        }
    }
}
