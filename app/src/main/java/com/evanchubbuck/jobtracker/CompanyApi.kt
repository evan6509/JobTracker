package com.evanchubbuck.jobtracker

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** [message] is shown to the person. [error] is the server's short code, blank when it didn't answer in our format. */
internal class CompanyException(message: String, val code: Int = 0, val error: String = "") : Exception(message)

internal class CompanyReply(val code: Int, val body: ByteArray)

/** One request. Replaced in tests. */
internal fun interface CompanyHttp {
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): CompanyReply

    companion object { var current: CompanyHttp = CompanyHttp(::sendOverHttps) }
}

private fun sendOverHttps(method: String, url: String, headers: Map<String, String>, body: ByteArray?): CompanyReply {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 60_000
        // Following one could hand this phone's key to another address.
        instanceFollowRedirects = false
        useCaches = false
        headers.forEach(::setRequestProperty)
    }
    try {
        if (body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        val out = ByteArrayOutputStream()
        stream?.use { input ->
            val buffer = ByteArray(16384)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > 20_000_000) throw IOException("Reply is too long")
            }
        }
        return CompanyReply(code, out.toByteArray())
    } finally { connection.disconnect() }
}

internal data class CompanyPhone(val id: String, val name: String, val role: String, val access: CompanyAccess,
    val accessVersion: Long, val lastSeen: Long, val platform: String)
internal data class DeletedJob(val id: String, val name: String, val deletedAt: Long)
internal data class CompanyRow(val jobId: String, val group: SyncCategory, val held: Held)
internal data class CompanyPage(val cursor: Long, val accessVersion: Long, val access: CompanyAccess, val role: String,
    val reset: Boolean, val more: Boolean, val rows: List<CompanyRow>, val deleted: List<String>)

/** Skips anything this version of the app doesn't know. */
internal fun JSONArray?.companyRows(): List<CompanyRow> = objects().mapNotNull { row ->
    val group = groupNamed(row.getString("group")) ?: return@mapNotNull null
    CompanyRow(row.getString("jobId"), group, Held(row.getLong("version"), decodeGroup(group, row.get("value"))))
}

internal class CompanyApi(private val server: String, private val key: String?) {
    private fun call(method: String, path: String, body: ByteArray? = null, type: String = "application/json",
                     password: String? = null): ByteArray {
        if (!server.startsWith("https://")) throw CompanyException("The server address has to start with https://.")
        val headers = buildMap {
            if (body != null) put("Content-Type", type)
            if (password != null) put("X-Upload-Key", password) else if (key != null) put("X-Phone-Key", key)
        }
        val reply = try { CompanyHttp.current.send(method, server + path, headers, body) } catch (e: IOException) {
            throw CompanyException("Couldn't reach the server. Check your connection.")
        }
        if (reply.code == 200 || reply.code == 201) return reply.body
        val json = runCatching { JSONObject(String(reply.body)) }.getOrNull()
        val error = json?.optString("error").orEmpty()
        throw CompanyException(when {
            reply.code == 401 && password != null -> "The server rejected the password. Check it in Settings."
            reply.code == 404 && error.isBlank() -> "That server doesn't have company phones yet."
            else -> json?.optString("message").orEmpty().ifBlank { "The server couldn't do that (error ${reply.code})." }
        }, reply.code, error)
    }

    private fun json(method: String, path: String, body: JSONObject? = null, password: String? = null) =
        String(call(method, path, body?.toString()?.toByteArray(), password = password)).let { if (it.isBlank()) JSONObject() else JSONObject(it) }

    fun setUpBoss(password: String, name: String) =
        json("POST", "/api/company/boss", JSONObject().put("name", name).put("platform", "android"), password)
    fun join(code: String) = json("POST", "/api/company/join", JSONObject().put("code", code).put("platform", "android"))
    fun leave() { json("POST", "/api/company/leave", JSONObject()) }

    fun newCode(name: String, role: String, access: CompanyAccess): Pair<String, Long> =
        json("POST", "/api/company/codes", JSONObject().put("name", name).put("role", role).put("access", access.toJson()))
            .let { it.getString("code") to it.getLong("expiresAt") }

    fun phones(): List<CompanyPhone> = String(call("GET", "/api/company/phones")).let { text ->
        (if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text).getJSONArray("phones")).objects().map {
            CompanyPhone(it.getString("id"), it.optString("name"), it.getString("role"), it.getJSONObject("access").toCompanyAccess(),
                it.optLong("accessVersion"), it.optLong("lastSeen"), it.optString("platform"))
        }
    }

    fun savePhone(phone: CompanyPhone) {
        json("PATCH", "/api/company/phones/${phone.id}", JSONObject().put("name", phone.name).put("role", phone.role)
            .put("accessVersion", phone.accessVersion).put("access", phone.access.toJson()))
    }
    fun removePhone(id: String) { json("DELETE", "/api/company/phones/$id") }

    fun bin(): List<DeletedJob> = json("GET", "/api/company/bin").getJSONArray("jobs").objects()
        .map { DeletedJob(it.getString("jobId"), it.optString("name"), it.optLong("deletedAt")) }

    fun sync(after: Long, accessVersion: Long): CompanyPage = json("GET", "/api/company/sync?after=$after&access=$accessVersion").let {
        val role = it.getString("role")
        CompanyPage(it.getLong("cursor"), it.getLong("accessVersion"),
            if (role == "boss") CompanyAccess.everything else it.getJSONObject("access").toCompanyAccess(), role,
            it.getBoolean("reset"), it.getBoolean("more"), it.optJSONArray("groups").companyRows(), it.optJSONArray("deleted").strings())
    }

    fun changes(changes: List<CompanyChange>): List<JSONObject> =
        json("POST", "/api/company/changes", JSONObject().put("changes", JSONArray(changes.map { it.toApi() }))).getJSONArray("results").objects()

    fun sendPhoto(jobId: String, name: String, bytes: ByteArray) { call("PUT", "/api/company/photos/$name?job=$jobId", bytes, "image/jpeg") }
    fun photo(jobId: String, name: String): ByteArray = call("GET", "/api/company/photos/$name?job=$jobId")
}

internal val phoneModel: String get() = Build.MODEL.orEmpty().ifBlank { "Android phone" }
