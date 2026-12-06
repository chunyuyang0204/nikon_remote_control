package com.nikonremote.app.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.ui.NumericLarge
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.PresetStepper
import com.nikonremote.app.ui.PulsingDot
import com.nikonremote.app.ui.ScreenHeader
import com.nikonremote.app.ui.StatusPill
import com.nikonremote.app.ui.TABULAR
import com.nikonremote.app.ui.TabularStyle
import com.nikonremote.app.ui.isLandscapeLayout
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ShootMode(val label: String) { SINGLE("单拍"), BULB("B 门"), INTERVAL("间隔"), MOVIE("录像") }

private val PARAM_ORDER = listOf(
    CameraPropertyId.SHUTTER_SPEED to "快门",
    CameraPropertyId.F_NUMBER to "光圈",
    CameraPropertyId.ISO to "ISO",
    CameraPropertyId.EV_BIAS to "曝光补偿",
)

private data class BulbTarget(val label: String, val seconds: Int?)

private val BULB_TARGETS = listOf(
    BulbTarget("不限时", null), BulbTarget("30 秒", 30), BulbTarget("1 分", 60), BulbTarget("2 分", 120),
    BulbTarget("4 分", 240), BulbTarget("8 分", 480), BulbTarget("15 分", 900), BulbTarget("30 分", 1800),
)
private val INTERVAL_SECONDS = listOf(1, 2, 3, 5, 8, 10, 15, 20, 30, 45, 60, 90, 120, 300)
private val INTERVAL_COUNTS = listOf(10, 20, 30, 50, 100, 150, 200, 300, 500, 999, 0)

class CameraActions(
    val onSetProperty: (CameraPropertyId, Long) -> Unit,
    val onTriggerAf: () -> Unit,
    val onCapture: (withAf: Boolean) -> Unit,
    val onStartBulb: (targetSeconds: Int?) -> Unit,
    val onStopBulb: () -> Unit,
    val onStartInterval: (seconds: Int, total: Int) -> Unit,
    val onStopInterval: () -> Unit,
    val onStartMovie: () -> Unit,
    val onStopMovie: () -> Unit,
    val onToggleAutoThumb: (Boolean) -> Unit,
)

/** Why a parameter can't be turned right now, or null when it can. */
private fun lockReason(id: CameraPropertyId, prop: PropertyState?, state: ProbeUiState, mode: ShootMode): String? = when {
    state.bulbActive -> "曝光进行中，结束后再调整"
    mode == ShootMode.BULB && id == CameraPropertyId.SHUTTER_SPEED -> "B 门模式下快门由目标时长决定"
    prop == null || prop.options.isEmpty() -> "相机没有提供可选档位"
    !prop.isWritable -> prop.readOnlyReason ?: "当前挡位（${state.exposureMode.label}）下由相机自动决定"
    else -> null
}

@Composable
fun CameraScreen(state: ProbeUiState, actions: CameraActions) {
    var selectedParam by rememberSaveable { mutableStateOf(CameraPropertyId.SHUTTER_SPEED) }
    var chosenMode by rememberSaveable { mutableStateOf(ShootMode.SINGLE) }
    var bulbTargetIdx by rememberSaveable { mutableIntStateOf(0) }
    var intervalIdx by rememberSaveable { mutableIntStateOf(INTERVAL_SECONDS.indexOf(10)) }
    var countIdx by rememberSaveable { mutableIntStateOf(INTERVAL_COUNTS.indexOf(100)) }

    // A running task pins the mode it belongs to; the switch is locked until it ends.
    val runningMode = when {
        state.bulbActive -> ShootMode.BULB
        state.intervalActive && !state.intervalAstroLive -> ShootMode.INTERVAL
        state.movieRecording -> ShootMode.MOVIE
        else -> null
    }
    val mode = runningMode ?: chosenMode
    val otherTaskBusy = state.intervalActive && state.intervalAstroLive

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(runningMode) {
        while (runningMode != null) {
            nowMs = System.currentTimeMillis()
            delay(250L)
        }
    }

    val flash = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val fireFlash: () -> Unit = {
        scope.launch {
            flash.snapTo(0.55f)
            flash.animateTo(0f, tween(420))
        }
    }

    val shutter: ShutterSpec = shutterSpec(
        state = state,
        mode = mode,
        bulbTarget = BULB_TARGETS[bulbTargetIdx].seconds,
        intervalSeconds = INTERVAL_SECONDS[intervalIdx],
        intervalCount = INTERVAL_COUNTS[countIdx],
        nowMs = nowMs,
        blockedByOtherTask = otherTaskBusy,
        actions = actions,
        onFired = fireFlash,
    )

    val header: @Composable () -> Unit = {
        ScreenHeader(
            title = state.profile.displayName.substringBefore(" (").ifBlank { state.model },
            subtitle = "USB 已连接 · ${exposureModeWords(state.exposureMode)}",
        ) {
            state.batteryPercent?.let {
                StatusPill(
                    text = "$it%",
                    icon = Icons.Default.BatteryFull,
                    color = if (it <= 20) Palette.Danger else Palette.TextSecondary,
                )
            }
        }
    }
    val viewer: @Composable (Modifier) -> Unit = { m -> Viewer(state, mode, nowMs, flash.value, m) }
    val controls: @Composable ColumnScope.() -> Unit = {
        ParameterCards(state, mode, selectedParam) { selectedParam = it }
        ParameterDial(state, mode, selectedParam, actions.onSetProperty)
        ModeSwitch(selected = mode, enabled = runningMode == null && !otherTaskBusy) { chosenMode = it }
        ModePanel(
            mode = mode,
            state = state,
            nowMs = nowMs,
            bulbTargetIdx = bulbTargetIdx,
            onBulbTarget = { bulbTargetIdx = it },
            intervalIdx = intervalIdx,
            onIntervalIdx = { intervalIdx = it },
            countIdx = countIdx,
            onCountIdx = { countIdx = it },
            otherTaskBusy = otherTaskBusy,
        )
    }

    if (isLandscapeLayout()) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                header()
                Box(
                    Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    viewer(Modifier.aspectRatio(3f / 2f, matchHeightConstraintsFirst = true))
                }
            }
            Column(
                Modifier
                    .width(340.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = controls,
            )
            ShutterBar(state, shutter, actions, vertical = true, modifier = Modifier.width(104.dp).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            header()
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                viewer(Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(3f / 2f))
                controls()
            }
            ShutterBar(state, shutter, actions, vertical = false, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun exposureModeWords(mode: ExposureMode): String = when (mode) {
    ExposureMode.UNKNOWN -> "挡位未知"
    ExposureMode.AUTO -> "自动挡"
    else -> "${mode.label} 挡"
}

// ───────────────────────────── Viewer ─────────────────────────────

@Composable
private fun Viewer(state: ProbeUiState, mode: ShootMode, nowMs: Long, flash: Float, modifier: Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Palette.SurfaceSunken)
            .border(1.dp, Palette.Hairline, shape),
    ) {
        Crossfade(targetState = state.lastThumbBitmap, animationSpec = tween(450), label = "thumb") { bmp ->
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "最新回传照片",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                ViewfinderGuides(Modifier.fillMaxSize())
            }
        }

        // Exposure summary over the photo; the empty viewfinder doesn't need it (the cards show it).
        if (state.lastThumbBitmap != null) {
            val summary = PARAM_ORDER.take(3).joinToString("   ") { (id, _) ->
                val short = if (mode == ShootMode.BULB && id == CameraPropertyId.SHUTTER_SPEED) "B"
                else shortExposureLabel(id, state.properties[id]?.currentLabel ?: "--")
                if (id == CameraPropertyId.ISO) "ISO $short" else short
            }
            StatusPill(
                summary,
                color = Palette.TextPrimary,
                background = Color(0xB30B0D10),
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            )
        }

        if (state.lastThumbBitmap != null && state.lastThumbMeta.isNotBlank()) {
            Text(
                text = state.lastThumbMeta,
                color = Palette.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC0B0D10))))
                    .padding(start = 14.dp, end = 14.dp, top = 18.dp, bottom = 10.dp),
            )
        } else if (state.lastThumbBitmap == null) {
            Text(
                text = if (state.autoFetchThumb) "拍摄后，照片缩略图会出现在这里" else "已关闭拍后回传",
                color = Palette.TextTertiary,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            )
        }

        LiveTaskOverlay(state, nowMs, Modifier.align(Alignment.Center))

        AnimatedVisibility(
            visible = state.busyAction && !state.bulbActive && !state.intervalActive,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(300)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().background(Color(0x990B0D10)), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(Palette.Accent)
                    Spacer(Modifier.width(4.dp))
                    Text("相机处理中…", color = Palette.TextPrimary, fontSize = 14.sp)
                }
            }
        }

        if (flash > 0f) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash)))
        }
    }
}

/** Empty-state frame: corner brackets and a faint rule-of-thirds grid. */
@Composable
private fun ViewfinderGuides(modifier: Modifier) {
    Canvas(modifier) {
        val inset = 18.dp.toPx()
        val arm = 18.dp.toPx()
        val stroke = 1.5.dp.toPx()
        val c = Palette.HairlineStrong
        val l = inset
        val t = inset
        val r = size.width - inset
        val b = size.height - inset
        listOf(
            Offset(l, t) to Offset(1f, 1f), Offset(r, t) to Offset(-1f, 1f),
            Offset(l, b) to Offset(1f, -1f), Offset(r, b) to Offset(-1f, -1f),
        ).forEach { (p, d) ->
            drawLine(c, p, Offset(p.x + arm * d.x, p.y), stroke, StrokeCap.Round)
            drawLine(c, p, Offset(p.x, p.y + arm * d.y), stroke, StrokeCap.Round)
        }
        val grid = Palette.Hairline.copy(alpha = 0.6f)
        for (i in 1..2) {
            val x = size.width * i / 3f
            val y = size.height * i / 3f
            drawLine(grid, Offset(x, t + arm), Offset(x, b - arm), 1.dp.toPx())
            drawLine(grid, Offset(l + arm, y), Offset(r - arm, y), 1.dp.toPx())
        }
        drawCircle(Palette.HairlineStrong, radius = 3.dp.toPx(), center = center)
    }
}

@Composable
private fun LiveTaskOverlay(state: ProbeUiState, nowMs: Long, modifier: Modifier) {
    val content: Triple<String, String, Color>? = when {
        state.bulbActive -> Triple(
            if (state.bulbUsesNativeShutter) "机身计时曝光" else "B 门曝光中",
            formatClock(state.bulbElapsedSec) + (state.bulbTargetSeconds?.let { " / ${formatClock(it)}" } ?: ""),
            Palette.Danger,
        )
        state.movieRecording -> Triple(
            "REC",
            formatClock((((nowMs - (state.movieStartEpochMs ?: nowMs)) / 1000L).toInt())),
            Palette.Danger,
        )
        state.intervalActive && !state.intervalAstroLive -> {
            val total = if (state.intervalTotalShots > 0) "${state.intervalTotalShots}" else "∞"
            val next = state.intervalNextShotEpochMs?.let { ((it - nowMs + 999) / 1000L).toInt().coerceAtLeast(0) }
            Triple(
                if (state.intervalReconnecting) "相机重连中…" else "间隔拍摄 ${state.intervalCompletedShots} / $total",
                if (state.intervalReconnecting) "--:--" else "下一张 ${formatClock(next ?: 0)}",
                Palette.Accent,
            )
        }
        else -> null
    }
    AnimatedVisibility(visible = content != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        if (content == null) return@AnimatedVisibility
        Column(
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xB30B0D10))
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(content.third, size = 6.dp)
                Text(content.first, color = content.third, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(
                content.second,
                color = Palette.TextPrimary,
                fontSize = 34.sp,
                fontWeight = FontWeight.Light,
                style = TabularStyle,
                letterSpacing = (-0.5).sp,
            )
        }
    }
}

// ───────────────────────── Parameters ─────────────────────────

@Composable
private fun ParameterCards(
    state: ProbeUiState,
    mode: ShootMode,
    selected: CameraPropertyId,
    onSelect: (CameraPropertyId) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PARAM_ORDER.forEach { (id, title) ->
            val prop = state.properties[id]
            val locked = lockReason(id, prop, state, mode) != null
            val value = if (mode == ShootMode.BULB && id == CameraPropertyId.SHUTTER_SPEED) "B"
            else prop?.let { shortExposureLabel(id, it.currentLabel) } ?: "--"
            val index = prop?.options?.indexOfFirst { it.rawValue == prop.currentRawValue } ?: -1
            ParamCard(
                title = title,
                value = value,
                valueIndex = index,
                selected = id == selected,
                locked = locked,
                pending = id in state.pendingProperties,
                modifier = Modifier.weight(1f),
            ) {
                if (id != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onSelect(id)
            }
        }
    }
}

@Composable
private fun ParamCard(
    title: String,
    value: String,
    valueIndex: Int,
    selected: Boolean,
    locked: Boolean,
    pending: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val border by animateColorAsState(if (selected) Palette.Accent else Palette.Hairline, tween(220), label = "cardBorder")
    val bg by animateColorAsState(if (selected) Color(0xFF1E1A12) else Palette.Surface, tween(220), label = "cardBg")
    val titleColor by animateColorAsState(if (selected) Palette.Accent else Palette.TextTertiary, label = "cardTitle")
    val scale by animateFloatAsState(if (selected) 1f else 0.97f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "cardScale")
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 11.sp, color = titleColor, modifier = Modifier.weight(1f), maxLines = 1)
            when {
                pending -> PulsingDot(Palette.Accent, size = 5.dp)
                locked -> Icon(Icons.Default.Lock, contentDescription = "不可调", tint = Palette.TextTertiary, modifier = Modifier.size(11.dp))
            }
        }
        // Odometer: higher index rolls up, lower rolls down.
        AnimatedContent(
            targetState = value to valueIndex,
            transitionSpec = {
                val up = targetState.second >= initialState.second
                (slideInVertically(tween(220)) { h -> if (up) h else -h } + fadeIn(tween(220)))
                    .togetherWith(slideOutVertically(tween(220)) { h -> if (up) -h else h } + fadeOut(tween(160)))
                    .using(SizeTransform(clip = true))
            },
            label = "paramValue",
        ) { (text, _) ->
            Text(
                text = text,
                style = NumericLarge,
                fontSize = if (text.length > 5) 17.sp else 20.sp,
                color = if (locked) Palette.TextTertiary else Palette.TextPrimary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun ParameterDial(
    state: ProbeUiState,
    mode: ShootMode,
    selected: CameraPropertyId,
    onSetProperty: (CameraPropertyId, Long) -> Unit,
) {
    val prop = state.properties[selected]
    val reason = lockReason(selected, prop, state, mode)
    AnimatedContent(
        targetState = selected,
        transitionSpec = { fadeIn(tween(200)).togetherWith(fadeOut(tween(120))) },
        label = "dialSwap",
    ) { id ->
        val p = state.properties[id]
        val options = p?.options.orEmpty()
        Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            if (options.isNotEmpty()) {
                // Keyed by parameter so each one keeps its own scroll position.
                androidx.compose.runtime.key(id) {
                    ExposureDial(
                        labels = options.map { shortExposureLabel(id, it.label) },
                        selectedIndex = options.indexOfFirst { it.rawValue == p?.currentRawValue },
                        enabled = reason == null,
                        onSelect = { idx -> options.getOrNull(idx)?.let { onSetProperty(id, it.rawValue) } },
                    )
                }
            } else {
                Spacer(Modifier.height(84.dp))
            }
            if (reason != null) {
                Row(
                    Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Palette.SurfaceRaised)
                        .border(1.dp, Palette.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Lock, null, tint = Palette.TextSecondary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(reason, color = Palette.TextSecondary, fontSize = 13.sp)
                }
            }
        }
    }
}

// ─────────────────────────── Modes ───────────────────────────

@Composable
private fun ModeSwitch(selected: ShootMode, enabled: Boolean, onSelect: (ShootMode) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val modes = ShootMode.entries
    BoxWithConstraints(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(21.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(21.dp)),
    ) {
        val segment = maxWidth / modes.size
        val offset by animateDpAsState(
            segment * selected.ordinal,
            spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
            label = "modeIndicator",
        )
        Box(
            Modifier
                .offset(x = offset)
                .width(segment)
                .fillMaxHeight()
                .padding(4.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(if (selected == ShootMode.MOVIE) Palette.DangerSoft else Palette.AccentSoft),
        )
        Row(Modifier.fillMaxSize()) {
            modes.forEach { m ->
                val color by animateColorAsState(
                    when {
                        m == selected && m == ShootMode.MOVIE -> Palette.Danger
                        m == selected -> Palette.Accent
                        !enabled -> Palette.HairlineStrong
                        else -> Palette.TextSecondary
                    },
                    label = "modeText",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (m != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onSelect(m)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.label, color = color, fontSize = 14.sp, fontWeight = if (m == selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun ModePanel(
    mode: ShootMode,
    state: ProbeUiState,
    nowMs: Long,
    bulbTargetIdx: Int,
    onBulbTarget: (Int) -> Unit,
    intervalIdx: Int,
    onIntervalIdx: (Int) -> Unit,
    countIdx: Int,
    onCountIdx: (Int) -> Unit,
    otherTaskBusy: Boolean,
) {
    AnimatedContent(
        targetState = mode,
        transitionSpec = {
            val forward = targetState.ordinal > initialState.ordinal
            (fadeIn(tween(220)) + slideInVertically(tween(260)) { if (forward) it / 6 else -it / 6 })
                .togetherWith(fadeOut(tween(140)))
                .using(SizeTransform(clip = false))
        },
        label = "modePanel",
        modifier = Modifier.padding(horizontal = 16.dp),
    ) { m ->
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            if (otherTaskBusy) {
                Hint("边拍边叠正在占用相机，可在「星空叠加」页停止", warn = true)
                return@Column
            }
            when (m) {
                ShootMode.SINGLE -> Hint("点按快门：对焦并拍摄　·　长按：不对焦直接释放")
                ShootMode.BULB -> {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // While exposing, show the target actually in use rather than the local pick.
                        val shownIdx = if (state.bulbActive) {
                            BULB_TARGETS.indexOfFirst { it.seconds == state.bulbTargetSeconds?.takeIf { s -> s > 0 } }.coerceAtLeast(0)
                        } else {
                            bulbTargetIdx
                        }
                        BULB_TARGETS.forEachIndexed { i, t ->
                            Chip(t.label, selected = i == shownIdx, enabled = !state.bulbActive) { onBulbTarget(i) }
                        }
                    }
                    val target = BULB_TARGETS[bulbTargetIdx].seconds
                    when {
                        state.bulbActive -> Hint(
                            if (state.bulbUsesNativeShutter) "相机按设定时长自行结束，无需操作" else "点按快门结束曝光",
                        )
                        state.exposureMode != ExposureMode.M && state.exposureMode != ExposureMode.UNKNOWN ->
                            Hint("B 门需要相机处于 M 挡，请先转动机身模式拨盘", warn = true)
                        target == null -> Hint("开门后一直曝光，再次点按快门关门")
                        else -> Hint("到 ${BULB_TARGETS[bulbTargetIdx].label} 时自动关门，期间可提前点按结束")
                    }
                }
                ShootMode.INTERVAL -> {
                    val sec = INTERVAL_SECONDS[intervalIdx]
                    val count = INTERVAL_COUNTS[countIdx]
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PresetStepper(
                            label = "间隔",
                            value = if (sec >= 60) "${sec / 60} 分${if (sec % 60 > 0) " ${sec % 60} 秒" else ""}" else "$sec 秒",
                            canDecrease = intervalIdx > 0,
                            canIncrease = intervalIdx < INTERVAL_SECONDS.lastIndex,
                            onDecrease = { onIntervalIdx(intervalIdx - 1) },
                            onIncrease = { onIntervalIdx(intervalIdx + 1) },
                            enabled = !state.intervalActive,
                            modifier = Modifier.weight(1f),
                        )
                        PresetStepper(
                            label = "张数",
                            value = if (count == 0) "不限" else "$count 张",
                            canDecrease = countIdx > 0,
                            canIncrease = countIdx < INTERVAL_COUNTS.lastIndex,
                            onDecrease = { onCountIdx(countIdx - 1) },
                            onIncrease = { onCountIdx(countIdx + 1) },
                            enabled = !state.intervalActive,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    val exposure = state.properties[CameraPropertyId.SHUTTER_SPEED]?.currentLabel?.let(::shutterSeconds)
                    when {
                        state.intervalActive -> {
                            val total = state.intervalTotalShots
                            if (total > 0) {
                                ProgressLine(state.intervalCompletedShots / total.toFloat())
                                val remain = (total - state.intervalCompletedShots) * state.intervalSeconds
                                val end = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs + remain * 1000L))
                                Hint("还需约 ${formatDurationWords(remain)}，预计 $end 完成")
                            } else {
                                Hint("不限张数，点按快门停止")
                            }
                        }
                        exposure != null && exposure + 1.0 > sec ->
                            Hint("间隔短于快门时间（${shortExposureLabel(CameraPropertyId.SHUTTER_SPEED, state.properties[CameraPropertyId.SHUTTER_SPEED]?.currentLabel ?: "")}）+ 1 秒，部分张会顺延", warn = true)
                        count == 0 -> Hint("不限张数，直到手动停止或存储卡写满")
                        else -> {
                            val total = sec * count
                            val end = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + total * 1000L))
                            Hint("共约 ${formatDurationWords(total)}，现在开始预计 $end 完成")
                        }
                    }
                }
                ShootMode.MOVIE -> Hint(
                    if (state.movieRecording) "点按快门停止录像" else "视频直接写入相机存储卡，开拍前先调好参数",
                )
            }
        }
    }
}

@Composable
private fun Hint(text: String, warn: Boolean = false) {
    Text(
        text = text,
        color = if (warn) Palette.Accent else Palette.TextSecondary,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun ProgressLine(fraction: Float) {
    val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(500), label = "progress")
    Box(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Palette.SurfaceRaised),
    ) {
        Box(Modifier.fillMaxWidth(animated).fillMaxHeight().background(Palette.Accent))
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) Palette.AccentSoft else Palette.Surface, label = "chipBg")
    val fg by animateColorAsState(
        when {
            selected -> Palette.Accent
            enabled -> Palette.TextSecondary
            else -> Palette.HairlineStrong
        },
        label = "chipFg",
    )
    Box(
        Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .border(1.dp, if (selected) Palette.Accent.copy(alpha = 0.5f) else Palette.Hairline, RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

// ─────────────────────────── Shutter ───────────────────────────

/** Everything the shutter button needs to draw and do for the current mode. */
private class ShutterSpec(
    val coreColor: Color,
    val running: Boolean,
    val enabled: Boolean,
    val progress: Float?,
    val onTap: () -> Unit,
    val onLongPress: (() -> Unit)?,
    val caption: String,
)

@Composable
private fun shutterSpec(
    state: ProbeUiState,
    mode: ShootMode,
    bulbTarget: Int?,
    intervalSeconds: Int,
    intervalCount: Int,
    nowMs: Long,
    blockedByOtherTask: Boolean,
    actions: CameraActions,
    onFired: () -> Unit,
): ShutterSpec {
    val idleBlocked = state.busyAction || blockedByOtherTask
    return when (mode) {
        ShootMode.SINGLE -> ShutterSpec(
            coreColor = Palette.TextPrimary,
            running = false,
            enabled = !idleBlocked,
            progress = null,
            onTap = { onFired(); actions.onCapture(true) },
            onLongPress = { onFired(); actions.onCapture(false) },
            caption = if (state.busyAction) "处理中" else "拍摄",
        )
        ShootMode.BULB -> if (state.bulbActive) {
            ShutterSpec(
                coreColor = Palette.Danger,
                running = true,
                enabled = !state.bulbUsesNativeShutter,
                progress = state.bulbTargetSeconds?.takeIf { it > 0 }?.let { state.bulbElapsedSec / it.toFloat() },
                onTap = actions.onStopBulb,
                onLongPress = null,
                caption = if (state.bulbUsesNativeShutter) "相机计时中" else "结束曝光",
            )
        } else {
            ShutterSpec(
                coreColor = Palette.Accent,
                running = false,
                enabled = !idleBlocked && (state.exposureMode == ExposureMode.M || state.exposureMode == ExposureMode.UNKNOWN),
                progress = null,
                onTap = { actions.onStartBulb(bulbTarget) },
                onLongPress = null,
                caption = "开门",
            )
        }
        ShootMode.INTERVAL -> if (state.intervalActive) {
            val next = state.intervalNextShotEpochMs
            val cycle = state.intervalSeconds.coerceAtLeast(1) * 1000f
            ShutterSpec(
                coreColor = Palette.Accent,
                running = true,
                enabled = true,
                progress = next?.let { (1f - (it - nowMs) / cycle).coerceIn(0f, 1f) },
                onTap = actions.onStopInterval,
                onLongPress = null,
                caption = "停止间隔",
            )
        } else {
            ShutterSpec(
                coreColor = Palette.Accent,
                running = false,
                enabled = !idleBlocked,
                progress = null,
                onTap = { actions.onStartInterval(intervalSeconds, intervalCount) },
                onLongPress = null,
                caption = "开始间隔",
            )
        }
        ShootMode.MOVIE -> ShutterSpec(
            coreColor = Palette.Danger,
            running = state.movieRecording,
            enabled = state.movieRecording || !idleBlocked,
            progress = null,
            onTap = if (state.movieRecording) actions.onStopMovie else actions.onStartMovie,
            onLongPress = null,
            caption = if (state.movieRecording) "停止录像" else "开始录像",
        )
    }
}

@Composable
private fun ShutterBar(
    state: ProbeUiState,
    spec: ShutterSpec,
    actions: CameraActions,
    vertical: Boolean,
    modifier: Modifier,
) {
    val af: @Composable () -> Unit = {
        RoundKey(
            enabled = !state.busyAction && !state.bulbActive && !state.movieRecording,
            onClick = actions.onTriggerAf,
        ) { Text("AF", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = it) }
    }
    val thumb: @Composable () -> Unit = {
        RoundKey(enabled = true, active = state.autoFetchThumb, onClick = { actions.onToggleAutoThumb(!state.autoFetchThumb) }) {
            Icon(
                if (state.autoFetchThumb) Icons.Outlined.Image else Icons.Outlined.HideImage,
                contentDescription = if (state.autoFetchThumb) "拍后回传：开" else "拍后回传：关",
                tint = it,
                modifier = Modifier.size(22.dp),
            )
        }
    }
    val shutter: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ShutterButton(spec, busy = state.busyAction)
            Spacer(Modifier.height(6.dp))
            Text(spec.caption, fontSize = 12.sp, color = Palette.TextSecondary)
        }
    }
    if (vertical) {
        Column(
            modifier.background(Palette.Surface).padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) { thumb(); shutter(); af() }
    } else {
        Row(
            modifier
                .background(Brush.verticalGradient(listOf(Palette.Background, Palette.Surface)))
                .padding(horizontal = 36.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) { af(); shutter(); thumb() }
    }
}

@Composable
private fun RoundKey(
    enabled: Boolean,
    onClick: () -> Unit,
    active: Boolean = false,
    content: @Composable (Color) -> Unit,
) {
    val tint by animateColorAsState(
        when {
            !enabled -> Palette.HairlineStrong
            active -> Palette.Accent
            else -> Palette.TextPrimary
        },
        label = "roundKey",
    )
    Box(
        Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Palette.SurfaceRaised)
            .border(1.dp, Palette.Hairline, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content(tint) }
}

@Composable
private fun ShutterButton(spec: ShutterSpec, busy: Boolean) {
    val haptics = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        if (pressed) 0.9f else 1f,
        spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    // Circle when idle, rounded square ("stop") while a task runs.
    val coreFraction by animateFloatAsState(if (spec.running) 0.44f else 0.78f, spring(dampingRatio = 0.7f), label = "core")
    val cornerFraction by animateFloatAsState(if (spec.running) 0.22f else 0.5f, spring(dampingRatio = 0.7f), label = "corner")
    val coreColor by animateColorAsState(
        if (spec.enabled) spec.coreColor else Palette.HairlineStrong,
        tween(250),
        label = "coreColor",
    )
    val progress by animateFloatAsState(spec.progress ?: 0f, tween(400, easing = LinearEasing), label = "ring")
    val spin = rememberInfiniteTransition(label = "spin")
    val sweepStart by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "sweep")
    val waiting = busy && !spec.running

    Box(
        Modifier
            .size(80.dp)
            .scale(pressScale)
            .pointerInput(spec) {
                detectTapGestures(
                    onPress = {
                        if (!spec.enabled) return@detectTapGestures
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        if (spec.enabled) {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            spec.onTap()
                        }
                    },
                    onLongPress = spec.onLongPress?.let { long ->
                        {
                            if (spec.enabled) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                long()
                            }
                        }
                    },
                )
            }
            .drawBehind {
                val stroke = 3.dp.toPx()
                val ringInset = stroke / 2f
                drawCircle(Palette.TextPrimary.copy(alpha = if (spec.enabled) 0.9f else 0.25f), radius = size.minDimension / 2f - ringInset, style = Stroke(stroke))
                if (spec.progress != null) {
                    drawArc(
                        color = spec.coreColor,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(ringInset, ringInset),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                } else if (waiting) {
                    drawArc(
                        color = Palette.Accent,
                        startAngle = sweepStart,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = Offset(ringInset, ringInset),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                val core = size.minDimension * coreFraction
                val corner = core * cornerFraction
                drawRoundRect(
                    color = coreColor,
                    topLeft = Offset((size.width - core) / 2f, (size.height - core) / 2f),
                    size = Size(core, core),
                    cornerRadius = CornerRadius(corner, corner),
                )
            },
    )
}
