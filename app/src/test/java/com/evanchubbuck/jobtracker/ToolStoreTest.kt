package com.evanchubbuck.jobtracker

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Bitmap
import kotlinx.coroutines.runBlocking
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], manifest = Config.NONE)
class ToolStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = context.getSharedPreferences("job_tools", Context.MODE_PRIVATE)
    private fun state() = ToolsState(ToolStore(context), mutableStateOf(null), mutableStateOf(false))
    private fun ToolsState.add(name: String, place: ToolPlace): Tool {
        newTool(place); draft = draft!!.copy(name = name); assertTrue(saveDraft())
        return data.tools.last()
    }

    @Test
    fun startsWithAHouseStorageUnitAndTruck() {
        assertEquals(listOf("House", "Storage unit", "Truck"), state().data.places.map { it.name })
    }

    @Test
    fun toolsAndPlacesAreSavedAndJobsAreUntouched() {
        val jobs = JobStore(context)
        jobs.saveJobs(listOf(Job(id = "job", title = "Deck", clients = listOf(Person("Ann")))))
        val before = context.getSharedPreferences("job_tracker", Context.MODE_PRIVATE).all.toMap()
        val state = state()
        state.savePlace(ToolPlace("van", "White van", PlaceKind.VEHICLE.key))
        state.newTool(state.data.places.last())
        state.draft = state.draft!!.copy(name = " Big drill ", description = "Two batteries\n\"18V\"", art = ToolArt.DRILL.key)
        assertTrue(state.saveDraft())
        state.move(setOf(state.data.tools.single().id), jobs.jobs().single().toToolPlace())

        assertEquals(state.data, state().data)
        assertEquals("Big drill", state().data.tools.single().name)
        assertEquals(listOf("job:job", "van"), state().data.tools.single().stops.map { it.placeId })
        assertEquals(before, context.getSharedPreferences("job_tracker", Context.MODE_PRIVATE).all.toMap())
    }

    @Test
    fun undoRestoresPlacesButKeepsLaterEdits() {
        val state = state()
        val (house, storage, truck) = state.data.places
        val drill = state.add("Drill", house)
        val saw = state.add("Saw", storage)
        val inTruck = state.add("Ladder", truck)
        val before = state.move(setOf(drill.id, saw.id, inTruck.id), truck)
        assertEquals(setOf(drill.id, saw.id), before.map { it.id }.toSet())
        assertEquals(3, state.toolsAt(truck.id).size)
        state.edit(state.data.tools.first { it.id == drill.id })
        state.draft = state.draft!!.copy(name = "Hammer drill")
        state.saveDraft()
        state.undoMove(before)
        assertEquals("Hammer drill", state.toolsAt(house.id).single().name)
        assertEquals(1, state.toolsAt(storage.id).single().stops.size)
        assertTrue(state.move(setOf(inTruck.id), truck).isEmpty())
    }

    @Test
    fun historyKeepsTheNewestStops() {
        val places = listOf(ToolPlace("a", "A"), ToolPlace("b", "B"))
        val tool = (0..50).fold(Tool(name = "Saw")) { tool, i -> tool.movedTo(places[i % 2], i.toLong()) }
        assertEquals(Tool.MAX_STOPS, tool.stops.size)
        assertEquals(50L, tool.stops.first().at)
        assertEquals("a", tool.placeId)
    }

    @Test
    fun unfinishedJobsArePlacesAndToolsNeverDropOutOfSight() {
        val own = listOf(ToolPlace("house", "House"))
        val jobs = listOf(Job(id = "plan", title = "Plan", priority = 0), Job(id = "active", title = "Active", priority = 1, state = Job.ACTIVE),
            Job(id = "done", title = "Done", state = Job.COMPLETED))
        assertEquals(listOf("house", "job:active", "job:plan"), movablePlaces(own, jobs).map { it.id })
        val tools = listOf(Tool().movedTo(jobs[2].toToolPlace()), Tool().movedTo(jobs[2].toToolPlace()),
            Tool().movedTo(ToolPlace("job:gone", "Old kitchen")))
        assertEquals(listOf("House", "Active", "Plan", "Done (completed)", "Old kitchen"), allPlaces(own, jobs, tools).map { it.name })
    }

    @Test
    fun onlyEmptyPlacesCanBeDeletedAndOneAlwaysStays() {
        val state = state()
        state.add("Drill", state.data.places[0])
        listOf("house", "storage", "truck").forEach(state::deletePlace)
        assertEquals(listOf("house"), state.data.places.map { it.id })
        state.deleteTool(state.data.tools.single().id)
        state.deletePlace("house")
        assertEquals(1, state.data.places.size)
    }

    private fun picture() = File(context.filesDir, "photos").apply { mkdirs() }.let { File(it, "${System.nanoTime()}.jpg") }.apply {
        outputStream().use { Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun photosAreShrunkSavedAndCleanedUp() = runBlocking {
        val state = state()
        val folder = ToolStore(context).photoDir
        val drill = state.add("Drill", state.data.places[0])
        val source = picture()
        state.edit(drill)
        state.addPhoto(source.path)
        assertFalse(source.exists())
        assertTrue(state.draftChanged)
        assertTrue(state.saveDraft())
        val first = state().data.tools.single().photo
        assertEquals(800 to 600, sampledBitmap(File(folder, first).path)!!.let { it.width to it.height })

        // Leaving without saving keeps the old photo and drops the new one.
        state.edit(state.data.tools.single())
        state.addPhoto(picture().path)
        state.closeDraft()
        assertEquals(listOf(first), folder.list()!!.toList())

        // Going back to a built-in picture removes the photo.
        state.edit(state.data.tools.single())
        state.draft = state.draft!!.copy(photo = "")
        state.saveDraft()
        assertTrue(folder.list()!!.isEmpty())

        state.edit(state.data.tools.single())
        state.addPhoto(File(context.filesDir, "photos/none.jpg").path)
        assertTrue(state.problem.isNotBlank())
        assertEquals("", state.draft!!.photo)
        state.addPhoto(picture().path)
        state.saveDraft()
        state.deleteTool(drill.id)
        assertTrue(folder.list()!!.isEmpty())
    }

    @Test
    fun toolsSavedBeforePhotosStillLoad() {
        prefs.edit().putString("data", """{"version":1,"places":[{"id":"house","name":"House","kind":"house"}],"tools":[
            {"id":"t","name":"Saw","description":"Old","art":"hand_saw","stops":[{"placeId":"house","placeName":"House","at":5}]}]}""").commit()
        assertEquals(Tool("t", "Saw", "Old", "hand_saw", listOf(ToolStop("house", "House", 5))), state().data.tools.single())
    }

    @Test
    fun damagedDataIsKeptAside() {
        prefs.edit().putString("data", "{broken").commit()
        assertEquals(3, state().data.places.size)
        assertEquals("{broken", prefs.getString("data_unreadable", null))
    }

    @Test
    fun pictureFollowsTheName() {
        mapOf("DeWalt circular saw" to ToolArt.CIRCULAR_SAW, "Hand saw" to ToolArt.HAND_SAW, "impact driver" to ToolArt.DRILL,
            "Screwdriver set" to ToolArt.SCREWDRIVER, "12ft Ladder" to ToolArt.LADDER, "Shop Vac" to ToolArt.VACUUM,
            "Thing" to ToolArt.TOOLBOX).forEach { (name, art) -> assertEquals(name, art, ToolArt.guess(name)) }
        assertEquals(ToolArt.entries.size, ToolArt.entries.map { it.key }.toSet().size)
    }
}
