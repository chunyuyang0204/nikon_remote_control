package com.nikonremote.app.astro

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.ui.AdaptivePanes
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.PanelBorder
import com.nikonremote.app.ui.PanelShape
import com.nikonremote.app.ui.ScreenHeader
import com.nikonremote.app.ui.panelCardColors
import androidx.compose.foundation.layout.WindowInsets
import com.nikonremote.astro.AlignmentMode
import com.nikonremote.astro.BlendMode
import com.nikonremote.astro.DemosaicMode
import com.nikonremote.astro.StackMode
import com.nikonremote.shared.model.CameraConnectionState
import java.util.Locale

private val CardBg = Palette.Surface
private val Muted = Palette.TextSecondary
private val Accent = Palette.Accent
private val RejectRed = Palette.Danger

private val INTERVAL_PRESETS = listOf(5, 10, 15, 20, 30, 60)
private val COUNT_PRESETS = listOf(30, 60, 120, 240, 0)
private val IMPORT_PRESETS = listOf(10, 20, 50)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AstroStackScreen(
    cameraState: ProbeUiState,
    astroState: AstroUiState,
    onStartLiveInterval: (intervalSeconds: Int, totalShots: Int) -> Unit,
    onStopInterval: () -> Unit,
    onImportFromCamera: (Int) -> Unit,
    onImportFiles: (List<Uri>) -> Unit,
    onSetStackMode: (StackMode) -> Unit,
    onSetAlignmentMode: (AlignmentMode) -> Unit,
    onSetBlendMode: (BlendMode) -> Unit,
    onSetDemosaicMode: (DemosaicMode) -> Unit,
    onSetFrameAccepted: (Int, Boolean) -> Unit,
    onExport: () -> Unit,
    onReset: () -> Unit,
) {
    val isConnected = cameraState.connectionState == CameraConnectionState.CONNECTED
    val liveRunning = cameraState.intervalActive && cameraState.intervalAstroLive
    val cameraBusy = cameraState.bulbActive || cameraState.movieRecording || cameraState.intervalActive

    var intervalSec by rememberSaveable { mutableIntStateOf(20) }
    var totalShots by rememberSaveable { mutableIntStateOf(120) }
    var importCount by rememberSaveable { mutableIntStateOf(20) }
    // A pending action that would wipe the current stack; confirmed through a dialog first.
    var confirmDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onImportFiles(uris)
    }

    fun guardDiscard(action: () -> Unit) {
        if (astroState.frames.isNotEmpty() && !astroState.exporting) confirmDiscard = action else action()
    }

    confirmDiscard?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmDiscard = null },
            title = { Text("开始新的叠加？") },
            text = { Text("当前已叠加 ${astroState.frames.size} 帧，开始新叠加会清空它们。还没导出的结果将无法找回。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = null
                    action()
                }) { Text("清空并开始", color = RejectRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = null }) { Text("取消") } },
        )
    }

    Scaffold(
        topBar = {
            val modePrefix = if (astroState.stackMode == StackMode.NORMAL) "普通模式" else "星空模式"
            ScreenHeader(
                title = "多帧叠加",
                subtitle = when {
                    liveRunning -> "$modePrefix · 边拍边叠 ${cameraState.intervalCompletedShots}/${totalLabel(cameraState.intervalTotalShots)} 张"
                    astroState.frames.isNotEmpty() -> "$modePrefix · ${astroState.frames.size} 帧 · 采用 ${astroState.acceptedCount}"
                    astroState.stackMode == StackMode.NORMAL -> "普通模式 · 手持对齐降噪 / 三脚架 / 光轨"
                    else -> "星空模式 · 星点配准 + σ-clipping 降噪"
                },
            )
        },
        containerColor = Palette.Background,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        AdaptivePanes(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            primary = {
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(astroState.statusMessage, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                            val progress = astroState.importProgress
                                ?: astroState.processingName?.let { name ->
                                    "正在叠加 $name" + if (astroState.queuedCount > 0) "（还有 ${astroState.queuedCount} 张排队）" else ""
                                }
                                ?: if (astroState.exporting) "正在导出全分辨率结果…" else null
                            if (progress != null) {
                                Text(progress, style = MaterialTheme.typography.labelSmall, color = Muted)
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }

                item { PreviewCard(astroState) }

                if (astroState.frames.isNotEmpty()) {
                    item { StatsRow(astroState) }
                    if (astroState.stackMode == StackMode.ASTRO) {
                        item { FwhmChart(astroState) }
                    }
                }

            },
            secondary = {
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("边拍边叠", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "手机托管间隔摄影，每拍一张就下载 NEF 并叠加。相机画质需为 RAW 或 RAW+JPEG。",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                            if (liveRunning) {
                                Text(
                                    text = if (cameraState.intervalReconnecting) {
                                        "相机连接中断，正在重连…（30 秒内恢复会自动继续）"
                                    } else {
                                        "已拍 ${cameraState.intervalCompletedShots}/${totalLabel(cameraState.intervalTotalShots)} 张 · 每 ${cameraState.intervalSeconds} 秒一张"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (cameraState.intervalReconnecting) Color(0xFFFBBF24) else Color.White,
                                )
                                Button(
                                    onClick = onStopInterval,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("停止拍摄（已叠加的帧会保留）") }
                            } else {
                                Text("间隔 ${intervalSec} 秒", style = MaterialTheme.typography.labelSmall, color = Muted)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    INTERVAL_PRESETS.forEach { sec ->
                                        FilterChip(
                                            selected = intervalSec == sec,
                                            onClick = { intervalSec = sec },
                                            label = { Text("${sec}s") },
                                        )
                                    }
                                }
                                Text("张数 ${totalLabel(totalShots)}", style = MaterialTheme.typography.labelSmall, color = Muted)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    COUNT_PRESETS.forEach { n ->
                                        FilterChip(
                                            selected = totalShots == n,
                                            onClick = { totalShots = n },
                                            label = { Text(totalLabel(n)) },
                                        )
                                    }
                                }
                                val startHint = when {
                                    !isConnected -> "请先连接相机"
                                    cameraBusy -> "相机正在执行其他任务"
                                    else -> null
                                }
                                Button(
                                    onClick = { guardDiscard { onStartLiveInterval(intervalSec, totalShots) } },
                                    enabled = startHint == null,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(startHint ?: "开始拍摄并叠加") }
                            }
                        }
                    }
                }

                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("导入已拍好的照片", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("导入的帧会追加到当前叠加里。", style = MaterialTheme.typography.labelSmall, color = Muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IMPORT_PRESETS.forEach { n ->
                                    FilterChip(
                                        selected = importCount == n,
                                        onClick = { importCount = n },
                                        label = { Text("最近 $n 张") },
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                FilledTonalButton(
                                    onClick = { onImportFromCamera(importCount) },
                                    enabled = isConnected && !cameraBusy && !astroState.importing,
                                    modifier = Modifier.weight(1f),
                                ) { Text("从存储卡导入", maxLines = 1) }
                                FilledTonalButton(
                                    onClick = { filePicker.launch(arrayOf("image/x-nikon-nef", "image/*", "application/octet-stream")) },
                                    enabled = !astroState.importing && !liveRunning,
                                    modifier = Modifier.weight(1f),
                                ) { Text("从手机选文件", maxLines = 1) }
                            }
                        }
                    }
                }

                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val locked = astroState.frames.isNotEmpty() || astroState.busy
                            Text("叠加模式", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val stackModes = listOf(StackMode.ASTRO to "星空模式", StackMode.NORMAL to "普通模式")
                                stackModes.forEachIndexed { i, (mode, label) ->
                                    SegmentedButton(
                                        selected = astroState.stackMode == mode,
                                        onClick = { onSetStackMode(mode) },
                                        enabled = !locked,
                                        shape = SegmentedButtonDefaults.itemShape(index = i, count = stackModes.size),
                                    ) { Text(label) }
                                }
                            }
                            Text(
                                text = if (astroState.stackMode == StackMode.NORMAL) {
                                    "普通模式：自动应用黑电平与相机白平衡，支持手持多尺度对齐、三脚架免对齐及 sRGB 自然预览。"
                                } else {
                                    "星空模式：保留线性 RAW，基于星点三角形配准、FWHM 筛选与 MTF 自动拉伸预览。"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )

                            if (astroState.stackMode == StackMode.NORMAL) {
                                Text("对齐方式", style = MaterialTheme.typography.labelSmall, color = Muted)
                                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                    val alignModes = listOf(AlignmentMode.AUTO to "自动对齐", AlignmentMode.NONE to "三脚架(免对齐)")
                                    alignModes.forEachIndexed { i, (mode, label) ->
                                        SegmentedButton(
                                            selected = astroState.alignmentMode == mode || (mode == AlignmentMode.AUTO && astroState.alignmentMode == AlignmentMode.IMAGE_PYRAMID),
                                            onClick = { onSetAlignmentMode(mode) },
                                            enabled = !locked,
                                            shape = SegmentedButtonDefaults.itemShape(index = i, count = alignModes.size),
                                        ) { Text(label, maxLines = 1) }
                                    }
                                }
                            }

                            Text("融合方式", style = MaterialTheme.typography.labelSmall, color = Muted)
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val blendModes = if (astroState.stackMode == StackMode.NORMAL) {
                                    listOf(
                                        BlendMode.MEAN to "均值降噪",
                                        BlendMode.SIGMA_CLIP to "去路人(σ)",
                                        BlendMode.MAXIMUM to "最大值(光轨)",
                                    )
                                } else {
                                    listOf(
                                        BlendMode.SIGMA_CLIP to "σ 剔除",
                                        BlendMode.MEAN to "均值",
                                        BlendMode.MAXIMUM to "星轨",
                                    )
                                }
                                blendModes.forEachIndexed { i, (mode, label) ->
                                    SegmentedButton(
                                        selected = astroState.blendMode == mode,
                                        onClick = { onSetBlendMode(mode) },
                                        enabled = !locked,
                                        shape = SegmentedButtonDefaults.itemShape(index = i, count = blendModes.size),
                                    ) { Text(label, maxLines = 1) }
                                }
                            }

                            Text("解马赛克", style = MaterialTheme.typography.labelSmall, color = Muted)
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val modes = listOf(DemosaicMode.MALVAR_MHC to "高质量", DemosaicMode.SUPERPIXEL_BIN2 to "快速 (2×2 合并)")
                                modes.forEachIndexed { i, (mode, label) ->
                                    SegmentedButton(
                                        selected = astroState.demosaicMode == mode,
                                        onClick = { onSetDemosaicMode(mode) },
                                        enabled = !locked,
                                        shape = SegmentedButtonDefaults.itemShape(index = i, count = modes.size),
                                    ) { Text(label) }
                                }
                            }
                            if (locked) {
                                Text("已有叠加帧，开始新叠加后才能更换", style = MaterialTheme.typography.labelSmall, color = Muted)
                            }
                        }
                    }
                }

                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { guardDiscard(onReset) },
                            enabled = !liveRunning && astroState.frames.isNotEmpty() && !astroState.exporting,
                            modifier = Modifier.weight(1f),
                        ) { Text("新叠加") }
                        val exportLabel = if (astroState.exporting) {
                            "导出中…"
                        } else if (astroState.stackMode == StackMode.NORMAL) {
                            "导出 16-bit TIFF"
                        } else {
                            "导出 FITS + TIFF"
                        }
                        Button(
                            onClick = onExport,
                            enabled = astroState.acceptedCount > 0 && !astroState.exporting,
                            modifier = Modifier.weight(2f),
                        ) { Text(exportLabel) }
                    }
                }

                astroState.lastExportSummary?.let { summary ->
                    item { Text("上次导出：$summary", style = MaterialTheme.typography.labelSmall, color = Muted) }
                }

                if (astroState.frames.isNotEmpty()) {
                    item {
                        Text(
                            "逐帧结果（关掉开关可手动剔除，打开可恢复）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    items(astroState.frames.asReversed(), key = { it.index }) { frame ->
                        FrameRow(
                            frame = frame,
                            stackMode = astroState.stackMode,
                            alignmentMode = astroState.alignmentMode,
                            maxFwhm = astroState.maxFwhm,
                            onToggle = { onSetFrameAccepted(frame.index, it) },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun PreviewCard(state: AstroUiState) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 2f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF07090C)),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = state.previewBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "叠加预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            val badge = if (state.stackMode == StackMode.NORMAL) {
                "${state.acceptedCount} 帧 · sRGB 自然预览"
            } else {
                "${state.acceptedCount} 帧 · MTF 自动拉伸"
            }
            Text(
                text = badge,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = Color(0xFFCBD5E1),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .background(Color(0xCC0A0C0F), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        } else {
            Text("叠加预览会在第一张被采用后出现", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8B97A8))
        }
    }
}

@Composable
private fun StatsRow(state: AstroUiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        StatTile("已采用", "${state.acceptedCount}", Color(0xFF4ADE80), Modifier.weight(1f))
        StatTile("已剔除", "${state.rejectedCount}", RejectRed, Modifier.weight(1f))
        if (state.stackMode == StackMode.NORMAL) {
            val valStr = if (state.alignmentMode == AlignmentMode.NONE) {
                "免对齐"
            } else {
                state.medianAlignmentScore?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
            }
            StatTile("对齐相关", valStr, Color.White, Modifier.weight(1f))
        } else {
            StatTile("星点中位", state.medianStars?.toString() ?: "--", Color.White, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, color: Color, modifier: Modifier) {
    Column(
        modifier = modifier
            .background(CardBg, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/** One bar per frame (most recent 60), height = star FWHM; the dashed line is the rejection threshold. */
@Composable
private fun FwhmChart(state: AstroUiState) {
    val frames = state.frames.takeLast(60)
    val scaleMax = maxOf(state.maxFwhm * 1.25f, frames.maxOfOrNull { it.fwhm } ?: 0f, 1f)
    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("每帧星点锐度 (FWHM)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    String.format(Locale.US, "阈值 %.0f px", state.maxFwhm),
                    style = MaterialTheme.typography.labelSmall,
                    color = Muted,
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
            ) {
                val gap = 2.dp.toPx()
                val barW = ((size.width - gap * (frames.size - 1)) / frames.size.coerceAtLeast(1)).coerceAtMost(16.dp.toPx())
                frames.forEachIndexed { i, f ->
                    val h = (f.fwhm / scaleMax).coerceIn(0.03f, 1f) * size.height
                    drawRoundRect(
                        color = if (f.accepted) Accent.copy(alpha = 0.75f) else RejectRed,
                        topLeft = Offset(i * (barW + gap), size.height - h),
                        size = Size(barW, h),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                    )
                }
                val y = size.height - (state.maxFwhm / scaleMax) * size.height
                drawLine(
                    color = RejectRed.copy(alpha = 0.6f),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                )
            }
            Text("红色柱 = 已剔除（云层、抖动或星点拖长）", style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
}

@Composable
private fun FrameRow(
    frame: AstroFrameItem,
    stackMode: StackMode,
    alignmentMode: AlignmentMode,
    maxFwhm: Float,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CardBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#${frame.index + 1}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (frame.accepted) Color.White else RejectRed,
                )
                Spacer(Modifier.width(8.dp))
                Text(frame.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (frame.manuallyOverridden) {
                    Spacer(Modifier.width(6.dp))
                    Text("手动", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFBBF24))
                }
            }
            val metricsText = if (stackMode == StackMode.NORMAL) {
                if (alignmentMode == AlignmentMode.NONE) {
                    "三脚架免对齐"
                } else {
                    String.format(
                        Locale.US,
                        "相关度 %.3f · 配准 %s",
                        frame.alignmentScore,
                        if (frame.registered) "成功" else "失败",
                    )
                }
            } else {
                String.format(
                    Locale.US,
                    "%d 星 · FWHM %.1f%s · 椭率 %.2f · 配准 %s",
                    frame.starCount,
                    frame.fwhm,
                    if (frame.fwhm > maxFwhm) "↑" else "",
                    frame.eccentricity,
                    if (frame.registered) String.format(Locale.US, "%.2fpx", frame.rmsPx) else "失败",
                )
            }
            Text(
                text = metricsText,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = Muted,
            )
            if (!frame.accepted && frame.message.isNotBlank()) {
                Text(frame.message, style = MaterialTheme.typography.labelSmall, color = RejectRed, maxLines = 2)
            }
        }
        Switch(checked = frame.accepted, onCheckedChange = onToggle, enabled = frame.registered)
    }
}

private fun totalLabel(n: Int): String = if (n == 0) "不限" else "$n"
