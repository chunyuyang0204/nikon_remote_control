package com.nikonremote.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Photo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.nikonremote.app.wear.WearUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ThumbnailReviewPage(state: WearUiState) {
    var showOverlay by remember { mutableStateOf(true) }
    val bmp = state.thumbBitmap
    val meta = state.thumbMeta

    ScreenScaffold { contentPadding ->
        if (bmp == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Photo,
                    contentDescription = null,
                    tint = NikonWearColors.TextSecondary,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "暂无缩略图回看",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "拍摄照片后，手机会自动压缩并回传最新预览图",
                    style = MaterialTheme.typography.bodySmall,
                    color = NikonWearColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            return@ScreenScaffold
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { showOverlay = !showOverlay },
        ) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "最新拍摄缩略图",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )

            if (showOverlay && meta != null) {
                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(meta.capturedAtMs))
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 18.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (meta.summary.isNotBlank()) {
                        Text(
                            text = meta.summary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = NikonWearColors.NikonGold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "$timeStr · ${meta.width}x${meta.height}",
                        fontSize = 10.sp,
                        color = NikonWearColors.TextSecondary,
                    )
                }
            }
        }
    }
}
