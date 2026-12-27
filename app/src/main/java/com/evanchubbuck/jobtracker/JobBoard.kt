package com.evanchubbuck.jobtracker

import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import android.icu.util.TimeZone
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun JobBoardHeading(jobs: List<Job>, onNew: () -> Unit) {
    val active = remember(jobs) { jobs.count { it.state == Job.ACTIVE } }
    Column(Modifier.padding(top = 14.dp, bottom = 8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Your jobs", Modifier.semantics { heading() }, color = UiInk, style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
            if (jobs.isNotEmpty()) NewJobButton(onNew)
        }
        if (jobs.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(painterResource(R.drawable.ic_job_book), null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp))
                Text("No jobs planned", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.titleLarge)
                NewJobButton(onNew)
            }
        } else {
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatusLabel("$active active", MaterialTheme.colorScheme.primary)
                StatusLabel("${jobs.size - active} planning", planningColor())
            }
        }
    }
}

@Composable
private fun NewJobButton(onNew: () -> Unit) {
    Button(onClick = onNew, shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        Icon(painterResource(R.drawable.ic_add), null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("New job", fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun StatusLabel(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(7.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun planningColor(): Color =
    if (UiCanvas.luminance() > 0.5f) Color(0xFF865000) else Color(0xFFFFC16B)

@Composable
internal fun JobStatus(job: Job) {
    val color = when (job.state) {
        Job.ACTIVE -> MaterialTheme.colorScheme.primary
        Job.PLANNED -> planningColor()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(job.displayState(), color = color, style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
        modifier = Modifier.background(color.copy(alpha = 0.12f), MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 9.dp, vertical = 4.dp))
}

@Composable
internal fun JobBoardActions(draftCount: Int, onDrafts: () -> Unit, onScan: () -> Unit, onSync: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                BoardAction("Drafts ($draftCount)", R.drawable.ic_drafts, onDrafts)
                BoardAction("Scan job QR", R.drawable.ic_scan_qr, onScan)
                BoardAction("Sync phones", R.drawable.ic_sync, onSync)
            }
        }
    }
}

@Composable
private fun RowScope.BoardAction(label: String, icon: Int, onClick: () -> Unit) {
    Column(Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelMedium, color = UiInk, textAlign = TextAlign.Center)
    }
}

internal fun Modifier.jobCardActions(index: Int, lastIndex: Int, onReorder: (Int, Int) -> Unit,
    onDelete: () -> Unit): Modifier = semantics {
    customActions = buildList {
        fun move(label: String, to: Int) {
            add(CustomAccessibilityAction(label) { onReorder(index, to); true })
        }
        if (index > 0) move("Move up", index - 1)
        if (index < lastIndex) move("Move down", index + 1)
        if (index > 0) move("Move to top", 0)
        add(CustomAccessibilityAction("Delete job") { onDelete(); true })
    }
}

@Composable
internal fun JobCardActions(job: Job, onNavigate: (String) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    HorizontalDivider(Modifier.padding(top = 14.dp, bottom = 10.dp))
    FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("View details", color = primary, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(6.dp))
            Icon(painterResource(R.drawable.ic_arrow_forward), null, tint = primary, modifier = Modifier.size(17.dp))
        }
        if (job.address.isNotBlank()) {
            FilledTonalButton(onClick = { onNavigate(job.address) }, shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Icon(painterResource(R.drawable.ic_navigation), null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Navigate")
            }
        }
    }
}

@Composable
internal fun boardSchedule(job: Job): String {
    val clock = LocalJobTimeFormat.current
    return remember(job.startDate, job.endDate, job.startTime, job.timeZone, clock) {
        val start = parseDate(job.startDate, job.timeZone)
        val end = if (job.endDate.isBlank()) start else parseDate(job.endDate, job.timeZone)
        if (start == null || end == null || end < start) return@remember scheduleSummary(job, clock)

        val dates = DateIntervalFormat.getInstance("yMMMd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(job.timeZone)
        }.format(DateInterval(start, end))
        if (job.startTime.isBlank()) dates else "$dates · starts\u00a0${displayTime(job.startTime, clock)}"
    }
}
