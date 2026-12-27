package com.evanchubbuck.jobtracker

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CompanyDataTest {
    private val names = object : PhotoNames {
        override fun name(path: String) = File(path).name
        override fun path(name: String) = "/photos/$name"
    }
    private val nails = InventoryItem("Nails", "1", "", "5", "nails")
    private val job = Job(id = "job-0001", title = "Deck", clients = listOf(Person("Ann", "5550100")), address = "1 Test St",
        startDate = "2027-01-02", timeZone = "America/Chicago", inventory = listOf(nails))

    /** The job as the server last sent it, at version 1. */
    private fun linked(from: Job = job) = JobLink(SyncCategory.entries.associateWith { GroupLink(Held(1, from.group(it, names))) })
    private fun JobLink.next(group: SyncCategory, value: Any) = with(group, groups.getValue(group).copy(next = Held(2, value)))

    @Test fun everyGroupSurvivesTheTripThroughJson() {
        val full = job.copy(workers = listOf(Person("Bo", "", "Roof")), description = "Line 1\nLine 2", photos = listOf("/photos/${UUID.randomUUID()}.jpg"))
        SyncCategory.entries.forEach { group ->
            val value = full.group(group, names)
            val text = JSONObject().put("v", encodeGroup(group, value)).toString()
            assertEquals(group.name, value, decodeGroup(group, JSONObject(text).get("v")))
        }
        assertFalse(encodeGroup(SyncCategory.INVENTORY, full.group(SyncCategory.INVENTORY, names)).toString().contains("price"))
    }

    @Test fun savedStateReadsBackTheSame() {
        val state = CompanyState("https://a.test", "phone-01", "crew", CompanyAccess(false, setOf("job-0001")), 3, 9, jobs =
            mapOf("job-0001" to linked().next(SyncCategory.WORK, "New")), sharing = setOf("job-0002"), private = setOf("job-0003"),
            queue = listOf(CompanyChange("delete", "job-0004")), sent = listOf(CompanyChange("set", "job-0001", SyncCategory.COSTS, 1, mapOf("nails" to "6")),
                CompanyChange("create", "job-0002", groups = mapOf(SyncCategory.NAME to "Roof"))),
            uploads = listOf(PhotoUpload("job-0001", "a.jpg", "/a.jpg")), notSent = listOf(NotSent("job-0001", "Deck", "Why", listOf("x"), job)))
        assertEquals(state, JSONObject(state.toJson().toString()).toCompanyState())
    }

    @Test fun aNewValueGoesInWhenNothingWasEditedHere() {
        val (updated, link) = settle(job, linked().next(SyncCategory.SITE, "2 New St"), names)
        assertEquals("2 New St", updated.address)
        assertTrue(link.clashes().isEmpty())
        assertTrue(unsentGroups(updated, link, names).isEmpty())
    }

    @Test fun twoEditsToTheSameDetailWaitForAChoice() {
        val mine = job.copy(description = "Mine")
        val (kept, link) = settle(mine, linked().next(SyncCategory.WORK, "Theirs"), names)
        assertEquals("Mine", kept.description)
        assertEquals(listOf(SyncCategory.WORK), link.clashes())
        val (minePicked, after) = choose(kept, link, link.clashes(), Keep.MINE, names)
        assertEquals("Mine", minePicked.description)
        assertEquals(listOf(SyncCategory.WORK), unsentGroups(minePicked, after, names))
        assertEquals(2L, after.groups.getValue(SyncCategory.WORK).base!!.version)
        val (theirsPicked, done) = choose(kept, link, link.clashes(), Keep.THEIRS, names)
        assertEquals("Theirs", theirsPicked.description)
        assertTrue(unsentGroups(theirsPicked, done, names).isEmpty())
    }

    @Test fun anEditSurvivesWhenTheServerOnlyRenumberedTheOldValue() {
        val (kept, link) = settle(job.copy(address = "Mine"), linked().next(SyncCategory.SITE, "1 Test St"), names)
        assertEquals("Mine", kept.address)
        assertTrue(link.clashes().isEmpty())
        assertEquals(listOf(SyncCategory.SITE), unsentGroups(kept, link, names))
    }

    @Test fun materialsMergeRowByRow() {
        val mine = job.copy(inventory = listOf(nails.copy(quantity = "3"), InventoryItem("Glue", "1", "", "2", "glue")))
        val theirs = listOf(nails.copy(price = ""), InventoryItem("Boards", "9", "", "", "boards"))
        val (merged, link) = settle(mine, linked().next(SyncCategory.INVENTORY, theirs), names)
        assertEquals(mapOf("nails" to "3", "boards" to "9", "glue" to "1"), merged.inventory.associate { it.id to it.quantity })
        assertEquals("5", merged.inventory.first { it.id == "nails" }.price)
        assertTrue(link.clashes().isEmpty())
        val clash = settle(mine, linked().next(SyncCategory.INVENTORY, listOf(nails.copy(price = "", quantity = "7"))), names)
        assertEquals(listOf(SyncCategory.INVENTORY), clash.second.clashes())
        // Choosing theirs for the row both changed still keeps the row only this phone added.
        assertEquals(mapOf("nails" to "7", "glue" to "1"), choose(clash.first, clash.second, clash.second.clashes(), Keep.THEIRS, names).first.inventory.associate { it.id to it.quantity })
    }

    @Test fun aPriceForAMaterialNotHereYetIsNotAnEdit() {
        val prices = mapOf("nails" to "5", "boards" to "100")
        val (first, link) = settle(job, linked().next(SyncCategory.COSTS, prices), names)
        assertTrue(unsentGroups(first, link, names).isEmpty())
        val (second, after) = settle(first, link.next(SyncCategory.INVENTORY, listOf(nails.copy(price = ""), InventoryItem("Boards", "10", "", "", "boards"))), names)
        assertEquals("100", second.inventory.first { it.id == "boards" }.price)
        assertTrue(unsentGroups(second, after, names).isEmpty())
    }

    @Test fun hiddenDetailsAreClearedAndNeverCountAsEdits() {
        val (hidden, link) = hideGroups(job, linked(), CompanyAccess(groups = setOf(SyncCategory.NAME, SyncCategory.INVENTORY)), names)
        assertEquals("Deck", hidden.title)
        assertEquals("", hidden.address)
        assertEquals("", hidden.inventory.single().price)
        assertEquals("Nails", hidden.inventory.single().name)
        assertTrue(unsentGroups(hidden, link, names).isEmpty())
        assertEquals("Untitled job", hidden.copy(title = "").label)
    }

    @Test fun aJobTheCompanyAlreadyHadAsksOnlyIfItDiffers() {
        fun joining(from: Job) = JobLink(SyncCategory.entries.associateWith { GroupLink(null, Held(4, from.group(it, names))) }, joining = true)
        assertFalse(settle(job, joining(job), names).second.joining)
        val (kept, link) = settle(job, joining(job.copy(address = "Other", inventory = emptyList())), names)
        assertEquals(job, kept)
        assertTrue(link.joining)
        assertEquals(listOf(SyncCategory.SITE, SyncCategory.INVENTORY, SyncCategory.COSTS), link.clashes())
        val (theirs, done) = choose(kept, link, link.clashes(), Keep.THEIRS, names)
        assertEquals("Other", theirs.address)
        assertTrue(theirs.inventory.isEmpty())
        assertFalse(done.joining)
    }

    @Test fun aBlankTimeZoneIsNotAnEdit() {
        val undated = Job(id = "job-0001", clients = listOf(Person("Ann")))
        val (updated, link) = settle(undated, linked(undated).next(SyncCategory.SCHEDULE, decodeGroup(SyncCategory.SCHEDULE,
            JSONObject("""{"startDate":"","startTime":"","endDate":"","timeZone":""}"""))), names)
        assertTrue(unsentGroups(updated, link, names).isEmpty())
        assertTrue(updated.timeZone.isNotBlank())
    }

    @Test fun photoNamesComeFromTheContents() {
        val file = File.createTempFile("capture-", ".jpg").apply { writeText("same photo") }
        val copy = File.createTempFile("synced_", ".jpg").apply { writeText("same photo") }
        assertEquals(photoName(file), photoName(copy))
        assertTrue(isPhotoName(photoName(file)))
        assertEquals('8', photoName(file)[14])
        assertTrue(photoName(file)[19] in "89ab")
    }

    @Test fun onlySecureCrewLinksAreRead() {
        assertEquals("https://a.example.com" to "ABCDE23456", parseCrewLink("https://a.example.com/crew#code=ABCDE23456"))
        assertNull(parseCrewLink("http://a.example.com/crew#code=ABCDE23456"))
        assertNull(parseCrewLink("https://a.example.com@evil.test/crew#code=ABCDE23456"))
        assertNull(parseCrewLink("https://a.example.com/crew#code=SHORT"))
        assertFalse(isPhotoName("../../x.jpg"))
    }

    @Test fun pricesNeedMaterials() {
        val shown = CompanyAccess(groups = emptySet()).withGroup(SyncCategory.COSTS, true)
        assertTrue(SyncCategory.INVENTORY in shown.groups)
        assertTrue(shown.withGroup(SyncCategory.INVENTORY, false).groups.isEmpty())
        assertEquals("Your boss will get the clients and prices. They'll be hidden on this phone after you share.",
            hiddenWarning(listOf(SyncCategory.COSTS, SyncCategory.CLIENTS)))
    }

    @Test fun companyPhonesCanHaveSeveralActiveJobs() {
        val jobs = listOf(Job(id = "a", state = Job.ACTIVE), Job(id = "b"))
        assertEquals(listOf(Job.ACTIVE, Job.ACTIVE), changeJobState(jobs, "b", Job.ACTIVE, severalActive = true).map { it.state })
        assertEquals(listOf(Job.PLANNED, Job.ACTIVE), changeJobState(jobs, "b", Job.ACTIVE).map { it.state })
    }
}
