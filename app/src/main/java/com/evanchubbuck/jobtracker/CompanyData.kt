package com.evanchubbuck.jobtracker

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// The rules for sharing jobs with a company, with no storage or network. Names follow notes/company-link-api.md.

internal const val COMPANY_PHOTO_PREFIX = "company_"
private val ID = Regex("[A-Za-z0-9_-]{8,64}")
private val PHOTO_NAME = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\.jpg")
internal fun isCompanyId(id: String) = ID.matches(id)
internal fun isPhotoName(name: String) = PHOTO_NAME.matches(name)

/** What one phone may see and do. */
internal data class CompanyAccess(
    val allJobs: Boolean = false, val jobs: Set<String> = emptySet(),
    val groups: Set<SyncCategory> = SyncCategory.jobDefaults, val canEdit: Boolean = true
) {
    /** Prices sit on materials, so one can't be shown without the other. */
    fun withGroup(group: SyncCategory, on: Boolean): CompanyAccess {
        var next = if (on) groups + group else groups - group
        if (group == SyncCategory.COSTS && on) next = next + SyncCategory.INVENTORY
        if (group == SyncCategory.INVENTORY && !on) next = next - SyncCategory.COSTS
        return copy(groups = next)
    }

    companion object {
        val everything = CompanyAccess(allJobs = true, groups = SyncCategory.entries.toSet())
    }
}

internal fun CompanyAccess.toJson() = JSONObject().put("allJobs", allJobs).put("jobs", JSONArray(jobs.toList()))
    .put("groups", JSONArray(groups.map { it.name })).put("canEdit", canEdit)

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
internal fun groupNamed(name: String) = SyncCategory.entries.firstOrNull { it.name == name }

internal fun JSONObject.toCompanyAccess() = CompanyAccess(getBoolean("allJobs"), optJSONArray("jobs").strings().toSet(),
    getJSONArray("groups").strings().mapNotNull(::groupNamed).toSet(), getBoolean("canEdit"))

// Values. In memory a group is a String, List or Map that can be compared with ==.

private fun List<Person>.used() = filter { it.name.isNotBlank() || it.phone.isNotBlank() || it.work.isNotBlank() }

internal fun encodeGroup(group: SyncCategory, value: Any): Any = when (group) {
    SyncCategory.NAME, SyncCategory.STATUS, SyncCategory.SITE, SyncCategory.WORK -> value
    SyncCategory.CLIENTS, SyncCategory.WORKERS -> JSONArray().apply {
        (value as List<*>).forEach { (it as Person); put(JSONObject().put("name", it.name).put("phone", it.phone).put("work", it.work)) }
    }
    SyncCategory.SCHEDULE -> (value as List<*>).let {
        JSONObject().put("startDate", it[0]).put("startTime", it[1]).put("endDate", it[2]).put("timeZone", it[3])
    }
    SyncCategory.INVENTORY -> JSONArray().apply {
        (value as List<*>).forEach { (it as InventoryItem)
            put(JSONObject().put("id", it.id).put("name", it.name).put("quantity", it.quantity).put("notes", it.notes)) }
    }
    SyncCategory.PHOTOS -> JSONArray(value as List<*>)
    SyncCategory.COSTS -> JSONObject().apply { (value as Map<*, *>).forEach { (id, price) -> put(id as String, price) } }
}

internal fun decodeGroup(group: SyncCategory, json: Any): Any = when (group) {
    SyncCategory.STATUS -> (json as String).let { if (it == Job.ACTIVE || it == Job.COMPLETED) it else Job.PLANNED }
    SyncCategory.NAME, SyncCategory.SITE, SyncCategory.WORK -> json as String
    SyncCategory.CLIENTS, SyncCategory.WORKERS -> (json as JSONArray).objects()
        .map { Person(it.optString("name"), it.optString("phone"), it.optString("work")) }.used()
    SyncCategory.SCHEDULE -> (json as JSONObject).let {
        scheduleValue(it.optString("startDate"), it.optString("startTime"), it.optString("endDate"), it.optString("timeZone"))
    }
    SyncCategory.INVENTORY -> (json as JSONArray).objects()
        .map { InventoryItem(it.optString("name"), it.optString("quantity"), it.optString("notes"), "", it.getString("id")) }.distinctBy { it.id }
    SyncCategory.PHOTOS -> (json as JSONArray).strings().filter(::isPhotoName).distinct()
    SyncCategory.COSTS -> (json as JSONObject).let { prices ->
        prices.keys().asSequence().associateWith { prices.getString(it) }.filterValues { it.isNotBlank() }
    }
}

/** The time zone only matters once there is a date, and each phone fills in its own until then. */
private fun scheduleValue(startDate: String, startTime: String, endDate: String, zone: String) =
    listOf(startDate, startTime, endDate, if (startDate.isBlank()) "" else zone)

internal fun isBlankGroup(group: SyncCategory, value: Any) = when (value) {
    is String -> value.isBlank() || group == SyncCategory.STATUS
    is Map<*, *> -> value.isEmpty()
    is List<*> -> if (group == SyncCategory.SCHEDULE) (value[0] as String).isBlank() else value.isEmpty()
    else -> false
}

/** Turns a photo's path into its shared name and back. */
internal interface PhotoNames {
    fun name(path: String): String?
    fun path(name: String): String
}

internal data class Held(val version: Long, val value: Any)
/** [base] is the last server value this phone's copy started from. [next] is a newer one that couldn't go in yet. */
internal data class GroupLink(val base: Held? = null, val next: Held? = null)
/** [joining]: the job was on this phone before it was linked, and still has differences nobody has decided on. */
internal data class JobLink(val groups: Map<SyncCategory, GroupLink> = emptyMap(), val joining: Boolean = false) {
    fun base(group: SyncCategory) = groups[group]?.base?.value
    fun with(group: SyncCategory, link: GroupLink) = copy(groups = groups + (group to link))
}

@Suppress("UNCHECKED_CAST")
internal fun JobLink?.basePrices() = this?.base(SyncCategory.COSTS) as Map<String, String>? ?: emptyMap()

internal fun Job.group(group: SyncCategory, names: PhotoNames, link: JobLink? = null): Any = when (group) {
    SyncCategory.NAME -> title
    SyncCategory.STATUS -> state
    SyncCategory.CLIENTS -> clients.used()
    SyncCategory.WORKERS -> workers.used()
    SyncCategory.SITE -> address
    SyncCategory.SCHEDULE -> scheduleValue(startDate, startTime, endDate, timeZone)
    SyncCategory.WORK -> description
    SyncCategory.INVENTORY -> inventory.map { it.copy(price = "") }
    SyncCategory.PHOTOS -> photos.mapNotNull(names::name).distinct()
    // A price whose material isn't on this phone yet isn't a price somebody removed.
    SyncCategory.COSTS -> inventory.map { it.id }.toSet().let { here ->
        link.basePrices().filterKeys { it !in here } + inventory.filter { it.price.isNotBlank() }.associate { it.id to it.price }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Job.withGroup(group: SyncCategory, value: Any, names: PhotoNames, link: JobLink? = null): Job = when (group) {
    SyncCategory.NAME -> copy(title = value as String)
    SyncCategory.STATUS -> copy(state = value as String)
    SyncCategory.CLIENTS -> copy(clients = (value as List<Person>).ifEmpty { listOf(Person()) })
    SyncCategory.WORKERS -> copy(workers = value as List<Person>)
    SyncCategory.SITE -> copy(address = value as String)
    SyncCategory.SCHEDULE -> (value as List<String>).let {
        copy(startDate = it[0], startTime = it[1], endDate = it[2], timeZone = it[3].ifBlank { java.util.TimeZone.getDefault().id })
    }
    SyncCategory.WORK -> copy(description = value as String)
    SyncCategory.INVENTORY -> {
        val prices = link.basePrices() + inventory.associate { it.id to it.price }
        copy(inventory = (value as List<InventoryItem>).map { it.copy(price = prices[it.id].orEmpty()) })
    }
    SyncCategory.PHOTOS -> photos.mapNotNull { path -> names.name(path)?.let { it to path } }.toMap().let { here ->
        copy(photos = (value as List<String>).map { here[it] ?: names.path(it) })
    }
    SyncCategory.COSTS -> (value as Map<String, String>).let { prices -> copy(inventory = inventory.map { it.copy(price = prices[it.id].orEmpty()) }) }
}

internal fun blankGroup(group: SyncCategory): Any = when (group) {
    SyncCategory.NAME, SyncCategory.SITE, SyncCategory.WORK -> ""
    SyncCategory.STATUS -> Job.PLANNED
    SyncCategory.SCHEDULE -> listOf("", "", "", "")
    SyncCategory.CLIENTS, SyncCategory.WORKERS, SyncCategory.INVENTORY, SyncCategory.PHOTOS -> emptyList<Any>()
    SyncCategory.COSTS -> emptyMap<String, String>()
}

internal enum class Keep { MINE, THEIRS }

/** Joins two edits row by row. Null when the same row changed on both sides and [keep] doesn't say which wins. */
private fun <T> mergeRows(base: Map<String, T>, mine: Map<String, T>, theirs: Map<String, T>, keep: Keep?): Map<String, T>? {
    val result = linkedMapOf<String, T>()
    for (id in theirs.keys + mine.keys) {
        val row = when {
            mine[id] == base[id] || mine[id] == theirs[id] -> theirs[id]
            theirs[id] == base[id] -> mine[id]
            else -> when (keep ?: return null) { Keep.MINE -> mine[id]; Keep.THEIRS -> theirs[id] }
        }
        if (row != null) result[id] = row
    }
    return result
}

/** Null means the person has to choose. */
@Suppress("UNCHECKED_CAST")
internal fun mergeGroup(group: SyncCategory, base: Any, mine: Any, theirs: Any, keep: Keep? = null): Any? = when {
    mine == theirs || mine == base -> theirs
    theirs == base -> mine
    group == SyncCategory.INVENTORY -> {
        fun rows(value: Any) = (value as List<InventoryItem>).associateBy { it.id }
        mergeRows(rows(base), rows(mine), rows(theirs), keep)?.values?.toList()
    }
    group == SyncCategory.COSTS -> mergeRows(base as Map<String, String>, mine as Map<String, String>, theirs as Map<String, String>, keep)
    group == SyncCategory.PHOTOS -> {
        fun rows(value: Any) = (value as List<String>).associateWith { it }
        mergeRows(rows(base), rows(mine), rows(theirs), keep)?.values?.toList()
    }
    keep == Keep.MINE -> mine
    keep == Keep.THEIRS -> theirs
    else -> null
}

/** Puts waiting server values into the job wherever that can't replace somebody's edit. */
internal fun settle(job: Job, link: JobLink, names: PhotoNames): Pair<Job, JobLink> {
    var current = job
    var links = link
    for (group in SyncCategory.entries) {
        val held = links.groups[group] ?: continue
        val next = held.next ?: continue
        val mine = current.group(group, names, links)
        val merged = when {
            mine == next.value -> mine
            held.base == null -> if (links.joining) null else next.value
            else -> mergeGroup(group, held.base.value, mine, next.value)
        } ?: continue
        links = links.with(group, GroupLink(next))
        if (merged != mine) current = current.withGroup(group, merged, names, links)
    }
    if (links.joining && links.groups.values.none { it.next != null }) links = links.copy(joining = false)
    return current to links
}

/** Groups where the person has to pick between two versions. */
internal fun JobLink.clashes() = groups.filterValues { it.next != null }.keys.sorted()

/** Settles the listed clashes the way the person chose. Theirs goes in; mine stays, and is sent as a newer edit. */
internal fun choose(job: Job, link: JobLink, groups: Collection<SyncCategory>, keep: Keep, names: PhotoNames): Pair<Job, JobLink> {
    var current = job
    var links = link
    for (group in groups.sorted()) {
        val held = links.groups[group] ?: continue
        val next = held.next ?: continue
        val mine = current.group(group, names, links)
        val chosen = if (held.base == null) (if (keep == Keep.MINE) mine else next.value)
            else mergeGroup(group, held.base.value, mine, next.value, keep) ?: mine
        links = links.with(group, GroupLink(next))
        if (chosen != mine) current = current.withGroup(group, chosen, names, links)
    }
    return settle(current, links, names)
}

/** Edits on this phone that the server doesn't have. */
internal fun unsentGroups(job: Job, link: JobLink, names: PhotoNames): List<SyncCategory> =
    SyncCategory.entries.filter { group -> link.groups[group]?.base.let { it != null && it.value != job.group(group, names, link) } }

/** Clears what this phone may no longer see. */
internal fun hideGroups(job: Job, link: JobLink, access: CompanyAccess, names: PhotoNames): Pair<Job, JobLink> {
    val hidden = SyncCategory.entries.filter { it !in access.groups }
    val links = link.copy(groups = link.groups - hidden.toSet())
    return hidden.reversed().fold(job) { current, group -> current.withGroup(group, blankGroup(group), names, links) } to links
}

/** Details in [job] that this phone couldn't see again after sharing it. */
internal fun CompanyAccess.wouldHide(job: Job, names: PhotoNames) =
    SyncCategory.entries.filter { it !in groups && !isBlankGroup(it, job.group(it, names)) }

/** A group in words, for showing two versions side by side. */
internal fun describeGroup(group: SyncCategory, value: Any, itemNames: Map<String, String> = emptyMap()): String = when (group) {
    SyncCategory.CLIENTS, SyncCategory.WORKERS -> (value as List<*>).joinToString("\n") { (it as Person)
        listOf(it.name, displayPhone(it.phone), it.work).filter(String::isNotBlank).joinToString(", ") }
    SyncCategory.SCHEDULE -> (value as List<*>).map { it as String }.let {
        if (it[0].isBlank()) "" else scheduleSummary(Job(startDate = it[0], startTime = it[1], endDate = it[2], timeZone = it[3].ifBlank { "UTC" }))
    }
    SyncCategory.INVENTORY -> (value as List<*>).joinToString("\n") { (it as InventoryItem)
        "${it.quantity.ifBlank { "1" }} × ${it.name}" + if (it.notes.isBlank()) "" else ", ${it.notes}" }
    SyncCategory.COSTS -> (value as Map<*, *>).entries.joinToString("\n") { "${itemNames[it.key] ?: "Item"}: ${displayMaterialPrice(it.value as String)}" }
    SyncCategory.PHOTOS -> (value as List<*>).size.let { if (it == 0) "" else if (it == 1) "1 photo" else "$it photos" }
    else -> value as String
}.ifBlank { "Empty" }

// What is waiting to go to the server.

internal data class CompanyChange(
    val op: String, val jobId: String, val group: SyncCategory? = null, val base: Long = 0, val value: Any? = null,
    val groups: Map<SyncCategory, Any> = emptyMap(), val id: String = UUID.randomUUID().toString(), val sentAt: Long = 0
) {
    fun toApi() = JSONObject().put("changeId", id).put("op", op).put("jobId", jobId).apply {
        if (group != null) put("group", group.name).put("base", base).put("value", encodeGroup(group, value!!))
        if (op == "create") put("groups", JSONObject().apply { groups.forEach { (group, value) -> put(group.name, encodeGroup(group, value)) } })
    }
}

/** An edit the server wouldn't take. [job] is a copy the person can keep, when that's allowed. */
internal data class NotSent(val jobId: String, val label: String, val reason: String, val lines: List<String>, val job: Job? = null,
    val id: String = UUID.randomUUID().toString(), val at: Long = System.currentTimeMillis())

/** A photo of a job this phone shared but can't see photos on. */
internal data class PhotoUpload(val jobId: String, val name: String, val path: String)

internal data class CompanyState(
    val server: String = "", val phoneId: String = "", val role: String = "", val access: CompanyAccess = CompanyAccess(),
    val accessVersion: Long = 0, val cursor: Long = 0, val relink: Boolean = false,
    val jobs: Map<String, JobLink> = emptyMap(),
    /** Jobs waiting to be shared, and jobs the person keeps on this phone. A job in neither is new. */
    val sharing: Set<String> = emptySet(), val private: Set<String> = emptySet(), val choosing: Boolean = false,
    val queue: List<CompanyChange> = emptyList(), val sent: List<CompanyChange> = emptyList(),
    val uploads: List<PhotoUpload> = emptyList(), val photosAfter: Long = 0,
    val notSent: List<NotSent> = emptyList(), val removed: Boolean = false
) {
    val linked get() = server.isNotBlank()
    val boss get() = role == "boss"
    val canEdit get() = boss || access.canEdit
    /** The server has this job, or may have it because the answer never came back. */
    fun isCompany(id: String) = linked && (id in jobs || sent.any { it.op == "create" && it.jobId == id })
    fun hidden(id: String): Set<SyncCategory> = if (id in jobs) SyncCategory.entries.toSet() - access.groups else emptySet()
}

internal fun CompanyState.toJson(): JSONObject {
    fun held(group: SyncCategory, held: Held) = JSONObject().put("version", held.version).put("value", encodeGroup(group, held.value))
    fun change(change: CompanyChange) = change.toApi().put("sentAt", change.sentAt)
    return JSONObject().put("server", server).put("phoneId", phoneId).put("role", role).put("access", access.toJson())
        .put("accessVersion", accessVersion).put("cursor", cursor).put("relink", relink).put("choosing", choosing).put("removed", removed)
        .put("sharing", JSONArray(sharing.toList())).put("private", JSONArray(private.toList())).put("photosAfter", photosAfter)
        .put("jobs", JSONObject().apply {
            jobs.forEach { (id, link) -> put(id, JSONObject().put("joining", link.joining).put("groups", JSONObject().apply {
                link.groups.forEach { (group, value) -> put(group.name, JSONObject().apply {
                    value.base?.let { put("base", held(group, it)) }
                    value.next?.let { put("next", held(group, it)) }
                }) }
            })) }
        })
        .put("queue", JSONArray(queue.map(::change))).put("sent", JSONArray(sent.map(::change)))
        .put("uploads", JSONArray(uploads.map { JSONObject().put("jobId", it.jobId).put("name", it.name).put("path", it.path) }))
        .put("notSent", JSONArray(notSent.map { entry ->
            JSONObject().put("id", entry.id).put("jobId", entry.jobId).put("label", entry.label).put("reason", entry.reason)
                .put("lines", JSONArray(entry.lines)).put("at", entry.at).apply { entry.job?.let { put("job", it.toJson()) } }
        }))
}

internal fun JSONObject.toCompanyState(): CompanyState {
    fun JSONObject.each(read: (String, JSONObject) -> Unit) = keys().forEach { read(it, getJSONObject(it)) }
    fun change(json: JSONObject): CompanyChange {
        val group = groupNamed(json.optString("group"))
        val groups = linkedMapOf<SyncCategory, Any>()
        json.optJSONObject("groups")?.let { all -> all.keys().forEach { name -> groupNamed(name)?.let { groups[it] = decodeGroup(it, all.get(name)) } } }
        return CompanyChange(json.getString("op"), json.getString("jobId"), group, json.optLong("base"),
            group?.let { decodeGroup(it, json.get("value")) }, groups, json.getString("changeId"), json.optLong("sentAt"))
    }
    val links = linkedMapOf<String, JobLink>()
    getJSONObject("jobs").each { id, link ->
        val groups = linkedMapOf<SyncCategory, GroupLink>()
        link.getJSONObject("groups").each { name, value -> groupNamed(name)?.let { group ->
            fun held(key: String) = value.optJSONObject(key)?.let { Held(it.getLong("version"), decodeGroup(group, it.get("value"))) }
            groups[group] = GroupLink(held("base"), held("next"))
        } }
        links[id] = JobLink(groups, link.optBoolean("joining"))
    }
    return CompanyState(getString("server"), getString("phoneId"), getString("role"), getJSONObject("access").toCompanyAccess(),
        getLong("accessVersion"), getLong("cursor"), optBoolean("relink"), links,
        optJSONArray("sharing").strings().toSet(), optJSONArray("private").strings().toSet(), optBoolean("choosing"),
        optJSONArray("queue").objects().map(::change), optJSONArray("sent").objects().map(::change),
        optJSONArray("uploads").objects().map { PhotoUpload(it.getString("jobId"), it.getString("name"), it.getString("path")) },
        optLong("photosAfter"), optJSONArray("notSent").objects().map {
            NotSent(it.getString("jobId"), it.getString("label"), it.getString("reason"), it.optJSONArray("lines").strings(),
                it.optJSONObject("job")?.toJob(), it.getString("id"), it.getLong("at"))
        }, optBoolean("removed"))
}

/** Reads the link inside a "Add a phone" QR code. Only https is accepted. */
internal fun parseCrewLink(text: String): Pair<String, String>? =
    Regex("(https://[A-Za-z0-9.-]+(?::\\d+)?)/crew/?#code=([A-Za-z0-9]{10})").matchEntire(text.trim())
        ?.let { it.groupValues[1] to it.groupValues[2] }
