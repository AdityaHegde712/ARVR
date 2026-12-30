package com.arvr.app.roomui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun RoomHomePlaceholder(
    onSwitchToLiveAr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RoomViewportScreen(
        onSwitchToLiveAr = onSwitchToLiveAr,
        modifier = modifier,
    )
}
