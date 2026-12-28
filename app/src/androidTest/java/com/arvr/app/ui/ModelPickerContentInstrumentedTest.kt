package com.arvr.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.ModelCredit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelPickerContentInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun showsAnEmptyMessageAndKeepsDismissAvailable() {
        var dismissed = false
        composeRule.setContent {
            ModelPickerSheet(ModelPickerState(emptyList()), onDismiss = { dismissed = true })
        }

        composeRule.onNodeWithText("No furniture models available.").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_dismiss").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun formatsAssetNamesAndPreservesSuppliedLabels() {
        val state = ModelPickerState(
            listOf(
                model("glam_velvet_sofa", "Glam_velvet_sofa"),
                model("chair", "CH24 Wishbone Chair"),
            ),
        )
        composeRule.setContent { ModelPickerSheet(state, onDismiss = {}) }

        composeRule.onNodeWithText("Glam Velvet Sofa").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("CH24 Wishbone Chair").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals("glam_velvet_sofa", state.selectedId) }
    }

    @Test
    fun scrollsToTheLastModelWithTheDismissActionStillVisible() {
        val state = ModelPickerState((1..16).map { model("model_$it", "Model $it") })
        composeRule.setContent {
            Box(Modifier.height(220.dp)) {
                ModelPickerSheet(state, onDismiss = {})
            }
        }

        composeRule.onNodeWithTag("picker_dismiss").assertIsDisplayed()
        composeRule.onNodeWithText("Model 16").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("picker_dismiss").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("model_16", state.selectedId)
            assertTrue(state.placementMode)
        }
    }

    @Test
    fun reportsThePickAndShowsCreditLoadingAndError() {
        val state = ModelPickerState(listOf(model("pouf", "Silk Pouf"), model("vase", "Vase")))
        val picked = mutableListOf<String>()
        composeRule.setContent {
            ModelPickerSheet(
                state = state,
                onDismiss = {},
                onSelect = { picked += it },
                credits = mapOf("pouf" to ModelCredit("Credit line", "https://example.invalid/licence")),
                loadingId = "vase",
                errorMessage = "Could not load",
            )
        }

        composeRule.onNodeWithText("Credit line · Licence").assertIsDisplayed()
        composeRule.onNodeWithText("Loading…").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_error").assertIsDisplayed()
        composeRule.onNodeWithText("Silk Pouf").performClick()
        composeRule.runOnIdle { assertEquals(listOf("pouf"), picked) }
    }

    private fun model(id: String, name: String) =
        FurnitureModel(id, name, "models/$id.glb", "furniture", 1f, 0f)
}
