package com.nikonremote.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

/** Landscape layout kicks in when the window is wider than tall and wide enough for two panes. */
@Composable
fun isLandscapeLayout(): Boolean {
    val config = LocalConfiguration.current
    return config.screenWidthDp > config.screenHeightDp && config.screenWidthDp >= 560
}

/**
 * Portrait: one scrolling column, [primary] then [secondary].
 * Landscape: [primary] (what you look at — preview, status) on the left and [secondary]
 * (what you operate — parameters, actions, logs) on the right, each scrolling on its own.
 */
@Composable
fun AdaptivePanes(
    modifier: Modifier = Modifier,
    primaryWeight: Float = 1.1f,
    primary: LazyListScope.() -> Unit,
    secondary: LazyListScope.() -> Unit,
) {
    val spacing = Arrangement.spacedBy(10.dp)
    if (isLandscapeLayout()) {
        Row(modifier) {
            LazyColumn(
                modifier = Modifier.weight(primaryWeight).fillMaxHeight(),
                contentPadding = PaddingValues(start = 12.dp, top = 10.dp, end = 6.dp, bottom = 12.dp),
                verticalArrangement = spacing,
                content = primary,
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(start = 6.dp, top = 10.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = spacing,
                content = secondary,
            )
        }
    } else {
        LazyColumn(
            modifier = modifier,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = spacing,
        ) {
            primary()
            secondary()
        }
    }
}
