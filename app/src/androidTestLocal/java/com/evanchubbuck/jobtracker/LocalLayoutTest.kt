package com.evanchubbuck.jobtracker

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.evanchubbuck.jobtracker.ui.theme.JobTrackerTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Only renders in-memory jobs in the test host activity. Never opens the user's store. */
@OptIn(ExperimentalTestApi::class)
class LocalLayoutTest {
    @get:Rule val ui = createComposeRule()

    private val job = Job(id = "test", title = "Door repair", state = Job.ACTIVE,
        address = "123 Example Lane", workers = listOf(Person("Worker", "2025550190")),
        inventory = listOf(InventoryItem(name = "Steel door", price = "12500000.99")))

    private fun screen(width: Int = 320, height: Int = 480, dark: Boolean = false,
        scale: Float = 2f, content: @Composable () -> Unit) {
        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, height.dp)) then
                    DeviceConfigurationOverride.FontScale(scale) then
                    DeviceConfigurationOverride.FontWeightAdjustment(300)
            ) {
                JobTrackerTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = UiCanvas, content = content)
                }
            }
        }
    }

    @Composable
    private fun details() {
        DetailScreen(job, Modifier.fillMaxSize(), {}, {}, {}, {}, {}, true, true, {}, {}, {})
    }

    private fun layout(label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    @Test fun workerCallFitsAndHasFullTouchTarget() {
        screen { details() }
        val call = "Call 202-555-0190"
        ui.onNodeWithText(call).performScrollTo().assertIsDisplayed()
        assertFalse("Worker phone clipped", layout(call).didOverflowHeight)
        ui.onNodeWithText(call).assertHeightIsAtLeast(48.dp)
    }

    @Test fun materialNameRemainsReadableWithLargePrice() {
        screen(dark = true) { details() }
        val item = "1 × Steel door"
        ui.onNodeWithText(item).performScrollTo().assertIsDisplayed()
        assertTrue("Material name squeezed into a sliver", layout(item).lineCount <= 3)
    }

    @Test fun editButtonsIdentifyTheirSections() {
        screen { details() }
        for (section in listOf("Clients", "Job site", "Schedule", "Work details", "Materials", "Outside workers", "Photos")) {
            ui.onNodeWithContentDescription("Edit $section").assertHasClickAction()
        }
    }

    @Test fun shareOptionsCanScrollToTheLastDescription() {
        screen(height = 300) { details() }
        ui.onNodeWithText("Share job").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        val description = "Choose details to include, then preview the PDF."
        ui.onNodeWithText(description).performScrollTo()
        assertFalse(layout(description).didOverflowHeight)
    }

    @Test fun stateButtonsDoNotSplitWords() {
        screen { details() }
        for (label in listOf("Move to Planning", "Mark completed")) {
            val result = layout(label)
            assertFalse(label, result.didOverflowHeight)
            for (line in 1 until result.lineCount) {
                assertTrue("$label broke mid-word", label[result.getLineStart(line) - 1].isWhitespace())
            }
        }
    }
}
