package com.arvr.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.arvr.app.model.FurnitureModel

class ModelPickerState(models: List<FurnitureModel>) {
    val models: List<FurnitureModel> = models
    var selectedId: String? = null
        private set
    var placementMode: Boolean = false
        private set

    fun select(id: String): Boolean {
        val model = models.find { it.id == id } ?: return false
        selectedId = model.id
        placementMode = true
        return true
    }

    fun dismiss() {
        selectedId = null
        placementMode = false
    }
}

/**
 * @param onSelect called with the model id after [state] has recorded the pick.
 * @param credits licence credit lines by model id, shown under the model's name.
 */
@Composable
fun ModelPickerSheet(
    state: ModelPickerState,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit = {},
    credits: Map<String, String> = emptyMap(),
    loadingId: String? = null,
    errorMessage: String? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = Color(0xFFFF8A80),
                modifier = Modifier.testTag("picker_error").padding(8.dp),
            )
        }
        if (state.models.isEmpty()) {
            Text(
                text = "No furniture models available.",
                color = Color.White,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                state.models.forEach { model ->
                    ModelRow(
                        label = model.pickerLabel(),
                        credit = credits[model.id],
                        isLoading = model.id == loadingId,
                        onClick = { if (state.select(model.id)) onSelect(model.id) },
                    )
                }
            }
        }
        Text(
            text = "Dismiss",
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier
                .testTag("picker_dismiss")
                .clickable(role = Role.Button, onClick = onDismiss)
                .padding(8.dp),
        )
    }
}

@Composable
private fun ModelRow(label: String, credit: String?, isLoading: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isLoading, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        Text(text = label, color = Color.White)
        if (isLoading) {
            Text(
                text = "Loading…",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (credit != null) {
            Text(
                text = credit,
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

private val snakeCaseModelId = Regex("[A-Za-z0-9]+(?:_[A-Za-z0-9]+)+")

private fun FurnitureModel.pickerLabel(): String {
    if (!name.equals(id, ignoreCase = true) || !snakeCaseModelId.matches(name)) return name
    return name.split('_').joinToString(" ") { word ->
        word.replaceFirstChar { it.titlecase() }
    }
}
