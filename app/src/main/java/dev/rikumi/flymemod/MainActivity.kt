package dev.rikumi.flymemod

import android.app.Activity
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme


private const val PAGE_TRANSITION_MS = 240
private const val DISABLED_APPS_ID = "disabled_apps"
private const val BATTERY_OPT_PAGE = "battery_opt"
private const val PRIVACY_PROTECT_PAGE = "privacy_protect"
private const val CAMERA_ADVANCED_PIPELINE_PAGE = "camera_advanced_pipeline"
private const val FULLY_HIDDEN_APPS_PAGE = "fully_hidden_apps"
private const val ROOT_ENV_APPS_PAGE = "root_env_apps"

private data class Category(
    val id: String,
    val title: String,
    val icon: Int,
    val iconForeground: Color,
    val colorosIcon: Boolean = false,
)

private object SettingsHomeColors {
    // Flyme Settings 的 fd_sys_color_primary_* 主题色。
    val blueForeground = Color(0xFF206CFF)
    val cyanForeground = Color(0xFF02BEBF)
    val greenForeground = Color(0xFF35C44F)
    // Extracted from Flyme Settings res/drawable/mz_function_list_ic_display.xml.
    val yellowForeground = Color(0xFFFFBE0A)
    val orangeForeground = Color(0xFFFF7024)
    val redForeground = Color(0xFFE42D22)
}

private val CATEGORY_GROUPS: List<List<Category>> = listOf(
    listOf(
        Category("desktop", "桌面", R.drawable.ic_coloros_category_grid_view, SettingsHomeColors.blueForeground, true),
        Category("quick_settings", "控制中心", R.drawable.ic_coloros_category_tune, SettingsHomeColors.cyanForeground, true),
        Category("notification", "通知中心与状态栏", R.drawable.ic_coloros_category_community, SettingsHomeColors.cyanForeground, true),
        Category("lockscreen", "锁屏", R.drawable.ic_coloros_category_lock, SettingsHomeColors.greenForeground, true),
    ),
    listOf(
        Category("hidden_apps", "隐藏应用", R.drawable.ic_coloros_category_hide, SettingsHomeColors.yellowForeground, true),
        Category(DISABLED_APPS_ID, "停用应用", R.drawable.ic_coloros_category_blocklist, SettingsHomeColors.yellowForeground, true),
        Category("navigation", "导航与手势", R.drawable.ic_coloros_category_backup, SettingsHomeColors.yellowForeground, true),
    ),
    listOf(
        Category("system_cleanup", "系统净化", R.drawable.ic_coloros_category_tune, SettingsHomeColors.orangeForeground, true),
        Category("system_fonts", "系统字体", R.drawable.ic_coloros_category_translate, SettingsHomeColors.orangeForeground, true),
        Category("hidden_notifications", "隐藏通知", R.drawable.ic_coloros_category_hide, SettingsHomeColors.redForeground, true),
        Category("storage", "杂项设置", R.drawable.ic_coloros_category_settings, SettingsHomeColors.redForeground, true),
    ),
)

private val CATEGORIES = CATEGORY_GROUPS.flatten()

class MainActivity : ComponentActivity() {
    private var requestedPage by mutableStateOf<String?>(null)
    private var pageRequest by mutableIntStateOf(0)
    private var resumeRequest by mutableIntStateOf(0)
    private var hiddenAppsMigrationPromptRequest by mutableIntStateOf(0)

    private fun readPageRequest() {
        val page = intent.getStringExtra(ModuleSettings.SETTINGS_PAGE_EXTRA)
        requestedPage = page
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readPageRequest()
        pageRequest++
    }
    override fun onResume() {
        super.onResume()
        resumeRequest++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repairRemovedThirdPartyOpsAsync(this)
        readPageRequest()
        setContent {
            val preferences = remember { ModuleSettings.preferences(this) }
            CompositionLocalProvider(LocalModulePreferences provides preferences) {
                val moduleTheme = rememberModuleThemeSettings()
                val darkPage = if (moduleTheme.blackBackground) Color.Black else FLUIX_PAGE_DARK
                MiuixTheme(
                    controller = remember(moduleTheme.blackBackground) {
                        ThemeController(
                            colorSchemeMode = ColorSchemeMode.System,
                            lightColors = lightColorScheme(
                                primary = Color(0xFF206CFF),
                                background = FLUIX_PAGE_LIGHT,
                                surface = FLUIX_PAGE_LIGHT,
                                onSurface = FLUIX_TEXT_LIGHT,
                                onSurfaceVariantSummary = FLUIX_SUMMARY_LIGHT,
                                surfaceContainer = FLUIX_GROUP_LIGHT,
                                dividerLine = Color.Transparent,
                            ),
                            darkColors = darkColorScheme(
                                primary = Color(0xFF1564ED),
                                background = darkPage,
                                surface = darkPage,
                                onSurface = FLUIX_TEXT_DARK,
                                onSurfaceVariantSummary = FLUIX_SUMMARY_DARK,
                                surfaceContainer = FLUIX_GROUP_DARK,
                                dividerLine = Color.Transparent,
                            ),
                        )
                    },
                    textStyles = fluixTextStyles(),
                ) {
                    FluixStatusBar()
                    FluixOverscrollHost {
                        SettingsScreen(
                            requestedPage = requestedPage,
                            pageRequest = pageRequest,
                            resumeRequest = resumeRequest,
                            hiddenAppsMigrationPromptRequest = hiddenAppsMigrationPromptRequest,
                        )
                    }
                    if (RestartUiState.showLoading) RestartLoadingOverlay()
                }
            }
        }
    }
}

private fun openLauncherHiddenApps(context: android.content.Context, migrateLegacy: Boolean = false) {
    val launcherPkg = listOf("com.meizu.flyme.launcher", "com.android.launcher3").firstOrNull { pkg ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
    } ?: "com.meizu.flyme.launcher"
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_HOME)
        .setPackage(launcherPkg)
        .putExtra(ModuleSettings.LAUNCHER_OPEN_HIDDEN_APPS_EXTRA, true)
        .putExtra(ModuleSettings.LAUNCHER_MIGRATE_HIDDEN_APPS_EXTRA, migrateLegacy)
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(intent); true }.getOrDefault(false).not()) {
        android.widget.Toast.makeText(context, "无法打开系统桌面隐藏应用界面", android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun SettingsScreen(
    requestedPage: String?,
    pageRequest: Int,
    resumeRequest: Int,
    hiddenAppsMigrationPromptRequest: Int,
) {
    val context = LocalContext.current
    val preferences = LocalModulePreferences.current
    val requestedCategory = if (requestedPage == "camera") "storage" else requestedPage
    var openCategoryId by remember {
        mutableStateOf(
            requestedCategory?.takeIf { page ->
                page == ABOUT_PAGE || page == LICENSES_PAGE
                    || page == BATTERY_OPT_PAGE || page == PRIVACY_PROTECT_PAGE
                    || page == CAMERA_ADVANCED_PIPELINE_PAGE || page == FULLY_HIDDEN_APPS_PAGE
                    || page == ROOT_ENV_APPS_PAGE
                    || CATEGORIES.any { it.id == page }
            },
        )
    }
    var importRefreshKey by remember { mutableIntStateOf(0) }
    var showHiddenAppsMigrationDialog by remember { mutableStateOf(false) }
    val migrateAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            openLauncherHiddenApps(context, migrateLegacy = true)
        } else {
            android.widget.Toast.makeText(context, "验证未通过，未执行迁移", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(pageRequest) {
        if (requestedCategory != null && (
                requestedCategory == BATTERY_OPT_PAGE ||
                    requestedCategory == PRIVACY_PROTECT_PAGE ||
                    CATEGORIES.any { it.id == requestedCategory }
            )
        ) {
            openCategoryId = requestedCategory
        }
    }
    LaunchedEffect(hiddenAppsMigrationPromptRequest) {
        if (hiddenAppsMigrationPromptRequest > 0 && ModuleSettings.hasPendingLegacyHiddenAppsMigration(preferences)) {
            showHiddenAppsMigrationDialog = true
        }
    }
    val triggerOpenHiddenAppsFolder: () -> Unit = {
        if (ModuleSettings.hasPendingLegacyHiddenAppsMigration(preferences)) {
            showHiddenAppsMigrationDialog = true
        } else if (!PrivacySpaceStore.isPrivacyModeOn(context)) {
            PrivacySpaceStore.openPrivacySpaceSettings(context)
        } else {
            openLauncherHiddenApps(context, migrateLegacy = false)
        }
    }
    val onPageBack: () -> Unit = {
        openCategoryId = when (openCategoryId) {
            LICENSES_PAGE -> ABOUT_PAGE
            CAMERA_ADVANCED_PIPELINE_PAGE -> "storage"
            FULLY_HIDDEN_APPS_PAGE, ROOT_ENV_APPS_PAGE -> "hidden_apps"
            else -> null
        }
    }
    BackHandler(enabled = openCategoryId != null, onBack = onPageBack)

    AnimatedContent(
        targetState = openCategoryId,
        transitionSpec = {
            val depth: (String?) -> Int = { page ->
                when (page) {
                    null -> 0
                    LICENSES_PAGE, CAMERA_ADVANCED_PIPELINE_PAGE, FULLY_HIDDEN_APPS_PAGE, ROOT_ENV_APPS_PAGE -> 2
                    else -> 1
                }
            }
            val direction = if (depth(targetState) >= depth(initialState)) 1 else -1
            val spec = tween<IntOffset>(durationMillis = PAGE_TRANSITION_MS)
            (fadeIn(animationSpec = tween(PAGE_TRANSITION_MS)) +
                slideInHorizontally(animationSpec = spec) { direction * it / 5 })
                .togetherWith(
                    fadeOut(animationSpec = tween(PAGE_TRANSITION_MS)) +
                        slideOutHorizontally(animationSpec = spec) { -direction * it / 5 },
                )
        },
        label = "settings_pages",
    ) { pageId ->
        val category = CATEGORIES.firstOrNull { it.id == pageId }
        if (pageId == ABOUT_PAGE) {
            AboutScreen(
                onBack = { openCategoryId = null },
                onOpenLicenses = { openCategoryId = LICENSES_PAGE },
                onSettingsImported = { importRefreshKey++ },
            )
        } else if (pageId == BATTERY_OPT_PAGE) {
            BatteryOptimizationScreen(onBack = { openCategoryId = null })
        } else if (pageId == PRIVACY_PROTECT_PAGE) {
            PrivacyProtectionScreen(onBack = { openCategoryId = null })
        } else if (pageId == LICENSES_PAGE) {
            OpenSourceScreen(onBack = { openCategoryId = ABOUT_PAGE })
        } else if (pageId == CAMERA_ADVANCED_PIPELINE_PAGE) {
            CategoryScreen(
                category = Category(
                    CAMERA_ADVANCED_PIPELINE_PAGE,
                    "高级管线设置",
                    R.drawable.ic_coloros_category_settings,
                    SettingsHomeColors.redForeground,
                    true,
                ),
                onBack = { openCategoryId = "storage" },
                onOpenSubPage = { openCategoryId = it },
            )
        } else if (pageId == FULLY_HIDDEN_APPS_PAGE) {
            HiddenAppsScreen(context, onBack = { openCategoryId = "hidden_apps" }, fullyHiddenApps = true)
        } else if (pageId == ROOT_ENV_APPS_PAGE) {
            HiddenAppsScreen(context, onBack = { openCategoryId = "hidden_apps" }, rootEnvApps = true)
        } else if (category == null) {
            HomeScreen(resumeRequest + importRefreshKey, onOpenCategory = { id ->
                openCategoryId = id
            })
        } else if (category.id == "hidden_notifications") {
            HiddenNotificationsScreen(context, onBack = { openCategoryId = null })
        } else if (category.id == DISABLED_APPS_ID) {
            DisabledAppsScreen(context, onBack = { openCategoryId = null })
        } else {
            CategoryScreen(
                category = category,
                onBack = { openCategoryId = null },
                onOpenSubPage = { openCategoryId = it },
                onOpenHiddenAppsFolder = triggerOpenHiddenAppsFolder,
            )
        }
    }

    if (showHiddenAppsMigrationDialog) {
        FluixConfirmDialog(
            title = "隐藏应用",
            text = PrivacySpaceStore.MIGRATION_DIALOG_MESSAGE,
            confirmLabel = "确定",
            dismissLabel = "暂不迁移",
            dismissNeutral = true,
            onConfirm = {
                showHiddenAppsMigrationDialog = false
                if (!PrivacySpaceStore.isPrivacyModeOn(context)) {
                    PrivacySpaceStore.openPrivacySpaceSettings(context)
                } else {
                    val authIntent = PrivacySpaceStore.createConfirmAuthIntent(context)
                    if (authIntent != null) {
                        val launched = runCatching {
                            migrateAuthLauncher.launch(authIntent)
                            true
                        }.getOrDefault(false)
                        if (!launched) {
                            android.widget.Toast.makeText(context, "无法启动隐私密码验证，未执行迁移", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        PrivacySpaceStore.openPrivacySpaceSettings(context)
                    }
                }
            },
            onDismiss = { showHiddenAppsMigrationDialog = false },
            onDismissButton = {
                showHiddenAppsMigrationDialog = false
                openLauncherHiddenApps(context, migrateLegacy = false)
            },
        )
    }
}

@Composable
private fun HomeScreen(resumeRequest: Int, onOpenCategory: (String) -> Unit) {
    val listState = rememberScrollState()
    val overscrollOffset = remember { mutableFloatStateOf(0f) }
    Scaffold(
        topBar = {
            FluixLargeTitle(
                title = "Flyme Mod",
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
            HomeModuleControls()
            HomeScopeStatus(resumeRequest)
            CATEGORY_GROUPS.forEach { group ->
                FluixCard {
                    group.forEachIndexed { index, category ->
                        if (index > 0) FluixItemDivider(startInset = FLUIX_CATEGORY_TEXT_START)
                        FluixCategoryRow(
                            icon = category.icon,
                            iconForeground = category.iconForeground,
                            colorosIcon = category.colorosIcon,
                            title = category.title,
                            onClick = { onOpenCategory(category.id) },
                        )
                    }
                }
            }
            FluixCard {
                FluixCategoryRow(
                    icon = R.drawable.ic_coloros_category_battery_opt,
                    iconForeground = SettingsHomeColors.greenForeground,
                    colorosIcon = true,
                    title = "耗电优化",
                    titleTag = "BETA",
                    onClick = { onOpenCategory(BATTERY_OPT_PAGE) },
                )
                FluixItemDivider(startInset = FLUIX_CATEGORY_TEXT_START)
                FluixCategoryRow(
                    icon = R.drawable.ic_coloros_category_privacy_opt,
                    iconForeground = SettingsHomeColors.cyanForeground,
                    colorosIcon = true,
                    title = "隐私防护",
                    titleTag = "BETA",
                    onClick = { onOpenCategory(PRIVACY_PROTECT_PAGE) },
                )
                FluixItemDivider(startInset = FLUIX_CATEGORY_TEXT_START)
                FluixCategoryRow(
                    icon = R.drawable.ic_coloros_category_info,
                    iconForeground = SettingsHomeColors.blueForeground,
                    colorosIcon = true,
                    title = "关于",
                    onClick = { onOpenCategory(ABOUT_PAGE) },
                )
            }
            Box(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun CategoryScreen(
    category: Category,
    onBack: () -> Unit,
    onOpenSubPage: (String) -> Unit = {},
    onOpenHiddenAppsFolder: () -> Unit = {},
) {
    var pickingFontApplications by remember { mutableStateOf(false) }
    if (pickingFontApplications) {
        BackHandler { pickingFontApplications = false }
        HiddenAppsScreen(LocalContext.current, onBack = { pickingFontApplications = false }, fontApplications = true)
        return
    }
    var pickingNavigationApplications by remember { mutableStateOf(false) }
    var pickingGameApplications by remember { mutableStateOf(false) }
    if (pickingGameApplications) {
        BackHandler { pickingGameApplications = false }
        HiddenAppsScreen(LocalContext.current, onBack = { pickingGameApplications = false }, landscapeGames = true)
        return
    }
    if (pickingNavigationApplications) {
        BackHandler { pickingNavigationApplications = false }
        HiddenAppsScreen(LocalContext.current, onBack = { pickingNavigationApplications = false },
            navigationApplications = true)
        return
    }
    val preferences = LocalModulePreferences.current
    var needsHiddenAppsMigration by remember(preferences) {
        mutableStateOf(ModuleSettings.hasPendingLegacyHiddenAppsMigration(preferences))
    }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
            needsHiddenAppsMigration = ModuleSettings.hasPendingLegacyHiddenAppsMigration(prefs)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val extraRowSupported = LauncherExtraRowDevice.isSupported(LocalContext.current)
    val listState = rememberScrollState()
    val overscrollOffset = remember { mutableFloatStateOf(0f) }
    Scaffold(
        topBar = {
            FluixTopAppBar(
                title = category.title,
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
            val ctx = LocalContext.current
            val stepOsSystemUi = remember(ctx) { StepOsCompat.isStepOsSystemUiInstalled(ctx) }
            SETTINGS_GROUPS[category.id].orEmpty().map { group ->
                val filtered = group.items.filter { item ->
                    when (item.key) {
                        ModuleSettings.LAUNCHER_EXTRA_ROW -> extraRowSupported
                        ModuleSettings.STEPOS_MBACK_SUPPORT -> stepOsSystemUi
                        ModuleSettings.LOCKSCREEN_DISABLE_STEPOS_LIGHTING -> stepOsSystemUi
                        ModuleSettings.EXPERIMENTAL_LIQUID_GLASS -> !stepOsSystemUi
                        ModuleSettings.CONTROL_CENTER_BUTTONS_UP -> !stepOsSystemUi
                        ModuleSettings.LOCK_CLOCK_FONT,
                        ModuleSettings.LOCK_CLOCK_MONOSPACE,
                        ModuleSettings.LOCK_CLOCK_SPACING_ENABLED,
                        ModuleSettings.CLOCK_FONT_WEIGHT -> !stepOsSystemUi
                        else -> true
                    }
                }.map { item ->
                    when {
                        category.id == "quick_settings" && stepOsSystemUi
                            && item is SwitchItem && item.key == ModuleSettings.TILES_CONTOUR ->
                            item.copy(title = "关闭 StepAOS 轮廓光效果")
                        else -> item
                    }
                }
                if (category.id == "hidden_apps" && !needsHiddenAppsMigration && group.title == "隐藏应用") {
                    group.copy(
                        title = "隐私空间",
                        items = filtered.map { item ->
                            when {
                                item is ActionItem && item.key == "open_launcher_hidden_apps" ->
                                    item.copy(title = "查看隐私空间")
                                item is SwitchItem && item.key == ModuleSettings.LAUNCHER_SPREAD_HIDDEN_APPS ->
                                    item.copy(title = "桌面双指张开打开隐私空间")
                                else -> item
                            }
                        },
                    )
                } else {
                    group.copy(items = filtered)
                }
            }.filter { it.items.isNotEmpty() }.forEach { group ->
                FluixSmallTitle(text = if (category.id == "system_fonts") "修改字体需重启 Zygote 生效" else group.title)
                group.items.forEachIndexed { index, item ->
                    FluixCardRow(first = index == 0, last = index == group.items.lastIndex) {
                        if (index > 0) FluixItemDivider()
                        SettingsItemRow(item, SettingsActions(
                            onSelectNavigationApplications = { pickingNavigationApplications = true },
                            onSelectFontApplications = { pickingFontApplications = true },
                            onSelectGameApplications = { pickingGameApplications = true },
                            onOpenCameraAdvancedPipeline = { onOpenSubPage(CAMERA_ADVANCED_PIPELINE_PAGE) },
                            onOpenHiddenAppsFolder = onOpenHiddenAppsFolder,
                            onSelectFullyHiddenApplications = { onOpenSubPage(FULLY_HIDDEN_APPS_PAGE) },
                            onSelectRootEnvApplications = { onOpenSubPage(ROOT_ENV_APPS_PAGE) },
                        ))
                    }
                }
            }
            Box(Modifier.height(24.dp))
        }
    }
}
