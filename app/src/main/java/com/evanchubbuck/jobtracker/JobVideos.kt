package com.evanchubbuck.jobtracker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4OrientationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Videos live apart from jobs, so phone sync, QR codes, PDFs and client updates are unchanged. */
internal class VideoStore(context: Context) {
    private val prefs = context.getSharedPreferences("job_videos", Context.MODE_PRIVATE)
    val folder = File(context.filesDir, "job_videos")

    /** Full paths, oldest first. */
    fun videos(jobId: String): List<String> = synchronized(lock) {
        val names = runCatching { JSONArray(prefs.getString(jobId, "[]")) }.getOrDefault(JSONArray())
        (0 until names.length()).map { File(folder, names.getString(it)).path }
    }

    /** Moves a finished video into the job. */
    fun add(jobId: String, file: File): Boolean = synchronized(lock) {
        val target = File(folder.apply { mkdirs() }, "${UUID.randomUUID()}.mp4")
        if (!file.renameTo(target)) return false
        write(jobId, videos(jobId) + target.path).also { if (!it) target.delete() }
    }

    fun remove(jobId: String, path: String): Unit = synchronized(lock) {
        if (path in videos(jobId) && write(jobId, videos(jobId) - path)) File(path).delete()
    }

    /** Removes a job's videos once the job is gone for good. */
    fun delete(jobId: String): Unit = synchronized(lock) {
        val paths = videos(jobId)
        if (prefs.edit().remove(jobId).commit()) paths.forEach { File(it).delete() }
    }

    private fun write(jobId: String, paths: List<String>) =
        prefs.edit().putString(jobId, JSONArray(paths.map { File(it).name }).toString()).commit()

    companion object { private val lock = Any() }
}

/** Shrinks new videos one at a time. It outlives the screen, so turning the phone doesn't stop it. */
internal object VideoImports {
    /** Finished videos waiting to join the client update being written, with the job each is for. */
    var readyForUpdate by mutableStateOf(emptyList<Pair<String, String>>())
        private set

    fun takeReadyForUpdate() = readyForUpdate.also { readyForUpdate = emptyList() }

    fun updateKey(jobId: String) = "update:$jobId"

    private val scope = MainScope()
    private val queue = kotlinx.coroutines.sync.Mutex()
    /** How many videos are still being saved for each job. */
    var saving by mutableStateOf(emptyMap<String, Int>())
        private set
    var revision by mutableIntStateOf(0)
    var problem by mutableStateOf("")

    fun workFolder(context: Context) = File(context.cacheDir, "videos").apply { mkdirs() }

    /** Clears what an interrupted import or recording left behind. */
    fun clearOld(context: Context) {
        val yesterday = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        if (saving.isEmpty()) workFolder(context).listFiles()?.filter { it.lastModified() < yesterday }?.forEach { it.delete() }
    }

    /** Saves to the job, or with [forUpdate] only to the client update being written. */
    fun add(context: Context, jobId: String, source: Uri, recording: File? = null, forUpdate: Boolean = false,
        name: String = "${UUID.randomUUID()}.mp4", convert: suspend (Context, Uri, File) -> Unit = if (forUpdate) ::shrinkForClients else ::shrinkVideo) {
        val app = context.applicationContext
        val key = if (forUpdate) updateKey(jobId) else jobId
        saving = saving + (key to (saving[key] ?: 0) + 1)
        scope.launch {
            val output = File(workFolder(app), "${UUID.randomUUID()}.mp4")
            try {
                queue.lock()
                try { convert(app, source, output) } finally { queue.unlock() }
                if (forUpdate) {
                    if (output.length() > UPDATE_VIDEO_BYTES) throw VideoTooLongException()
                    val target = File(ProgressStore(app).photoDir.apply { mkdirs() }, name)
                    if (!output.renameTo(target)) error("Could not save")
                    readyForUpdate = readyForUpdate + (jobId to target.path)
                    return@launch
                }
                val jobs = JobStore(app)
                val exists = (jobs.jobs() + jobs.drafts() + jobs.recycled().map { it.job }).any { it.id == jobId }
                if (exists && !VideoStore(app).add(jobId, output)) error("Could not save")
            } catch (e: CancellationException) {
                throw e
            } catch (_: VideoTooLongException) {
                problem = "That video is too long for a client update, so it was left out. About 1 minute 40 seconds fits. Trim it in your gallery app, then choose it again."
            } catch (_: Exception) {
                problem = "Couldn't save that video. Check that the phone has free space, or try a shorter one."
            } finally {
                output.delete()
                recording?.delete()
                val left = (saving[key] ?: 1) - 1
                saving = if (left > 0) saving + (key to left) else saving - key
                revision++
            }
        }
    }
}

internal class VideoTooLongException : Exception()

internal suspend fun shrinkVideo(context: Context, source: Uri, output: File) = convertVideo(context, source, output, null)

/** Small enough to send, about 2 Mbit/s with sound. The job keeps its own better copy. */
internal suspend fun shrinkForClients(context: Context, source: Uri, output: File) = convertVideo(context, source, output, 1_850_000)

/** Writes an H.264 copy, 720p at most, without the place it was filmed. */
@OptIn(UnstableApi::class)
private suspend fun convertVideo(context: Context, source: Uri, output: File, bitrate: Int?) {
    val shortSide = withContext(Dispatchers.IO) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, source)
            // Don't spend minutes on a video that can't fit.
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (bitrate != null && length > 150_000) throw VideoTooLongException()
            minOf(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(),
                reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt())
        } finally { reader.release() }
    }
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { done ->
            // Only what's needed to play it upright is kept; location and device tags are dropped.
            val muxer = InAppMp4Muxer.Factory { entries -> entries.removeAll { it !is Mp4OrientationData && it !is Mp4TimestampData } }
            val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .apply {
                    if (bitrate != null) setEncoderFactory(DefaultEncoderFactory.Builder(context)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                        .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(128_000).build()).build())
                }.setMuxerFactory(muxer).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.resume(Unit)
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                        done.resumeWithException(exportException)
                }).build()
            val effects = if (shortSide > 720) Effects(emptyList(), listOf(Presentation.createForShortSide(720))) else Effects.EMPTY
            done.invokeOnCancellation { transformer.cancel() }
            transformer.start(EditedMediaItem.Builder(MediaItem.fromUri(source)).setEffects(effects).build(), output.path)
        }
    }
}

private fun videoPicture(path: String): Bitmap? {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(path)
        reader.getFrameAtTime(0)?.let { full ->
            val scale = minOf(1f, 300f / minOf(full.width, full.height))
            Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
        }
    } catch (_: Exception) { null } finally { reader.release() }
}

internal fun photoAndVideoCount(photos: Int, videos: Int) = listOfNotNull(
    if (photos == 0 && videos > 0) null else if (photos == 1) "1 photo" else "$photos photos",
    if (videos == 0) null else if (videos == 1) "1 video" else "$videos videos").joinToString(", ")

internal fun isVideo(path: String) = path.endsWith(".mp4", ignoreCase = true)

/** A photo, or a video's first picture with a play badge. */
@Composable
internal fun MediaThumb(path: String, modifier: Modifier = Modifier) {
    if (!isVideo(path)) return PhotoImage(path, modifier)
    val picture by produceState<ImageBitmap?>(null, path) { value = withContext(Dispatchers.IO) { videoPicture(path)?.asImageBitmap() } }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF263238)), contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = "Video", tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun VideoRow(path: String, number: Int, onPlay: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Play", onClick = onPlay).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        MediaThumb(path, Modifier.size(72.dp))
        Text("Video $number · play", color = UiInk, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        action()
    }
}

/** The video half of the "Photos and videos" step. */
@Composable
internal fun VideoEditor(videos: List<String>, saving: Int, onRecord: () -> Unit, onPick: () -> Unit, onPlay: (String) -> Unit,
    onRemove: (String) -> Unit) {
    var removing by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalButton(onClick = onRecord, modifier = Modifier.weight(1f)) { Text("Record video") }
        OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) { Text("Choose videos") }
    }
    if (saving > 0) Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(if (saving == 1) "Saving video… Keep the app open." else "Saving $saving videos… Keep the app open.", color = muted,
            modifier = Modifier.padding(start = 10.dp))
    }
    videos.forEachIndexed { index, path ->
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                VideoRow(path, index + 1, { onPlay(path) }) {
                    IconButton(onClick = { removing = path }) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Remove video ${index + 1}", tint = muted, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    removing?.let { path -> AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove this video?") },
        text = { Text("It will be deleted from the app. You can't undo this.") },
        confirmButton = { TextButton(onClick = { removing = null; onRemove(path) }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }) }
}

/** Plays one of the app's own videos full screen. */
class VideoPlayerActivity : Activity() {
    private lateinit var player: VideoView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = File(intent.getStringExtra(VIDEO_PATH).orEmpty()).name
        val file = listOf(VideoStore(this).folder, ProgressStore(this).photoDir).map { File(it, name) }.firstOrNull { it.isFile }
            ?: File(VideoStore(this).folder, name)
        player = VideoView(this)
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            fitsSystemWindows = true
            addView(player, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        })
        val controls = MediaController(this)
        controls.setAnchorView(player)
        player.setMediaController(controls)
        player.setOnPreparedListener { player.seekTo(savedInstanceState?.getInt(POSITION) ?: 0); player.start(); controls.show() }
        player.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, "This video can't be played.", Toast.LENGTH_LONG).show()
            finish()
            true
        }
        player.setVideoPath(file.path)
    }

    override fun onPause() { player.pause(); super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt(POSITION, player.currentPosition) }

    companion object {
        private const val VIDEO_PATH = "video_path"
        private const val POSITION = "position"
        fun intent(context: Context, path: String) = Intent(context, VideoPlayerActivity::class.java).putExtra(VIDEO_PATH, path)
    }
}
