package com.evanchubbuck.jobtracker

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal fun todayDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

internal fun displayLogDate(date: String): String = runCatching {
    SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)!!)
}.getOrDefault(date)

private fun displayLogTime(context: Context, log: ProgressLog) =
    displayLogDate(log.date) + if (log.postedAt > 0) " · ${DateFormat.getTimeFormat(context).format(Date(log.postedAt))}" else ""

/** Client updates card on the job detail screen: every update, latest first. */
@Composable
internal fun ProgressSection(logs: List<ProgressLog>, uploading: Boolean, linkOn: Boolean, changingLink: Boolean,
                             onPost: () -> Unit, onEdit: (ProgressLog) -> Unit, onDelete: (ProgressLog) -> Unit, onRetry: () -> Unit, onPhoto: (String) -> Unit,
                             onSendLink: () -> Unit, onLinkOff: () -> Unit) {
    val context = LocalContext.current
    GlassCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Client updates", color = UiInk, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            MainButton(onClick = onPost, modifier = Modifier.fillMaxWidth()) { Text("New update") }
            GlassButton(onClick = onSendLink, enabled = !changingLink, modifier = Modifier.fillMaxWidth()) { Text("Send client link") }
            if (linkOn) TextButton(onClick = onLinkOff, enabled = !changingLink) { Text("Turn off client link") }
            when {
                uploading -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("  Sending to client page…", color = muted)
                }
                logs.any { !it.uploaded } -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Some updates aren't on the client page yet.", color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetry) { Text("Retry upload") }
                }
            }
            if (logs.isEmpty()) Text("No updates yet. Clients open the link without a login, and see only the updates you post.", color = muted,
                modifier = Modifier.padding(top = 8.dp))
            logs.forEach { log ->
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(displayLogTime(context, log), color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("${log.percent}%", color = green, fontWeight = FontWeight.Bold)
                }
                LinearProgressIndicator(progress = { log.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                if (log.notes.isNotBlank()) Text(log.notes, color = UiInk)
                if (log.photos.isNotEmpty()) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    log.photos.take(4).forEach { MediaThumb(it, Modifier.size(64.dp).clickable { onPhoto(it) }) }
                    if (log.photos.size > 4) Text("+${log.photos.size - 4}", color = muted, modifier = Modifier.align(Alignment.CenterVertically))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (log.uploaded) "" else "Not sent yet", color = muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onEdit(log) }, enabled = !uploading) { Text("Edit") }
                    TextButton(onClick = { onDelete(log) }, enabled = !uploading) { Text("Delete") }
                }
            }
        }
    }
}

/** Write a new update or correct an earlier one: notes, percent complete, photos and videos. */
@Composable
internal fun ProgressPostScreen(job: Job, editing: Boolean, date: String, notes: String, percent: Int, media: List<String>, saved: List<String>, savingVideos: Int,
                                modifier: Modifier, onNotes: (String) -> Unit, onPercent: (Int) -> Unit, onUseSaved: (List<String>) -> Unit,
                                onPickPhotos: () -> Unit, onTakePhoto: () -> Unit, onPickVideos: () -> Unit, onRecordVideo: () -> Unit,
                                onRemove: (String) -> Unit, onOpen: (String) -> Unit, onPost: () -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val room = UPDATE_MEDIA_MAX - media.size - savingVideos
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
        PageTitle(if (editing) "Edit update" else "New update", "${job.label} · ${displayLogDate(date)}")
        Text("Percent complete: $percent%", color = UiInk, fontWeight = FontWeight.SemiBold)
        Slider(value = percent.toFloat(), onValueChange = { onPercent(it.roundToInt()) }, valueRange = 0f..100f, steps = 19)
        OutlinedTextField(notes, onNotes, label = { Text("What got done?") }, minLines = 4,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
        Text("Photos and videos", color = UiInk, fontWeight = FontWeight.SemiBold)
        Text("${media.size} of $UPDATE_MEDIA_MAX", color = muted, style = MaterialTheme.typography.bodySmall)
        if (saved.isNotEmpty()) FilledTonalButton(onClick = { choosing = true }, enabled = room > 0,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Use ones saved in this job") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            GlassButton(onClick = onTakePhoto, enabled = room > 0, modifier = Modifier.weight(1f)) { Text("Take photo") }
            GlassButton(onClick = onPickPhotos, enabled = room > 0, modifier = Modifier.weight(1f)) { Text("Choose photos") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            GlassButton(onClick = onRecordVideo, enabled = room > 0, modifier = Modifier.weight(1f)) { Text("Record video") }
            GlassButton(onClick = onPickVideos, enabled = room > 0, modifier = Modifier.weight(1f)) { Text("Choose videos") }
        }
        media.forEachIndexed { index, path ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                MediaThumb(path, Modifier.size(72.dp).clickable { onOpen(path) })
                Text("${if (isVideo(path)) "Video" else "Photo"} ${index + 1}", color = UiInk, modifier = Modifier.weight(1f).padding(start = 12.dp))
                TextButton(onClick = { onRemove(path) }) { Text("Remove") }
            }
        }
        if (savingVideos > 0) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(if (savingVideos == 1) "  Getting your video ready…" else "  Getting $savingVideos videos ready…", color = muted)
        }
        if (room <= 0) Text("That's the most one update can hold.", color = muted)
        Spacer(Modifier.height(16.dp))
        MainButton(onClick = onPost, enabled = savingVideos == 0, modifier = Modifier.fillMaxWidth()) { Text(if (editing) "Save and send" else "Post update") }
        Text(if (editing) "This corrects the update your client already has. Your other updates stay as they are."
            else "Your client sees this on the job's link, along with every earlier update.",
            color = muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
    if (choosing) SavedMediaSheet(saved, media, room, onDismiss = { choosing = false }) { choosing = false; onUseSaved(it) }
}

/** Pick from the job's own photos and videos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SavedMediaSheet(saved: List<String>, media: List<String>, room: Int, onDismiss: () -> Unit, onUse: (List<String>) -> Unit) {
    var picked by remember { mutableStateOf(emptyList<String>()) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("Saved in this job", color = UiInk, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(if (picked.size >= room) "That's all this update has room for." else "Tap the ones your client should see.", color = muted,
                modifier = Modifier.padding(bottom = 12.dp))
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(saved, key = { _, path -> path }) { index, path ->
                    val added = alreadyInUpdate(path, media)
                    val on = path in picked
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                        .toggleable(on, enabled = !added && (on || picked.size < room), role = Role.Checkbox) { picked = if (on) picked - path else picked + path }
                        .semantics { contentDescription = "Saved ${if (isVideo(path)) "video" else "photo"} ${index + 1}" }) {
                        MediaThumb(path, Modifier.fillMaxSize().alpha(if (added) 0.4f else 1f))
                        if (added) Text("Added", color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.BottomCenter)
                            .padding(6.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
                        else Checkbox(on, null, Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), RoundedCornerShape(4.dp)))
                    }
                }
            }
            MainButton(onClick = { onUse(picked) }, enabled = picked.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                Text(if (picked.isEmpty()) "Pick photos or videos" else "Add ${picked.size}")
            }
        }
    }
}
