package com.arvr.app.roomui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.room.Evidence
import com.arvr.app.room.Obstacle
import com.arvr.app.room.Review
import com.arvr.app.room.RoomLayout
import com.arvr.app.room.Source
import java.util.UUID

internal val DialogBg = Color(0xFF181D25)
internal val DialogText = Color(0xFFF3F5F8)
internal val DialogMuted = Color(0xFFA7B0BE)
internal val DialogError = Color(0xFFFF8A80)

/** Dark dialog whose fields and outlined buttons use light text. The app theme is light. */
@Composable
internal fun RoomAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        AlertDialog(
            containerColor = DialogBg,
            titleContentColor = DialogText,
            textContentColor = DialogText,
            onDismissRequest = onDismissRequest,
            title = title,
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
    }
}

@Composable
fun RoomSetupDialog(
    layout: RoomLayout,
    onDismiss: () -> Unit,
    onApplyDimensions: (
        widthM: Float,
        lengthM: Float,
        heightM: Float,
        doorWidthM: Float?,
        checkLengthM: Float?,
        attestFloorObserved: Boolean,
    ) -> Unit,
) {
    val initialW = remember(layout) {
        val xs = layout.corners.map { it.x }
        if (xs.isEmpty()) 4f else (xs.max() - xs.min()).coerceAtLeast(0.5f)
    }
    val initialL = remember(layout) {
        val zs = layout.corners.map { it.z }
        if (zs.isEmpty()) 3f else (zs.max() - zs.min()).coerceAtLeast(0.5f)
    }
    val initialDoor = remember(layout) { layout.openings.firstOrNull()?.widthM?.toString() ?: "0.9" }
    val initialCheck = remember(layout) { layout.scale.verification?.lengthM?.toString() ?: "" }

    var widthText by remember { mutableStateOf("%.2f".format(initialW)) }
    var lengthText by remember { mutableStateOf("%.2f".format(initialL)) }
    var heightText by remember { mutableStateOf("%.2f".format(layout.ceilingHeight.valueM)) }
    var doorWidthText by remember { mutableStateOf(initialDoor) }
    var checkLengthText by remember { mutableStateOf(initialCheck) }
    var floorObserved by remember { mutableStateOf(layout.observedFloor.isNotEmpty()) }
    var errorText by remember { mutableStateOf<String?>(null) }

    RoomAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Room Setup", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NumericField("Width (m)", widthText) { widthText = it }
                NumericField("Length (m)", lengthText) { lengthText = it }
                NumericField("Ceiling Height (m)", heightText) { heightText = it }
                NumericField("Doorway Width (m, optional)", doorWidthText) { doorWidthText = it }
                NumericField("Independent Check Length (m, optional)", checkLengthText) { checkLengthText = it }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(checked = floorObserved, onCheckedChange = { floorObserved = it })
                    Text(
                        text = "I added everything on the floor (attest observed)",
                        fontSize = 13.sp,
                        color = DialogMuted,
                    )
                }
                errorText?.let { Text(it, color = DialogError, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val w = widthText.toFloatOrNull()
                    val l = lengthText.toFloatOrNull()
                    val h = heightText.toFloatOrNull()
                    if (w == null || l == null || h == null || w < 0.5f || l < 0.5f || h < 1.5f) {
                        errorText = "Enter valid dimensions (W/L >= 0.5m, H >= 1.5m)."
                        return@Button
                    }
                    val doorW = doorWidthText.trim().takeIf { it.isNotEmpty() }?.toFloatOrNull()
                    val checkL = checkLengthText.trim().takeIf { it.isNotEmpty() }?.toFloatOrNull()
                    onApplyDimensions(w, l, h, doorW, checkL, floorObserved)
                    onDismiss()
                },
            ) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = DialogMuted) }
        },
    )
}

@Composable
fun ObstacleEditorDialog(
    initial: Obstacle? = null,
    defaultCenterX: Float = 2f,
    defaultCenterZ: Float = -1.5f,
    onDismiss: () -> Unit,
    onSave: (Obstacle) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    var label by remember { mutableStateOf(initial?.label ?: "Obstacle") }
    var widthText by remember { mutableStateOf("%.2f".format(initial?.widthM ?: 1.0f)) }
    var depthText by remember { mutableStateOf("%.2f".format(initial?.depthM ?: 0.8f)) }
    var heightText by remember { mutableStateOf("%.2f".format(initial?.let { it.topM - it.bottomM } ?: 0.75f)) }
    var bottomText by remember { mutableStateOf("%.2f".format(initial?.bottomM ?: 0f)) }
    var xText by remember { mutableStateOf("%.2f".format(initial?.centerX ?: defaultCenterX)) }
    var zText by remember { mutableStateOf("%.2f".format(initial?.centerZ ?: defaultCenterZ)) }
    var yawText by remember { mutableStateOf("%.0f".format(initial?.yawDeg ?: 0f)) }
    var confirmed by remember { mutableStateOf(initial?.evidence?.review == Review.CONFIRMED) }
    var errorText by remember { mutableStateOf<String?>(null) }

    RoomAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Obstacle" else "Edit Obstacle", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumericField("Width (m)", widthText, Modifier.weight(1f)) { widthText = it }
                    NumericField("Depth (m)", depthText, Modifier.weight(1f)) { depthText = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumericField("Bottom (m)", bottomText, Modifier.weight(1f)) { bottomText = it }
                    NumericField("Height (m)", heightText, Modifier.weight(1f)) { heightText = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumericField("X (m)", xText, Modifier.weight(1f)) { xText = it }
                    NumericField("Z (m)", zText, Modifier.weight(1f)) { zText = it }
                    NumericField("Yaw°", yawText, Modifier.weight(1f)) { yawText = it }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (confirmed) "Status: CONFIRMED" else "Status: PROPOSED",
                        color = if (confirmed) Color(0xFF4ADE80) else Color(0xFFFBBF24),
                        fontSize = 13.sp,
                    )
                    Switch(checked = confirmed, onCheckedChange = { confirmed = it })
                }
                errorText?.let { Text(it, color = DialogError, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val w = widthText.toFloatOrNull()
                    val d = depthText.toFloatOrNull()
                    val h = heightText.toFloatOrNull()
                    val b = bottomText.toFloatOrNull()
                    val x = xText.toFloatOrNull()
                    val z = zText.toFloatOrNull()
                    val yaw = yawText.toFloatOrNull()
                    if (w == null || d == null || h == null || b == null || x == null || z == null || yaw == null ||
                        w <= 0f || d <= 0f || h <= 0f || b < 0f
                    ) {
                        errorText = "Enter valid positive dimensions and finite coordinates."
                        return@Button
                    }
                    val obstacle = Obstacle(
                        id = initial?.id ?: "obs-${UUID.randomUUID().toString().take(8)}",
                        label = label.ifBlank { "Obstacle" },
                        centerX = x,
                        centerZ = z,
                        yawDeg = yaw,
                        widthM = w,
                        depthM = d,
                        bottomM = b,
                        topM = b + h,
                        evidence = Evidence(
                            source = initial?.evidence?.source ?: Source.USER_MEASURED,
                            review = if (confirmed) Review.CONFIRMED else Review.PROPOSED,
                            uncertaintyM = initial?.evidence?.uncertaintyM ?: 0.02f,
                        ),
                    )
                    onSave(obstacle)
                    onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onDelete != null) {
                    TextButton(
                        onClick = {
                            onDelete()
                            onDismiss()
                        },
                    ) { Text("Delete", color = DialogError) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = DialogMuted) }
            }
        },
    )
}

@Composable
internal fun NumericField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.sp) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.fillMaxWidth(),
    )
}
