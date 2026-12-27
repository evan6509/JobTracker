package com.evanchubbuck.jobtracker

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** Runs whole phones against a real copy of the server, with made-up jobs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28])
class CompanyTrialTest {
    @get:Rule val company = CompanyServer()
    private val log get() = company.log
    private val keys get() = company.keys
    private val address get() = company.address
    private val password get() = company.password
    private var offline by company::offline
    private var loseReplyTo by company::loseReplyTo

    private fun deck(photo: String? = null) = Job(id = UUID.randomUUID().toString(), title = "TEST Deck", clients = listOf(Person("Test Person", "5550100")),
        address = "1 Test St", description = "Build", inventory = listOf(InventoryItem("Boards", "10", "", "100", "boards-1")), photos = listOfNotNull(photo))

    private fun boss(vararg jobs: Job) = Phone("boss").also { phone ->
        jobs.forEach(phone::add)
        runBlocking { phone.sync.setUpBoss(address, password, "Boss") }
        assertTrue(phone.state.sharing.isEmpty())
        phone.sync.share(jobs.map { it.id }.toSet())
        phone.run()
    }

    private fun crew(boss: Phone, access: CompanyAccess, own: Job? = null) = Phone("crew").also { phone ->
        own?.let(phone::add)
        val (code) = runBlocking { boss.sync.boss { it.newCode("Crew", "crew", access) } }
        runBlocking { phone.sync.join(address, code) }
        phone.run()
    }

    private fun access(boss: Phone, change: (CompanyAccess) -> CompanyAccess) = runBlocking {
        boss.sync.boss { api -> api.phones().first { it.role == "crew" }.let { api.savePhone(it.copy(access = change(it.access))) } }
    }

    private val sees = CompanyAccess()
    private fun seeing(vararg ids: String) = sees.copy(jobs = ids.toSet())

    @Test fun crewSeesOnlyWhatTheBossAllows() {
        val a = Phone("draw").photo(0xFF336699.toInt())
        val boss = Phone("boss").also { File(a).copyTo(File(File(it.filesDir, "photos").apply { mkdirs() }, "capture-1.jpg")) }
        val deck = deck(File(boss.filesDir, "photos/capture-1.jpg").path)
        val roof = Job(id = UUID.randomUUID().toString(), title = "TEST Roof", clients = listOf(Person("Other")))
        boss.add(deck); boss.add(roof)
        runBlocking { boss.sync.setUpBoss(address, password, "Boss") }
        boss.sync.share(setOf(deck.id, roof.id)); boss.run()
        assertEquals(1, log.count { it.startsWith("PUT") })
        val crew = crew(boss, sees, Job(id = UUID.randomUUID().toString(), title = "TEST Mine", clients = listOf(Person("Own"))))
        assertEquals(listOf("TEST Mine"), crew.jobs.map { it.title })
        assertEquals(setOf(crew.jobs.single().id), crew.state.private)

        access(boss) { it.copy(jobs = setOf(deck.id)) }
        crew.run()
        val seen = crew.job("TEST Deck")
        assertEquals("Test Person", seen.clients.single().name)
        assertEquals("", seen.inventory.single().price)
        assertTrue(File(seen.photos.single()).length() > 0)
        assertFalse(crew.jobs.any { it.title == "TEST Roof" })
        assertEquals(setOf(SyncCategory.COSTS), crew.state.hidden(deck.id))

        access(boss) { it.copy(groups = it.groups - SyncCategory.CLIENTS) }
        crew.run()
        assertEquals(listOf(Person()), crew.job("TEST Deck").clients)
        access(boss) { it.withGroup(SyncCategory.COSTS, true) }
        crew.run()
        assertEquals("100", crew.job("TEST Deck").inventory.single().price)
        assertTrue(crew.state.notSent.isEmpty())

        // Nothing new costs one small request.
        log.clear(); crew.run(); boss.run()
        assertEquals(2, log.size)
        assertEquals(deck.photos, boss.job("TEST Deck").photos)
    }

    @Test fun changingMaterialsWithoutPricesKeepsThePrices() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.edit(deck.id) { it.copy(inventory = it.inventory.map { item -> item.copy(quantity = "12") } + InventoryItem("Screws", "1", "", "", "screws-1")) }
        crew.run(); boss.run()
        assertEquals("12" to "100", boss.job("TEST Deck").inventory.first().let { it.quantity to it.price })
        boss.edit(deck.id) { it.copy(inventory = it.inventory.map { item -> if (item.id == "screws-1") item.copy(price = "3") else item }) }
        boss.run(); crew.run()
        assertEquals(listOf("", ""), crew.job("TEST Deck").inventory.map { it.price })
        assertTrue(crew.state.notSent.isEmpty())
    }

    @Test fun differentDetailsAreBothKeptAndTheSameDetailAsks() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        boss.edit(deck.id) { it.copy(address = "2 New St") }
        crew.edit(deck.id) { it.copy(description = "Crew wrote this") }
        crew.run(); boss.run(); crew.run()
        listOf(boss, crew).forEach { assertEquals("2 New St" to "Crew wrote this", it.job("TEST Deck").let { job -> job.address to job.description }) }

        offline = true
        crew.edit(deck.id) { it.copy(description = "Crew offline") }
        assertThrows(CompanyException::class.java) { crew.run() }
        offline = false
        boss.edit(deck.id) { it.copy(description = "Boss version") }
        boss.run()
        crew.restart()
        crew.run()
        assertEquals("Crew offline", crew.job("TEST Deck").description)
        assertEquals(listOf(SyncCategory.WORK), crew.state.jobs.getValue(deck.id).clashes())
        // Waiting on the choice must not send anything over and over.
        log.clear(); crew.run()
        assertEquals(1, log.size)
        crew.sync.choose(deck.id, listOf(SyncCategory.WORK), Keep.MINE)
        crew.run(); boss.run()
        assertEquals("Crew offline", boss.job("TEST Deck").description)
    }

    @Test fun aLostReplyNeverAppliesTwiceOrAsks() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.edit(deck.id) { it.copy(inventory = it.inventory + InventoryItem("Glue", "1", "", "", "glue-001"), description = "First") }
        loseReplyTo = "/changes"
        assertThrows(CompanyException::class.java) { crew.run() }
        crew.edit(deck.id) { it.copy(description = "Second") }
        crew.restart(); crew.run(); boss.run()
        assertTrue(crew.state.jobs.getValue(deck.id).clashes().isEmpty())
        assertEquals("Second", boss.job("TEST Deck").description)
        assertEquals(listOf("Boards", "Glue"), boss.job("TEST Deck").inventory.map { it.name })

        // The same for a new job.
        val fence = Job(id = UUID.randomUUID().toString(), title = "TEST Fence", clients = listOf(Person("F")))
        crew.add(fence)
        loseReplyTo = "/changes"
        assertThrows(CompanyException::class.java) { crew.run() }
        assertTrue(crew.state.isCompany(fence.id))
        crew.run(); boss.run()
        assertEquals(1, boss.jobs.count { it.title == "TEST Fence" })
        assertTrue(crew.state.notSent.isEmpty())
    }

    @Test fun materialsAddedOnBothPhonesAreKept() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        boss.edit(deck.id) { it.copy(inventory = it.inventory + InventoryItem("Paint", "1", "", "9", "paint-01")) }
        crew.edit(deck.id) { it.copy(inventory = it.inventory + InventoryItem("Tape", "2", "", "", "tape-001")) }
        boss.run(); crew.run(); boss.run()
        listOf(boss, crew).forEach { phone ->
            assertEquals(setOf("Boards", "Paint", "Tape"), phone.job("TEST Deck").inventory.map { it.name }.toSet())
            assertTrue(phone.state.jobs.getValue(deck.id).clashes().isEmpty())
        }
        assertEquals("9", boss.job("TEST Deck").inventory.first { it.name == "Paint" }.price)
    }

    @Test fun aNewCrewJobWithHiddenPricesWaitsForAYes() {
        val boss = boss()
        val crew = crew(boss, sees)
        val fence = Job(id = UUID.randomUUID().toString(), title = "TEST Fence", clients = listOf(Person("F")), inventory = listOf(InventoryItem("Posts", "4", "", "50", "posts-01")))
        crew.add(fence); crew.run()
        assertEquals(setOf(fence.id), crew.state.private)
        boss.run()
        assertTrue(boss.jobs.isEmpty())
        crew.sync.share(setOf(fence.id)); crew.run(); boss.run(); crew.run()
        assertEquals("50", boss.job("TEST Fence").inventory.single().price)
        assertEquals("", crew.job("TEST Fence").inventory.single().price)
        assertTrue(crew.state.isCompany(fence.id))
    }

    @Test fun photosHiddenFromTheirMakerStillReachTheBoss() {
        val boss = boss()
        val crew = crew(boss, sees.withGroup(SyncCategory.PHOTOS, false))
        val fence = Job(id = UUID.randomUUID().toString(), title = "TEST Fence", clients = listOf(Person("F")), photos = listOf(crew.photo(0xFF00AA00.toInt())))
        crew.add(fence)
        crew.sync.share(setOf(fence.id)); crew.run(); boss.run()
        assertTrue(File(boss.job("TEST Fence").photos.single()).length() > 0)
        assertTrue(crew.job("TEST Fence").photos.isEmpty())
        assertTrue(crew.state.uploads.isEmpty())
        assertFalse(File(fence.photos.single()).exists())
    }

    @Test fun viewOnlyPhonesCantChangeAnything() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.edit(deck.id) { it.copy(address = "Edited just before") }
        access(boss) { it.copy(canEdit = false) }
        crew.run()
        assertEquals("1 Test St", crew.job("TEST Deck").address)
        assertEquals(listOf("Job site: Edited just before"), crew.state.notSent.single().lines)
        crew.add(Job(id = UUID.randomUUID().toString(), title = "TEST Own", clients = listOf(Person("O"))))
        crew.run()
        assertEquals(1, crew.state.private.size)
        boss.run()
        assertEquals(1, boss.jobs.size)
    }

    @Test fun deletedJobsLeaveCrewPhonesAndComeBackWhenRestored() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        boss.edit(deck.id) { it.copy(description = "Last words") }
        boss.sync.delete(deck.id)
        crew.edit(deck.id) { it.copy(description = "Offline edit") }
        boss.run(); crew.run()
        assertTrue(boss.jobs.isEmpty() && crew.jobs.isEmpty())
        val lost = crew.state.notSent.single()
        assertEquals(listOf("Work details: Offline edit"), lost.lines)
        assertEquals(listOf("TEST Deck"), runBlocking { boss.sync.boss { it.bin() } }.map { it.name })

        boss.sync.queue("restore", deck.id); boss.run(); crew.run()
        assertEquals("Last words", boss.job("TEST Deck").description)
        assertEquals("100", boss.job("TEST Deck").inventory.single().price)
        assertEquals("Last words", crew.job("TEST Deck").description)
        assertTrue(crew.state.jobs.getValue(deck.id).clashes().isEmpty())

        crew.sync.dismiss(lost.id, keepCopy = true)
        assertEquals("Offline edit", crew.jobs.single { it.id in crew.state.private }.description)
        boss.sync.delete(deck.id); boss.sync.queue("purge", deck.id); boss.run()
        assertTrue(runBlocking { boss.sync.boss { it.bin() } }.isEmpty())
        assertTrue(boss.state.notSent.isEmpty())
        crew.run()
        assertEquals(1, crew.jobs.size)
    }

    @Test fun aRevokedJobLeavesAndItsEditIsListed() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.edit(deck.id) { it.copy(description = "Offline edit") }
        access(boss) { it.copy(jobs = emptySet()) }
        crew.run()
        assertTrue(crew.jobs.isEmpty())
        assertEquals(listOf("Work details: Offline edit"), crew.state.notSent.single().lines)
        assertNull(crew.state.notSent.single().job)
        boss.run()
        assertEquals("Build", boss.job("TEST Deck").description)
    }

    @Test fun aRemovedPhoneLosesCompanyJobsAndKeepsItsOwn() {
        val photo = Phone("x").photo(0xFFAA0000.toInt())
        val deck = deck()
        val boss = boss(deck)
        val own = Job(id = UUID.randomUUID().toString(), title = "TEST Mine", clients = listOf(Person("Own")))
        val crew = Phone("crew").apply {
            val file = File(File(filesDir, "photos").apply { mkdirs() }, "capture-own.jpg"); File(photo).copyTo(file)
            add(own.copy(photos = listOf(file.path)))
        }
        val (code) = runBlocking { boss.sync.boss { it.newCode("Crew", "crew", seeing(deck.id)) } }
        runBlocking { crew.sync.join(address, code) }
        crew.run()
        crew.edit(deck.id) { it.copy(description = "Never sent") }
        runBlocking { boss.sync.boss { api -> api.removePhone(api.phones().first { it.role == "crew" }.id) } }
        assertEquals("phone_removed", assertThrows(CompanyException::class.java) { crew.run() }.error)
        assertEquals(listOf("TEST Mine"), crew.jobs.map { it.title })
        assertTrue(File(crew.jobs.single().photos.single()).isFile)
        assertFalse(crew.state.linked)
        assertTrue(crew.state.removed)
        assertEquals(listOf("Work details: Never sent"), crew.state.notSent.single().lines)
        crew.run()
    }

    @Test fun aRemovedPhoneThatJoinsAgainGetsTheWholeJob() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        repeat(2) {
            runBlocking { boss.sync.boss { api -> api.removePhone(api.phones().first { it.role == "crew" }.id) } }
            assertThrows(CompanyException::class.java) { crew.run() }
            assertTrue(crew.jobs.isEmpty())
            val (code) = runBlocking { boss.sync.boss { it.newCode("Crew", "crew", seeing(deck.id)) } }
            runBlocking { crew.sync.join(address, code) }
            assertEquals(0L to 0L, crew.state.cursor.toLong() to crew.state.accessVersion.toLong())
            crew.run()
            assertEquals("Build" to "1 Test St", crew.job("TEST Deck").let { it.description to it.address })
            assertFalse(crew.state.removed)
        }
    }

    @Test fun anUnknownKeyKeepsEverythingAndLinkingAgainSendsTheEdits() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.edit(deck.id) { it.copy(description = "Kept edit") }
        val key = keys.getValue(crew)
        keys[crew] = "not-a-key"
        assertThrows(CompanyException::class.java) { crew.run() }
        assertTrue(crew.state.relink)
        assertEquals("Kept edit", crew.job("TEST Deck").description)
        keys[crew] = key
        val (code) = runBlocking { boss.sync.boss { it.newCode("Crew again", "crew", seeing(deck.id)) } }
        runBlocking { crew.sync.join(address, code) }
        crew.run(); boss.run()
        assertEquals("Kept edit", boss.job("TEST Deck").description)
    }

    @Test fun aServerFaultNeverWipesOrRelinks() {
        val deck = deck()
        val boss = boss(deck)
        val real = CompanyHttp.current
        for (code in listOf(500, 503, 403, 401)) {
            CompanyHttp.current = CompanyHttp { _, _, _, _ -> CompanyReply(code, "<html>".toByteArray()) }
            assertThrows(CompanyException::class.java) { boss.run() }
            assertEquals(1, boss.jobs.size)
            assertFalse(boss.state.relink)
        }
        CompanyHttp.current = real
        boss.run()
    }

    @Test fun theSameJobOnTwoPhonesAsksOnceIfItDiffers() {
        val deck = deck()
        val boss = boss(deck)
        val crew = Phone("crew").apply { add(deck.copy(description = "My copy", inventory = deck.inventory.map { it.copy(price = "77") })) }
        val (code) = runBlocking { boss.sync.boss { it.newCode("Crew", "crew", seeing(deck.id)) } }
        runBlocking { crew.sync.join(address, code) }
        crew.run()
        val link = crew.state.jobs.getValue(deck.id)
        assertTrue(link.joining)
        assertEquals(listOf(SyncCategory.WORK), link.clashes())
        // The version with this phone's own prices stays as a private job.
        val original = crew.jobs.single { it.id in crew.state.private }
        assertEquals("77", original.inventory.single().price)
        crew.sync.choose(deck.id, link.clashes(), Keep.MINE); crew.run(); boss.run()
        assertEquals("My copy", boss.job("TEST Deck").description)
        assertEquals("100", boss.job("TEST Deck").inventory.single().price)
    }

    @Test fun aHiddenCompanyJobStaysPrivateHere() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, sees, deck)
        crew.sync.share(setOf(deck.id)); crew.run()
        assertEquals(setOf(deck.id), crew.state.private)
        assertEquals("The company already has this job. Ask your boss to show it on this phone.", crew.state.notSent.single().reason)
        assertEquals("100", crew.jobs.single().inventory.single().price)
    }

    @Test fun theOpenJobDoesntChangeWhileTyping() {
        val deck = deck()
        val boss = boss(deck)
        val crew = crew(boss, seeing(deck.id))
        crew.open = deck.id
        crew.edit(deck.id) { it.copy(description = "Half a sent") }
        boss.edit(deck.id) { it.copy(address = "9 Moved St") }
        boss.run(); crew.run(); boss.run()
        assertEquals("1 Test St", crew.job("TEST Deck").address)
        assertEquals("Build", boss.job("TEST Deck").description)
        crew.clock = 30_000
        crew.run(); boss.run()
        assertEquals("Half a sent", boss.job("TEST Deck").description)
        crew.open = ""
        crew.run()
        assertEquals("9 Moved St" to "Half a sent", crew.job("TEST Deck").let { it.address to it.description })
    }

    @Test fun manyJobsGoUpInSmallRequestsAndAllArrive() {
        val jobs = (1..180).map { Job(id = UUID.randomUUID().toString(), title = "TEST $it", clients = listOf(Person("C$it")), description = "x".repeat(4000)) }
        val boss = boss(*jobs.toTypedArray())
        assertTrue(boss.state.sharing.isEmpty())
        val other = crew(boss, CompanyAccess(allJobs = true))
        assertEquals(180, other.jobs.size)
        assertTrue(other.jobs.all { it.description.length == 4000 })
        assertTrue(log.count { it.startsWith("GET /api/company/sync") } > 5)
    }

    @Test fun linkingCopiesEverythingFirstAndChangesNothing() {
        val phone = Phone("full")
        val photo = phone.photo(0xFF112233.toInt())
        val store = JobStore(phone)
        val saved = deck(photo)
        store.saveJobs(listOf(saved, Job(id = "old-short", title = "Old", clients = listOf(Person("O")), state = Job.COMPLETED)))
        store.saveDraft(Job(id = UUID.randomUUID().toString(), title = "Draft"))
        store.saveJobs(store.jobs() + Job(id = "binned-01", title = "Binned", clients = listOf(Person("B"))))
        store.recycle("binned-01", draft = false)
        val before = Triple(store.jobs(), store.drafts(), store.recycled())
        runBlocking { phone.sync.setUpBoss(address, password, "Boss") }
        phone.run()
        assertEquals(before, Triple(store.jobs(), store.drafts(), store.recycled()))
        val copy = phone.sync.store.backup.latest()!!
        assertArrayEquals(File(photo).readBytes(), File(copy, "photos/${File(photo).name}").readBytes())
        assertTrue(File(copy, "jobs.json").readText().contains("TEST Deck"))

        phone.sync.share(setOf(saved.id)); phone.run()
        phone.sync.delete(saved.id); phone.run()
        assertFalse(File(photo).exists())
        assertEquals(1, phone.sync.store.backup.restoreMissing())
        assertEquals(saved.photos, phone.job("TEST Deck").photos)
        assertTrue(File(photo).isFile)
    }

    @Test fun aWrongPasswordOrCodeLeavesThePhoneAsItWas() {
        val phone = Phone("p").apply { add(deck()) }
        val before = phone.jobs
        assertThrows(CompanyException::class.java) { runBlocking { phone.sync.setUpBoss(address, "wrong-password-000000", "Boss") } }
        assertThrows(CompanyException::class.java) { runBlocking { phone.sync.join(address, "ABCDE23456") } }
        assertFalse(phone.state.linked)
        assertEquals(before, phone.jobs)
    }

    @Test fun leavingKeepsABossesJobsAndClearsACrewPhone() {
        val deck = deck()
        val boss = boss(deck)
        val (code) = runBlocking { boss.sync.boss { it.newCode("Second boss", "boss", CompanyAccess.everything) } }
        val second = Phone("boss2")
        runBlocking { second.sync.join(address, code) }
        second.run()
        assertEquals("100", second.job("TEST Deck").inventory.single().price)
        val crew = crew(boss, seeing(deck.id))
        runBlocking { crew.sync.leave(); second.sync.leave() }
        assertTrue(crew.jobs.isEmpty())
        assertEquals("TEST Deck", second.jobs.single().title)
        assertEquals("last_boss", assertThrows(CompanyException::class.java) { runBlocking { boss.sync.leave() } }.error)
        assertTrue(boss.state.linked)
    }
}
