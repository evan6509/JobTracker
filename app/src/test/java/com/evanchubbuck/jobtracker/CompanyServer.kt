package com.evanchubbuck.jobtracker

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID

/**
 * Starts a real copy of the server on this computer and points the app at it.
 * Tests are skipped unless COMPANY_SERVER is the server's folder and COMPANY_NODE is Node 22 or newer.
 */
class CompanyServer : ExternalResource() {
    private lateinit var server: Process
    private var port = 0
    val password = "local-test-key-0123456789"
    val address = "https://company.test"
    var offline = false
    var loseReplyTo: String? = null
    val keys = mutableMapOf<Context, String>()
    val log = mutableListOf<String>()

    override fun before() {
        val folder = System.getenv("COMPANY_SERVER")
        val node = System.getenv("COMPANY_NODE")
        assumeTrue(folder != null && node != null)
        port = ServerSocket(0).use { it.localPort }
        server = ProcessBuilder(node, File(folder!!, "local.js").path).redirectErrorStream(true)
            .redirectOutput(File.createTempFile("company", ".log")).apply {
                environment()["PORT"] = "$port"
                environment()["UPLOAD_KEY"] = password
                environment()["SITE_ORIGIN"] = "https://localhost"
                environment()["DATA_DIR"] = File.createTempFile("company", "").let { it.delete(); it.path }
            }.start()
        repeat(100) { if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return@repeat else Thread.sleep(50) }
        CompanyHttp.current = CompanyHttp(::send)
        KeyVault.open = { context -> object : KeyVault {
            override fun save(key: String) { keys[context] = key }
            override fun load() = keys[context]
            override fun clear() { keys.remove(context) }
        } }
    }

    override fun after() { if (::server.isInitialized) server.destroy() }

    /** Plain HTTP/1.0, because this computer's Java can't send PATCH the way a phone does. */
    private fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): CompanyReply {
        if (offline) throw IOException("offline")
        val path = URL(url).file
        log += "$method $path"
        Socket("127.0.0.1", port).use { socket ->
            val out = socket.getOutputStream()
            val head = "$method $path HTTP/1.0\r\nHost: company.test\r\n" + headers.map { "${it.key}: ${it.value}\r\n" }.joinToString("") +
                (if (body != null) "Content-Length: ${body.size}\r\n" else "") + "\r\n"
            out.write(head.toByteArray())
            if (body != null) out.write(body)
            out.flush()
            val reply = socket.getInputStream().readBytes()
            if (loseReplyTo != null && path.contains(loseReplyTo!!)) { loseReplyTo = null; throw IOException("reply lost") }
            val split = String(reply, Charsets.ISO_8859_1).indexOf("\r\n\r\n")
            return CompanyReply(String(reply, 9, 3).toInt(), reply.copyOfRange(split + 4, reply.size))
        }
    }
}

/** A made-up phone with its own files and settings. */
internal class Phone(name: String) : ContextWrapper(RuntimeEnvironment.getApplication()) {
    private val tag = "$name-${UUID.randomUUID()}"
    private val files = File(baseContext.filesDir, tag).apply { mkdirs(); ShadowStatFs.registerStats(this, 1_000_000, 900_000, 900_000) }
    override fun getApplicationContext() = this
    override fun getFilesDir() = files
    override fun getSharedPreferences(name: String, mode: Int) = baseContext.getSharedPreferences("$tag-$name", mode)
    var clock = 0L
    var open = ""
    var sync = newSync()
    private fun newSync() = CompanySync(this, { System.currentTimeMillis() + clock }) { open }
    /** Closes and reopens the app. */
    fun restart() { sync = newSync() }
    val state get() = sync.store.state()
    val jobs get() = JobStore(this).jobs()
    fun job(title: String) = jobs.single { it.title == title }
    fun add(job: Job) = JobStore(this).let { it.saveJobs(it.jobs() + job) }
    fun edit(id: String, change: (Job) -> Job) = JobStore(this).let { store -> store.saveJobs(store.jobs().map { if (it.id == id) change(it).copy(updatedAt = System.currentTimeMillis()) else it }) }
    fun run() = runBlocking { withTimeout(20_000) { sync.run() } }
    fun photo(color: Int): String {
        val file = File(File(files, "photos").apply { mkdirs() }, "capture-${UUID.randomUUID()}.jpg")
        val image = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.path
    }
}
