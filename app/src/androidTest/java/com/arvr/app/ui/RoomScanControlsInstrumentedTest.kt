package com.arvr.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomScanControlsInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun keepsScanDisabledUntilTheDepthModelIsReady() {
        val readiness = mutableStateOf(DepthModelReadiness.Waiting)
        var clickCount = 0
        composeRule.setContent {
            Column {
                if (readiness.value == DepthModelReadiness.Loading) DepthModelLoadingOverlay()
                RoomScanButton(readiness.value, scanning = false, hasKeyframe = false) { clickCount++ }
            }
        }

        val scan = composeRule.onNodeWithTag("scan_room_button")
        scan.assertIsNotEnabled()
        composeRule.runOnIdle { readiness.value = DepthModelReadiness.Loading }
        composeRule.onNodeWithText("Loading the depth model…").assertIsDisplayed()
        scan.assertIsNotEnabled()
        composeRule.runOnIdle { readiness.value = DepthModelReadiness.Ready }
        composeRule.onNodeWithText("Loading the depth model…").assertDoesNotExist()
        scan.assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1, clickCount) }
    }

    @Test
    fun showsAnUnavailableScanControlWhenLoadingFails() {
        composeRule.setContent {
            RoomScanButton(DepthModelReadiness.Unavailable, scanning = false, hasKeyframe = false) {}
        }

        composeRule.onNodeWithText("Depth unavailable").assertIsDisplayed().assertIsNotEnabled()
    }
}
