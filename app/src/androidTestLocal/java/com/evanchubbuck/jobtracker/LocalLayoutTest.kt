package com.evanchubbuck.jobtracker

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.evanchubbuck.jobtracker.ui.theme.JobTrackerTheme
import org.junit.Assert.assertEquals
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

    @Composable
    private fun board(jobs: List<Job>, events: MutableList<String>) {
        HomeScreen(jobs, 1, Modifier.fillMaxSize(), onNew = {}, onDrafts = {},
            onOpen = { events.add("open $it") }, onNavigate = { events.add("navigate $it") },
            onScan = {}, onSync = {}, onReorder = { from, to -> events.add("move $from $to") },
            onDeleteJob = { events.add("confirm $it") }, onDeleteJobImmediately = { error("Skipped confirmation") },
            instantDeleteOnLongSwipe = true)
    }

    @Test fun largeBoardWrapsCountsAndOpensTheLastVisibleJobByPriority() {
        val jobs = List(10_000) { i ->
            Job(id = "id$i", title = "Work $i", priority = i,
                state = if (i == 0) Job.ACTIVE else Job.PLANNED)
        }.reversed() + Job(title = "Finished", priority = -1, state = Job.COMPLETED)
        val events = mutableListOf<String>()
        screen(dark = true) { board(jobs, events) }
        assertEquals(1, layout("1 active").lineCount)
        assertEquals(1, layout("9999 planning").lineCount)
        ui.onNodeWithText("Finished").assertDoesNotExist()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(1)
        ui.onNodeWithText("Work 0").assertIsDisplayed()
        list.performScrollToIndex(10_000)
        ui.onNodeWithText("Work 9999").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("open id9999"), events)
    }

    @Test fun compactBoardKeepsDetailsAndNavigationLegibleAndIndependent() {
        val events = mutableListOf<String>()
        screen { board(listOf(job), events) }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        assertEquals(1, layout("View details").lineCount)
        ui.onNodeWithText("Navigate").performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText(job.title).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("navigate ${job.address}", "open test"), events)
    }

    @Test fun tabletCardsOfferAccessibleReorderingAndConfirmedDeletion() {
        val events = mutableListOf<String>()
        val jobs = List(3) { i -> Job(id = "$i", title = "Task $i", priority = i) }
        screen(width = 840, height = 960, scale = 1f) { board(jobs, events) }
        val middle = ui.onNodeWithText("Task 1")
        middle.performCustomAccessibilityActionWithLabel("Move up")
        middle.performCustomAccessibilityActionWithLabel("Move down")
        middle.performCustomAccessibilityActionWithLabel("Move to top")
        middle.performCustomAccessibilityActionWithLabel("Delete job")
        assertEquals(listOf("move 1 0", "move 1 2", "move 1 0", "confirm 1"), events)
    }

    @Test fun changingThemeKeepsBoardAndDetailTextReadable() {
        val dark = mutableStateOf(false)
        lateinit var colors: ColorScheme
        var planning = Color.Unspecified
        ui.setContent {
            JobTrackerTheme(darkTheme = dark.value) {
                val scheme = MaterialTheme.colorScheme
                val planningInk = planningColor()
                SideEffect { colors = scheme; planning = planningInk }
                Surface(color = UiCanvas) { details() }
            }
        }

        fun checkContrast(ink: Color, background: Color) {
            val ratio = ColorUtils.calculateContrast(ink.toArgb(), background.toArgb())
            assertTrue("Contrast $ratio for $ink on $background", ratio >= 4.5)
        }
        for (night in listOf(false, true, false)) {
            ui.runOnIdle { dark.value = night }
            ui.waitForIdle()
            assertEquals(night, colors.background.luminance() < 0.5f)
            for (background in listOf(colors.surface, colors.background)) {
                checkContrast(colors.onSurface, background)
                checkContrast(colors.onSurfaceVariant, background)
                for (status in listOf(colors.primary, planning, colors.onSurfaceVariant)) {
                    checkContrast(status, status.copy(alpha = 0.12f).compositeOver(background))
                }
            }
            checkContrast(colors.onPrimary, colors.primary)
            checkContrast(colors.onSecondaryContainer, colors.secondaryContainer)
            checkContrast(colors.onSurface, colors.surfaceContainerLow)
        }
    }
}
