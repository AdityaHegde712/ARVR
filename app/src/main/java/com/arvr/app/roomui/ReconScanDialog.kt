package com.arvr.app.roomui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.room.RoomProposal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private val DialogInfo = Color(0xFF93C5FD)
private val DialogSuccess = Color(0xFF4ADE80)
private val DialogWarning = Color(0xFFFCD34D)

/** True when opening this draft shows the user something new and needs no explanation first. */
internal fun RoomProposal.canOpenAutomatically(): Boolean =
    rejectedPhotoIndices.isEmpty() && (proposedWalls.isNotEmpty() || proposedObstacles.isNotEmpty())

/** Scans 2–5 photos on the user's own computer, or imports a finished draft from a file. */
@Composable
fun ReconScanDialog(
    client: RoomReconClient = remember { RoomReconClient() },
    proposedCount: Int = 0,
    confirmedCount: Int = 0,
    onAcceptAllProposals: () -> Unit = {},
    onClearProposed: () -> Unit = {},
    onDismiss: () -> Unit,
    /** Returns false if the draft could not be used and the current room was kept. */
    onAcceptProposal: (RoomProposal) -> Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ReconServerStore.from(context) }
    val runner = remember(client) { ReconScanRunner(client) }

    var server by remember { mutableStateOf<ReconServerConfig?>(null) }
    var serverLoaded by remember { mutableStateOf(false) }
    var showServerSettings by remember { mutableStateOf(false) }
    var pastedJson by remember { mutableStateOf("") }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<ReconScanProgress?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var pendingProposal by remember { mutableStateOf<RoomProposal?>(null) }
    val isBusy = scanJob != null

    LaunchedEffect(store) {
        server = withContext(Dispatchers.IO) { store.load() }
        serverLoaded = true
    }

    fun openDraft(proposal: RoomProposal) {
        if (onAcceptProposal(proposal)) {
            onDismiss()
        } else {
            pendingProposal = null
            errorText = "This draft is not a usable room shape, so your current room was kept. Try different photos."
        }
    }

    fun startScan(config: ReconServerConfig) {
        errorText = null
        pendingProposal = null
        statusText = "Preparing photos…"
        scanJob = scope.launch {
            try {
                val photos = withContext(Dispatchers.IO) {
                    selectedUris.mapIndexed { index, uri ->
                        try {
                            encodePhotoForUpload(context.contentResolver, uri)
                        } catch (e: Exception) {
                            throw RoomReconException("Photo ${index + 1} could not be read. Choose a different one.", cause = e)
                        }
                    }
                }
                statusText = null
                val proposal = runner.run(config, photos, metadataJson = "{}") { progress = it }
                if (proposal.canOpenAutomatically()) openDraft(proposal) else pendingProposal = proposal
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText = reconErrorMessage(e, config.baseUrl)
            } finally {
                statusText = null
                progress = null
                scanJob = null
            }
        }
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 5),
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = uris.take(5)
            pendingProposal = null
            errorText = if (selectedUris.size < 2) "Choose at least 2 photos." else null
        }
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
                pendingProposal = RoomReconClient.strictJson.decodeFromString(RoomProposal.serializer(), text)
                errorText = null
                statusText = "Loaded proposal JSON from file."
            } catch (e: Exception) {
                errorText = "Invalid RoomProposal JSON: ${e.message}"
            }
        }
    }

    if (showServerSettings) {
        ReconServerDialog(
            initial = server,
            client = client,
            onDismiss = { showServerSettings = false },
            onSave = { config ->
                withContext(Dispatchers.IO) { store.save(config) }
                server = config
                errorText = null
                showServerSettings = false
            },
        )
        return
    }

    RoomAlertDialog(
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
                    text = "Photos are sent only to the computer below, without location data.",
                    fontSize = 12.sp,
                    color = DialogMuted,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(server?.baseUrl ?: if (serverLoaded) "No server set" else "", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(enabled = !isBusy && serverLoaded, onClick = { showServerSettings = true }) {
                        Text(if (server == null) "Set up" else "Change")
                    }
                }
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
                progress?.let { ScanProgress(it) }
                statusText?.let { Text(it, color = DialogInfo, fontSize = 12.sp) }
                errorText?.let { Text(it, color = DialogError, fontSize = 12.sp) }
                pendingProposal?.let { ProposalSummary(it) }

                if (!isBusy) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Offline Proposal Import (no server needed)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DialogText,
                    )
                    OutlinedButton(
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
                        enabled = pastedJson.isNotBlank(),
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
                                enabled = proposedCount > 0,
                                onClick = {
                                    onAcceptAllProposals()
                                    statusText = "Accepted all [Proposed] elements."
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("Accept All", fontSize = 12.sp) }
                            OutlinedButton(
                                enabled = proposedCount > 0,
                                onClick = {
                                    onClearProposed()
                                    statusText = "Cleared [Proposed] elements."
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("Clear Proposed", fontSize = 12.sp, color = DialogError) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val proposal = pendingProposal
            val config = server
            when {
                isBusy || !serverLoaded -> Unit
                proposal != null -> Button(onClick = { openDraft(proposal) }) { Text("Open Draft") }
                config == null -> Button(onClick = { showServerSettings = true }) { Text("Set Up Server") }
                else -> Button(
                    enabled = selectedUris.size in 2..5,
                    onClick = { startScan(config) },
                ) { Text(if (errorText != null && selectedUris.size >= 2) "Try Again" else "Start Scan") }
            }
        },
        dismissButton = {
            val job = scanJob
            // Cancelling the job also deletes it on the server; see ReconScanRunner.
            TextButton(onClick = { if (job != null) job.cancel() else onDismiss() }) {
                Text(if (job != null) "Cancel Scan" else "Close", color = DialogMuted)
            }
        },
    )
}

@Composable
private fun ScanProgress(progress: ReconScanProgress) {
    val label = when (progress) {
        is ReconScanProgress.Uploading -> "Uploading photos… ${(progress.fraction * 100).toInt()}%"
        ReconScanProgress.Queued -> "Waiting for the GPU…"
        is ReconScanProgress.Building -> "Building your room…"
        ReconScanProgress.Reconnecting -> "Connection lost. Reconnecting…"
        ReconScanProgress.Downloading -> "Loading the draft…"
    }
    Text(label, color = DialogInfo, fontSize = 12.sp)
    if (progress is ReconScanProgress.Uploading) {
        LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ProposalSummary(proposal: RoomProposal) {
    val isEmpty = proposal.proposedWalls.isEmpty() && proposal.proposedObstacles.isEmpty()
    Text(
        text = if (isEmpty) {
            "The scan finished but found no walls or furniture. Try photos that show more of the room."
        } else {
            "Draft ready: ${proposal.proposedWalls.size} wall(s), ${proposal.proposedObstacles.size} obstacle(s)."
        },
        color = if (isEmpty) DialogError else DialogSuccess,
        fontSize = 13.sp,
    )
    if (proposal.rejectedPhotoIndices.isNotEmpty()) {
        Text(
            text = "Not used: photo " + proposal.rejectedPhotoIndices.joinToString { "${it + 1}" } + ".",
            color = DialogMuted,
            fontSize = 12.sp,
        )
    }
}

@Composable
internal fun ReconServerDialog(
    initial: ReconServerConfig?,
    client: RoomReconClient,
    onDismiss: () -> Unit,
    onSave: suspend (ReconServerConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var token by remember { mutableStateOf(initial?.token.orEmpty()) }
    var testing by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf<ReconHealth?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun readConfig(): ReconServerConfig? = try {
        ReconServerConfig(ReconServerAddress.normalize(address), token.trim().ifEmpty { null })
    } catch (e: IllegalArgumentException) {
        health = null
        error = e.message
        null
    }

    fun edited() {
        health = null
        error = null
    }

    RoomAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan Server", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Run scripts/start_recon_server.ps1 on the computer with the GPU. " +
                        "It prints the address and token to enter here. Use the same Wi-Fi.",
                    fontSize = 12.sp,
                    color = DialogMuted,
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; edited() },
                    enabled = !testing,
                    label = { Text("Address") },
                    placeholder = { Text("192.168.1.20:8000") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it; edited() },
                    enabled = !testing,
                    label = { Text("Access token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    enabled = !testing && address.isNotBlank(),
                    onClick = {
                        edited()
                        readConfig()?.let { config ->
                            testing = true
                            scope.launch {
                                try {
                                    health = withContext(Dispatchers.IO) {
                                        client.checkHealth(config.baseUrl, config.token)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = reconErrorMessage(e, config.baseUrl)
                                } finally {
                                    testing = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (testing) "Testing…" else "Test Connection") }
                health?.let {
                    Text(describeHealth(it), color = if (it.canScan) DialogSuccess else DialogWarning, fontSize = 12.sp)
                }
                error?.let { Text(it, color = DialogError, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = !testing && address.isNotBlank(),
                onClick = {
                    readConfig()?.let { config ->
                        scope.launch {
                            try {
                                onSave(config)
                            } catch (e: IOException) {
                                error = "Could not save these settings on the phone."
                            }
                        }
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = DialogMuted) }
        },
    )
}

private val ReconHealth.canScan: Boolean get() = gpu.available && modelReady && queue.accepting

internal fun describeHealth(health: ReconHealth): String {
    val gpu = if (health.gpu.available) health.gpu.name ?: "GPU found" else "no NVIDIA GPU found"
    val note = when {
        !health.gpu.available -> " Scans will probably fail."
        !health.modelReady -> " The scan model is not installed on it yet, so scans will fail."
        !health.queue.accepting -> " It is busy with other scans right now."
        else -> " Ready to scan."
    }
    return "Connected ($gpu).$note"
}
