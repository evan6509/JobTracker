package com.evanchubbuck.jobtracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** Daily progress card on the job detail screen: latest update first, then the job's history. */
@Composable
internal fun ProgressSection(logs: List<ProgressLog>, uploading: Boolean, linkOn: Boolean, changingLink: Boolean,
                             onPost: () -> Unit, onRetry: () -> Unit, onPhoto: (String) -> Unit,
                             onSendLink: () -> Unit, onLinkOff: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp)) {
            Text("Client updates", color = UiInk, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onPost, modifier = Modifier.fillMaxWidth()) {
                Text(if (logs.any { it.date == todayDate() }) "Edit today's update" else "Post today's update")
            }
            OutlinedButton(onClick = onSendLink, enabled = !changingLink, modifier = Modifier.fillMaxWidth()) { Text("Send client link") }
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
                    Text(displayLogDate(log.date), color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("${log.percent}%", color = green, fontWeight = FontWeight.Bold)
                }
                LinearProgressIndicator(progress = { log.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                if (log.notes.isNotBlank()) Text(log.notes, color = UiInk)
                if (log.photos.isNotEmpty()) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    log.photos.take(4).forEach { PhotoImage(it, Modifier.size(64.dp).clickable { onPhoto(it) }) }
                    if (log.photos.size > 4) Text("+${log.photos.size - 4}", color = muted, modifier = Modifier.align(Alignment.CenterVertically))
                }
                if (!log.uploaded) Text("Not sent yet", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Write today's update: notes, percent complete and photos. */
@Composable
internal fun ProgressPostScreen(job: Job, date: String, notes: String, percent: Int, photos: List<String>, modifier: Modifier,
                                onNotes: (String) -> Unit, onPercent: (Int) -> Unit, onPickPhotos: () -> Unit,
                                onTakePhoto: () -> Unit, onRemovePhoto: (String) -> Unit, onPhoto: (String) -> Unit,
                                onPost: () -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
        PageTitle("Today's update", "${job.label} · ${displayLogDate(date)}")
        Text("Percent complete: $percent%", color = UiInk, fontWeight = FontWeight.SemiBold)
        Slider(value = percent.toFloat(), onValueChange = { onPercent(it.roundToInt()) }, valueRange = 0f..100f, steps = 19)
        OutlinedTextField(notes, onNotes, label = { Text("What got done today?") }, minLines = 4,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
        Text("Photos", color = UiInk, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            OutlinedButton(onClick = onTakePhoto, enabled = photos.size < 10) { Text("Take photo") }
            OutlinedButton(onClick = onPickPhotos, enabled = photos.size < 10) { Text("Choose photos") }
        }
        photos.forEachIndexed { index, path ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PhotoImage(path, Modifier.size(72.dp).clickable { onPhoto(path) })
                Text("Photo ${index + 1}", color = UiInk, modifier = Modifier.weight(1f).padding(start = 12.dp))
                TextButton(onClick = { onRemovePhoto(path) }) { Text("Remove") }
            }
        }
        if (photos.size >= 10) Text("Up to 10 photos per day.", color = muted)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onPost, modifier = Modifier.fillMaxWidth()) { Text("Post update") }
        Text("Your client sees this on the job's link, along with every earlier update. Posting again today replaces today's update.",
            color = muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}
