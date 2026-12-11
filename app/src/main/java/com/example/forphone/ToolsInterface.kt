package com.example.forphone

import android.os.SystemClock
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.forphone.ext.host.AppRoute
import com.example.forphone.ext.model.BuiltInExtensionIds
import com.example.forphone.ext.model.ExtensionDescriptor
import com.example.forphone.ext.model.ExtensionIconSpec
import com.example.forphone.ext.model.ExtensionId
import com.example.forphone.ext.registry.BuiltInExtensions
import com.example.forphone.ext.registry.ExtensionRegistry
import kotlinx.coroutines.delay

internal val PageColor = Color(0xFFF6F6FA)
internal val Ink = Color(0xFF20212C)
internal val Secondary = Color(0xFF626571)
internal val Purple = Color(0xFF5843A4)
internal val PurpleSoft = Color(0xFFEEEAF8)
internal val Lavender = Color(0xFFEDE9F6)
internal val Line = Color(0xFFE7E5EE)
internal val Emerald = Color(0xFF237A5B)
internal val WarmTint = Color(0xFFFFF0D8)
internal val CoolTint = Color(0xFFE8EEFC)

@Composable
internal fun Copy(
    text: String,
    size: Int,
    line: Int,
    color: Color = Ink,
    weight: FontWeight = FontWeight.Normal,
    tabular: Boolean = false,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            lineHeight = line.sp,
            fontWeight = weight,
            letterSpacing = 0.sp,
            fontFeatureSettings = if (tabular) "tnum" else null,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
        )
    )
}

@Composable
internal fun Glyph(id: Int, modifier: Modifier = Modifier, tint: Color? = null) {
    Image(
        painter = painterResource(id),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Fit,
        colorFilter = tint?.let { ColorFilter.tint(it) }
    )
}

@Composable
internal fun ExtensionGlyph(spec: ExtensionIconSpec, modifier: Modifier = Modifier, tint: Color? = null) {
    when (spec) {
        is ExtensionIconSpec.Drawable -> Glyph(spec.resId, modifier, tint)
        is ExtensionIconSpec.Emoji -> Copy(spec.glyph, 16, 18, tint ?: Ink)
        is ExtensionIconSpec.Preset, is ExtensionIconSpec.AssetFile ->
            Glyph(R.drawable.design_layers, modifier, tint)
    }
}

internal fun Modifier.tile(radius: Int, color: Color = Color.White) =
    clip(RoundedCornerShape(radius.dp)).background(color)

@Composable
internal fun rememberRemainingMs(deadline: Long): Long {
    var leftMs by remember(deadline) {
        mutableLongStateOf(if (deadline > 0L) (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L) else 0L)
    }
    LaunchedEffect(deadline) {
        if (deadline <= 0L) {
            leftMs = 0L
            return@LaunchedEffect
        }
        while (true) {
            val nowLeft = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            leftMs = nowLeft
            if (nowLeft <= 0L) break
            val wait = (nowLeft % 250L).let { if (it < 40L) 250L else it }
            delay(wait)
        }
    }
    return leftMs
}

/**
 * Reusable per-tool preference card letting the user decide inside each tool
 * whether that tool appears in the edge sidebar.
 */
@Composable
internal fun ToolSidebarToggleCard(
    shownInSidebar: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .tile(16)
            .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(16.dp))
            .tactileClickable(
                scaleDown = 0.985f,
                role = Role.Switch,
                haptic = HapticKind.Tick
            ) { onToggle(!shownInSidebar) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Copy("在侧边栏中显示", 15, 20, weight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Copy(
                text = if (shownInSidebar) "已加入侧边栏工具列，可跨应用随时呼出" else "已从侧边栏隐藏，仍可在本页直接使用",
                size = 12,
                line = 16,
                color = Secondary
            )
        }
        Switch(
            checked = shownInSidebar,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Purple
            )
        )
    }
}

@Composable
internal fun AppShell(
    page: AppRoute,
    navigate: (AppRoute) -> Unit,
    pageContent: @Composable (AppRoute) -> Unit
) {
    Box(
        Modifier.fillMaxSize().background(PageColor).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(Modifier.widthIn(max = 550.dp).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                pageContent(page)
            }
            AnimatedVisibility(
                visible = page in AppRoute.PrimaryTabs,
                enter = fadeIn(tween(160)) + slideInVertically(spring(dampingRatio = 0.85f, stiffness = 500f)) { it / 2 },
                exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 2 }
            ) {
                BottomTabBar(selectedTab = page, onSelect = navigate)
            }
        }
    }
}

@Composable
private fun BottomTabBar(selectedTab: AppRoute, onSelect: (AppRoute) -> Unit) {
    val tabs = AppRoute.PrimaryTabs
    val selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)
    val icons = listOf(R.drawable.design_tools, R.drawable.design_monitor, R.drawable.design_layers)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 4.dp)
            .tile(20)
            .border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(20.dp))
            .padding(horizontal = 6.dp, vertical = 5.dp)
            .selectableGroup()
    ) {
        val spacing = 6.dp
        val tabWidth = (maxWidth - spacing * (tabs.size - 1)) / tabs.size
        val indicatorOffset by animateDpAsState(
            targetValue = (tabWidth + spacing) * selectedIndex,
            animationSpec = spring(dampingRatio = 0.8f, stiffness = 520f),
            label = "tabIndicator"
        )
        Box(
            Modifier
                .offset(x = indicatorOffset)
                .width(tabWidth)
                .height(48.dp)
                .tile(15, PurpleSoft)
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing)
        ) {
            tabs.forEachIndexed { i, tab ->
                val selected = tab == selectedTab
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.08f else 0.96f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = 560f),
                    label = "tabIconScale"
                )
                val labelColor by animateColorAsState(
                    targetValue = if (selected) Purple else Secondary,
                    animationSpec = tween(160),
                    label = "tabLabelColor"
                )
                Column(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .semantics { this.selected = selected }
                        .tactileClickable(
                            scaleDown = 0.94f,
                            highlightAlpha = 0.04f,
                            role = Role.Tab,
                            haptic = if (selected) HapticKind.None else HapticKind.Tick
                        ) { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Glyph(icons[i], Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale })
                    Spacer(Modifier.height(3.dp))
                    Copy(
                        text = if (tab == AppRoute.Tools) "工具" else ExtensionRegistry.titleFor(tab),
                        size = 11,
                        line = 14,
                        color = labelColor,
                        weight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
internal fun PageScrollColumn(
    page: AppRoute,
    back: () -> Unit,
    openSettings: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val topInset = with(LocalDensity.current) { WindowInsets.safeDrawing.getTop(this).toDp() }
    val title = ExtensionRegistry.titleFor(page)
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height((34.dp - topInset).coerceIn(8.dp, 18.dp)))
        when {
            page == AppRoute.Tools -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Copy(title, 28, 36, weight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Copy("跨应用常亮、抓屏贴图与分段浮块", 12, 16, Secondary)
                    }
                    Box(
                        Modifier
                            .size(42.dp)
                            .tile(14)
                            .border(1.dp, Line, RoundedCornerShape(14.dp))
                            .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Tap, onClick = openSettings)
                            .semantics { contentDescription = "设置" },
                        contentAlignment = Alignment.Center
                    ) {
                        Glyph(R.drawable.design_settings)
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            page in AppRoute.PrimaryTabs -> {
                Copy(title, 28, 36, weight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
            }
            else -> {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 42.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .tile(12)
                            .border(1.dp, Line, RoundedCornerShape(12.dp))
                            .tactileClickable(scaleDown = 0.91f, haptic = HapticKind.Tap, onClick = back)
                            .semantics { contentDescription = "返回" },
                        contentAlignment = Alignment.Center
                    ) {
                        Glyph(R.drawable.design_chevron, Modifier.rotate(180f))
                    }
                    Spacer(Modifier.width(12.dp))
                    Copy(title, 22, 28, weight = FontWeight.Bold)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
        content()
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
internal fun SegmentedToggle(
    options: List<Pair<Boolean, String>>,
    selectedValue: Boolean,
    compact: Boolean = false,
    onSelect: (Boolean) -> Unit
) {
    val selectedIndex = options.indexOfFirst { it.first == selectedValue }.coerceAtLeast(0)
    val itemWidth = if (compact) 42.dp else 56.dp
    val itemHeight = if (compact) 26.dp else 32.dp
    val trackBg = if (compact) Color(0xFFE2DCF0) else PageColor
    val pillBg = if (compact) Color.White else Lavender
    val slideOffset by animateDpAsState(
        targetValue = itemWidth * selectedIndex,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 560f),
        label = "segmentSlide"
    )
    Box(
        Modifier
            .tile(if (compact) 9 else 11, trackBg)
            .padding(2.5.dp)
    ) {
        Box(
            Modifier
                .offset(x = slideOffset)
                .size(itemWidth, itemHeight)
                .tile(if (compact) 7 else 9, pillBg)
        )
        Row {
            options.forEach { (value, label) ->
                val active = value == selectedValue
                Box(
                    Modifier
                        .size(itemWidth, itemHeight)
                        .clip(RoundedCornerShape((if (compact) 7 else 9).dp))
                        .semantics { selected = active }
                        .tactileClickable(
                            scaleDown = 0.94f,
                            highlightAlpha = 0.03f,
                            role = Role.RadioButton,
                            haptic = if (active) HapticKind.None else HapticKind.Tick
                        ) {
                            if (!active) onSelect(value)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Copy(
                        text = label,
                        size = if (compact) 11 else 13,
                        line = if (compact) 14 else 17,
                        color = if (active) Purple else Secondary,
                        weight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
internal fun ToolsHome(
    enabled: Boolean,
    left: Boolean,
    edgeOffset: Float,
    visibleSidebarExtensions: List<ExtensionDescriptor>,
    homePinnedExtensions: List<ExtensionDescriptor>,
    deadline: Long,
    totalMs: Long,
    defaultTime: Int,
    hasReference: Boolean,
    snippetCount: Int,
    snippetsVisible: Boolean,
    onToggleSidebar: (Boolean) -> Unit,
    onChangeLeft: (Boolean) -> Unit,
    onQuickStart: (Int) -> Unit,
    onQuickExtend: (Int) -> Unit,
    onQuickStop: () -> Unit,
    onCaptureScreen: () -> Unit,
    onPickReference: () -> Unit,
    onCloseReference: () -> Unit,
    onSpawnSnippet: () -> Unit,
    onAddAnotherSnippet: () -> Unit,
    onHideSnippets: () -> Unit,
    open: (AppRoute) -> Unit
) {
    val remainingMs = rememberRemainingMs(deadline)
    val active = deadline > 0L && remainingMs > 0L
    val remainingSeconds = (remainingMs + 999L) / 1000L
    val progress = if (active && totalMs > 0L) (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f
    val runningIds = buildSet {
        if (active) add(BuiltInExtensionIds.KeepAwake)
        if (hasReference) add(BuiltInExtensionIds.ReferenceImage)
        if (snippetsVisible && snippetCount > 0) add(BuiltInExtensionIds.SnippetBlocks)
    }

    PreviewCard(
        enabled = enabled,
        left = left,
        edgeOffset = edgeOffset,
        visibleSidebarExtensions = visibleSidebarExtensions,
        runningExtensionIds = runningIds,
        onToggleSidebar = onToggleSidebar,
        onChangeLeft = onChangeLeft,
        onClick = { open(AppRoute.Layout) }
    )

    SectionTitle("快捷工具", top = 18)
    Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
        homePinnedExtensions.forEachIndexed { index, ext ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp).height(1.dp).background(Line))
            }
            when (ext.id) {
                BuiltInExtensionIds.KeepAwake -> KeepAwakeToolRow(
                    tool = ext,
                    active = active,
                    remainingSeconds = remainingSeconds,
                    progress = progress,
                    defaultTime = defaultTime,
                    onOpen = { open(AppRoute.ExtensionDetail(ext.id)) },
                    onQuickStart = { onQuickStart(defaultTime) },
                    onQuickExtend = { onQuickExtend(300) },
                    onQuickStop = onQuickStop
                )
                BuiltInExtensionIds.ReferenceImage -> ReferenceToolRow(
                    tool = ext,
                    hasReference = hasReference,
                    onOpen = { open(AppRoute.ExtensionDetail(ext.id)) },
                    onCaptureScreen = onCaptureScreen,
                    onPick = onPickReference,
                    onClose = onCloseReference
                )
                BuiltInExtensionIds.SnippetBlocks -> SnippetToolRow(
                    tool = ext,
                    snippetCount = snippetCount,
                    snippetsVisible = snippetsVisible,
                    onOpen = { open(AppRoute.ExtensionDetail(ext.id)) },
                    onSpawn = onSpawnSnippet,
                    onAddMore = onAddAnotherSnippet,
                    onHide = onHideSnippets
                )
                else -> ItemRow(
                    title = ext.name,
                    subtitle = ext.summary,
                    iconSpec = ext.icon,
                    tint = ext.accentTint,
                    onClick = { open(AppRoute.ExtensionDetail(ext.id)) }
                )
            }
        }
        if (homePinnedExtensions.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp).height(1.dp).background(Line))
        }
        ItemRow(
            title = "跨设备发送",
            subtitle = "暂未开放",
            icon = R.drawable.design_send,
            tint = Color(0xFFE7EFFC),
            onClick = null
        )
    }

    SectionTitle("已连接设备", top = 18)
    Column(Modifier.fillMaxWidth().tile(18).border(1.dp, Color(0xFFECEAF3), RoundedCornerShape(18.dp))) {
        ItemRow("暂无已连接设备", "0 台在线 · 点击查看状态", R.drawable.design_monitor, Color(0xFFF0EFF5), height = 64) {
            open(AppRoute.Devices)
        }
    }
}

@Composable
private fun KeepAwakeToolRow(
    tool: ExtensionDescriptor,
    active: Boolean,
    remainingSeconds: Long,
    progress: Float,
    defaultTime: Int,
    onOpen: () -> Unit,
    onQuickStart: () -> Unit,
    onQuickExtend: () -> Unit,
    onQuickStop: () -> Unit
) {
    val rowBg by animateColorAsState(
        targetValue = if (active) Color(0xFFFAF8FF) else Color.White,
        animationSpec = tween(220),
        label = "keepAwakeRowBg"
    )
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(240, easing = LinearOutSlowInEasing),
        label = "homeTimerProgress"
    )
    Column(Modifier.fillMaxWidth().background(rowBg)) {
        Row(
            Modifier
                .fillMaxWidth()
                .tactileClickable(scaleDown = 0.98f, haptic = HapticKind.Tap, onClick = onOpen)
                .heightIn(min = 66.dp)
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(40.dp).tile(13, if (active) Color(0xFFFFE8BD) else tool.accentTint), contentAlignment = Alignment.Center) {
                ExtensionGlyph(tool.icon)
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Copy(tool.name, 15, 20, Ink, FontWeight.SemiBold)
                    if (active) {
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.tile(6, PurpleSoft).padding(horizontal = 6.dp, vertical = 2.dp)) {
                            Copy(formatCountdownClock(remainingSeconds), 11, 14, Purple, FontWeight.SemiBold, tabular = true)
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Copy(
                    text = if (active) "常亮中 · 点按调整或查看翻页计时" else "默认 ${formatDurationCompact(defaultTime)} · 点按自选时长",
                    size = 12,
                    line = 16,
                    color = Secondary
                )
            }
            if (active) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .tile(9, PurpleSoft)
                            .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Confirm, onClick = onQuickExtend)
                            .padding(horizontal = 9.dp, vertical = 7.dp)
                    ) {
                        Copy("+5分", 12, 15, Purple, FontWeight.Medium)
                    }
                    Box(
                        Modifier
                            .tile(9, Color(0xFF3E3159))
                            .tactileClickable(scaleDown = 0.92f, highlightColor = Color.White, haptic = HapticKind.Stop, onClick = onQuickStop)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Copy("结束", 12, 15, Color.White, FontWeight.Medium)
                    }
                }
            } else {
                Box(
                    Modifier
                        .tile(10, PurpleSoft)
                        .tactileClickable(scaleDown = 0.93f, haptic = HapticKind.Confirm, onClick = onQuickStart)
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                ) {
                    Copy("开启 ${formatDurationCompact(defaultTime)}", 12, 16, Purple, FontWeight.SemiBold)
                }
            }
        }
        AnimatedVisibility(visible = active) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp).height(3.dp).tile(2, Color(0xFFEAE5F5))) {
                Box(Modifier.fillMaxWidth(animatedProgress).fillMaxHeight().tile(2, Purple))
            }
        }
    }
}

@Composable
private fun ReferenceToolRow(
    tool: ExtensionDescriptor,
    hasReference: Boolean,
    onOpen: () -> Unit,
    onCaptureScreen: () -> Unit,
    onPick: () -> Unit,
    onClose: () -> Unit
) {
    val rowBg by animateColorAsState(
        targetValue = if (hasReference) Color(0xFFFAF8FF) else Color.White,
        animationSpec = tween(220),
        label = "refRowBg"
    )
    Row(
        Modifier
            .fillMaxWidth()
            .background(rowBg)
            .tactileClickable(scaleDown = 0.98f, haptic = HapticKind.Tap, onClick = onOpen)
            .heightIn(min = 66.dp)
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).tile(13, if (hasReference) Color(0xFFE3DAF7) else tool.accentTint),
            contentAlignment = Alignment.Center
        ) {
            ExtensionGlyph(tool.icon, Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Copy(tool.name, 15, 20, Ink, FontWeight.SemiBold)
                if (hasReference) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.tile(6, Color(0xFFDDF0E8)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Copy("已贴出", 10, 13, Emerald, FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            Copy(
                text = if (hasReference) "单指拖动、双指缩放 · 点按管理" else "实时抓屏框选（不存相册）或选图贴屏",
                size = 12,
                line = 16,
                color = Secondary
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .tile(9, PurpleSoft)
                    .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Confirm, onClick = onCaptureScreen)
                    .padding(horizontal = 9.dp, vertical = 7.dp)
            ) {
                Copy("抓屏", 12, 15, Purple, FontWeight.SemiBold)
            }
            if (hasReference) {
                Box(
                    Modifier
                        .tile(9, Color(0xFF3E3159))
                        .tactileClickable(scaleDown = 0.92f, highlightColor = Color.White, haptic = HapticKind.Stop, onClick = onClose)
                        .padding(horizontal = 9.dp, vertical = 7.dp)
                ) {
                    Copy("关闭", 12, 15, Color.White, FontWeight.Medium)
                }
            } else {
                Box(
                    Modifier
                        .tile(9, PageColor)
                        .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Tap, onClick = onPick)
                        .padding(horizontal = 9.dp, vertical = 7.dp)
                ) {
                    Copy("选图", 12, 15, Ink, FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun SnippetToolRow(
    tool: ExtensionDescriptor,
    snippetCount: Int,
    snippetsVisible: Boolean,
    onOpen: () -> Unit,
    onSpawn: () -> Unit,
    onAddMore: () -> Unit,
    onHide: () -> Unit
) {
    val active = snippetsVisible && snippetCount > 0
    val rowBg by animateColorAsState(
        targetValue = if (active) Color(0xFFFAF8FF) else Color.White,
        animationSpec = tween(220),
        label = "snippetRowBg"
    )
    Row(
        Modifier
            .fillMaxWidth()
            .background(rowBg)
            .tactileClickable(scaleDown = 0.98f, haptic = HapticKind.Tap, onClick = onOpen)
            .heightIn(min = 66.dp)
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).tile(13, if (active) Color(0xFFDDE7FC) else tool.accentTint),
            contentAlignment = Alignment.Center
        ) {
            ExtensionGlyph(tool.icon, Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Copy(tool.name, 15, 20, Ink, FontWeight.SemiBold)
                if (active) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.tile(6, PurpleSoft).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Copy("${snippetCount} 块悬浮", 10, 13, Purple, FontWeight.SemiBold)
                    }
                } else if (snippetCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.tile(6, PageColor).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Copy("已暂存 $snippetCount 块", 10, 13, Secondary, FontWeight.Medium)
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            Copy(
                text = if (active) "点 + 增建，拖入目标块自动编为一、二、三、" else tool.summary,
                size = 12,
                line = 16,
                color = Secondary
            )
        }
        if (active) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .tile(9, PurpleSoft)
                        .tactileClickable(scaleDown = 0.92f, haptic = HapticKind.Confirm, onClick = onAddMore)
                        .padding(horizontal = 9.dp, vertical = 7.dp)
                ) {
                    Copy("+1块", 12, 15, Purple, FontWeight.SemiBold)
                }
                Box(
                    Modifier
                        .tile(9, Color(0xFF3E3159))
                        .tactileClickable(scaleDown = 0.92f, highlightColor = Color.White, haptic = HapticKind.Tap, onClick = onHide)
                        .padding(horizontal = 9.dp, vertical = 7.dp)
                ) {
                    Copy("收起", 12, 15, Color.White, FontWeight.Medium)
                }
            }
        } else {
            Box(
                Modifier
                    .tile(10, PurpleSoft)
                    .tactileClickable(scaleDown = 0.93f, haptic = HapticKind.Confirm, onClick = onSpawn)
                    .padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                Copy(if (snippetCount > 0) "恢复浮块" else "新建浮块", 12, 16, Purple, FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun SectionTitle(title: String, top: Int = 18) {
    Spacer(Modifier.height(top.dp))
    Copy(title, 13, 17, Secondary, FontWeight.SemiBold, modifier = Modifier.padding(start = 2.dp))
    Spacer(Modifier.height(8.dp))
}

@Composable
internal fun ItemRow(
    title: String,
    subtitle: String,
    icon: Int,
    tint: Color,
    height: Int = 62,
    onClick: (() -> Unit)? = null
) = ItemRow(
    title = title,
    subtitle = subtitle,
    iconSpec = ExtensionIconSpec.Drawable(icon),
    tint = tint,
    height = height,
    onClick = onClick
)

@Composable
internal fun ItemRow(
    title: String,
    subtitle: String,
    iconSpec: ExtensionIconSpec,
    tint: Color,
    height: Int = 62,
    onClick: (() -> Unit)? = null
) {
    val interactive = if (onClick == null) Modifier else {
        Modifier.tactileClickable(scaleDown = 0.98f, haptic = HapticKind.Tap, onClick = onClick)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .then(interactive)
            .heightIn(min = height.dp)
            .padding(start = 12.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(38.dp).tile(12, tint), contentAlignment = Alignment.Center) {
            ExtensionGlyph(iconSpec, Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Copy(title, 15, 20, if (onClick == null) Secondary else Ink, FontWeight.Medium)
            Spacer(Modifier.height(3.dp))
            Copy(subtitle, 12, 16, Secondary)
        }
        if (onClick != null) Glyph(R.drawable.design_chevron)
    }
}

@Composable
internal fun PreviewCard(
    enabled: Boolean,
    left: Boolean,
    edgeOffset: Float = DEFAULT_EDGE_OFFSET_Y,
    visibleSidebarExtensions: List<ExtensionDescriptor> = BuiltInExtensions.all,
    runningExtensionIds: Set<ExtensionId> = emptySet(),
    onToggleSidebar: ((Boolean) -> Unit)? = null,
    onChangeLeft: ((Boolean) -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val cardInteractive = if (onClick != null) {
        Modifier.tactileClickable(scaleDown = 0.985f, haptic = HapticKind.Tap, onClick = onClick)
    } else Modifier

    val infiniteTransition = rememberInfiniteTransition(label = "statusPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dotPulse"
    )

    Row(
        Modifier
            .fillMaxWidth()
            .tile(20, Lavender)
            .border(1.dp, Color(0xFFE1DBF0), RoundedCornerShape(20.dp))
            .then(cardInteractive)
            .heightIn(min = 134.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(start = 16.dp, top = 13.dp, bottom = 13.dp, end = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pillAction = if (onToggleSidebar != null) {
                    Modifier.tactileClickable(
                        scaleDown = 0.93f,
                        haptic = if (!enabled) HapticKind.Confirm else HapticKind.Tap
                    ) { onToggleSidebar(!enabled) }
                } else Modifier
                Row(
                    Modifier
                        .tile(10, if (enabled) Color(0xFFDDF0E8) else Color(0xFFE3DFEE))
                        .then(pillAction)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .alpha(if (enabled) pulseAlpha else 1f)
                            .clip(CircleShape)
                            .background(if (enabled) Emerald else Color(0xFF8C8799))
                    )
                    Spacer(Modifier.width(6.dp))
                    Copy(
                        text = if (onToggleSidebar != null) {
                            if (enabled) "已启用 · 点按关闭" else "未启用 · 点按开启"
                        } else {
                            if (enabled) "已启用" else "未启用"
                        },
                        size = 11,
                        line = 14,
                        color = if (enabled) Emerald else Secondary,
                        weight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Copy("侧边栏", 22, 28, weight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Copy("${visibleSidebarExtensions.size} 个启用工具", 12, 18, Secondary)
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (onChangeLeft != null) {
                    SegmentedToggle(
                        options = listOf(true to "左", false to "右"),
                        selectedValue = left,
                        compact = true,
                        onSelect = onChangeLeft
                    )
                } else {
                    Copy(if (left) "左侧停靠" else "右侧停靠", 12, 16, Secondary)
                }
                if (onClick != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Copy("调整布局", 12, 16, Purple, FontWeight.SemiBold)
                        Spacer(Modifier.width(4.dp))
                        Glyph(R.drawable.design_chevron)
                    }
                }
            }
        }
        Box(Modifier.padding(top = 14.dp, end = 2.dp).size(116.dp, 118.dp)) {
            MiniPhone(
                enabled = enabled,
                left = left,
                edgeOffset = edgeOffset,
                visibleSidebarExtensions = visibleSidebarExtensions,
                runningExtensionIds = runningExtensionIds
            )
        }
    }
}

@Composable
private fun MiniPhone(
    enabled: Boolean,
    left: Boolean,
    edgeOffset: Float,
    visibleSidebarExtensions: List<ExtensionDescriptor>,
    runningExtensionIds: Set<ExtensionId>
) {
    val normalizedHeight = ((edgeOffset - MIN_EDGE_OFFSET_Y) / (MAX_EDGE_OFFSET_Y - MIN_EDGE_OFFSET_Y)).coerceIn(0f, 1f)
    val overflow = visibleSidebarExtensions.size > 3
    val renderedSlots = if (overflow) visibleSidebarExtensions.take(2) else visibleSidebarExtensions
    val slotCount = if (overflow) 3 else renderedSlots.size
    val railHeight = when (slotCount) {
        0, 1 -> 38.dp
        2 -> 62.dp
        else -> 82.dp
    }
    val railY by animateDpAsState(
        targetValue = (10f + normalizedHeight * (104f - railHeight.value).coerceAtLeast(10f)).dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 440f),
        label = "miniRailY"
    )
    val handleY by animateDpAsState(
        targetValue = (28f + normalizedHeight * 38f).dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 440f),
        label = "miniHandleY"
    )
    val railX by animateDpAsState(
        targetValue = if (left) 6.dp else 77.dp,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 430f),
        label = "miniRailX"
    )
    val handleX by animateDpAsState(
        targetValue = if (left) 1.dp else 111.dp,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 430f),
        label = "miniHandleX"
    )
    val railAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.42f,
        animationSpec = tween(220),
        label = "miniRailAlpha"
    )
    val railScale by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.92f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 460f),
        label = "miniRailScale"
    )
    val anyActive = runningExtensionIds.isNotEmpty()

    Box(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
            .background(Color(0xFFDBD5ED))
    ) {
        Box(
            Modifier
                .offset(5.dp, 4.dp)
                .size(106.dp, 134.dp)
                .background(Color(0xFFEFECF7), RoundedCornerShape(topStart = 15.dp, topEnd = 15.dp))
        ) {
            listOf(Triple(19, 34, 4), Triple(31, 60, 3), Triple(40, 48, 3), Triple(58, 58, 28)).forEachIndexed { i, (y, w, h) ->
                val lineX: Dp = if (left) 38.dp else 12.dp
                val animatedLineX by animateDpAsState(
                    targetValue = lineX,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
                    label = "miniContentX"
                )
                Box(
                    Modifier
                        .offset(animatedLineX, y.dp)
                        .size(w.dp, h.dp)
                        .tile(
                            if (i == 3) 5 else 2,
                            when (i) {
                                0 -> Color(0xFFBAB2D0)
                                3 -> Color(0xFFE2DEED)
                                else -> Color(0xFFD3CEDF)
                            }
                        )
                )
            }
        }
        Column(
            Modifier
                .offset(railX, railY)
                .graphicsLayer {
                    alpha = railAlpha
                    scaleX = railScale
                    scaleY = railScale
                }
                .size(33.dp, railHeight)
                .tile(11, Color.White),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (renderedSlots.isEmpty()) {
                Glyph(R.drawable.rail_adjust, Modifier.size(13.dp), tint = Purple)
            } else {
                renderedSlots.forEachIndexed { index, ext ->
                    if (index > 0) {
                        Spacer(Modifier.height(2.dp))
                        Box(Modifier.size(17.dp, 1.dp).background(Line))
                        Spacer(Modifier.height(2.dp))
                    }
                    val lit = ext.id in runningExtensionIds
                    Box(
                        Modifier
                            .size(21.dp)
                            .tile(6, if (lit) PurpleSoft else Color.Transparent),
                        contentAlignment = Alignment.Center
                    ) {
                        val iconModifier = if (ext.id == BuiltInExtensionIds.KeepAwake) Modifier else Modifier.size(12.dp)
                        ExtensionGlyph(ext.miniSidebarIcon, iconModifier)
                    }
                }
                if (overflow) {
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.size(17.dp, 1.dp).background(Line))
                    Spacer(Modifier.height(2.dp))
                    Box(
                        Modifier
                            .size(21.dp)
                            .tile(6, PurpleSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Copy("+${visibleSidebarExtensions.size - 2}", 8, 10, Purple, FontWeight.SemiBold, tabular = true)
                    }
                }
            }
        }
        Box(
            Modifier
                .offset(handleX, handleY)
                .alpha(railAlpha)
                .size(4.dp, 30.dp)
                .tile(2, if (anyActive) Purple else Color(0xFF7864BC)),
            contentAlignment = Alignment.TopCenter
        ) {
            if (anyActive) {
                Box(Modifier.padding(top = 4.dp).size(2.dp).clip(CircleShape).background(Color.White))
            }
        }
    }
}
