package com.arvr.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.arvr.app.ar.DepthMode

@Composable
fun TopBar(modelCount: Int, depthMode: DepthMode, onReset: () -> Unit) {
    Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Caption("Placed")
        Text(
            text = "$modelCount",
            color = Color.White,
            modifier = Modifier.padding(end = 8.dp),
        )
        Caption("Depth")
        Text(
            text = depthMode.name,
            color = Color.White,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            text = "Reset",
            color = Color(0xFFFF8A80),
            modifier = Modifier
                .testTag("reset_button")
                .clickable(role = Role.Button, onClick = onReset)
                .padding(8.dp),
        )
    }
}

@Composable
private fun Caption(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.7f),
        modifier = Modifier.padding(end = 4.dp),
    )
}
