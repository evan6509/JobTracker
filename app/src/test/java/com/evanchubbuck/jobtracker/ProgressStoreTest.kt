package com.evanchubbuck.jobtracker

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ProgressStoreTest {
    private val store = ProgressStore(RuntimeEnvironment.getApplication())

    @Test
    fun updatesFromOneDayAreAllKept() {
        val first = ProgressLog("2026-12-13", "framing", 30, listOf("/b.jpg", "/c.jpg"), postedAt = 1, id = newUpdateId())
        store.save("job", first)
        assertTrue(store.save("job", ProgressLog("2026-12-13", "roof", 50, listOf("/d.jpg"), postedAt = 2, id = newUpdateId())).isEmpty())
        store.save("job", ProgressLog("2026-12-12", "demo", 20, emptyList(), postedAt = 3, id = newUpdateId()))
        assertEquals(listOf("roof", "framing", "demo"), store.logs("job").map { it.notes })
        assertEquals("Correcting one reports the photo it dropped", listOf("/b.jpg"), store.save("job", first.copy(notes = "framing done", photos = listOf("/c.jpg"))))
        assertEquals(listOf("roof", "framing done", "demo"), store.logs("job").map { it.notes })
        store.remove("job", first.id)
        assertEquals(listOf("roof", "demo"), store.logs("job").map { it.notes })
        assertTrue(store.logs("other").isEmpty())
    }

    @Test
    fun updatesSavedBeforeIdsAreKeptAndMatched() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("job_progress", 0)
        prefs.edit().putString("logs_job", """[{"date":"2026-12-13","notes":"old","percent":30,"photos":["/a.jpg"],"postedAt":5,"uploaded":true}]""").commit()
        val old = store.logs("job").single()
        assertEquals(ProgressLog("2026-12-13", "old", 30, listOf("/a.jpg"), 5, true), old)
        store.save("job", ProgressLog("2026-12-13", "new", 40, emptyList(), id = newUpdateId()))
        assertEquals(listOf("new", "old"), store.logs("job").map { it.notes })
        store.save("job", old.copy(notes = "corrected", uploaded = false))
        assertEquals("Correcting it doesn't add another", 2, store.logs("job").size)

        val updates = org.json.JSONArray("""[{"id":"abcdefgh1","date":"2026-12-13","percent":30,"notes":"old"},{"id":"d-2026-12-13-ab","date":"2026-12-13","percent":35,"notes":"x"},
            {"id":"d-2026-12-13","date":"2026-12-13","percent":30,"notes":"old"},{"id":"d-2026-12-12","date":"2026-12-12","percent":30,"notes":"old"}]""")
        assertEquals("d-2026-12-13", matchingUpdateId(updates, old))
        assertEquals("d-2026-12-13-ab", matchingUpdateId(updates, old.copy(notes = "corrected")))
        assertNull(matchingUpdateId(updates, old.copy(date = "2026-12-01")))
        val pending = store.logs("job").first { it.id.isBlank() }
        assertEquals(store.setId("job", pending, "d-2026-12-13"), store.logs("job").first { it.id == "d-2026-12-13" })
    }

    @Test
    fun onlyTheSentVersionIsMarkedUploaded() {
        val sent = ProgressLog("2026-12-13", "first", 10, emptyList(), postedAt = 1)
        store.save("job", sent)
        store.save("job", sent.copy(notes = "edited while sending", postedAt = 2))
        store.markUploaded("job", sent)
        assertFalse(store.logs("job").single().uploaded)
        store.markUploaded("job", store.logs("job").single())
        assertTrue(store.logs("job").single().uploaded)
    }

    @Test
    fun fileNamesMatchTheServerAndStayTheSame() {
        val log = ProgressLog("2026-12-13", "", 10, listOf("/a.jpg", "/b.mp4"), id = newUpdateId())
        store.save("job", log)
        val saved = store.logs("job").single()
        assertTrue(saved.names.getValue("/a.jpg").matches(Regex("2026-12-13-0-[0-9a-f]{8}\\.jpg")))
        assertTrue(saved.names.getValue("/b.mp4").matches(Regex("2026-12-13-1-[0-9a-f]{8}\\.mp4")))
        store.save("job", saved.copy(photos = listOf("/b.mp4", "/c.jpg")))
        val edited = store.logs("job").single().names
        assertEquals(saved.names["/b.mp4"], edited["/b.mp4"])
        assertEquals(setOf("/b.mp4", "/c.jpg"), edited.keys)
    }

    @Test
    fun linkTokenIsPermanentPerJob() {
        val token = store.token("job")
        assertTrue(token.matches(Regex("[A-Za-z0-9_-]{22}")))
        assertEquals(token, ProgressStore(RuntimeEnvironment.getApplication()).token("job"))
        assertNotEquals(token, store.token("other"))
        store.setLinkOn("job", true)
        store.delete("job")
        assertFalse(store.linkOn("job"))
        assertEquals(setOf(token), store.linksToClose())
        store.linkClosed(token)
        assertTrue(store.linksToClose().isEmpty())
        assertNotEquals(token, store.token("job"))
    }
}
