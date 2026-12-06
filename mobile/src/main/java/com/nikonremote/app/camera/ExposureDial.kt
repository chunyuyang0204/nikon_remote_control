package com.nikonremote.app.camera

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.TABULAR
import com.nikonremote.app.ui.TabularStyle
import kotlinx.coroutines.launch
import kotlin.math.abs

private val ITEM_WIDTH = 60.dp

/**
 * A horizontal ruler for one discrete camera setting, modelled on a command dial:
 * swipe or fling and it snaps to a stop with a haptic tick per stop crossed; tapping a stop
 * jumps straight to it; the arrows nudge one stop. Every stop the user lands on is reported
 * immediately ([onSelect]) — the host debounces camera writes, so dragging stays fluid.
 */
@Composable
fun ExposureDial(
    labels: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onSelectState by rememberUpdatedState(onSelect)
    val selectedState by rememberUpdatedState(selectedIndex)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(84.dp)
            .alpha(if (enabled) 1f else 0.18f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onSelectState(selectedIndex - 1) },
            enabled = enabled && selectedIndex > 0,
        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一档", tint = Palette.TextSecondary) }

        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val sidePadding = ((maxWidth - ITEM_WIDTH) / 2).coerceAtLeast(0.dp)
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
            val centered by remember { derivedStateOf { listState.centeredIndex() } }
            val scope = rememberCoroutineScope()
            val haptics = LocalHapticFeedback.current
            // True from the moment the user touches the dial until it comes to rest.
            var userDriven by remember { mutableStateOf(false) }

            LaunchedEffect(listState) {
                listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) userDriven = true }
            }
            LaunchedEffect(listState) {
                snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                    if (!scrolling && userDriven) {
                        val rest = listState.centeredIndex()
                        if (rest in labels.indices && rest != selectedState) onSelectState(rest)
                        userDriven = false
                    }
                }
            }
            // Live feedback: every stop the user turns onto ticks and is applied.
            LaunchedEffect(listState) {
                snapshotFlow { centered }.collect { idx ->
                    if (userDriven && idx in labels.indices) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                        onSelectState(idx)
                    }
                }
            }
            // Follow the camera when the value changes from elsewhere (arrows, rollback, the watch).
            LaunchedEffect(selectedIndex, labels.size) {
                if (selectedIndex in labels.indices && !userDriven && listState.centeredIndex() != selectedIndex) {
                    listState.animateScrollToItem(selectedIndex)
                }
            }

            LazyRow(
                state = listState,
                flingBehavior = rememberSnapFlingBehavior(listState, SnapPosition.Center),
                contentPadding = PaddingValues(horizontal = sidePadding),
                userScrollEnabled = enabled,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Transparent,
                                0.22f to Color.Black,
                                0.78f to Color.Black,
                                1f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    },
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(labels) { index, label ->
                    DialStop(
                        label = label,
                        isCenter = index == centered,
                        listState = listState,
                        index = index,
                        onClick = {
                            if (enabled && index != centered) {
                                userDriven = true
                                scope.launch { listState.animateScrollToItem(index) }
                            }
                        },
                    )
                }
            }
            CenterNotch(Modifier.align(Alignment.TopCenter))
        }

        IconButton(
            onClick = { onSelectState(selectedIndex + 1) },
            enabled = enabled && selectedIndex in 0 until labels.lastIndex,
        ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一档", tint = Palette.TextSecondary) }
    }
}

@Composable
private fun DialStop(
    label: String,
    isCenter: Boolean,
    listState: LazyListState,
    index: Int,
    onClick: () -> Unit,
) {
    val color by animateColorAsState(if (isCenter) Palette.Accent else Palette.TextSecondary, label = "stopColor")
    val tickHeight by animateDpAsState(if (isCenter) 24.dp else 12.dp, label = "tick")
    Column(
        modifier = Modifier
            .width(ITEM_WIDTH)
            .fillMaxHeight()
            .clickable(interactionSource = null, indication = null, onClick = onClick)
            .graphicsLayer {
                // Continuous falloff by distance from the center line, read at draw time only.
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                if (item != null) {
                    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                    val dist = abs(item.offset + item.size / 2f - viewportCenter) / item.size
                    val scale = (1.12f - 0.12f * dist).coerceIn(0.82f, 1.12f)
                    scaleX = scale
                    scaleY = scale
                    alpha = (1f - 0.2f * dist).coerceIn(0.25f, 1f)
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.height(26.dp), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier
                    .width(if (isCenter) 2.dp else 1.5.dp)
                    .height(tickHeight)
                    .background(color, RoundedCornerShape(1.dp)),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            color = color,
            fontSize = if (isCenter) 15.sp else 13.sp,
            fontWeight = if (isCenter) FontWeight.SemiBold else FontWeight.Normal,
            style = TabularStyle,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CenterNotch(modifier: Modifier) {
    Canvas(modifier.size(width = 12.dp, height = 8.dp)) {
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width / 2f, size.height)
            close()
        }
        drawPath(path, Palette.Accent)
    }
}

private fun LazyListState.centeredIndex(): Int {
    val info = layoutInfo
    val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
    return info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - center) }?.index ?: -1
}
