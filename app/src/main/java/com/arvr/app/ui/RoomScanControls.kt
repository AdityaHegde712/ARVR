package com.arvr.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class DepthModelReadiness { Waiting, Loading, Ready, Unavailable }

@Composable
internal fun RoomScanButton(
    readiness: DepthModelReadiness,
    scanning: Boolean,
    hasKeyframe: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = readiness == DepthModelReadiness.Ready && !scanning,
        modifier = Modifier.testTag("scan_room_button"),
    ) {
        Text(
            when {
                scanning -> "Scanning…"
                readiness == DepthModelReadiness.Unavailable -> "Depth unavailable"
                hasKeyframe -> "Re-scan"
                else -> "Scan room"
            },
        )
    }
}

@Composable
internal fun DepthModelLoadingOverlay(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(Modifier.size(28.dp))
            Text("Preparing room scanning", style = MaterialTheme.typography.titleMedium)
            Text("Loading the depth model…", textAlign = TextAlign.Center)
        }
    }
}
