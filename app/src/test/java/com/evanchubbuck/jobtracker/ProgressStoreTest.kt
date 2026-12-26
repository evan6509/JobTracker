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
    fun sameDayReplacesAndReportsDroppedPhotos() {
        store.save("job", ProgressLog("2026-12-12", "demo", 20, listOf("/a.jpg")))
        store.save("job", ProgressLog("2026-12-13", "framing", 30, listOf("/b.jpg", "/c.jpg")))
        val dropped = store.save("job", ProgressLog("2026-12-13", "framing done", 40, listOf("/c.jpg")))
        assertEquals(listOf("/b.jpg"), dropped)
        assertEquals(listOf("2026-12-13" to 40, "2026-12-12" to 20), store.logs("job").map { it.date to it.percent })
        assertTrue(store.logs("other").isEmpty())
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
    fun photoNamesMatchTheServerAndStayTheSame() {
        val name = progressPhotoName("2026-12-13", 3, byteArrayOf(1, 2, 3))
        assertEquals("2026-12-13-3-55bc801d.jpg", name)
        assertNotEquals(name, progressPhotoName("2026-12-13", 3, byteArrayOf(1, 2, 4)))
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
