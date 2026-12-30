package com.arvr.app.roomui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.room.Evidence
import com.arvr.app.room.Obstacle
import com.arvr.app.room.Review
import com.arvr.app.room.RoomLayout
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

private val DialogBg = Color(0xFF181D25)
private val DialogText = Color(0xFFF3F5F8)
private val DialogMuted = Color(0xFFA7B0BE)
private val DialogError = Color(0xFFFF8A80)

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

    AlertDialog(
        containerColor = DialogBg,
        titleContentColor = DialogText,
        textContentColor = DialogText,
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

    AlertDialog(
        containerColor = DialogBg,
        titleContentColor = DialogText,
        textContentColor = DialogText,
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
fun ReconScanDialog(
    client: RoomReconClient = remember { RoomReconClient() },
    proposedCount: Int = 0,
    confirmedCount: Int = 0,
    onAcceptAllProposals: () -> Unit = {},
    onClearProposed: () -> Unit = {},
    onDismiss: () -> Unit,
    onAcceptProposal: (RoomProposal) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf("https://localhost:8000") }
    var bearerToken by remember { mutableStateOf("") }
    var refLengthText by remember { mutableStateOf("4.0") }
    var pastedJson by remember { mutableStateOf("") }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeJobId by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var pendingProposal by remember { mutableStateOf<RoomProposal?>(null) }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 5),
    ) { uris ->
        selectedUris = uris.take(5)
        errorText = if (selectedUris.size in 1 until 2) "Select at least 2 photos (2–5 total)." else null
    }

    val jsonPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }
                if (text.isNullOrBlank()) {
                    errorText = "Selected JSON file was empty."
                    return@launch
                }
                val decoded = RoomReconClient.strictJson.decodeFromString(RoomProposal.serializer(), text)
                pendingProposal = decoded
                errorText = null
                statusText = "Loaded proposal JSON from file."
            } catch (e: Exception) {
                errorText = "Invalid RoomProposal JSON: ${e.message}"
            }
        }
    }

    AlertDialog(
        containerColor = DialogBg,
        titleContentColor = DialogText,
        textContentColor = DialogText,
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("Scan 2–5 Photos", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Photos are re-encoded without EXIF location before upload.",
                    fontSize = 12.sp,
                    color = DialogMuted,
                )
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Reconstruction Server URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = bearerToken,
                    onValueChange = { bearerToken = it },
                    label = { Text("Bearer Token (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                NumericField("Known Reference Length (m)", refLengthText) { refLengthText = it }
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (selectedUris.isEmpty()) "Pick 2–5 Photos"
                        else "${selectedUris.size} photo(s) selected",
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Offline Proposal Import (no server needed)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DialogText,
                )
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = { jsonPicker.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Import Proposal .json File")
                }
                OutlinedTextField(
                    value = pastedJson,
                    onValueChange = { pastedJson = it },
                    label = { Text("Or paste RoomProposal JSON") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    enabled = !isBusy && pastedJson.isNotBlank(),
                    onClick = {
                        runCatching {
                            RoomReconClient.strictJson.decodeFromString(RoomProposal.serializer(), pastedJson)
                        }.onSuccess { decoded ->
                            pendingProposal = decoded
                            errorText = null
                            statusText = "Parsed pasted proposal JSON."
                        }.onFailure { e ->
                            errorText = "Invalid RoomProposal JSON: ${e.message}"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Parse Pasted JSON")
                }
                if (proposedCount > 0 || confirmedCount > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Review: $proposedCount [Proposed] / $confirmedCount Confirmed",
                        fontSize = 12.sp,
                        color = DialogMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            enabled = !isBusy && proposedCount > 0,
                            onClick = {
                                onAcceptAllProposals()
                                statusText = "Accepted all [Proposed] elements."
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Accept All", fontSize = 12.sp) }
                        OutlinedButton(
                            enabled = !isBusy && proposedCount > 0,
                            onClick = {
                                onClearProposed()
                                statusText = "Cleared [Proposed] elements."
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("Clear Proposed", fontSize = 12.sp, color = DialogError) }
                    }
                }
                statusText?.let { Text(it, color = Color(0xFF93C5FD), fontSize = 12.sp) }
                errorText?.let { Text(it, color = DialogError, fontSize = 12.sp) }
                pendingProposal?.let { prop ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Proposal ready: ${prop.proposedWalls.size} wall(s), " +
                            "${prop.proposedObstacles.size} obstacle(s), " +
                            "${prop.rejectedPhotoIndices.size} rejected photo(s).",
                        color = Color(0xFF4ADE80),
                        fontSize = 13.sp,
                    )
                }
            }
        },
        confirmButton = {
            val proposal = pendingProposal
            if (proposal != null) {
                Button(
                    onClick = {
                        onAcceptProposal(proposal)
                        onDismiss()
                    },
                ) { Text("Accept Proposal") }
            } else {
                Button(
                    enabled = !isBusy && selectedUris.size in 2..5,
                    onClick = {
                        isBusy = true
                        errorText = null
                        statusText = "Stripping EXIF & preparing photos…"
                        scope.launch {
                            try {
                                val photoBytes = withContext(Dispatchers.IO) {
                                    selectedUris.mapNotNull { uri -> reencodeJpegWithoutExif(context, uri) }
                                }
                                if (photoBytes.size < 2) {
                                    errorText = "Could not decode at least 2 photos."
                                    isBusy = false
                                    return@launch
                                }
                                val refLen = refLengthText.toFloatOrNull() ?: 4.0f
                                val metadata = """{"referenceLengthM":$refLen}"""
                                statusText = "Uploading to server…"
                                val token = bearerToken.trim().ifEmpty { null }
                                val jobId = withContext(Dispatchers.IO) {
                                    client.submitReconstruction(serverUrl, token, photoBytes, metadata)
                                }
                                activeJobId = jobId
                                var backoffMs = 2000L
                                while (true) {
                                    val st = withContext(Dispatchers.IO) {
                                        client.pollStatus(serverUrl, token, jobId)
                                    }
                                    statusText = "Job $jobId: ${st.state}${st.stage?.let { " ($it)" } ?: ""}"
                                    when (st.state) {
                                        ReconJobState.SUCCEEDED -> {
                                            pendingProposal = withContext(Dispatchers.IO) {
                                                client.fetchResult(serverUrl, token, jobId)
                                            }
                                            statusText = "Reconstruction complete."
                                            break
                                        }
                                        ReconJobState.FAILED, ReconJobState.CANCELLED, ReconJobState.EXPIRED -> {
                                            errorText = st.errorMessage ?: "Reconstruction ${st.state.name.lowercase()}."
                                            break
                                        }
                                        ReconJobState.QUEUED, ReconJobState.RUNNING -> {
                                            delay(backoffMs)
                                            backoffMs = (backoffMs * 1.25).toLong().coerceAtMost(8000L)
                                        }
                                    }
                                }
                            } catch (e: RoomReconException) {
                                errorText = "${e.errorCode.name}: ${e.message}"
                            } catch (e: Exception) {
                                errorText = e.message ?: "Network error contacting reconstruction server."
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) { Text(if (isBusy) "Working…" else "Submit Scan") }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val jobId = activeJobId
                    if (isBusy && jobId != null) {
                        val token = bearerToken.trim().ifEmpty { null }
                        scope.launch(Dispatchers.IO) {
                            runCatching { client.cancelJob(serverUrl, token, jobId) }
                        }
                    }
                    onDismiss()
                },
            ) { Text(if (isBusy) "Cancel Job" else "Close", color = DialogMuted) }
        },
    )
}

@Composable
private fun NumericField(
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

/**
 * Decodes an image URI and re-encodes to JPEG so all EXIF GPS/location metadata is stripped.
 */
private fun reencodeJpegWithoutExif(context: Context, uri: Uri, maxDim: Int = 1024): ByteArray? {
    val raw = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
    val scale = maxDim.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)
    val resized = if (scale < 1f) {
        Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true)
    } else {
        raw
    }
    return ByteArrayOutputStream().use { out ->
        resized.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (resized !== raw) resized.recycle()
        raw.recycle()
        out.toByteArray()
    }
}
