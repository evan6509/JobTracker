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
import java.util.zip.CRC32

/** Photos and videos in one update. The server has the same limit. */
internal const val UPDATE_MEDIA_MAX = 25
internal const val UPDATE_VIDEO_BYTES = 25L * 1024 * 1024

/** One contractor update per job per day; posting again the same day replaces it. */
internal data class ProgressLog(
    val date: String, val notes: String, val percent: Int,
    /** Photos, and videos ending in .mp4. */
    val photos: List<String>,
    val postedAt: Long = System.currentTimeMillis(), val uploaded: Boolean = false
)

/** Logs and share links live apart from jobs, so phone sync, QR codes and PDFs are unchanged. */
internal class ProgressStore(context: Context) {
    private val prefs = context.getSharedPreferences("job_progress", Context.MODE_PRIVATE)
    val photoDir = File(context.filesDir, "progress_photos")

    fun logs(jobId: String): List<ProgressLog> = synchronized(lock) {
        runCatching { JSONArray(prefs.getString("logs_$jobId", "[]")) }.getOrDefault(JSONArray()).let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toLog() }
        }.sortedByDescending { it.date }
    }

    /** Saves [log], replacing that day's entry, and returns photos no longer used so the caller can delete them. */
    fun save(jobId: String, log: ProgressLog): List<String> = synchronized(lock) {
        val old = logs(jobId)
        val replaced = old.firstOrNull { it.date == log.date }?.photos.orEmpty() - log.photos.toSet()
        write(jobId, old.filterNot { it.date == log.date } + log)
        replaced
    }

    fun markUploaded(jobId: String, log: ProgressLog) = synchronized(lock) {
        // Only the exact version that was sent; a newer edit of the same day stays pending.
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
        prefs.getString("token_$jobId", null) ?: ByteArray(16).also(SecureRandom()::nextBytes)
            .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
            .also { prefs.edit().putString("token_$jobId", it).commit() }
    }

    fun linkOn(jobId: String): Boolean = prefs.getBoolean("link_$jobId", false)
    fun setLinkOn(jobId: String, on: Boolean) = prefs.edit().putBoolean("link_$jobId", on).apply()

    fun linksToClose(): Set<String> = prefs.getStringSet("links_to_close", null).orEmpty().toSet()
    fun linkClosed(token: String) = synchronized(lock) {
        prefs.edit().putStringSet("links_to_close", linksToClose() - token).commit()
    }

    private fun write(jobId: String, logs: List<ProgressLog>) {
        val array = JSONArray().apply { logs.sortedByDescending { it.date }.forEach { put(it.toJson()) } }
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
    .put("photos", JSONArray(photos)).put("postedAt", postedAt).put("uploaded", uploaded)

private fun JSONObject.toLog(): ProgressLog? {
    val date = optString("date").takeIf { it.matches(Regex("""\d{4}-\d{2}-\d{2}""")) } ?: return null
    val photos = optJSONArray("photos") ?: JSONArray()
    return ProgressLog(date, optString("notes"), optInt("percent").coerceIn(0, 100),
        (0 until photos.length()).map { photos.optString(it) }.filter { it.isNotBlank() },
        optLong("postedAt"), optBoolean("uploaded"))
}

internal class ProgressUploadException(message: String) : Exception(message)

/** The same photo always gets the same name, so a retry replaces it on the server instead of adding a copy. */
internal fun progressPhotoName(date: String, index: Int, jpeg: ByteArray): String =
    mediaName(date, index, CRC32().apply { update(jpeg) }, "jpg")

private fun mediaName(date: String, index: Int, crc: CRC32, type: String) =
    "$date-$index-${crc.value.toString(16).padStart(8, '0')}.$type"

private fun progressVideoName(date: String, index: Int, video: File): String {
    val crc = CRC32()
    video.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) { val read = input.read(buffer); if (read < 0) break; crc.update(buffer, 0, read) }
    }
    return mediaName(date, index, crc, "mp4")
}

/** Sends one log to the progress server: each photo and video first, at phone-screen size, then the log that names them. */
internal suspend fun uploadProgressLog(serverUrl: String, serverKey: String, token: String, jobTitle: String, log: ProgressLog) =
    withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/')
        if (!isServerUrl(base)) throw ProgressUploadException("Set the server address in Settings.")
        if (serverKey.isBlank()) throw ProgressUploadException("Set the server password in Settings.")
        val photos = JSONArray()
        log.photos.forEachIndexed { index, path ->
            if (isVideo(path)) {
                val video = File(path).takeIf { it.isFile } ?: throw ProgressUploadException("A video in this update is missing.")
                val name = progressVideoName(log.date, index, video)
                sendProgress("$base/api/jobs/$token/photos/$name", "PUT", "video/mp4", serverKey, video.length()) { out ->
                    video.inputStream().use { it.copyTo(out) }
                }
                photos.put(name)
                return@forEachIndexed
            }
            val bitmap = sampledBitmap(path) ?: throw ProgressUploadException("A photo in this log is missing.")
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            val name = progressPhotoName(log.date, index, bytes)
            sendProgress("$base/api/jobs/$token/photos/$name", "PUT", "image/jpeg", serverKey, bytes)
            photos.put(name)
        }
        val body = JSONObject().put("jobTitle", jobTitle)
            .put("log", JSONObject().put("date", log.date).put("percent", log.percent).put("notes", log.notes).put("photos", photos))
            .toString().toByteArray(Charsets.UTF_8)
        sendProgress("$base/api/jobs/$token/logs", "POST", "application/json", serverKey, body)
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

private fun sendProgress(url: String, method: String, type: String, serverKey: String, size: Long, write: (OutputStream) -> Unit): String {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        doOutput = true
        connectTimeout = 15_000
        readTimeout = 60_000
        setFixedLengthStreamingMode(size)
        setRequestProperty("Content-Type", type)
        setRequestProperty("X-Upload-Key", serverKey.trim())
    }
    try {
        connection.outputStream.use(write)
        return when (val code = connection.responseCode) {
            200 -> connection.inputStream.bufferedReader().use { it.readText() }
            401 -> throw ProgressUploadException("The server rejected the password. Check it in Settings.")
            413 -> throw ProgressUploadException("A photo or video in this update is too big for the server. Remove it or use a shorter video.")
            507 -> throw ProgressUploadException("The server is full, so this update wasn't sent. It's still saved on this phone. Delete an old job on your requests page to make room, then try again.")
            else -> throw ProgressUploadException("The server couldn't do that (error $code).")
        }
    } finally { connection.disconnect() }
}
