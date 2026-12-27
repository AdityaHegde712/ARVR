package com.arvr.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.ModelCredit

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
 * @param credits licence credits by model id, shown under the model's name.
 * @param thumbnails drawable ids by model id; a model without one gets a blank tile.
 */
@Composable
fun ModelPickerSheet(
    state: ModelPickerState,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit = {},
    credits: Map<String, ModelCredit> = emptyMap(),
    thumbnails: Map<String, Int> = emptyMap(),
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
                        thumbnail = thumbnails[model.id],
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
private fun ModelRow(
    label: String,
    credit: ModelCredit?,
    thumbnail: Int?,
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !isLoading, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelThumbnail(thumbnail)
        Column {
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
                    text = credit.withLicenceLink(),
                    color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private fun ModelCredit.withLicenceLink() = buildAnnotatedString {
    append("$attribution · ")
    val style = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    withLink(LinkAnnotation.Url(licenseUrl, style)) { append("Licence") }
}

@Composable
private fun ModelThumbnail(drawable: Int?) {
    val tile = Modifier
        .size(56.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(Color.White.copy(alpha = 0.15f))
    if (drawable == null) {
        Box(tile)
        return
    }
    // The label beside it already names the model for screen readers.
    Image(painter = painterResource(drawable), contentDescription = null, modifier = tile)
}

private val snakeCaseModelId = Regex("[A-Za-z0-9]+(?:_[A-Za-z0-9]+)+")

private fun FurnitureModel.pickerLabel(): String {
    if (!name.equals(id, ignoreCase = true) || !snakeCaseModelId.matches(name)) return name
    return name.split('_').joinToString(" ") { word ->
        word.replaceFirstChar { it.titlecase() }
    }
}
