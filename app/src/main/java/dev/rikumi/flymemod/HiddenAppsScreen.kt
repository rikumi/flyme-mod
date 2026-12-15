package dev.rikumi.flymemod

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class HiddenAppEntry(
    val pkg: String,
    val name: String,
    val icon: Bitmap?,
    val privacyHidden: Boolean = false,
)

private fun drawableToBitmap(drawable: Drawable, size: Int = 192): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(Canvas(bitmap))
    return bitmap
}

private fun loadArchivePackageEntry(context: Context, key: String, pkg: String): HiddenAppEntry? {
    val pm = context.packageManager
    val escaped = "'" + pkg.replace("'", "'\\''") + "'"
    val apkPath = runRoot("pm path $escaped")?.lineSequence()
        ?.map { it.trim() }
        ?.firstOrNull { it.startsWith("package:") }
        ?.removePrefix("package:")
        ?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageArchiveInfo(apkPath, 0) ?: return null
        val appInfo = pkgInfo.applicationInfo ?: return null
        appInfo.sourceDir = apkPath
        appInfo.publicSourceDir = apkPath
        val label = appInfo.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
        val icon = runCatching { drawableToBitmap(appInfo.loadIcon(pm)) }.getOrNull()
        HiddenAppEntry(key, label, icon)
    }.getOrNull()
}

private fun appEntry(context: Context, pkg: String, key: String = pkg): HiddenAppEntry {
    val targetPkg = ComponentName.unflattenFromString(pkg)?.packageName ?: pkg
    val pm = context.packageManager
    return runCatching {
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(targetPkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val drawable = runCatching { SystemIconPackClient.applicationIcon(context, info) }.getOrNull()
            ?: runCatching { info.loadIcon(pm) }.getOrNull()
        val bitmap = drawable?.let { runCatching { drawableToBitmap(it) }.getOrNull() }
        val label = pm.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() } ?: targetPkg
        HiddenAppEntry(key, label, bitmap)
    }.getOrElse {
        loadArchivePackageEntry(context, key, targetPkg) ?: HiddenAppEntry(key, targetPkg, null)
    }
}

private fun componentEntry(context: Context, component: String): HiddenAppEntry {
    val cn = ComponentName.unflattenFromString(component)
        ?: return appEntry(context, component)
    val pm = context.packageManager
    val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
    return runCatching {
        @Suppress("DEPRECATION")
        val info = pm.getActivityInfo(cn, flags)
        val rawLabel = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() && it != cn.className && it != component }
        val appLabel = info.applicationInfo?.let { pm.getApplicationLabel(it)?.toString()?.takeIf { name -> name.isNotBlank() } }
        val drawable = runCatching { SystemIconPackClient.applicationIcon(context, info.applicationInfo) }.getOrNull()
            ?: runCatching { info.loadIcon(pm) }.getOrNull()
            ?: runCatching { info.applicationInfo?.loadIcon(pm) }.getOrNull()
        val bitmap = drawable?.let { runCatching { drawableToBitmap(it) }.getOrNull() }
        if (rawLabel != null && bitmap != null) {
            HiddenAppEntry(component, rawLabel, bitmap)
        } else {
            val fallback = appEntry(context, cn.packageName, key = component)
            HiddenAppEntry(component, rawLabel ?: appLabel ?: fallback.name, bitmap ?: fallback.icon)
        }
    }.getOrElse {
        appEntry(context, cn.packageName, key = component)
    }
}

private fun readInstalledApps(context: Context, includeSystem: Boolean = false): List<HiddenAppEntry>? {
    val output = runRoot("cmd package list packages ${if (includeSystem) "" else "-3"} --user current")
        ?: return null
    val packages = output.lineSequence().mapNotNull {
        it.trim().takeIf { line -> line.startsWith("package:") }?.removePrefix("package:")
    }.toSet()
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return packages.map { appEntry(context, it) }.sortedWith { a, b ->
        val result = collator.compare(a.name, b.name)
        if (result == 0) a.pkg.compareTo(b.pkg) else result
    }
}

private fun readLauncherActivities(context: Context): List<HiddenAppEntry> {
    fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    val user = android.os.Process.myUid() / 100000
    val privacyPackages = PrivacySpaceStore.readPrimaryPackageSet(context)
    val privacyArg = privacyPackages.joinToString(",")
    val output = runRoot(
        "CLASSPATH=${quote(context.applicationInfo.sourceDir)} /system/bin/app_process /system/bin " +
            "dev.rikumi.flymemod.HiddenAppsQueryCommand $user ${quote(privacyArg)}",
    )
    val json = output?.lineSequence()?.firstOrNull { it.startsWith("HIDDEN_APPS_QUERY:") }
        ?.removePrefix("HIDDEN_APPS_QUERY:")
    val apps = if (json != null) {
        val array = JSONArray(json)
        (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            val component = entry.getString("component")
            val rawName = entry.getString("name")
            val rawIcon = entry.optString("icon").takeIf { it.isNotEmpty() }?.let { encoded ->
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            val fallback = if (rawIcon == null || rawName.isBlank() || rawName == component) {
                componentEntry(context, component)
            } else null
            HiddenAppEntry(
                pkg = component,
                name = rawName.takeIf { it.isNotBlank() && it != component } ?: fallback?.name ?: rawName,
                icon = rawIcon ?: fallback?.icon,
                privacyHidden = entry.optBoolean("privacyHidden", false),
            )
        }.distinctBy { it.pkg }
    } else {
        val privacyPackages = PrivacySpaceStore.readPrimaryPackageSet(context)
        FullyHiddenApps.queryActivities(context).mapNotNull { resolveInfo ->
            val activity = resolveInfo.activityInfo ?: return@mapNotNull null
            val component = ComponentName(activity.packageName, activity.name).flattenToString()
            val base = componentEntry(context, component)
            base.copy(privacyHidden = activity.packageName in privacyPackages)
        }.distinctBy { it.pkg }
    }
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return apps.sortedWith { a, b ->
        val result = collator.compare(a.name, b.name)
        if (result == 0) a.pkg.compareTo(b.pkg) else result
    }
}

private fun readRootEnvApps(context: Context): List<HiddenAppEntry> {
    val pm = context.packageManager
    val privacyPackages = PrivacySpaceStore.readPrimaryPackageSet(context)
    val packages = LinkedHashSet<String>()
    @Suppress("DEPRECATION")
    val installed = runCatching { pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrDefault(emptyList())
    for (info in installed) {
        val isPureSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        if (isPureSystem) continue
        val hasApk = (info.flags and ApplicationInfo.FLAG_INSTALLED) != 0 ||
            (info.sourceDir != null && File(info.sourceDir).isFile)
        if (hasApk) packages.add(info.packageName)
    }
    runRoot("cmd package list packages -3 --user current")?.lineSequence()
        ?.map { it.trim() }
        ?.filter { it.startsWith("package:") }
        ?.forEach { packages.add(it.removePrefix("package:")) }
    for (pkg in privacyPackages) {
        if (pkg in packages) continue
        val info = runCatching {
            @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }.getOrNull()
        if (info != null) {
            val isPureSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val hasApk = (info.flags and ApplicationInfo.FLAG_INSTALLED) != 0 ||
                (info.sourceDir != null && File(info.sourceDir).isFile)
            if (!isPureSystem && hasApk) packages.add(pkg)
        } else {
            val escaped = "'" + pkg.replace("'", "'\\''") + "'"
            val hasApk = runRoot("pm path $escaped")?.lineSequence()?.any { it.trim().startsWith("package:") } == true
            if (hasApk) packages.add(pkg)
        }
    }
    packages.add(context.packageName)
    val collator = Collator.getInstance(context.resources.configuration.locales[0])
    return packages.map { pkg ->
        appEntry(context, pkg).copy(privacyHidden = pkg in privacyPackages)
    }.sortedWith { a, b ->
        val result = collator.compare(a.name, b.name)
        if (result == 0) a.pkg.compareTo(b.pkg) else result
    }
}

@Composable
internal fun HiddenAppsScreen(
    context: Context,
    onBack: () -> Unit,
    navigationApplications: Boolean = false,
    landscapeGames: Boolean = false,
    fontApplications: Boolean = false,
    fullyHiddenApps: Boolean = false,
    rootEnvApps: Boolean = false,
) {
    val fontApplicationsTitle = stringResource(R.string.ui_system_font_mount_apps)
    val preferences = LocalModulePreferences.current
    val defaults = when {
        fontApplications -> remember(context) { SystemFontMounts.defaultApplications(context) }
        else -> emptySet<String>()
    }
    val packagesKey = when {
        fontApplications -> SystemFontMounts.PACKAGES
        landscapeGames -> ModuleSettings.LANDSCAPE_GAME_PACKAGES
        fullyHiddenApps -> FullyHiddenApps.COMPONENTS
        rootEnvApps -> RootEnvironmentApps.PACKAGES
        else -> ModuleSettings.APP_IMMERSIVE_NAVIGATION_PACKAGES
    }
    var initialized by remember(packagesKey, fullyHiddenApps, rootEnvApps) {
        mutableStateOf((!fullyHiddenApps && !rootEnvApps) || preferences.contains(packagesKey))
    }
    var selected by remember(packagesKey) {
        mutableStateOf(
            if (fullyHiddenApps || rootEnvApps) {
                if (preferences.contains(packagesKey)) {
                    preferences.getStringSet(packagesKey, emptySet()).orEmpty().toSet()
                } else {
                    emptySet()
                }
            } else {
                preferences.getStringSet(packagesKey, defaults).orEmpty().toSet()
            },
        )
    }
    LaunchedEffect(fullyHiddenApps, rootEnvApps, packagesKey) {
        if ((fullyHiddenApps || rootEnvApps) && !preferences.contains(packagesKey)) {
            val defaultItems = withContext(Dispatchers.IO) {
                if (fullyHiddenApps) FullyHiddenApps.ensureInitialized(context, preferences)
                else RootEnvironmentApps.ensureInitialized(context, preferences)
            }
            selected = defaultItems
            initialized = true
            context.contentResolver.notifyChange(ModuleSettings.URI, null)
        }
    }
    DisposableEffect(preferences, packagesKey) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == packagesKey) selected = prefs.getStringSet(packagesKey, defaults).orEmpty().toSet()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var picking by remember { mutableStateOf(false) }
    var showSystemApplications by remember(picking) { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<HiddenAppEntry>?>(null) }
    var entries by remember(packagesKey) { mutableStateOf<List<HiddenAppEntry>?>(null) }
    val listState = rememberScrollState()
    val overscroll = remember { mutableFloatStateOf(0f) }
    fun save(packages: Set<String>, autoEnable: Boolean = false) {
        val editor = preferences.edit().putStringSet(packagesKey, packages)
        if (autoEnable) {
            if (landscapeGames) editor.putBoolean(ModuleSettings.LANDSCAPE_GAME_ENABLED, true)
            if (fullyHiddenApps) editor.putBoolean(FullyHiddenApps.ENABLED, true)
            if (rootEnvApps) editor.putBoolean(RootEnvironmentApps.ENABLED, true)
        }
        editor.apply()
        if (fontApplications) SystemFontMounts.applicationsChanged(context)
        selected = packages
        context.contentResolver.notifyChange(ModuleSettings.URI, null)
    }
    BackHandler(enabled = picking) { picking = false }
    LaunchedEffect(selected, fullyHiddenApps, initialized) {
        if (!initialized) {
            entries = null
            return@LaunchedEffect
        }
        val previous = entries.orEmpty().associateBy { it.pkg }
        entries = withContext(Dispatchers.IO) {
            val collator = Collator.getInstance(context.resources.configuration.locales[0])
            selected.map { key ->
                previous[key] ?: if (fullyHiddenApps) componentEntry(context, key) else appEntry(context, key)
            }.sortedWith { a, b ->
                val result = collator.compare(a.name, b.name)
                if (result == 0) a.pkg.compareTo(b.pkg) else result
            }
        }
    }
    LaunchedEffect(picking, showSystemApplications, fullyHiddenApps, rootEnvApps) {
        listState.scrollTo(0)
        if (picking) {
            choices = null
            if (fullyHiddenApps) {
                val result = withContext(Dispatchers.IO) { runCatching { readLauncherActivities(context) } }
                choices = result.getOrDefault(emptyList())
                if (result.isFailure) Toast.makeText(context, "读取应用失败", Toast.LENGTH_SHORT).show()
            } else if (rootEnvApps) {
                val result = withContext(Dispatchers.IO) { runCatching { readRootEnvApps(context) } }
                choices = result.getOrDefault(emptyList())
                if (result.isFailure) Toast.makeText(context, "读取应用失败", Toast.LENGTH_SHORT).show()
            } else {
                val result = withContext(Dispatchers.IO) {
                    readInstalledApps(context, includeSystem = fontApplications && showSystemApplications)
                }
                choices = result.orEmpty()
                if (result == null) Toast.makeText(context, "读取失败，请检查 root 授权", Toast.LENGTH_SHORT).show()
            }
        }
    }
    Scaffold(topBar = {
        FluixTopAppBar(
            title = when {
                picking -> "选择应用"
                fontApplications -> fontApplicationsTitle
                landscapeGames -> "横屏游戏宽度适配"
                fullyHiddenApps -> "彻底隐藏应用"
                rootEnvApps -> "隐藏 Root 环境"
                else -> "强制沉浸应用列表"
            },
            navigationIcon = {
                IconButton(onClick = { if (picking) picking = false else onBack() }) {
                    Icon(MiuixIcons.Back, "返回", tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(FLUIX_BACK_ICON))
                }
            },
            actions = {
                if (!picking) BasicText(
                    "添加",
                    style = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.primary),
                    modifier = Modifier.clickable { picking = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                )
                if (picking && fontApplications) {
                    BasicText(
                        stringResource(if (showSystemApplications) R.string.ui_font_hide_system else R.string.ui_font_show_system),
                        style = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.primary),
                        modifier = Modifier.clickable { showSystemApplications = !showSystemApplications }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                } else RestartMenu()
            },
        )
    }) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).fluixOverscroll(listState, overscroll).verticalScroll(listState)) {
            if ((!fullyHiddenApps && !rootEnvApps) || !picking) {
                FluixSmallTitle(
                    when {
                        fontApplications -> if (picking) {
                            if (showSystemApplications) "所有应用" else "非系统应用"
                        } else fontApplicationsTitle
                        fullyHiddenApps -> "彻底隐藏应用列表"
                        rootEnvApps -> "隐藏的 Root 环境应用列表"
                        picking -> "非系统应用"
                        landscapeGames -> "横屏游戏宽度适配列表"
                        else -> "强制沉浸应用列表"
                    },
                )
            }
            val current = if (picking) choices?.filter { it.pkg !in selected } else entries
            when {
                current == null -> FluixSmallTitle("加载中…")
                current.isEmpty() -> FluixSmallTitle("暂无应用")
                else -> {
                    val groups = if (picking && (fullyHiddenApps || rootEnvApps)) {
                        listOf(
                            (if (rootEnvApps) "非系统应用" else "全部应用") to current.filter { !it.privacyHidden },
                            "已被隐私空间隐藏" to current.filter { it.privacyHidden },
                        )
                    } else {
                        listOf(null to current)
                    }
                    groups.forEach { (groupTitle, groupApps) ->
                        if (groupApps.isNotEmpty()) {
                            if (groupTitle != null) FluixSmallTitle(groupTitle)
                            groupApps.forEachIndexed { index, app ->
                                FluixCardRow(first = index == 0, last = index == groupApps.lastIndex) {
                                    if (landscapeGames && !picking) {
                                        val displayMode = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                                            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.mode
                                        val options = GameWidthGeometry.options(
                                            displayMode?.physicalWidth ?: 0,
                                            displayMode?.physicalHeight ?: 0,
                                        ).toList()
                                        var mode by remember(app.pkg) {
                                            mutableIntStateOf(preferences.getInt(ModuleSettings.LANDSCAPE_GAME_MODE_PREFIX + app.pkg, 0))
                                        }
                                        FluixDropdownPreference(
                                            title = app.name,
                                            options = options.map { GameWidthGeometry.NAMES[it] } + "移除",
                                            selected = options.indexOf(mode).coerceAtLeast(0),
                                            onSelected = { chosen ->
                                                if (chosen == options.size) {
                                                    preferences.edit().remove(ModuleSettings.LANDSCAPE_GAME_MODE_PREFIX + app.pkg).apply()
                                                    save(selected - app.pkg)
                                                } else {
                                                    mode = options[chosen]
                                                    preferences.edit()
                                                        .putInt(ModuleSettings.LANDSCAPE_GAME_MODE_PREFIX + app.pkg, mode)
                                                        .putBoolean(ModuleSettings.LANDSCAPE_GAME_ENABLED, true)
                                                        .apply()
                                                    context.contentResolver.notifyChange(ModuleSettings.URI, null)
                                                }
                                            },
                                        )
                                    } else {
                                        val targetPkg = if (fullyHiddenApps) {
                                            ComponentName.unflattenFromString(app.pkg)?.packageName
                                        } else {
                                            app.pkg
                                        }
                                        HiddenAppRow(
                                            app = app,
                                            picking = picking,
                                            removeLabel = if (fullyHiddenApps || rootEnvApps) "取消隐藏" else "移除",
                                            showAppInfo = fullyHiddenApps || rootEnvApps,
                                            onAdd = { save(selected + app.pkg, autoEnable = true); picking = false },
                                            onRemove = { save(selected - app.pkg) },
                                            onOpen = {
                                                val launch = if (fullyHiddenApps) {
                                                    ComponentName.unflattenFromString(app.pkg)?.let { cn ->
                                                        Intent(Intent.ACTION_MAIN)
                                                            .addCategory(Intent.CATEGORY_LAUNCHER)
                                                            .setComponent(cn)
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                } else {
                                                    context.packageManager.getLaunchIntentForPackage(app.pkg)
                                                }
                                                if (launch == null || runCatching { context.startActivity(launch); true }.getOrDefault(false).not()) {
                                                    if ((fullyHiddenApps || rootEnvApps) && targetPkg != null) {
                                                        val cn = app.pkg
                                                        Thread {
                                                            if (fullyHiddenApps) {
                                                                runRoot("pm unhide --user current $targetPkg && am start --user current -n $cn")
                                                            } else {
                                                                runRoot("pm unhide --user current $targetPkg && monkey -p $targetPkg -c android.intent.category.LAUNCHER 1")
                                                            }
                                                        }.start()
                                                    } else {
                                                        Toast.makeText(context, "无法打开应用", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            onAppInfo = {
                                                val pkgName = targetPkg
                                                val intent = pkgName?.let {
                                                    Intent(
                                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        Uri.fromParts("package", it, null),
                                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                if (intent == null || runCatching { context.startActivity(intent); true }.getOrDefault(false).not()) {
                                                    Toast.makeText(context, "无法打开应用信息", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun HiddenAppRow(
    app: HiddenAppEntry,
    picking: Boolean,
    removeLabel: String,
    showAppInfo: Boolean = false,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
    onAppInfo: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = FLUIX_ROW_MIN_HEIGHT)
                .clickable { if (picking) onAdd() else expanded = true }
                .padding(horizontal = FLUIX_ROW_HPADDING, vertical = FLUIX_ROW_VPADDING),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            app.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp))) }
                ?: Box(Modifier.size(32.dp).background(MiuixTheme.colorScheme.onSurfaceVariantSummary, RoundedCornerShape(8.dp)))
            BasicText(
                app.name,
                style = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
                modifier = Modifier.padding(start = 12.dp).weight(1f),
            )
        }
        if (expanded) Popup(
            alignment = Alignment.TopEnd,
            onDismissRequest = { expanded = false },
            properties = PopupProperties(focusable = true),
        ) {
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier.width(160.dp)
                    .shadow(8.dp, shape)
                    .background(if (isSystemInDarkTheme()) FLUIX_POPUP_DARK else FLUIX_POPUP_LIGHT, shape)
                    .clip(shape),
            ) {
                val actions = buildList {
                    add("打开" to onOpen)
                    if (showAppInfo) add("应用信息" to onAppInfo)
                    add(removeLabel to onRemove)
                }
                actions.forEach { (label, action) ->
                    BasicText(
                        label,
                        style = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
                        modifier = Modifier.fillMaxWidth()
                            .clickable { expanded = false; action() }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}
