package com.evanchubbuck.jobtracker

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EstimateRequestsTest {
    private val request = EstimateRequest("1", 5, "Pat Doe", "+1 (219) 555-0100", "pat@example.com", "1 Main St", "Deck", "Flexible", "12x16 deck")

    @Test
    fun readsTheServersList() {
        val json = """{"estimates":[{"id":"1","receivedAt":5,"name":"Pat Doe","phone":"+1 (219) 555-0100","email":"pat@example.com",
            "address":"1 Main St","project":"Deck","timing":"Flexible","details":"12x16 deck"}]}"""
        assertEquals(listOf(request), parseEstimates(json))
        assertTrue(parseEstimates("{}").isEmpty())
    }

    @Test
    fun onlyNewRequestsNotifyOldestFirst() {
        val list = listOf(request.copy(id = "3", receivedAt = 9), request.copy(id = "2", receivedAt = 7), request)
        assertEquals(listOf("2", "3"), unseen(list, 5).map { it.id })
        assertTrue(unseen(list, 9).isEmpty())
    }

    @Test
    fun draftKeepsEveryAnswerAndCanBeFinished() {
        val job = request.toDraftJob()
        assertEquals("Deck, Pat Doe", job.title)
        assertEquals(listOf(Person("Pat Doe", "2195550100")), job.clients)
        assertEquals("1 Main St", job.address)
        assertEquals("12x16 deck\nTiming: Flexible\nEmail: pat@example.com", job.description)
        assertNull(validationError(job))
    }

    @Test
    fun unusualPhoneMovesToTheDescription() {
        val job = request.copy(phone = "219-555-0100 ext 12", email = "").toDraftJob()
        assertEquals("", job.clients.single().phone)
        assertTrue(job.description.endsWith("Phone: 219-555-0100 ext 12"))
        assertNull(validationError(job))
    }
}
