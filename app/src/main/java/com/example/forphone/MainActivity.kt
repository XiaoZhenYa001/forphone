package com.example.forphone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.registry.ExtensionPrefsSnapshot
import com.example.forphone.ext.registry.ExtensionPrefsStore
import com.example.forphone.ext.registry.ExtensionRegistry
import com.example.forphone.ui.theme.ForPhoneTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class NavMotion { Push, Pop, TabRight, TabLeft }

private val PresetChoices = listOf(
    60 to "1分",
    300 to "5分",
    600 to "10分",
    900 to "15分",
    1800 to "30分",
    3600 to "1小时"
)

private val ExtendChoices = listOf(
    60 to "+1 分钟",
    300 to "+5 分钟",
    900 to "+15 分钟"
)

class MainActivity : ComponentActivity() {
    private var sidebar by mutableStateOf(false)
    private var left by mutableStateOf(false)
    private var edgeOffset by mutableFloatStateOf(DEFAULT_EDGE_OFFSET_Y)
    private var defaultTime by mutableIntStateOf(300)
    private var canNotify by mutableStateOf(true)
    private var pendingExternalRoute by mutableStateOf<AppRoute?>(null)

    private var awaitingOverlay = false
    private var pendingAfterOverlay: (() -> Unit)? = null

    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readOptions() }
    private val authorizeOverlay = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val deferred = pendingAfterOverlay
        pendingAfterOverlay = null
        if (awaitingOverlay) {
            awaitingOverlay = false
            if (Settings.canDrawOverlays(this)) {
                if (deferred != null) deferred() else changeSidebar(true)
            } else {
                Toast.makeText(this, "未授予悬浮窗权限，仍可在应用内启动常亮", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ExtensionPrefsStore.ensureMigrated(this)
        SnippetStore.ensureLoaded(this)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(0, 0), navigationBarStyle = SystemBarStyle.light(0, 0))
        awaitingOverlay = savedInstanceState?.getBoolean("awaitingOverlay") == true
        readOptions()
        extractRouteFromIntent(intent)?.let { pendingExternalRoute = it }
        setContent { ForPhoneTheme(darkTheme = false, dynamicColor = false) { Home() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractRouteFromIntent(intent)?.let { pendingExternalRoute = it }
    }

    private fun extractRouteFromIntent(intent: Intent?): AppRoute? {
        val raw = intent?.getStringExtra(AppRoute.EXTRA_ROUTE) ?: return null
        intent.removeExtra(AppRoute.EXTRA_ROUTE)
        return AppRoute.decode(raw)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("awaitingOverlay", awaitingOverlay)
    }

    override fun onResume() {
        super.onResume()
        options().registerOnSharedPreferenceChangeListener(changed)
        readOptions()
        if (sidebar) {
            if (Settings.canDrawOverlays(this)) LightService.reconcile(this) else changeSidebar(false)
        }
    }

    override fun onPause() {
        options().unregisterOnSharedPreferenceChangeListener(changed)
        super.onPause()
    }

    private fun readOptions() {
        sidebar = options().getBoolean(SIDEBAR, false)
        left = options().getBoolean(LEFT, false)
        edgeOffset = edgeOffsetY()
        defaultTime = defaultSeconds()
        ExtensionPrefsStore.reload(this)
        canNotify = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private fun toggleToolInSidebar(id: ExtensionId, shown: Boolean) {
        ExtensionPrefsStore.setShownInSidebar(this, id, shown)
        if (sidebar && Settings.canDrawOverlays(this)) {
            LightService.reconcile(this)
        }
    }

    private fun reorderSidebarExtension(fromIndex: Int, toIndex: Int) {
        ExtensionPrefsStore.moveSidebarOrder(this, fromIndex, toIndex)
        if (sidebar && Settings.canDrawOverlays(this)) {
            LightService.reconcile(this)
        }
    }

    private fun runWithOverlayPermission(action: () -> Unit) {
        if (Settings.canDrawOverlays(this)) {
            action()
        } else {
            awaitingOverlay = true
            pendingAfterOverlay = action
            try {
                authorizeOverlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                awaitingOverlay = false
                pendingAfterOverlay = null
                Toast.makeText(this, "请在系统设置中允许 ForPhone 显示在其他应用上层", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun changeSidebar(enabled: Boolean) {
        if (enabled && !Settings.canDrawOverlays(this)) {
            runWithOverlayPermission {
                options().edit().putBoolean(SIDEBAR, true).apply()
                LightService.reconcile(this)
            }
        } else {
            options().edit().putBoolean(SIDEBAR, enabled).apply()
            LightService.reconcile(this)
        }
    }

    private fun changeLeft(dockLeft: Boolean) {
        options().edit().putBoolean(LEFT, dockLeft).apply()
        if (sidebar) LightService.reconcile(this)
    }

    private fun changeEdgeOffset(newOffset: Float) {
        val clamped = newOffset.coerceIn(MIN_EDGE_OFFSET_Y, MAX_EDGE_OFFSET_Y)
        edgeOffset = clamped
        options().edit().putFloat(EDGE_OFFSET_Y, clamped).apply()
        if (sidebar) LightService.reconcile(this)
    }

    private fun resetEdgeOffset() {
        changeEdgeOffset(DEFAULT_EDGE_OFFSET_Y)
    }

    private fun triggerScreenCaptureFromApp() {
        // Step ForPhone to background first so we capture the user's underlying screen rather than this settings page
        moveTaskToBack(true)
        ReferenceCropActivity.openScreenCapture(this)
    }

    @Composable
    private fun Home() {
        var history by rememberSaveable { mutableStateOf(arrayListOf(AppRoute.Tools.encode())) }
        var motion by remember { mutableStateOf(NavMotion.Push) }
        val page = AppRoute.decode(history.lastOrNull())
        val activeUntil by LightService.deadline.collectAsState()
        val totalMs by LightService.totalDurationMs.collectAsState()
        val activeReference by ReferenceStore.activeBitmap.collectAsState()
        val snippetBlocks by SnippetStore.blocks.collectAsState()
        val snippetsVisible by SnippetStore.overlayVisible.collectAsState()
        val extPrefs by ExtensionPrefsStore.snapshot.collectAsState()
        val registeredExtensions by ExtensionRegistry.extensions.collectAsState()
        val visibleSidebarExtensions = remember(extPrefs, registeredExtensions) {
            ExtensionRegistry.orderedSidebarExtensions(extPrefs)
        }
        val homePinnedExtensions = remember(extPrefs, registeredExtensions) {
            ExtensionRegistry.homePinnedExtensions(extPrefs)
        }

        val back: () -> Unit = {
            motion = NavMotion.Pop
            history = if (history.size > 1) ArrayList(history.dropLast(1)) else arrayListOf(AppRoute.Tools.encode())
        }
        val navigate: (AppRoute) -> Unit = { target ->
            if (target != page) {
                if (target in AppRoute.PrimaryTabs && page in AppRoute.PrimaryTabs) {
                    motion = if (AppRoute.PrimaryTabs.indexOf(target) > AppRoute.PrimaryTabs.indexOf(page)) NavMotion.TabRight else NavMotion.TabLeft
                    history = arrayListOf(target.encode())
                } else if (target in AppRoute.PrimaryTabs) {
                    motion = NavMotion.Pop
                    history = arrayListOf(target.encode())
                } else {
                    motion = NavMotion.Push
                    history = ArrayList(history + target.encode())
                }
            }
        }

        val externalTarget = pendingExternalRoute
        LaunchedEffect(externalTarget) {
            if (externalTarget != null) {
                pendingExternalRoute = null
                navigate(externalTarget)
            }
        }

        BackHandler(enabled = page != AppRoute.Tools, onBack = back)
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canNotify = it }

        AppShell(page = page, navigate = navigate) { currentPage ->
            AnimatedContent(
                targetState = currentPage,
                label = "页面切换",
                transitionSpec = {
                    val ease = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
                    when (motion) {
                        NavMotion.Push -> (
                            fadeIn(tween(190, easing = ease)) +
                                slideInHorizontally(tween(220, easing = ease)) { it / 6 }
                            ) togetherWith (
                            fadeOut(tween(130)) +
                                slideOutHorizontally(tween(200, easing = ease)) { -it / 12 }
                            )
                        NavMotion.Pop -> (
                            fadeIn(tween(190, easing = ease)) +
                                slideInHorizontally(tween(220, easing = ease)) { -it / 9 }
                            ) togetherWith (
                            fadeOut(tween(130)) +
                                slideOutHorizontally(tween(200, easing = ease)) { it / 6 }
                            )
                        NavMotion.TabRight -> (
                            fadeIn(tween(170, easing = ease)) +
                                slideInHorizontally(tween(200, easing = ease)) { it / 10 }
                            ) togetherWith (
                            fadeOut(tween(110)) +
                                slideOutHorizontally(tween(170, easing = ease)) { -it / 10 }
                            )
                        NavMotion.TabLeft -> (
                            fadeIn(tween(170, easing = ease)) +
                                slideInHorizontally(tween(200, easing = ease)) { -it / 10 }
                            ) togetherWith (
                            fadeOut(tween(110)) +
                                slideOutHorizontally(tween(170, easing = ease)) { it / 10 }
                            )
                    }
                }
            ) { visible ->
                PageScrollColumn(
                    page = visible,
                    back = back,
                    openSettings = { navigate(AppRoute.Settings) }
                ) {
                    when (visible) {
                        AppRoute.Tools -> ToolsHome(
                            enabled = sidebar,
                            left = left,
                            edgeOffset = edgeOffset,
                            visibleSidebarExtensions = visibleSidebarExtensions,
                            homePinnedExtensions = homePinnedExtensions,
                            deadline = activeUntil,
                            totalMs = totalMs,
                            defaultTime = defaultTime,
                            hasReference = activeReference != null,
                            snippetCount = snippetBlocks.size,
                            snippetsVisible = snippetsVisible,
                            onToggleSidebar = ::changeSidebar,
                            onChangeLeft = ::changeLeft,
                            onQuickStart = { sec -> LightService.start(this@MainActivity, sec) },
                            onQuickExtend = { delta -> LightService.extend(this@MainActivity, delta) },
                            onQuickStop = { LightService.stop(this@MainActivity) },
                            onCaptureScreen = ::triggerScreenCaptureFromApp,
                            onPickReference = { ReferenceCropActivity.openPicker(this@MainActivity) },
                            onCloseReference = { LightService.closeReference(this@MainActivity) },
                            onSpawnSnippet = {
                                runWithOverlayPermission { LightService.showOrSpawnSnippet(this@MainActivity) }
                            },
                            onAddAnotherSnippet = {
                                runWithOverlayPermission { LightService.spawnAdditionalSnippet(this@MainActivity) }
                            },
                            onHideSnippets = { LightService.hideSnippets(this@MainActivity) },
                            open = navigate
                        )
                        is AppRoute.ExtensionDetail -> when (visible.id) {
                            BuiltInExtensionIds.KeepAwake -> TimerDetail(
                                deadline = activeUntil,
                                totalMs = totalMs,
                                shownInSidebar = BuiltInExtensionIds.KeepAwake in extPrefs.sidebarVisibleIds
                            )
                            BuiltInExtensionIds.ReferenceImage -> ReferenceDetail(
                                activeBitmap = activeReference,
                                shownInSidebar = BuiltInExtensionIds.ReferenceImage in extPrefs.sidebarVisibleIds
                            )
                            BuiltInExtensionIds.SnippetBlocks -> SnippetDetail(
                                blocks = snippetBlocks,
                                overlayVisible = snippetsVisible,
                                shownInSidebar = BuiltInExtensionIds.SnippetBlocks in extPrefs.sidebarVisibleIds
                            )
                            else -> {
                                val desc = ExtensionRegistry.findById(visible.id)
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
                                        ItemRow(
                                            title = desc?.name ?: visible.id.raw,
                                            subtitle = desc?.summary ?: "扩展详情页将在后续版本开放",
                                            icon = R.drawable.design_layers,
                                            tint = desc?.accentTint ?: Color(0xFFF0EFF5)
                                        )
                                    }
                                    if (desc?.surfaces?.sidebarSupported == true) {
                                        ToolSidebarToggleCard(
                                            shownInSidebar = visible.id in extPrefs.sidebarVisibleIds,
                                            onToggle = { toggleToolInSidebar(visible.id, it) }
                                        )
                                    }
                                }
                            }
                        }
                        AppRoute.Layout -> LayoutDetail(
                            extPrefs = extPrefs,
                            visibleSidebarExtensions = visibleSidebarExtensions,
                            hasReference = activeReference != null,
                            hasSnippets = snippetsVisible && snippetBlocks.isNotEmpty()
                        )
                        AppRoute.Settings -> {
                            Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
                                ItemRow("侧边栏", "启用、左右停靠、65% 高度与工具管理", R.drawable.design_tools, Lavender) { navigate(AppRoute.Layout) }
                                HorizontalDivider(color = Line)
                                ItemRow("屏幕常亮", "选时常亮与侧栏开关（默认 ${formatDurationCompact(defaultTime)}）", R.drawable.design_sun, WarmTint) {
                                    navigate(AppRoute.ExtensionDetail(BuiltInExtensionIds.KeepAwake))
                                }
                                HorizontalDivider(color = Line)
                                ItemRow("悬浮参考图", "实时抓屏或选图框选贴屏", R.drawable.ic_crop, Color(0xFFECE7F9)) {
                                    navigate(AppRoute.ExtensionDetail(BuiltInExtensionIds.ReferenceImage))
                                }
                                HorizontalDivider(color = Line)
                                ItemRow("分段浮块", "空白输入块与拖拽自动编号", R.drawable.ic_snippet, CoolTint) {
                                    navigate(AppRoute.ExtensionDetail(BuiltInExtensionIds.SnippetBlocks))
                                }
                            }
                            if (!canNotify && Build.VERSION.SDK_INT >= 33) {
                                SectionTitle("通知", top = 18)
                                Column(Modifier.fillMaxWidth().tile(16).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(16.dp))) {
                                    ItemRow("允许显示状态通知", "便于在通知栏直接延长时间或关闭浮层", R.drawable.design_sun, PurpleSoft) {
                                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                            }
                        }
                        AppRoute.Devices, AppRoute.Extensions -> {
                            val devices = visible == AppRoute.Devices
                            Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
                                ItemRow(
                                    if (devices) "暂无已连接设备" else "暂无已安装扩展",
                                    if (devices) "跨设备连接能力将在后续版本开放" else "扩展底座已就绪，添加扩展与接力能力将在下一阶段开放",
                                    if (devices) R.drawable.design_monitor else R.drawable.design_layers,
                                    Color(0xFFF0EFF5)
                                )
                            }
                        }
                        is AppRoute.ExtensionCreateWizard,
                        is AppRoute.ExtensionImportReview,
                        is AppRoute.ExtensionCustomize,
                        is AppRoute.ExtensionDiagnostics -> {
                            Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
                                ItemRow(
                                    ExtensionRegistry.titleFor(visible),
                                    "该扩展工作页将在后续阶段接入",
                                    R.drawable.design_layers,
                                    Color(0xFFF0EFF5)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LayoutDetail(
        extPrefs: ExtensionPrefsSnapshot,
        visibleSidebarExtensions: List<ExtensionDescriptor>,
        hasReference: Boolean,
        hasSnippets: Boolean
    ) {
        val view = LocalView.current
        val activeUntil by LightService.deadline.collectAsState()
        val eligibleExtensions = remember(extPrefs) { ExtensionRegistry.allSidebarEligibleOrdered(extPrefs) }
        val runningIds = buildSet {
            if (activeUntil > 0L) add(BuiltInExtensionIds.KeepAwake)
            if (hasReference) add(BuiltInExtensionIds.ReferenceImage)
            if (hasSnippets) add(BuiltInExtensionIds.SnippetBlocks)
        }
        val percentFloat = ((0.5f + edgeOffset) * 100f).coerceIn(20f, 85f)
        val anchorPercent = percentFloat.roundToInt()
        val customizedOffset = abs(edgeOffset - DEFAULT_EDGE_OFFSET_Y) > 0.008f
        var lastHapticBucket by remember { mutableIntStateOf(anchorPercent / 5) }

        PreviewCard(
            enabled = sidebar,
            left = left,
            edgeOffset = edgeOffset,
            visibleSidebarExtensions = visibleSidebarExtensions,
            runningExtensionIds = runningIds,
            onToggleSidebar = ::changeSidebar,
            onChangeLeft = ::changeLeft
        )
        Spacer(Modifier.height(10.dp))
        Copy("常亮面板置顶或收窄为胶囊后独立贴屏，屏幕边缘细条依然常驻，可随时继续呼出其他工具。", 12, 18, Secondary)

        SectionTitle("布局控制", top = 16)
        Column(
            Modifier
                .fillMaxWidth()
                .tile(18)
                .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))
                .padding(horizontal = 16.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .tactileClickable(
                        scaleDown = 0.985f,
                        role = Role.Switch,
                        haptic = if (!sidebar) HapticKind.Confirm else HapticKind.Tap
                    ) { changeSidebar(!sidebar) }
                    .heightIn(min = 58.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Copy("启用侧边栏", 15, 20, weight = FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    Copy("在其他应用上层显示贴边把手", 12, 16, Secondary)
                }
                Switch(
                    checked = sidebar,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Purple)
                )
            }
            HorizontalDivider(color = Line)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 58.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Copy("停靠位置", 15, 20, weight = FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    Copy("匹配单手握持习惯", 12, 16, Secondary)
                }
                SegmentedToggle(
                    options = listOf(true to "左侧", false to "右侧"),
                    selectedValue = left,
                    onSelect = ::changeLeft
                )
            }
            HorizontalDivider(color = Line)
            Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Copy("纵向停靠高度", 15, 20, weight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Copy("屏幕高度 $anchorPercent% 处（也可长按边缘细条拖动）", 12, 16, Secondary)
                    }
                    if (customizedOffset) {
                        Box(
                            Modifier
                                .tile(9, PurpleSoft)
                                .tactileClickable(scaleDown = 0.93f, haptic = HapticKind.Tick, onClick = ::resetEdgeOffset)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Copy("恢复 65%", 12, 15, Purple, FontWeight.SemiBold)
                        }
                    } else {
                        Box(Modifier.tile(8, PageColor).padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Copy("默认 65%", 11, 14, Secondary, FontWeight.Medium, tabular = true)
                        }
                    }
                }
                Slider(
                    value = percentFloat,
                    onValueChange = { newPercent ->
                        val bucket = newPercent.roundToInt() / 5
                        if (bucket != lastHapticBucket) {
                            lastHapticBucket = bucket
                            Haptics.tick(view, throttleMs = 25L)
                        }
                        changeEdgeOffset(newPercent / 100f - 0.5f)
                    },
                    valueRange = 20f..85f,
                    colors = SliderDefaults.colors(
                        thumbColor = Purple,
                        activeTrackColor = Purple,
                        inactiveTrackColor = Color(0xFFE7E2F3)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        SectionTitle("侧边栏显示的工具", top = 18)
        Column(
            Modifier
                .fillMaxWidth()
                .tile(18)
                .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp)
        ) {
            eligibleExtensions.forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider(color = Line)
                val checked = item.id in extPrefs.sidebarVisibleIds
                Row(
                    Modifier
                        .fillMaxWidth()
                        .tactileClickable(scaleDown = 0.985f, role = Role.Switch, haptic = HapticKind.Tick) {
                            toggleToolInSidebar(item.id, !checked)
                        }
                        .heightIn(min = 58.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(36.dp).tile(11, item.accentTint), contentAlignment = Alignment.Center) {
                        ExtensionGlyph(item.icon, Modifier.size(19.dp))
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Copy(item.name, 15, 20, weight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Copy(item.summary, 12, 16, Secondary)
                    }
                    if (eligibleExtensions.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            val canUp = idx > 0
                            val canDown = idx < eligibleExtensions.lastIndex
                            Box(
                                Modifier
                                    .size(24.dp)
                                    .tile(7, PageColor)
                                    .tactileClickable(enabled = canUp, scaleDown = 0.9f, haptic = HapticKind.Tick) {
                                        val globalOrder = extPrefs.sidebarOrder
                                        val from = globalOrder.indexOf(item.id)
                                        val to = globalOrder.indexOf(eligibleExtensions[idx - 1].id)
                                        if (from >= 0 && to >= 0) reorderSidebarExtension(from, to)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Copy("↑", 11, 13, if (canUp) Secondary else Secondary.copy(alpha = 0.28f), FontWeight.SemiBold)
                            }
                            Box(
                                Modifier
                                    .size(24.dp)
                                    .tile(7, PageColor)
                                    .tactileClickable(enabled = canDown, scaleDown = 0.9f, haptic = HapticKind.Tick) {
                                        val globalOrder = extPrefs.sidebarOrder
                                        val from = globalOrder.indexOf(item.id)
                                        val to = globalOrder.indexOf(eligibleExtensions[idx + 1].id)
                                        if (from >= 0 && to >= 0) reorderSidebarExtension(from, to)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Copy("↓", 11, 13, if (canDown) Secondary else Secondary.copy(alpha = 0.28f), FontWeight.SemiBold)
                            }
                        }
                    }
                    Switch(
                        checked = checked,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Purple)
                    )
                }
            }
        }
    }

    @Composable
    private fun ReferenceDetail(activeBitmap: Bitmap?, shownInSidebar: Boolean) {
        val hasSource = ReferenceStore.sourceBitmap != null
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .tile(20)
                    .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).tile(10, Color(0xFFECE7F9)), contentAlignment = Alignment.Center) {
                        Glyph(R.drawable.ic_crop, Modifier.size(19.dp))
                    }
                    Spacer(Modifier.width(9.dp))
                    Copy(
                        text = if (activeBitmap != null) "当前悬浮贴图" else "获取并框选参考图",
                        size = 16,
                        line = 21,
                        weight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier
                            .tile(8, if (activeBitmap != null) Color(0xFFDDF0E8) else PurpleSoft)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Copy(
                            text = if (activeBitmap != null) "屏幕悬浮中" else "抓屏 / 相册 / 分享",
                            size = 11,
                            line = 14,
                            color = if (activeBitmap != null) Emerald else Purple,
                            weight = FontWeight.SemiBold
                        )
                    }
                }

                if (activeBitmap != null) {
                    val previewImg = remember(activeBitmap) { activeBitmap.asImageBitmap() }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 180.dp)
                            .tile(14, PageColor)
                            .border(1.dp, Line, RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = previewImg,
                            contentDescription = "当前悬浮参考图预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        )
                    }
                }

                // Dual primary sources: Live Screen Snip + Photo Picker
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier
                            .weight(1f)
                            .height(46.dp)
                            .tile(13, Purple)
                            .tactileClickable(
                                scaleDown = 0.96f,
                                highlightColor = Color.White,
                                highlightAlpha = 0.08f,
                                haptic = HapticKind.Confirm,
                                onClick = ::triggerScreenCaptureFromApp
                            )
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Glyph(R.drawable.ic_screen_snip, Modifier.size(17.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Copy("抓当前屏幕", 14, 18, Color.White, FontWeight.SemiBold)
                    }

                    Row(
                        Modifier
                            .weight(1f)
                            .height(46.dp)
                            .tile(13, PurpleSoft)
                            .tactileClickable(
                                scaleDown = 0.96f,
                                haptic = HapticKind.Tap
                            ) { ReferenceCropActivity.openPicker(this@MainActivity) }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Glyph(R.drawable.ic_crop, Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Copy("从相册选图", 14, 18, Purple, FontWeight.SemiBold)
                    }
                }

                if (activeBitmap != null || hasSource) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasSource) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .tile(11, PageColor)
                                    .tactileClickable(scaleDown = 0.96f, haptic = HapticKind.Tap) {
                                        ReferenceCropActivity.openRecrop(this@MainActivity)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Copy("重新框选上一张画面", 13, 17, Ink, FontWeight.Medium)
                            }
                        }
                        if (activeBitmap != null) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .tile(11, Color(0xFF3E3159))
                                    .tactileClickable(
                                        scaleDown = 0.96f,
                                        highlightColor = Color.White,
                                        highlightAlpha = 0.08f,
                                        haptic = HapticKind.Stop
                                    ) { LightService.closeReference(this@MainActivity) },
                                contentAlignment = Alignment.Center
                            ) {
                                Copy("关闭悬浮贴图", 13, 17, Color.White, FontWeight.SemiBold)
                            }
                        }
                    }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .tile(12, PageColor)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Copy(REFERENCE_HELP, 12, 18, Secondary, modifier = Modifier.fillMaxWidth())
                }
            }

            ToolSidebarToggleCard(
                shownInSidebar = shownInSidebar,
                onToggle = { toggleToolInSidebar(BuiltInExtensionIds.ReferenceImage, it) }
            )
        }
    }

    @Composable
    private fun SnippetDetail(blocks: List<SnippetBlock>, overlayVisible: Boolean, shownInSidebar: Boolean) {
        val clipboard = remember { getSystemService(ClipboardManager::class.java) }
        val activeFloating = overlayVisible && blocks.isNotEmpty()

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .tile(20)
                    .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).tile(10, CoolTint), contentAlignment = Alignment.Center) {
                        Glyph(R.drawable.ic_snippet, Modifier.size(19.dp))
                    }
                    Spacer(Modifier.width(9.dp))
                    Copy(
                        text = "分段浮块",
                        size = 16,
                        line = 21,
                        weight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier
                            .tile(8, if (activeFloating) Color(0xFFDDF0E8) else PageColor)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Copy(
                            text = when {
                                activeFloating -> "${blocks.size} 块悬浮中"
                                blocks.isNotEmpty() -> "已暂存 ${blocks.size} 块"
                                else -> "拖拽自动编号"
                            },
                            size = 11,
                            line = 14,
                            color = if (activeFloating) Emerald else Secondary,
                            weight = FontWeight.SemiBold
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(46.dp)
                            .tile(13, Purple)
                            .tactileClickable(
                                scaleDown = 0.96f,
                                highlightColor = Color.White,
                                highlightAlpha = 0.08f,
                                haptic = HapticKind.Confirm
                            ) {
                                runWithOverlayPermission {
                                    if (activeFloating) LightService.spawnAdditionalSnippet(this@MainActivity)
                                    else LightService.showOrSpawnSnippet(this@MainActivity)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Copy(
                            text = when {
                                activeFloating -> "+ 新建另一个空白块"
                                blocks.isNotEmpty() -> "在屏幕上恢复浮块"
                                else -> "呼出空白浮块"
                            },
                            size = 14,
                            line = 18,
                            color = Color.White,
                            weight = FontWeight.SemiBold
                        )
                    }

                    if (activeFloating) {
                        Box(
                            Modifier
                                .height(46.dp)
                                .tile(13, PurpleSoft)
                                .tactileClickable(scaleDown = 0.95f, haptic = HapticKind.Tap) {
                                    LightService.hideSnippets(this@MainActivity)
                                }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Copy("收起浮窗", 14, 18, Purple, FontWeight.SemiBold)
                        }
                    }
                }

                if (blocks.isNotEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .tile(14, PageColor)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Copy("当前浮块内容预览", 12, 16, Secondary, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Box(
                                Modifier
                                    .tile(7, Color.White)
                                    .tactileClickable(scaleDown = 0.93f, haptic = HapticKind.Stop) {
                                        LightService.clearSnippets(this@MainActivity)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Copy("全部清空", 11, 14, Color(0xFF8A3854), FontWeight.Medium)
                            }
                        }

                        blocks.forEachIndexed { idx, b ->
                            val formatted = b.formattedCopyText()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .tile(10, Color.White)
                                    .border(1.dp, Line, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Copy(
                                        text = if (b.sections.size >= 2) "组合块 ${idx + 1}（共 ${b.sections.size} 段）" else "独立块 ${idx + 1}",
                                        size = 11,
                                        line = 14,
                                        color = Purple,
                                        weight = FontWeight.SemiBold
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Copy(
                                        text = formatted.ifBlank { "（空白待输入）" },
                                        size = 13,
                                        line = 18,
                                        color = if (formatted.isBlank()) Secondary else Ink
                                    )
                                }
                                if (formatted.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        Modifier
                                            .tile(8, PurpleSoft)
                                            .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Confirm) {
                                                clipboard?.setPrimaryClip(ClipData.newPlainText("分段浮块", formatted))
                                                Toast.makeText(this@MainActivity, "已复制该块内容", Toast.LENGTH_SHORT).show()
                                            }
                                            .padding(horizontal = 9.dp, vertical = 6.dp)
                                    ) {
                                        Copy("复制", 11, 14, Purple, FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .tile(12, PageColor)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Copy(SNIPPET_HELP, 12, 18, Secondary, modifier = Modifier.fillMaxWidth())
                }
            }

            ToolSidebarToggleCard(
                shownInSidebar = shownInSidebar,
                onToggle = { toggleToolInSidebar(BuiltInExtensionIds.SnippetBlocks, it) }
            )
        }
    }

    @Composable
    private fun TimerDetail(deadline: Long, totalMs: Long, shownInSidebar: Boolean) {
        val remainingMs = rememberRemainingMs(deadline)
        val active = deadline > 0L && remainingMs > 0L
        var duration by rememberSaveable(defaultTime) { mutableIntStateOf(defaultTime) }
        var wheelView by remember { mutableStateOf<DurationWheels?>(null) }

        val progress = if (active && totalMs > 0L) (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f
        val animatedProgress by animateFloatAsState(
            targetValue = progress,
            animationSpec = tween(220, easing = LinearOutSlowInEasing),
            label = "detailProgress"
        )
        val actionColor by animateColorAsState(
            targetValue = if (active) Color(0xFF3E3159) else Purple,
            animationSpec = tween(200),
            label = "ctaColor"
        )

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .tile(20)
                    .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(20.dp))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).tile(10, WarmTint), contentAlignment = Alignment.Center) {
                        Glyph(R.drawable.design_sun)
                    }
                    Spacer(Modifier.width(9.dp))
                    Copy(if (active) "剩余时间" else "本次时长", 16, 21, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (active) {
                        val etaText = remember(deadline) {
                            val endEpoch = System.currentTimeMillis() + (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                            "预计 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(endEpoch)) + " 结束"
                        }
                        Box(Modifier.tile(8, PurpleSoft).padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Copy(etaText, 11, 14, Purple, FontWeight.Medium, tabular = true)
                        }
                    } else if (duration > 0 && duration != defaultTime) {
                        Box(
                            Modifier
                                .tile(9, PurpleSoft)
                                .tactileClickable(scaleDown = 0.93f, haptic = HapticKind.Confirm) {
                                    options().edit().putInt(DURATION, duration).apply()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Copy("将此时长设为默认", 12, 15, Purple, FontWeight.SemiBold)
                        }
                    } else if (duration > 0) {
                        Box(Modifier.tile(8, PageColor).padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Copy("默认 ${formatDurationCompact(defaultTime)}", 11, 14, Secondary, FontWeight.Medium)
                        }
                    }
                }

                AnimatedContent(
                    targetState = active,
                    label = "计时态切换",
                    transitionSpec = {
                        (fadeIn(tween(200)) + scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.96f)) togetherWith
                            (fadeOut(tween(130)) + scaleOut(tween(150), targetScale = 0.97f))
                    }
                ) { isRunning ->
                    if (isRunning) {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            key(deadline) {
                                AndroidView(
                                    factory = { ctx -> FlipCountdown(ctx, deadline) },
                                    modifier = Modifier.fillMaxWidth().height(88.dp)
                                )
                            }
                            Box(Modifier.fillMaxWidth().height(5.dp).tile(3, Color(0xFFECE7F6))) {
                                Box(Modifier.fillMaxWidth(animatedProgress).fillMaxHeight().tile(3, Purple))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ExtendChoices.forEach { (deltaSec, text) ->
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height(34.dp)
                                            .tile(10, PurpleSoft)
                                            .tactileClickable(scaleDown = 0.94f, haptic = HapticKind.Confirm) {
                                                LightService.extend(this@MainActivity, deltaSec)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Copy(text, 12, 16, Purple, FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            key(defaultTime) {
                                AndroidView(
                                    factory = { ctx ->
                                        DurationWheels(ctx, duration, Ink.toArgb()) { duration = it }.also { wheelView = it }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PresetChoices.forEach { (sec, label) ->
                                    val selected = duration == sec
                                    val chipBg by animateColorAsState(
                                        targetValue = if (selected) Purple else PageColor,
                                        animationSpec = tween(150),
                                        label = "presetBg"
                                    )
                                    val chipText by animateColorAsState(
                                        targetValue = if (selected) Color.White else Ink,
                                        animationSpec = tween(150),
                                        label = "presetFg"
                                    )
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height(32.dp)
                                            .tile(9, chipBg)
                                            .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Tick) {
                                                duration = sec
                                                wheelView?.setSeconds(sec, animate = true)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Copy(label, 11, 14, chipText, if (selected) FontWeight.SemiBold else FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }

                val canTrigger = active || duration > 0
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .tile(13, if (canTrigger) actionColor else Color(0xFFD5D0E5))
                        .tactileClickable(
                            enabled = canTrigger,
                            scaleDown = 0.97f,
                            highlightColor = Color.White,
                            highlightAlpha = 0.08f,
                            haptic = if (active) HapticKind.Stop else HapticKind.Confirm
                        ) {
                            if (active) LightService.stop(this@MainActivity)
                            else LightService.start(this@MainActivity, duration)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Copy(
                        text = if (active) "提前结束" else if (duration > 0) "开始常亮（${formatDurationCompact(duration)}）" else "请选择时长",
                        size = 15,
                        line = 20,
                        color = Color.White,
                        weight = FontWeight.SemiBold
                    )
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .tile(12, PageColor)
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Copy(LIGHT_HELP, 12, 17, Secondary, modifier = Modifier.fillMaxWidth())
                }
            }

            ToolSidebarToggleCard(
                shownInSidebar = shownInSidebar,
                onToggle = { toggleToolInSidebar(BuiltInExtensionIds.KeepAwake, it) }
            )
        }
    }
}
