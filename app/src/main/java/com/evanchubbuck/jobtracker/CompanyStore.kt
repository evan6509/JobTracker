package com.evanchubbuck.jobtracker

import android.content.Context
import android.os.StatFs
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Shared photo names, worked out from each file's contents so every phone gives the same photo the same name. */
internal class PhotoNameStore(context: Context) : PhotoNames {
    private val folder = File(context.filesDir, "photos")
    private val prefs = context.getSharedPreferences("company_photos", Context.MODE_PRIVATE)

    override fun name(path: String): String? {
        val file = File(path)
        file.name.removePrefix(COMPANY_PHOTO_PREFIX).let { if (it != file.name && isPhotoName(it)) return it }
        prefs.getString(path, null)?.let { return it }
        return runCatching { photoName(file) }.getOrNull()?.also { prefs.edit().putString(path, it).apply() }
    }

    override fun path(name: String): String =
        prefs.all.entries.firstOrNull { it.value == name && File(it.key).isFile }?.key ?: File(folder, COMPANY_PHOTO_PREFIX + name).path
}

internal fun photoName(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
    }
    val bytes = digest.digest().copyOf(16)
    bytes[6] = (bytes[6].toInt() and 0x0F or 0x80).toByte()
    bytes[8] = (bytes[8].toInt() and 0x3F or 0x80).toByte()
    return ByteBuffer.wrap(bytes).let { UUID(it.long, it.long) }.toString() + ".jpg"
}

/** Keeps this phone's company key encrypted with a key that never leaves the phone's secure storage. */
internal interface KeyVault {
    fun save(key: String)
    fun load(): String?
    fun clear()

    companion object { var open: (Context) -> KeyVault = ::PhoneKeyVault }
}

private class PhoneKeyVault(context: Context) : KeyVault {
    private val prefs = context.getSharedPreferences("company_key", Context.MODE_PRIVATE)
    private fun secret(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    override fun save(key: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = cipher.iv + cipher.doFinal(key.toByteArray())
        check(prefs.edit().putString("key", Base64.encodeToString(sealed, Base64.NO_WRAP)).commit())
    }

    /** Null on a phone restored from a backup, because the secure part stays behind. */
    override fun load(): String? = runCatching {
        val sealed = Base64.decode(prefs.getString("key", null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, sealed, 0, 12)) }
        String(cipher.doFinal(sealed, 12, sealed.size - 12))
    }.getOrNull()

    override fun clear() { prefs.edit().clear().commit() }

    private companion object { const val ALIAS = "company_key" }
}

/** A copy of every job, draft and photo, made before this phone is first linked. */
internal class CompanyBackup(private val context: Context) {
    private val folder = File(context.filesDir, "company_backup")
    private val photos = File(context.filesDir, "photos")
    fun latest(): File? = folder.listFiles()?.filter { File(it, "done").isFile }?.maxByOrNull { it.name }

    /** Throws if the copy can't be finished, so that linking doesn't go ahead without it. */
    fun make(now: Long = System.currentTimeMillis()): File {
        val size = photos.listFiles().orEmpty().sumOf { it.length() }
        if (runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE) < size + 50_000_000L)
            throw CompanyException("This phone needs more free space to copy your jobs before linking. Free up ${size / 1_000_000 + 50} MB, then try again.")
        val target = File(folder, "%015d".format(now)).apply { deleteRecursively() }
        try {
            check(File(target, "photos").mkdirs())
            val saved = JSONObject()
            JobStore(context).transaction {
                context.getSharedPreferences("job_tracker", Context.MODE_PRIVATE).all.forEach { (key, value) -> if (key != "company") saved.put(key, value) }
            }
            File(target, "jobs.json").writeText(saved.toString())
            photos.listFiles().orEmpty().filter { it.isFile }.forEach { photo ->
                val copy = photo.copyTo(File(target, "photos/${photo.name}"))
                check(copy.length() == photo.length())
            }
            check(File(target, "jobs.json").readText() == saved.toString())
            check(File(target, "done").createNewFile())
        } catch (e: Exception) {
            target.deleteRecursively()
            throw CompanyException("Couldn't copy your jobs, so this phone wasn't linked. Check that it has free space, then try again.")
        }
        folder.listFiles().orEmpty().sortedByDescending { it.name }.drop(2).forEach { it.deleteRecursively() }
        return target
    }

    /** Puts back jobs from the copy that aren't on this phone anymore. Returns how many. */
    fun restoreMissing(): Int {
        val source = latest() ?: return 0
        val saved = JSONObject(File(source, "jobs.json").readText())
        val store = JobStore(context)
        return store.transaction {
            val here = (store.jobs() + store.drafts() + store.recycled().map { it.job }).map { it.id }.toSet()
            val missing = JSONArray(saved.optString("jobs", "[]")).objects().map { it.toJob() }.filter { it.id !in here }
            missing.flatMap { it.photos }.forEach { path ->
                val copy = File(source, "photos/${File(path).name}")
                if (!File(path).isFile && copy.isFile) copy.copyTo(File(path))
            }
            store.saveJobs(store.jobs() + missing)
            missing.size
        }
    }
}

/** The link's saved state. It sits beside the jobs, and both change under the same lock. */
internal class CompanyStore(private val context: Context) {
    val jobs = JobStore(context)
    val names = PhotoNameStore(context)
    val vault = KeyVault.open(context)
    val backup = CompanyBackup(context)
    private val prefs = context.getSharedPreferences("job_tracker", Context.MODE_PRIVATE)
    private val photoFolder = File(context.filesDir, "photos")

    private companion object { var cached: Pair<String, CompanyState>? = null }

    fun state(): CompanyState = jobs.transaction {
        val raw = prefs.getString("company", null) ?: return CompanyState()
        cached?.takeIf { it.first == raw }?.second ?: JSONObject(raw).toCompanyState().also { cached = raw to it }
    }

    /** Changes jobs and link together. [change] gets both, and photos nobody uses afterwards are deleted. */
    fun <T> change(block: Edit.() -> T): T {
        return jobs.transaction {
            val before = state()
            val list = jobs.jobs()
            val edit = Edit(before, list)
            val result = edit.block()
            if (edit.jobs != list) jobs.saveJobs(edit.jobs)
            if (edit.state != before) {
                val raw = edit.state.toJson().toString()
                check(prefs.edit().putString("company", raw).commit()) { "Couldn't save. Check that this phone has free space." }
                cached = raw to edit.state
            }
            val gone = (list.flatMap { it.photos } + before.uploads.map { it.path } + before.notSent.flatMap { it.job?.photos.orEmpty() }).distinct() -
                edit.jobs.flatMap { it.photos }.toSet()
            if (gone.isNotEmpty()) deleteUnreferencedJobPhotos(context, gone, usedPhotos())
            result
        }
    }

    fun usedPhotos(): Set<String> = jobs.transaction {
        val state = state()
        ((jobs.jobs() + jobs.drafts() + jobs.recycled().map { it.job } + state.notSent.mapNotNull { it.job }).flatMap { it.photos } +
            state.uploads.map { it.path }).toSet()
    }

    /** Reads photo files before the lock is taken, so naming them later is quick. */
    fun warmNames() = jobs.jobs().forEach { job -> job.photos.forEach { names.name(it) } }

    inner class Edit(var state: CompanyState, var jobs: List<Job>) {
        fun job(id: String) = jobs.firstOrNull { it.id == id }
        fun put(job: Job) { jobs = if (jobs.any { it.id == job.id }) jobs.map { if (it.id == job.id) job else it } else jobs + job }
        fun remove(id: String) { jobs = jobs.filterNot { it.id == id } }
        fun link(id: String, link: JobLink) { state = state.copy(jobs = state.jobs + (id to link)) }
        fun nextPriority() = (jobs.maxOfOrNull { it.priority } ?: -1) + 1

        /** Lists edits that didn't go through, in the person's own words. */
        fun notSent(job: Job, groups: Collection<SyncCategory>, reason: String, keepCopy: Boolean) {
            val link = state.jobs[job.id]
            val items = job.inventory.associate { it.id to it.name }
            val lines = groups.sorted().map { "${it.label}: ${describeGroup(it, job.group(it, names, link), items)}" }
            val same = state.notSent.firstOrNull { it.jobId == job.id && it.reason == reason }
            val entry = NotSent(job.id, job.label, reason, (same?.lines.orEmpty() + lines).distinct(), if (keepCopy) job else null)
            state = state.copy(notSent = state.notSent.filterNot { it.id == same?.id } + entry)
        }

        fun unsent(id: String): List<SyncCategory> {
            val job = job(id) ?: return emptyList()
            val link = state.jobs[id] ?: return emptyList()
            return (unsentGroups(job, link, names) + link.clashes()).distinct()
        }

        /** Takes a company job off this phone, first listing edits that were never sent. */
        fun drop(id: String, reason: String?, keepCopy: Boolean) {
            val job = job(id)
            val unsent = unsent(id)
            if (job != null && reason != null && unsent.isNotEmpty()) notSent(job, unsent, reason, keepCopy)
            remove(id)
            state = state.copy(jobs = state.jobs - id, sharing = state.sharing - id, private = state.private - id,
                uploads = state.uploads.filterNot { it.jobId == id })
        }

        fun settle(id: String) {
            val link = state.jobs[id] ?: return
            val job = job(id) ?: newJob(id)
            val (updated, links) = settle(job, link, names)
            if (updated != job || job(id) == null) put(updated)
            if (links != link) link(id, links)
        }

        private fun newJob(id: String): Job {
            val link = state.jobs.getValue(id)
            val blank = Job(id = id, priority = nextPriority())
            return SyncCategory.entries.fold(blank) { job, group -> link.base(group)?.let { job.withGroup(group, it, names, link) } ?: job }
        }

        /** Keeps the person's own version under a new id when sharing would hide part of it from them. */
        fun keepPrivateCopy(job: Job) {
            val copy = job.copy(id = UUID.randomUUID().toString(), priority = nextPriority())
            put(copy)
            state = state.copy(private = state.private + copy.id)
        }

        fun hide(id: String) {
            val job = job(id) ?: return
            val link = state.jobs[id] ?: return
            val (updated, links) = hideGroups(job, link, state.access, names)
            if (updated != job) put(updated)
            if (links != link) link(id, links)
        }
    }
}
