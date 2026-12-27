package com.evanchubbuck.jobtracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowStatFs
import java.io.File

/** Drives the real app on one phone while other made-up phones use the same server. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "w411dp-h860dp-xhdpi")
class CompanyScreensTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @get:Rule(order = 0) val company = CompanyServer()
    @get:Rule(order = 1) val saved = object : ExternalResource() {
        override fun before() {
            ShadowStatFs.registerStats(app.filesDir, 1_000_000, 900_000, 900_000)
            JobStore(app).saveJobs(listOf(job("test-deck-01", "TEST Deck"), job("test-roof-01", "TEST Roof")))
            app.getSharedPreferences("job_tracker_settings", Context.MODE_PRIVATE).edit()
                .putString("requests_server_url", company.address).putString("requests_server_key", company.password).commit()
        }
    }
    @get:Rule(order = 2) val compose = createAndroidComposeRule<MainActivity>()

    private fun job(id: String, title: String) = Job(id = id, title = title, clients = listOf(Person("Test Person", "5550100")), address = "1 Test St",
        description = "Build", inventory = listOf(InventoryItem("Boards", "10", "", "100", "boards-1")))

    private fun shot(name: String) {
        val folder = System.getenv("TOOL_SCREENSHOTS") ?: return
        compose.waitForIdle()
        val image = Bitmap.createBitmap(822, 1720, Bitmap.Config.ARGB_8888)
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { node ->
            val view = (node.root as ViewRootForTest).view.rootView
            val spot = IntArray(2).also(view::getLocationOnScreen)
            compose.runOnUiThread { view.draw(Canvas(image).apply { translate(spot[0].toFloat(), spot[1].toFloat()) }) }
        }
        File(folder, "company_$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(text: String, substring: Boolean = false) = try {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: ComposeTimeoutException) {
        shot("stuck")
        throw AssertionError("Never saw \"$text\"", e)
    }
    private fun tap(text: String) { waitFor(text); compose.onAllNodes(hasText(text) and hasClickAction()).onFirst().let { node -> runCatching { node.performScrollTo() }; node.performClick() } }
    private fun waitUntil(what: String, test: () -> Boolean) = try { compose.waitUntil(15_000, test) } catch (e: ComposeTimeoutException) { shot("stuck"); throw AssertionError(what, e) }
    private fun openCompany() {
        compose.onNodeWithContentDescription("Open menu").performClick()
        tap("Company phones")
    }
    private fun showJob(title: String) { waitFor("Your jobs"); compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(title)) }
    /** A swipe all the way across, which deletes a private job without asking. */
    private fun swipeAway(title: String) { waitFor(title); compose.onNodeWithText(title).performTouchInput { swipeLeft(startX = 300f, endX = -900f, durationMillis = 400) } }
    private fun here(title: String) = JobStore(app).jobs().single { it.title == title }

    @Test fun aBossSharesAddsAPhoneChoosesAndDeletes() {
        openCompany()
        waitFor("Set up as boss phone")
        shot("unlinked")
        tap("Set up as boss phone")
        waitFor("Share with company (2)")
        shot("share")
        compose.onNodeWithText("TEST Roof").performClick()
        tap("Share with company (1)")
        waitFor("Up to date", substring = true)
        val state = CompanyStore(app).state()
        waitUntil("Deck shared") { CompanyStore(app).state().isCompany("test-deck-01") }
        assertFalse(state.isCompany("test-roof-01"))

        tap("Add a phone")
        compose.onNodeWithText("Name").performTextInput("Crew truck")
        shot("add_phone")
        tap("Make a code")
        waitFor("Works once", substring = true)
        shot("code")
        val code = compose.onNode(SemanticsMatcher("code") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { Regex("[2-9A-Z]{5} [2-9A-Z]{5}").matches(it.text) }
        }).fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        val crew = Phone("crew")
        runBlocking { crew.sync.join(company.address, cleanCode(code)) }
        crew.run()
        assertTrue(crew.jobs.isEmpty())

        tap("‹ Back")
        waitFor("Crew truck")
        shot("linked")
        tap("Crew truck")
        shot("access")
        tap("TEST Deck")
        tap("Save")
        waitUntil("Access saved") { crew.run(); crew.jobs.size == 1 }
        assertEquals("", crew.job("TEST Deck").inventory.single().price)

        // Both change the same thing, and this phone asks.
        crew.edit("test-deck-01") { it.copy(description = "Crew wrote this") }
        crew.run()
        JobStore(app).let { store -> store.saveJobs(store.jobs().map { if (it.title == "TEST Deck") it.copy(description = "Boss wrote this") else it }) }
        tap("Choose for TEST Deck")
        waitFor("Keep mine")
        waitFor("Crew wrote this")
        shot("clash")
        tap("Keep mine")
        waitUntil("Mine sent") { crew.run(); crew.job("TEST Deck").description == "Boss wrote this" }

        // The job's own page, then deleting it everywhere.
        waitFor("Materials")
        shot("boss_job")
        tap("‹ Back")
        swipeAway("TEST Deck")
        waitFor("every phone in the company", substring = true)
        shot("delete")
        compose.onAllNodesWithText("Delete").onLast().performClick()
        waitUntil("Deleted everywhere") { crew.run(); crew.jobs.isEmpty() }
        assertEquals(listOf("TEST Roof"), JobStore(app).jobs().map { it.title })
        openCompany()
        waitFor("Deleted company jobs")
        shot("bin")
        tap("Restore")
        waitUntil("Restored") { crew.run(); crew.jobs.size == 1 }
        assertEquals("100", here("TEST Deck").inventory.single().price)
    }

    @Test fun aCrewPhoneJoinsWithACodeAndSeesWhatItMay() {
        val boss = Phone("boss").apply { add(job("test-fence-1", "TEST Fence")) }
        runBlocking { boss.sync.setUpBoss(company.address, company.password, "Boss") }
        boss.sync.share(setOf("test-fence-1")); boss.run()
        val access = CompanyAccess(jobs = setOf("test-fence-1")).withGroup(SyncCategory.CLIENTS, false)
        val (code) = runBlocking { boss.sync.boss { it.newCode("Crew", "crew", access) } }

        openCompany()
        compose.onNodeWithText("Code").performScrollTo().performTextInput(code.chunked(5).joinToString("-").lowercase())
        tap("Join with a code")
        waitFor("Keep all on this phone")
        shot("crew_share")
        tap("Keep all on this phone")
        waitFor("This is a crew phone")
        waitUntil("Fence arrives") { JobStore(app).jobs().any { it.title == "TEST Fence" } }
        shot("crew_linked")
        tap("‹ Back")
        waitFor("Only on this phone")
        showJob("TEST Fence")
        shot("crew_home")
        tap("TEST Fence")
        waitFor("Hidden by your boss")
        shot("crew_job")
        compose.onAllNodesWithText("Edit").onFirst().performClick()
        waitFor("Street address")
        tap("Clients")
        waitFor("Hidden by your boss")
        shot("crew_editor")
        tap("Close")
        waitFor("Client updates")
        tap("‹ Back")
        showJob("TEST Fence")
        swipeAway("TEST Fence")
        waitFor("Only a boss phone can delete company jobs.")
        tap("OK")
        tap("TEST Fence")

        runBlocking { boss.sync.boss { api -> api.phones().first { it.role == "crew" }.let { api.savePhone(it.copy(access = it.access.copy(canEdit = false))) } } }
        compose.mainClock.advanceTimeBy(70_000)
        waitFor("View only")
        compose.onAllNodesWithText("Edit").assertCountEquals(0)
        shot("crew_view_only")

        runBlocking { boss.sync.boss { api -> api.removePhone(api.phones().first { it.role == "crew" }.id) } }
        compose.mainClock.advanceTimeBy(70_000)
        waitUntil("Company job gone") { JobStore(app).jobs().none { it.title == "TEST Fence" } }
        assertEquals(2, JobStore(app).jobs().size)
        tap("‹ Back")
        compose.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
        waitFor("Removed from the company", substring = true)
        shot("crew_removed")
        openCompany()
        waitFor("This phone was removed from the company")
        tap("OK")
        waitUntil("Notice closed") { !CompanyStore(app).state().removed }
        waitFor("Join with a code")
    }

}
