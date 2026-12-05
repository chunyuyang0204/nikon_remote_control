package com.nikonremote.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.Text
import com.nikonremote.app.wear.WearRemoteViewModel
import com.nikonremote.app.wear.WearUiState

@Composable
fun WearRemoteApp(
    state: WearUiState,
    viewModel: WearRemoteViewModel,
) {
    val pagerState = rememberPagerState(pageCount = { 4 })

    AppScaffold {
        Box(modifier = Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> CaptureControlPage(
                        state = state,
                        onTriggerShutter = viewModel::triggerShutter,
                        onTriggerAf = viewModel::triggerAutoFocus,
                        onToggleAfWithShutter = viewModel::toggleAfWithShutter,
                        onOpenDial = viewModel::openDial,
                        onRequestSync = viewModel::requestSync,
                    )
                    1 -> BulbAndMoviePage(
                        state = state,
                        onSelectBulbPreset = viewModel::selectBulbPreset,
                        onStartBulb = viewModel::startBulb,
                        onStopBulb = viewModel::stopBulb,
                        onStartMovie = viewModel::startMovie,
                        onStopMovie = viewModel::stopMovie,
                        onToggleHostMode = viewModel::toggleHostMode,
                    )
                    2 -> IntervalPage(
                        state = state,
                        onSelectIntervalSec = viewModel::setIntervalSeconds,
                        onSelectTotalShots = viewModel::setIntervalTotalShots,
                        onSelectDelaySec = viewModel::setIntervalDelaySeconds,
                        onToggleIntervalAf = viewModel::toggleIntervalAf,
                        onStartInterval = viewModel::startInterval,
                        onStopInterval = viewModel::stopInterval,
                    )
                    else -> ThumbnailReviewPage(state = state)
                }
            }

            HorizontalPageIndicator(
                pagerState = pagerState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp),
            )

            val dialPropId = state.activeDialProperty
            if (dialPropId != null) {
                RotaryDialScreen(
                    propertyId = dialPropId,
                    property = state.effectiveProperties[dialPropId],
                    isOptimistic = dialPropId in state.optimisticProperties,
                    onRotaryPixels = viewModel::onDialRotaryPixels,
                    onStep = viewModel::stepActiveProperty,
                    onSwitchProperty = viewModel::openDial,
                    onClose = viewModel::closeDial,
                )
            }

            AnimatedVisibility(
                visible = state.banner != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp, start = 18.dp, end = 18.dp),
            ) {
                val banner = state.banner
                if (banner != null) {
                    Text(
                        text = banner.text,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (banner.isError) NikonWearColors.DangerRed.copy(alpha = 0.92f)
                                else Color(0xFF1E293B).copy(alpha = 0.92f),
                            )
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
