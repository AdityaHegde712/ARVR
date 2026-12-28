package com.arvr.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.arvr.app.ar.DepthMode

fun nextDepthMode(current: DepthMode, mlAvailable: Boolean): DepthMode {
    return when (current) {
        DepthMode.API -> if (mlAvailable) DepthMode.ML else DepthMode.API
        DepthMode.ML -> DepthMode.API
        DepthMode.NONE -> DepthMode.API
    }
}

@Composable
fun DepthToggle(
    currentMode: DepthMode,
    mlAvailable: Boolean,
    onModeChange: (DepthMode) -> Unit,
    apiSupported: Boolean = true,
) {
    val next = nextDepthMode(currentMode, mlAvailable)
    if (!mlAvailable || (next == DepthMode.API && !apiSupported)) {
        Text(
            text = if (!mlAvailable) "ML depth unavailable" else "ARCore depth unavailable",
            color = Color.White.copy(alpha = 0.5f),
            modifier = Modifier.padding(8.dp).semantics { disabled() },
        )
        return
    }
    Text(
        text = if (next == DepthMode.ML) "Use ML depth" else "Use ARCore depth",
        color = Color.White,
        modifier = Modifier
            .clickable(role = Role.Button) { onModeChange(next) }
            .padding(8.dp),
    )
}
