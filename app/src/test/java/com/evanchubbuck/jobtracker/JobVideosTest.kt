package com.evanchubbuck.jobtracker

import android.content.Context
import android.net.Uri
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class JobVideosTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = VideoStore(context)
    private fun clip(text: String) = File(context.cacheDir, "$text.mp4").apply { writeText(text) }
    private fun settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }

    @Test
    fun videosAreKeptPerJobAndRemovedWithTheirFiles() {
        assertTrue(store.add("a", clip("one")))
        assertTrue(store.add("a", clip("two")))
        assertTrue(store.add("b", clip("three")))
        val (one, two) = VideoStore(context).videos("a")
        assertEquals("one" to "two", File(one).readText() to File(two).readText())

        store.remove("a", store.videos("b").single()) // Another job's video is left alone.
        assertTrue(File(store.videos("b").single()).exists())
        store.remove("a", one)
        assertFalse(File(one).exists())
        assertEquals(listOf(two), store.videos("a"))
        store.delete("a")
        assertFalse(File(two).exists())
        assertEquals(1, store.folder.listFiles()!!.size)
    }

    @Test
    fun importSavesToTheJobAndClearsTheRecording() {
        JobStore(context).saveJobs(listOf(Job(id = "a", clients = listOf(Person("Ann")))))
        val recording = clip("raw")
        VideoImports.add(context, "a", Uri.fromFile(recording), recording) { _, _, output -> output.writeText("small") }
        settle()
        assertEquals("small", File(store.videos("a").single()).readText())
        assertFalse(recording.exists())
        assertTrue(VideoImports.saving.isEmpty())
        assertEquals("", VideoImports.problem)
    }

    @Test
    fun aFailedOrOrphanedImportLeavesNothingBehind() {
        JobStore(context).saveJobs(listOf(Job(id = "a", clients = listOf(Person("Ann")))))
        VideoImports.add(context, "a", Uri.EMPTY) { _, _, output -> output.writeText("half"); error("no space") }
        settle()
        assertTrue(VideoImports.problem.isNotBlank())
        VideoImports.problem = ""
        VideoImports.add(context, "gone", Uri.EMPTY) { _, _, output -> output.writeText("small") }
        settle()
        assertTrue(store.videos("a").isEmpty() && store.videos("gone").isEmpty())
        assertTrue(VideoImports.workFolder(context).listFiles()!!.isEmpty())
    }

    @Test
    fun updateVideosWaitForTheUpdateAndLongOnesAreRefused() {
        JobStore(context).saveJobs(listOf(Job(id = "a", clients = listOf(Person("Ann")))))
        val saved = "/x/abc.mp4"
        VideoImports.add(context, "a", Uri.EMPTY, forUpdate = true, name = updateCopyName(saved)) { _, _, output -> output.writeText("small") }
        settle()
        val (job, path) = VideoImports.takeReadyForUpdate().single()
        assertEquals("a" to "small", job to File(path).readText())
        assertTrue(alreadyInUpdate(saved, listOf(path)) && !alreadyInUpdate("/x/ab.mp4", listOf(path)))
        assertTrue("The job's own videos are untouched", store.videos("a").isEmpty())
        VideoImports.add(context, "a", Uri.EMPTY, forUpdate = true) { _, _, output ->
            java.io.RandomAccessFile(output, "rw").use { it.setLength(UPDATE_VIDEO_BYTES + 1) }
        }
        settle()
        assertTrue(VideoImports.problem.contains("too long"))
        VideoImports.problem = ""
        assertTrue(VideoImports.takeReadyForUpdate().isEmpty() && VideoImports.saving.isEmpty())
    }

    @Test
    fun countsReadNaturally() {
        assertEquals("0 photos", photoAndVideoCount(0, 0))
        assertEquals("1 photo, 1 video", photoAndVideoCount(1, 1))
        assertEquals("2 videos", photoAndVideoCount(0, 2))
    }

    @Test
    fun appearanceKeepsTheEarlierDarkModeChoice() {
        val prefs = context.getSharedPreferences("job_tracker_settings", Context.MODE_PRIVATE)
        assertEquals(Appearance.DARK, Appearance.load(prefs))
        prefs.edit().putBoolean("dark_mode", false).commit()
        assertEquals(Appearance.LIGHT, Appearance.load(prefs))
        Appearance.entries.forEach { it.save(prefs); assertEquals(it, Appearance.load(prefs)) }
        assertTrue(Appearance.SYSTEM.look(true).dark && !Appearance.SYSTEM.look(false).dark)
    }
}
