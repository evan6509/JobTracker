package com.evanchubbuck.jobtracker

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.UUID

/** Photos and videos in one update. The server has the same limit. */
internal const val UPDATE_MEDIA_MAX = 25
internal const val UPDATE_VIDEO_BYTES = 25L * 1024 * 1024

/** One update for the client. A job can have several on the same day. */
internal data class ProgressLog(
    val date: String, val notes: String, val percent: Int,
    /** Photos, and videos ending in .mp4. */
    val photos: List<String>,
    val postedAt: Long = System.currentTimeMillis(), val uploaded: Boolean = false,
    /** The server's id for this update. Blank for ones saved when there was one per day, until they're matched up. */
    val id: String = "",
    /** Each file's name on the server, by its path here. Made up once and saved, so a retry replaces the file instead of adding a copy. */
    val names: Map<String, String> = emptyMap()
) {
    /** Tells a job's saved updates apart. */
    val key get() = id.ifBlank { date }

    fun withNames() = copy(names = photos.withIndex().associate { (index, path) ->
        path to (names[path] ?: "$date-$index-${UUID.randomUUID().toString().take(8)}.${if (isVideo(path)) "mp4" else "jpg"}")
    })
}

/** Made once per update and saved before the first try, so sending it again never adds a second copy. */
internal fun newUpdateId() = randomId()

private fun randomId(): String = ByteArray(16).also(SecureRandom()::nextBytes)
    .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }

private val newestFirst = compareByDescending<ProgressLog> { it.date }.thenByDescending { it.postedAt }

/** Logs and share links live apart from jobs, so phone sync, QR codes and PDFs are unchanged. */
internal class ProgressStore(context: Context) {
    private val prefs = context.getSharedPreferences("job_progress", Context.MODE_PRIVATE)
    val photoDir = File(context.filesDir, "progress_photos")

    fun logs(jobId: String): List<ProgressLog> = synchronized(lock) {
        runCatching { JSONArray(prefs.getString("logs_$jobId", "[]")) }.getOrDefault(JSONArray()).let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toLog() }
        }.sortedWith(newestFirst)
    }

    /** Adds [log], or corrects the saved one with the same key, and returns photos no longer used so the caller can delete them. */
    fun save(jobId: String, log: ProgressLog): List<String> = synchronized(lock) {
        val (same, others) = logs(jobId).partition { it.key == log.key }
        val kept = others + log.withNames()
        write(jobId, kept)
        same.flatMap { it.photos } - kept.flatMap { it.photos }.toSet()
    }

    /** Remembers which update on the server an older saved one is. */
    fun setId(jobId: String, log: ProgressLog, id: String): ProgressLog = synchronized(lock) {
        val matched = log.copy(id = id).withNames()
        write(jobId, logs(jobId).map { if (it == log) matched else it })
        matched
    }

    fun remove(jobId: String, key: String) = synchronized(lock) {
        val (gone, kept) = logs(jobId).partition { it.key == key }
        write(jobId, kept)
        (gone.flatMap { it.photos } - kept.flatMap { it.photos }.toSet()).forEach { File(it).delete() }
    }

    fun markUploaded(jobId: String, log: ProgressLog) = synchronized(lock) {
        // Only the exact version that was sent; a newer edit of the same update stays pending.
        write(jobId, logs(jobId).map { if (it == log) it.copy(uploaded = true) else it })
    }

    /** Moves a photo from the app's photo folder (camera or gallery copy) into the progress folder. */
    fun adopt(path: String, photosDir: File): String? {
        val source = File(path).canonicalFile
        if (source.parentFile != photosDir.canonicalFile || !source.isFile) return null
        val target = File(photoDir.apply { mkdirs() }, source.name)
        return if (source.renameTo(target)) target.path else { source.delete(); null }
    }

    /** Copies a photo saved in the job, so removing either one later doesn't affect the other. */
    fun copyFromJob(path: String): String? {
        val source = File(path)
        val target = File(photoDir.apply { mkdirs() }, updateCopyName(path))
        return try { source.copyTo(target).path } catch (_: java.io.IOException) { target.delete(); null }
    }

    /** Removes a job's logs, link and photos once the job is gone for good. */
    fun delete(jobId: String) {
        synchronized(lock) {
            logs(jobId).flatMap { it.photos }.forEach { File(it).delete() }
            val edit = prefs.edit().remove("logs_$jobId").remove("token_$jobId").remove("link_$jobId")
            // Without this, a deleted job's page would stay online with no way to reach it.
            prefs.getString("token_$jobId", null)?.let { edit.putStringSet("links_to_close", linksToClose() + it) }
            edit.commit()
        }
    }

    /** The job's permanent client link id: 128 random bits, created once. */
    fun token(jobId: String): String = synchronized(lock) {
        prefs.getString("token_$jobId", null) ?: randomId().also { prefs.edit().putString("token_$jobId", it).commit() }
    }

    fun linkOn(jobId: String): Boolean = prefs.getBoolean("link_$jobId", false)
    fun setLinkOn(jobId: String, on: Boolean) = prefs.edit().putBoolean("link_$jobId", on).apply()

    fun linksToClose(): Set<String> = prefs.getStringSet("links_to_close", null).orEmpty().toSet()
    fun linkClosed(token: String) = synchronized(lock) {
        prefs.edit().putStringSet("links_to_close", linksToClose() - token).commit()
    }

    private fun write(jobId: String, logs: List<ProgressLog>) {
        val array = JSONArray().apply { logs.sortedWith(newestFirst).forEach { put(it.toJson()) } }
        check(prefs.edit().putString("logs_$jobId", array.toString()).commit()) { "Could not save the progress log." }
    }

    companion object { private val lock = Any() }
}

private const val COPY_MARK = "_copy_"

/** A new name that still shows which saved photo or video it came from. */
internal fun updateCopyName(path: String) =
    "${File(path).nameWithoutExtension}$COPY_MARK${UUID.randomUUID().toString().take(8)}.${File(path).extension}"

/** Whether [saved], a photo or video in the job, was already copied into an update holding [media]. */
internal fun alreadyInUpdate(saved: String, media: List<String>) =
    media.any { File(it).name.startsWith(File(saved).nameWithoutExtension + COPY_MARK) }

private fun ProgressLog.toJson() = JSONObject().put("date", date).put("notes", notes).put("percent", percent)
    .put("photos", JSONArray(photos)).put("postedAt", postedAt).put("uploaded", uploaded).put("id", id).put("names", JSONObject(names))

private fun JSONObject.toLog(): ProgressLog? {
    val date = optString("date").takeIf { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) } ?: return null
    val photos = optJSONArray("photos") ?: JSONArray()
    return ProgressLog(date, optString("notes"), optInt("percent").coerceIn(0, 100),
        (0 until photos.length()).map { photos.optString(it) }.filter { it.isNotBlank() },
        optLong("postedAt"), optBoolean("uploaded"), optString("id"),
        optJSONObject("names")?.let { names -> names.keys().asSequence().associateWith(names::getString) }.orEmpty())
}

internal class ProgressUploadException(message: String, val code: Int = 0) : Exception(message)

/** Sends one log to the progress server: each photo and video first, at phone-screen size, then the log that names them. */
internal suspend fun uploadProgressLog(serverUrl: String, serverKey: String, token: String, jobTitle: String, log: ProgressLog) =
    withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/')
        if (!isServerUrl(base)) throw ProgressUploadException("Set the server address in Settings.")
        if (serverKey.isBlank()) throw ProgressUploadException("Set the server password in Settings.")
        val photos = JSONArray()
        log.photos.forEach { path ->
            val name = log.names.getValue(path)
            if (isVideo(path)) {
                val video = File(path).takeIf { it.isFile } ?: throw ProgressUploadException("A video in this update is missing.")
                sendProgress("$base/api/jobs/$token/photos/$name", "PUT", "video/mp4", serverKey, video.length()) { out ->
                    video.inputStream().use { it.copyTo(out) }
                }
                photos.put(name)
                return@forEach
            }
            val bitmap = sampledBitmap(path) ?: throw ProgressUploadException("A photo in this log is missing.")
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            sendProgress("$base/api/jobs/$token/photos/$name", "PUT", "image/jpeg", serverKey, bytes)
            photos.put(name)
        }
        val body = JSONObject().put("jobTitle", jobTitle)
            .put("log", JSONObject().put("id", log.id).put("date", log.date).put("percent", log.percent).put("notes", log.notes).put("photos", photos)
                .apply { if (log.postedAt > 0) put("at", log.postedAt) })
            .toString().toByteArray(Charsets.UTF_8)
        sendProgress("$base/api/jobs/$token/logs", "POST", "application/json", serverKey, body)
    }

/** Finds which update on the server an older saved one is. Null if the server doesn't have it. */
internal suspend fun findUpdateId(serverUrl: String, serverKey: String, token: String, log: ProgressLog): String? = withContext(Dispatchers.IO) {
    val base = serverUrl.trim().trimEnd('/')
    if (!isServerUrl(base) || serverKey.isBlank()) throw ProgressUploadException("Add your server address and password in Settings first.")
    val reply = try { sendProgress("$base/api/jobs/$token", "GET", null, serverKey, 0) {} } catch (e: ProgressUploadException) {
        if (e.code == 404) return@withContext null else throw e
    }
    val updates = JSONObject(reply).optJSONArray("updates") ?: throw ProgressUploadException("The server needs its latest version first.")
    matchingUpdateId(updates, log)
}

/** [updates] come newest first. Ones from before updates had ids start with "d-" on the server. */
internal fun matchingUpdateId(updates: JSONArray, log: ProgressLog): String? {
    val sameDay = (0 until updates.length()).map(updates::getJSONObject).filter { it.getString("date") == log.date && it.getString("id").startsWith("d-") }
    return (sameDay.firstOrNull { it.getInt("percent") == log.percent && it.getString("notes") == log.notes } ?: sameDay.firstOrNull())?.getString("id")
}

/** Takes one update off the client page for good. It's fine if the server never had it. */
internal suspend fun deleteUpdate(serverUrl: String, serverKey: String, token: String, log: ProgressLog) {
    val id = log.id.ifBlank { findUpdateId(serverUrl, serverKey, token, log) ?: return }
    if (!isServerUrl(serverUrl) || serverKey.isBlank()) throw ProgressUploadException("Add your server address and password in Settings first.")
    withContext(Dispatchers.IO) { sendProgress("${serverUrl.trim().trimEnd('/')}/api/jobs/$token/logs/$id", "DELETE", null, serverKey, 0) {} }
}

/** Turns a job's client page on or off and returns the page's address. */
internal suspend fun setClientLink(serverUrl: String, serverKey: String, token: String, jobTitle: String, on: Boolean): String =
    withContext(Dispatchers.IO) {
        if (!isServerUrl(serverUrl) || serverKey.isBlank()) throw ProgressUploadException("Add your server address and password in Settings first.")
        val body = JSONObject().put("on", on).put("jobTitle", jobTitle).toString().toByteArray(Charsets.UTF_8)
        JSONObject(sendProgress("${serverUrl.trim().trimEnd('/')}/api/jobs/$token/link", "POST", "application/json", serverKey, body)).getString("link")
    }

private fun sendProgress(url: String, method: String, type: String, serverKey: String, body: ByteArray): String =
    sendProgress(url, method, type, serverKey, body.size.toLong()) { it.write(body) }

private fun sendProgress(url: String, method: String, type: String?, serverKey: String, size: Long, write: (OutputStream) -> Unit): String {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 60_000
        if (type != null) {
            doOutput = true
            setFixedLengthStreamingMode(size)
            setRequestProperty("Content-Type", type)
        }
        setRequestProperty("X-Upload-Key", serverKey.trim())
    }
    try {
        if (type != null) connection.outputStream.use(write)
        return when (val code = connection.responseCode) {
            200 -> connection.inputStream.bufferedReader().use { it.readText() }
            401 -> throw ProgressUploadException("The server rejected the password. Check it in Settings.")
            413 -> throw ProgressUploadException("A photo or video in this update is too big for the server. Remove it or use a shorter video.")
            507 -> throw ProgressUploadException("The server is full, so this update wasn't sent. It's still saved on this phone. Delete an old job on your requests page to make room, then try again.")
            else -> throw ProgressUploadException("The server couldn't do that (error $code).", code)
        }
    } finally { connection.disconnect() }
}
