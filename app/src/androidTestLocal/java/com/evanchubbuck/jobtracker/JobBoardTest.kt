package com.evanchubbuck.jobtracker

import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.evanchubbuck.jobtracker.ui.theme.JobTrackerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class JobBoardTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val events = CopyOnWriteArrayList<String>()

    private fun board(jobs: List<Job>, dark: Boolean, test: () -> Unit) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                JobTrackerTheme(darkTheme = dark) {
                    Surface(color = UiCanvas) {
                        HomeScreen(jobs, 1, Modifier.fillMaxSize().systemBarsPadding(),
                            onNew = { events.add("new") }, onDrafts = { events.add("drafts") },
                            onOpen = { events.add("open $it") }, onNavigate = { events.add("navigate $it") },
                            onScan = { events.add("scan") }, onSync = { events.add("sync") },
                            onReorder = { _, _ -> }, onDeleteJob = {}, onDeleteJobImmediately = {},
                            instantDeleteOnLongSwipe = false)
                    }
                }
            } }
            test()
        }
    }

    // Use accessibility actions like HistoryUiTest. Espresso 3.5 cannot inject input on API 37.
    private fun text(value: String): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.contains(value) == true) return node
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        val until = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < until) {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            find(instrumentation.uiAutomation.rootInActiveWindow)?.let { return it }
            SystemClock.sleep(100)
        }
        error("Missing board text: $value")
    }

    private fun click(value: String) {
        var node: AccessibilityNodeInfo? = text(value)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue(value, node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
        instrumentation.waitForIdleSync()
    }

    @Test fun completedJobsLeaveEmptyBoardAndAllActionsAvailable() {
        board(listOf(Job(title = "Finished", state = Job.COMPLETED)), dark = false) {
            text("No jobs planned")
            listOf("New job", "Drafts (1)", "Scan job QR", "Sync phones").forEach(::click)
            assertEquals(listOf("new", "drafts", "scan", "sync"), events)
        }
    }

    @Test fun activeCardShowsLocalDatesAndSeparatesNavigationFromOpening() {
        val active = Job(id = "a", title = "Active example", state = Job.ACTIVE, priority = 0,
            address = "123 Example Lane", startDate = "2026-12-31", endDate = "2027-01-02",
            startTime = "08:00", timeZone = "Pacific/Auckland")
        board(listOf(Job(priority = 1), active), dark = true) {
            text("1 active")
            text("1 planning")
            text("Dec 31, 2026")
            text("Jan 2, 2027")
            click("Navigate")
            click(active.title)
            assertEquals(listOf("navigate ${active.address}", "open a"), events)
        }
    }
}
