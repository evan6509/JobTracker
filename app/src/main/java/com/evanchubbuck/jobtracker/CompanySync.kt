package com.evanchubbuck.jobtracker

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

private const val DAY = 86_400_000L
private const val TYPING_PAUSE = 20_000L
private const val MAX_REQUEST = 400_000

/** Sends and fetches company jobs. New values for [openJob], the job in the editor, wait until it closes, so text doesn't change while someone types. */
internal class CompanySync(context: Context, private val now: () -> Long = System::currentTimeMillis, private val openJob: () -> String = { "" }) {
    private val context = context.applicationContext
    val store = CompanyStore(this.context)
    private val names get() = store.names

    private companion object {
        val running = Mutex()
        /** Photos known to be on the server, and ones it didn't have yet. Asking again is harmless, so neither is saved. */
        val uploaded: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val missing = ConcurrentHashMap<String, Long>()
    }

    private fun api(state: CompanyState = store.state()): CompanyApi {
        val key = store.vault.load()
        if (key == null) {
            store.change { this.state = this.state.copy(relink = true) }
            throw CompanyException(RELINK)
        }
        return CompanyApi(state.server, key)
    }

    // Linking

    suspend fun setUpBoss(server: String, password: String, name: String) = link(server) { it.setUpBoss(password, name) }
    suspend fun join(server: String, code: String) = link(server) { it.join(code) }

    private suspend fun link(address: String, ask: (CompanyApi) -> JSONObject) = work {
        val server = address.trim().trimEnd('/')
        if (!isServerUrl(server)) throw CompanyException("The server address has to start with https://.")
        val before = store.state()
        if (before.linked && before.server != server) throw CompanyException("This phone is linked to another company. Leave it first.")
        // The copy comes first, so a failure here leaves both the phone and the code unused.
        if (!before.linked) store.backup.make(now())
        val reply = ask(CompanyApi(server, null))
        store.vault.save(reply.getString("key"))
        store.change {
            val fresh = if (before.linked) state else CompanyState(notSent = state.notSent, private = jobs.map { it.id }.toSet(), choosing = true)
            state = fresh.copy(server = server, phoneId = reply.getString("phoneId"), role = reply.getString("role"),
                access = if (reply.getString("role") == "boss") CompanyAccess.everything else fresh.access,
                accessVersion = 0, cursor = 0, relink = false, removed = false)
        }
    }

    /** A boss keeps the jobs as private ones. Anyone else's company jobs are deleted from the phone. */
    suspend fun leave() = work {
        val state = store.state()
        if (!state.relink) guarded { api(state).leave() }
        if (state.boss) store.change { this.state = CompanyState(notSent = this.state.notSent) } else wipe(null, false)
        store.vault.clear()
    }

    private fun wipe(reason: String?, removed: Boolean) {
        val ids = store.state().jobs.keys
        store.change {
            ids.forEach { drop(it, reason, false) }
            state = CompanyState(notSent = state.notSent, removed = removed)
        }
        val videos = VideoStore(context)
        ids.forEach(videos::delete)
        store.vault.clear()
    }

    /** Turns "removed" and "unknown key" answers into what this phone has to do about them. */
    private fun <T> guarded(sharing: Boolean = false, block: () -> T): T = try { block() } catch (e: CompanyException) {
        if (e.code == 403 && e.error == "phone_removed") {
            wipe("This phone was removed from the company.", true)
            throw CompanyException("This phone was removed from the company, so its company jobs were deleted. Your own jobs are still here.", 403, e.error)
        }
        if (e.error.isNotBlank() && (e.code == 401 || sharing && e.code == 403)) {
            store.change { state = state.copy(relink = true) }
            throw CompanyException(RELINK, e.code, e.error)
        }
        throw e
    }

    private suspend fun <T> work(block: suspend () -> T): T = withContext(Dispatchers.IO) { running.withLock { block() } }

    // Boss tools

    suspend fun <T> boss(block: (CompanyApi) -> T): T = withContext(Dispatchers.IO) { guarded { block(api()) } }

    // Refreshing

    /** Sends what's waiting, then fetches what's new. */
    suspend fun run() = work {
        val state = store.state()
        if (!state.linked || state.relink) return@work
        val api = api(state)
        store.warmNames()
        prepare()
        finishSent(api)
        for (round in 1..3) {
            sendAll(api)
            refresh(api)
            if (nextChanges().isEmpty()) break
        }
        photos(api)
    }

    private fun prepare() = store.change {
        val known = state.jobs.keys + state.sharing + state.private
        jobs.filter { it.id !in known }.forEach { job ->
            // A new job goes to the company, unless this phone would lose sight of part of it. Then the person decides.
            val share = state.canEdit && isCompanyId(job.id) && state.access.wouldHide(job, names).isEmpty()
            state = if (share) state.copy(sharing = state.sharing + job.id) else state.copy(private = state.private + job.id)
        }
        val here = jobs.map { it.id }.toSet()
        if (!here.containsAll(state.sharing)) state = state.copy(sharing = state.sharing.intersect(here))
        state.jobs.keys.forEach { if (it != openJob()) settle(it) }
    }

    private fun stillTyping(job: Job) = job.id == openJob() && now() - job.updatedAt in 0 until TYPING_PAUSE

    /** What to send next: deletes and restores in order, then new jobs, then edits. */
    private fun nextChanges(): List<CompanyChange> = store.jobs.transaction {
        val state = store.state()
        if (state.queue.isNotEmpty()) return fit(state.queue, 50)
        val jobs = store.jobs.jobs().associateBy { it.id }
        val creates = state.sharing.mapNotNull(jobs::get).filterNot(::stillTyping).map { job ->
            CompanyChange("create", job.id, groups = SyncCategory.entries.associateWith { group ->
                if (group == SyncCategory.PHOTOS && group in state.access.groups) emptyList<String>() else job.group(group, names)
            })
        }
        if (creates.isNotEmpty()) return fit(creates, 10)
        return fit(state.jobs.flatMap { (id, link) ->
            val job = jobs[id]?.takeUnless(::stillTyping) ?: return@flatMap emptyList()
            edits(job, link)
        }, 50)
    }

    private fun edits(job: Job, link: JobLink) = unsentGroups(job, link, names).mapNotNull { group ->
        val held = link.groups.getValue(group)
        val base = held.base ?: return@mapNotNull null
        if (held.next != null) return@mapNotNull null
        var value = job.group(group, names, link)
        if (group == SyncCategory.PHOTOS) {
            val there = (base.value as List<*>).toSet()
            value = (value as List<*>).filter { it in there || it in uploaded }
            if (value == base.value) return@mapNotNull null
        }
        CompanyChange("set", job.id, group, base.version, value)
    }

    private fun fit(changes: List<CompanyChange>, count: Int): List<CompanyChange> {
        var size = 0
        val fits = changes.take(count).takeWhile { size += it.toApi().toString().toByteArray().size; size <= MAX_REQUEST }
        return fits.ifEmpty { changes.take(1) }
    }

    private suspend fun sendAll(api: CompanyApi) {
        // Every pass settles something, so this only guards against a server that keeps changing its mind.
        repeat(200) {
            checkActive()
            val changes = nextChanges()
            if (changes.isEmpty()) return
            val ids = changes.map { it.id }.toSet()
            store.change { state = state.copy(sent = changes.map { it.copy(sentAt = now()) }, queue = state.queue.filterNot { it.id in ids }) }
            post(api)
        }
    }

    private suspend fun checkActive() = currentCoroutineContext().ensureActive()

    /** The last answer may have been lost. The same change ids are sent again, so nothing is applied twice. */
    private suspend fun finishSent(api: CompanyApi) {
        val sent = store.state().sent
        if (sent.isEmpty()) return
        if (now() - sent.minOf { it.sentAt } < 30 * DAY) return post(api)
        // Too old for the server to remember. The edits are still in the jobs, and are worked out again after a refresh.
        store.change {
            state = state.copy(sent = emptyList(), sharing = state.sharing + sent.filter { it.op == "create" }.map { it.jobId },
                queue = sent.filter { it.op != "create" && it.op != "set" } + state.queue)
        }
        refresh(api)
    }

    private fun post(api: CompanyApi) {
        val sent = store.state().sent
        val results = guarded(sharing = true) { api.changes(sent) }.associateBy { it.getString("changeId") }
        store.change {
            sent.forEach { change -> results[change.id]?.let { answer(change, it) } }
            state = state.copy(sent = state.sent.filterNot { it.id in results })
        }
        if (store.state().sent.isNotEmpty()) throw CompanyException("The server's answer was incomplete. The app will try again.")
    }

    private fun CompanyStore.Edit.answer(change: CompanyChange, result: JSONObject) {
        val id = change.jobId
        when (result.getString("status")) {
            "saved" -> if (change.op == "create") created(change, result.getLong("version"))
                else if (change.op == "set") saved(change, result.getLong("version"))
            "exists" -> exists(id, result.optJSONArray("groups").companyRows(), result.optJSONArray("ignored").strings().isNotEmpty())
            "conflict" -> state.jobs[id]?.let { link ->
                val group = change.group!!
                val next = Held(result.getLong("version"), decodeGroup(group, result.get("value")))
                link(id, link.with(group, GroupLink(link.groups[group]?.base, next)))
                if (id != openJob()) settle(id)
            }
            "gone" -> gone(change, result.optString("state"))
            "refused" -> refused(change, result.optString("reason"))
            else -> throw CompanyException("The server's answer wasn't understood. The app will try again.")
        }
    }

    private fun CompanyStore.Edit.saved(change: CompanyChange, version: Long) {
        val link = state.jobs[change.jobId] ?: return
        val group = change.group!!
        val next = link.groups[group]?.next?.takeIf { it.version > version }
        link(change.jobId, link.with(group, GroupLink(Held(version, change.value!!), next)))
    }

    private fun CompanyStore.Edit.created(change: CompanyChange, version: Long) {
        val id = change.jobId
        val job = job(id)
        state = state.copy(sharing = state.sharing - id, private = state.private - id)
        link(id, JobLink(change.groups.filterKeys { it in state.access.groups }.mapValues { GroupLink(Held(version, it.value)) }))
        if (SyncCategory.PHOTOS !in state.access.groups && job != null) {
            val wanted = (change.groups[SyncCategory.PHOTOS] as List<*>).toSet()
            state = state.copy(uploads = state.uploads + job.photos.mapNotNull { path ->
                names.name(path)?.takeIf { it in wanted }?.let { PhotoUpload(id, it, path) }
            })
        }
        hide(id)
    }

    /** The company already had this job, usually from an earlier Wi-Fi sync. */
    private fun CompanyStore.Edit.exists(id: String, rows: List<CompanyRow>, keepOriginal: Boolean) {
        val job = job(id)
        if (job != null && (keepOriginal || state.access.wouldHide(job, names).isNotEmpty())) keepPrivateCopy(job)
        state = state.copy(sharing = state.sharing - id, private = state.private - id)
        link(id, JobLink(rows.associate { it.group to GroupLink(null, it.held) }, joining = job != null))
        hide(id)
        if (id != openJob()) settle(id)
    }

    private fun CompanyStore.Edit.gone(change: CompanyChange, how: String) {
        val id = change.jobId
        val reason = if (how == "purged") "This job was deleted for good." else "This job was deleted by a boss."
        when (change.op) {
            "create" -> job(id)?.let {
                state = state.copy(sharing = state.sharing - id, private = state.private + id)
                notSent(it, emptyList(), "The company deleted this job, so it's only on this phone.", false)
            }
            "set" -> if (id in state.jobs) drop(id, reason, true)
            else -> state = state.copy(notSent = state.notSent + NotSent(id, "Deleted job", reason, emptyList()))
        }
    }

    private fun CompanyStore.Edit.refused(change: CompanyChange, reason: String) {
        val id = change.jobId
        val words = when (reason) {
            "view_only" -> "This phone can only view company jobs."
            "hidden_group", "not_found" -> "Your boss changed what this phone can see."
            "boss_only" -> "Only a boss phone can do that."
            "exists_hidden" -> "The company already has this job. Ask your boss to show it on this phone."
            else -> "The server couldn't save this."
        }
        val job = job(id)
        when (change.op) {
            "create" -> {
                state = state.copy(sharing = state.sharing - id, private = state.private + id)
                if (job != null) notSent(job, emptyList(), words, false)
            }
            "set" -> state.jobs[id]?.let { link ->
                if (job == null) return
                val group = change.group!!
                notSent(job, listOf(group), words, reason == "invalid")
                link.base(group)?.let { put(job.withGroup(group, it, names, link)) }
            }
            else -> state = state.copy(notSent = state.notSent + NotSent(id, job?.label ?: "Company job", words, emptyList()))
        }
    }

    private suspend fun refresh(api: CompanyApi) {
        val start = store.state()
        var after = start.cursor
        var version = start.accessVersion
        var reset = false
        val rows = mutableListOf<CompanyRow>()
        val deleted = mutableSetOf<String>()
        var pages = 0
        while (true) {
            checkActive()
            val page = guarded(sharing = true) { api.sync(after, version) }
            // The server started over, so anything read before this is out of date.
            if (page.reset) { reset = true; rows.clear(); deleted.clear() }
            rows += page.rows
            deleted += page.deleted
            after = page.cursor
            version = page.accessVersion
            if (!page.more) return store.change { received(page, reset, rows, deleted) }
            if (++pages > 1000) throw CompanyException("The server sent too much at once. The app will try again.")
        }
    }

    private fun CompanyStore.Edit.received(last: CompanyPage, reset: Boolean, rows: List<CompanyRow>, deleted: Set<String>) {
        state = state.copy(cursor = last.cursor, accessVersion = last.accessVersion, role = last.role)
        val leaving = state.queue.filter { it.op == "delete" || it.op == "purge" }.map { it.jobId }.toSet()
        // Edits to details that are now hidden can't be sent, so they're listed before they disappear.
        state.jobs.keys.forEach { id ->
            val lost = unsent(id).filter { it !in last.access.groups }
            if (lost.isNotEmpty()) job(id)?.let { notSent(it, lost, "Your boss changed what this phone can see.", false) }
        }
        state = state.copy(access = last.access)
        rows.groupBy { it.jobId }.filterKeys { isCompanyId(it) && it !in leaving }.forEach { (id, mine) ->
            if (id !in state.jobs) {
                if (job(id) != null) return@forEach exists(id, mine, false)
                link(id, JobLink())
            }
            var link = state.jobs.getValue(id)
            mine.forEach { row ->
                val held = link.groups[row.group]
                if (row.held.version > maxOf(held?.base?.version ?: -1, held?.next?.version ?: -1))
                    link = link.with(row.group, GroupLink(held?.base, row.held))
            }
            link(id, link)
        }
        deleted.filter { it in state.jobs }.forEach { drop(it, "This job was deleted by a boss.", true) }
        if (reset) {
            val seen = rows.map { it.jobId }.toSet()
            (state.jobs.keys - seen).forEach { drop(it, if (last.role == "boss") "This job was deleted by a boss." else "This phone no longer has this job.", last.role == "boss") }
        }
        state.jobs.keys.forEach { id ->
            hide(id)
            if (id != openJob()) settle(id)
        }
    }

    // Photos

    private suspend fun photos(api: CompanyApi) {
        var state = store.state()
        if (now() >= state.photosAfter) try {
            for (upload in state.uploads) {
                sendPhoto(api, upload.jobId, upload.name, upload.path)
                store.change { this.state = this.state.copy(uploads = this.state.uploads - upload) }
            }
            val waiting = state.jobs.flatMap { (id, link) ->
                val there = (link.base(SyncCategory.PHOTOS) as? List<*>)?.toSet() ?: return@flatMap emptyList()
                store.jobs.jobs().firstOrNull { it.id == id }?.photos.orEmpty().mapNotNull { path ->
                    names.name(path)?.takeIf { it !in there && it !in uploaded && File(path).isFile }?.let { PhotoUpload(id, it, path) }
                }
            }
            if (state.canEdit) waiting.forEach { if (sendPhoto(api, it.jobId, it.name, it.path)) uploaded += it.name }
        } catch (e: CompanyException) {
            val wait = when { e.code == 507 -> DAY / 4; e.error == "daily_limit" -> DAY - now() % DAY + 60_000; else -> throw e }
            store.change { this.state = this.state.copy(photosAfter = now() + wait) }
        }
        sendAll(api)
        state = store.state()
        for (job in store.jobs.jobs().filter { it.id in state.jobs }) for (path in job.photos) {
            val name = names.name(path) ?: continue
            if (File(path).isFile || now() - (missing[name] ?: 0) < 10 * 60_000) continue
            checkActive()
            try {
                val bytes = guarded { api.photo(job.id, name) }
                val part = File(path + ".part").apply { parentFile?.mkdirs(); writeBytes(bytes) }
                if (!part.renameTo(File(path))) part.delete()
                PhotoFiles.changed()
            } catch (e: CompanyException) {
                if (e.code == 404 || e.code == 403 && e.error != "phone_removed") missing[name] = now() else throw e
            }
        }
    }

    /** False when the server won't take this photo. The rest carry on. */
    private suspend fun sendPhoto(api: CompanyApi, jobId: String, name: String, path: String): Boolean {
        checkActive()
        val bytes = shrinkPhoto(path) ?: return false
        return try { guarded { api.sendPhoto(jobId, name, bytes) }; true } catch (e: CompanyException) {
            if (e.code in setOf(400, 403, 404, 413) && e.error != "phone_removed") false else throw e
        }
    }

    // Things the person does

    fun share(ids: Set<String>) = store.change {
        val mine = jobs.map { it.id }.filter { it in ids && it !in state.jobs && isCompanyId(it) }.toSet()
        state = state.copy(sharing = state.sharing + mine, private = state.private - mine, choosing = false)
    }
    fun keepHere(id: String) = store.change { if (id !in state.jobs) state = state.copy(private = state.private + id, sharing = state.sharing - id) }

    fun choose(id: String, groups: Collection<SyncCategory>, keep: Keep) = store.change {
        val job = job(id) ?: return@change
        val (updated, link) = choose(job, state.jobs[id] ?: return@change, groups, keep, names)
        put(updated)
        link(id, link)
    }

    /** Boss only. The company's bin keeps the job. Edits made just before are sent first. */
    fun delete(id: String) = store.change {
        val link = state.jobs[id]
        val last = job(id)?.let { job -> link?.let { edits(job, it) } }.orEmpty()
        drop(id, null, false)
        state = state.copy(queue = state.queue + last + CompanyChange("delete", id))
    }
    fun queue(op: String, id: String) = store.change { state = state.copy(queue = state.queue + CompanyChange(op, id)) }

    fun dismiss(entryId: String, keepCopy: Boolean) = store.change {
        val entry = state.notSent.firstOrNull { it.id == entryId } ?: return@change
        if (keepCopy) entry.job?.let(::keepPrivateCopy)
        state = state.copy(notSent = state.notSent - entry)
    }
}

internal const val RELINK = "Link this phone again. Your jobs and unsent changes are still here."

/** A JPEG of at most 1600 pixels and 2 MB. Redrawing it also leaves out the location. */
internal fun shrinkPhoto(path: String): ByteArray? {
    val bitmap = sampledBitmap(path) ?: return null
    for (quality in listOf(85, 70, 50, 30)) {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        if (bytes.size <= 2_000_000) return bytes
    }
    return null
}
