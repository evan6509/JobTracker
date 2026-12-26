package com.evanchubbuck.jobtracker

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun RequestsScreen(requests: List<EstimateRequest>, loading: Boolean, error: String, alertsOn: Boolean, modifier: Modifier,
    onAlerts: () -> Unit, onRefresh: () -> Unit, onCall: (String) -> Unit, onMakeJob: (EstimateRequest) -> Unit,
    onDelete: (EstimateRequest) -> Unit) {
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PageTitle("Estimate requests", "Sent from your website.")
            if (!alertsOn) OutlinedCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Get a notification when a request comes in. The app checks about every 15 minutes.", color = UiInk, modifier = Modifier.weight(1f))
                    TextButton(onClick = onAlerts) { Text("Turn on") }
                }
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            else if (!loading && requests.isEmpty()) Text("No requests yet.", color = muted)
            TextButton(onClick = onRefresh, enabled = !loading) { Text(if (loading) "Checking…" else "Refresh") }
        }
        items(requests, key = { it.id }) { request ->
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(16.dp)) {
                    Text(request.project, color = UiInk, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    Text(DateUtils.getRelativeTimeSpanString(request.receivedAt).toString(), color = muted,
                        style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(request.name, request.phone, request.email, request.address, request.timing)
                                .filter { it.isNotBlank() }.forEach { Text(it, color = UiInk) }
                            Text(request.details, color = muted)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { onCall(request.phone) }, modifier = Modifier.weight(1f)) { Text("Call") }
                        OutlinedButton(onClick = { onMakeJob(request) }, modifier = Modifier.weight(1f)) { Text("Make a job") }
                    }
                    TextButton(onClick = { onDelete(request) }) { Text("Delete") }
                }
            }
        }
    }
}
