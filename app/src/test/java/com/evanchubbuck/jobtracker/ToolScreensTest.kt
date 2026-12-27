package com.evanchubbuck.jobtracker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.app.Activity
import android.content.Intent
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.platform.ViewRootForTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Drives the real app from the home screen. Set TOOL_SCREENSHOTS to a folder to save pictures of each step. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "w411dp-h860dp-xhdpi")
class ToolScreensTest {
    @get:Rule(order = 0)
    val savedJobs = object : ExternalResource() {
        override fun before() = JobStore(RuntimeEnvironment.getApplication()).saveJobs(listOf(
            Job(id = "deck", title = "Miller deck", clients = listOf(Person("Ann")), state = Job.ACTIVE, address = "12 Oak St"),
            Job(id = "bath", title = "Bathroom remodel", clients = listOf(Person("Bo")), priority = 1)))
    }
    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun saved() = ToolStore(RuntimeEnvironment.getApplication()).load()
    private fun placeOf(name: String) = saved().tools.first { it.name == name }.placeId

    private fun shot(name: String) {
        val folder = System.getenv("TOOL_SCREENSHOTS") ?: return
        compose.waitForIdle()
        val image = Bitmap.createBitmap(822, 1720, Bitmap.Config.ARGB_8888)
        // Sheets and dialogs are windows of their own, drawn over the screen.
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { node ->
            val view = (node.root as ViewRootForTest).view.rootView
            val spot = IntArray(2).also(view::getLocationOnScreen)
            compose.runOnUiThread { view.draw(Canvas(image).apply { translate(spot[0].toFloat(), spot[1].toFloat()) }) }
        }
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun add(name: String, description: String = "") {
        compose.onNodeWithText("Add tool").performClick()
        compose.onNodeWithText("Name").performTextInput(name)
        if (description.isNotBlank()) compose.onNodeWithText("Description").performTextInput(description)
        shot("editor")
        compose.onNodeWithText("Add tool").performClick()
    }

    @Test
    fun addMoveUndoAndBringToAJob() {
        shot("home")
        compose.onNodeWithText("Tools (0)").performClick()
        shot("empty")
        add("Cordless drill", "DeWalt 20V, two batteries")
        add("Circular saw", "7 1/4 inch")
        add("Step ladder", "8 ft")
        assertEquals(listOf("drill", "circular_saw", "ladder"), saved().tools.map { it.art })

        // One tool: Move, then the place.
        compose.onAllNodesWithText("Move")[1].performClick()
        shot("move")
        compose.onAllNodesWithText("Truck").onLast().performClick()
        assertEquals("truck", placeOf("Cordless drill"))
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals("house", placeOf("Cordless drill"))

        // Several tools to a job.
        compose.onNodeWithText("Circular saw").performTouchInput { longClick() }
        compose.onNodeWithText("Step ladder").performClick()
        shot("select")
        compose.onNodeWithText("2 selected").assertExists()
        compose.onNodeWithText("Move").performClick()
        compose.onNodeWithText("Miller deck").performClick()
        assertEquals("job:deck", placeOf("Circular saw"))
        assertEquals("job:deck", placeOf("Step ladder"))
        assertEquals("house", placeOf("Cordless drill"))
        shot("tools")

        // From the job's page.
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("Miller deck").performClick()
        compose.onNodeWithText("Bring tools here").performScrollTo().performClick()
        compose.onNodeWithText("Cordless drill").performClick()
        shot("bring")
        compose.onNodeWithText("Bring 1 tool").performClick()
        compose.waitForIdle()
        assertEquals("job:deck", placeOf("Cordless drill"))
        shot("job")

        compose.onNodeWithText("Mark completed").performScrollTo().performClick()
        compose.onNodeWithText("3 tools still at this job", substring = true).assertExists()
        assertEquals(listOf("Miller deck", "Bathroom remodel"), JobStore(RuntimeEnvironment.getApplication()).jobs().map { it.title })
    }

    @Test
    fun cameraPhotoReplacesThePictureUntilOneIsPicked() {
        compose.onNodeWithText("Tools (0)").performClick()
        compose.onNodeWithText("Add tool").performClick()
        compose.onNodeWithText("Name").performTextInput("Miter saw")
        compose.onNodeWithText("Take photo").performScrollTo().performClick()
        val started = shadowOf(compose.activity).nextStartedActivityForResult
        assertEquals(PhotoCaptureActivity::class.java.name, started.intent.component!!.className)
        val file = File(compose.activity.filesDir, "photos").apply { mkdirs() }.let { File(it, "shot.jpg") }
        val picture = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFB08050.toInt())
            Canvas(this).drawCircle(450f, 600f, 250f, android.graphics.Paint().apply { color = 0xFFD9473D.toInt() })
        }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        compose.runOnUiThread { shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_OK,
            Intent().putExtra(PhotoCaptureActivity.PHOTO_PATH, file.path)) }
        fun seen() = compose.onAllNodesWithContentDescription("Your photo").fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) { seen() }
        shot("photo_editor")
        compose.onNodeWithText("Add tool").performClick()
        compose.waitUntil(10_000) { seen() }
        shot("photo_list")
        assertTrue(saved().tools.single().photo.isNotBlank())

        compose.onNodeWithText("Miter saw").performClick()
        compose.onNodeWithContentDescription("Hammer").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals("" to "hammer", saved().tools.single().let { it.photo to it.art })
    }

    @Test
    fun clientUpdateUsesPhotosSavedInTheJob() {
        val folder = File(compose.activity.filesDir, "photos").apply { mkdirs() }
        val paths = (1..27).map { n -> File(folder, "saved$n.jpg").also { file ->
            val picture = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(n * 13f, 0.5f, 0.8f))) }
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }.path }
        val jobs = JobStore(compose.activity)
        jobs.saveJobs(jobs.jobs().map { if (it.id == "deck") it.copy(photos = paths) else it })
        VideoStore(compose.activity).add("deck", File(compose.activity.cacheDir, "clip.mp4").apply { writeText("video") })
        val progress = ProgressStore(compose.activity)
        progress.save("deck", ProgressLog("2026-01-02", "Footings poured", 20, emptyList(), uploaded = true))
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Miller deck").performClick()
        compose.onNodeWithText("New update").performScrollTo().performClick()
        compose.onNodeWithText("Use ones saved in this job").performScrollTo().performClick()
        shot("saved_media")
        for (n in 1..26) {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(n - 1)
            if (n <= 25) compose.onNodeWithContentDescription("Saved photo $n").performClick()
            else compose.onNodeWithContentDescription("Saved photo $n").assertIsNotEnabled()
        }
        compose.onNodeWithText("Add 25").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("25 of 25").fetchSemanticsNodes().isNotEmpty() }
        shot("update")
        compose.onNodeWithText("Use ones saved in this job").assertIsNotEnabled()
        compose.onNodeWithText("Post update").performScrollTo().performClick()
        compose.waitForIdle()
        val posted = progress.logs("deck").first()
        assertEquals(25, posted.photos.size)
        assertTrue(posted.photos.all { File(it).isFile && File(it).parentFile == progress.photoDir })
        assertTrue("The job keeps its own photos", paths.all { File(it).isFile })

        compose.onNodeWithText("New update").performScrollTo().performClick()
        compose.onNodeWithText("0 of 25").assertExists()
        compose.onNodeWithText("Post update").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Both of today's updates stay", listOf(0, 25, 0), progress.logs("deck").map { it.photos.size })
        shot("updates")
        compose.onAllNodesWithText("Edit").filter(hasAnySibling(hasText("Not sent yet")))[1].performScrollTo().performClick()
        compose.onNodeWithText("25 of 25").assertExists()
        shot("update_edit")
        compose.onNodeWithText("Save and send").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(0, 25, 0), progress.logs("deck").map { it.photos.size })
        compose.onAllNodesWithText("Delete").filter(hasAnySibling(hasText("Not sent yet")))[1].performScrollTo().performClick()
        compose.onNodeWithText("Are you sure?").assertExists()
        compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(10_000) { progress.logs("deck").size == 2 }
        assertTrue(posted.photos.none { File(it).exists() } && paths.all { File(it).isFile })
    }

    @Test
    fun themesCanBePickedAndAreRemembered() {
        val tools = ToolStore(compose.activity)
        val data = tools.load()
        fun tool(id: String, name: String, note: String, place: String) = Tool(id, name, note, ToolArt.guess(name).key, listOf(ToolStop(place, place, 1)))
        tools.save(data.copy(tools = listOf(tool("1", "Cordless drill", "DeWalt 20V", "house"), tool("2", "Step ladder", "8 ft", "house"),
            tool("3", "Hammer", "Framing", "storage"), tool("4", "Level", "4 ft", "truck"))))
        compose.activityRule.scenario.recreate()
        for (choice in Appearance.entries.drop(1)) {
            compose.onNodeWithContentDescription("Open menu").performClick()
            compose.onNodeWithText("Settings").performClick()
            compose.onNodeWithText(choice.label).performScrollTo().performClick()
            compose.onNodeWithText(choice.label).assertIsSelected()
            if (choice == Appearance.OCEAN) shot("look_settings")
            assertEquals(choice, Appearance.load(compose.activity.getSharedPreferences("job_tracker_settings", android.content.Context.MODE_PRIVATE)))
            compose.onNodeWithText("\u2039 Back").performClick()
            shot("look_home_${choice.name}")
            compose.onNodeWithText("Tools (4)").performClick()
            shot("look_tools_${choice.name}")
            compose.onNodeWithText("\u2039 Back").performClick()
            if (choice == Appearance.OCEAN || choice == Appearance.DARK) {
                compose.onNodeWithText("New job").performClick()
                shot("look_editor_${choice.name}")
                compose.onNodeWithText("Save & exit").performClick()
                compose.onNodeWithText("\u2039 Back").performClick()
                compose.onNodeWithText("Miller deck").performClick()
                shot("look_job_${choice.name}")
                compose.onNodeWithText("\u2039 Back").performClick()
            }
        }
    }

    @Test
    fun editingAsksBeforeLosingChangesAndPlacesCanBeAdded() {
        compose.onNodeWithText("Tools (0)").performClick()
        add("Hammer")
        compose.onNodeWithText("Hammer").performClick()
        compose.onNodeWithText("Name").performTextReplacement("Framing hammer")
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("Leave without saving?").assertExists()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals("Framing hammer", saved().tools.single().name)

        compose.onNodeWithText("Edit places").performClick()
        shot("places")
        compose.onNodeWithText("Add place").performClick()
        compose.onNodeWithText("Name").performTextInput("White van")
        shot("place")
        compose.onNodeWithText("Save").performClick()
        assertEquals("White van", saved().places.last().name)
        compose.onNodeWithText("House").performClick()
        compose.onNodeWithText("To delete this place, move its 1 tool first.").assertExists()
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("‹ Back").performClick()
        compose.onNodeWithText("Framing hammer").performClick()
        compose.onNodeWithText("Delete tool").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        assertTrue(saved().tools.isEmpty())
    }

    @Test
    fun searchIsAlwaysThereAndAlsoWhenBringingTools() {
        compose.onNodeWithText("Tools (0)").performClick()
        add("Cordless drill", "DeWalt 20V")
        add("Step ladder", "8 ft")
        compose.onNodeWithText("Search tools").performTextInput("dewalt")
        compose.onNodeWithText("Cordless drill").assertExists()
        compose.onNodeWithText("Step ladder").assertDoesNotExist()
        shot("search")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithText("Step ladder").performTouchInput { longClick() }
        compose.onNodeWithText("Select all").performClick()
        compose.onNodeWithText("2 selected").assertExists()
        shot("select_all")
        compose.onNodeWithText("Move").performClick()
        compose.onAllNodesWithText("Truck").onLast().performClick()
        assertEquals("truck", placeOf("Cordless drill"))
        assertEquals("truck", placeOf("Step ladder"))

        compose.onNodeWithText("\u2039 Back").performClick()
        compose.onNodeWithText("Miller deck").performClick()
        compose.onNodeWithText("Bring tools here").performScrollTo().performClick()
        compose.onNodeWithText("Search tools").performTextInput("LADDER")
        compose.onNodeWithText("Cordless drill").assertDoesNotExist()
        shot("bring_search")
        compose.onNodeWithText("Step ladder").performClick()
        compose.onNodeWithText("Bring 1 tool").performClick()
        compose.waitForIdle()
        assertEquals("job:deck", placeOf("Step ladder"))
    }

    @Test
    fun jobPageShowsVideosAndExternalContractors() {
        val videos = VideoStore(compose.activity)
        val clip = File(compose.activity.cacheDir, "clip.mp4").apply { writeText("video") }
        assertTrue(videos.add("deck", clip))
        compose.onNodeWithText("Miller deck").performClick()
        compose.onNodeWithText("External contractors").performScrollTo().assertExists()
        compose.onNodeWithText("Photos and videos").performScrollTo().assertExists()
        shot("job_video")
        compose.onNodeWithText("Video 1", substring = true).performScrollTo().performClick()
        val opened = shadowOf(compose.activity).nextStartedActivity
        assertEquals(VideoPlayerActivity::class.java.name, opened.component!!.className)
        assertEquals(emptyList<String>(), JobStore(compose.activity).jobs().first { it.id == "deck" }.photos)
    }
}
