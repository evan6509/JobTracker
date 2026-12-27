package com.evanchubbuck.jobtracker

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Bumped when a company photo arrives, so pictures on screen load it. */
internal object PhotoFiles {
    var revision by mutableIntStateOf(0)
        private set
    fun changed() { revision++ }
}

/** How one job relates to the company, for the screens that show it. */
internal data class JobSharing(val company: Boolean = false, val private: Boolean = false, val hidden: Set<SyncCategory> = emptySet(),
    val canEdit: Boolean = true, val waiting: Boolean = false, val clash: Boolean = false) {
    val note get() = when {
        clash -> "Two versions. Open to choose."
        private -> "Only on this phone"
        waiting -> "Waiting to send"
        company && !canEdit -> "View only"
        else -> ""
    }
}

/** Everything the company screens share, and the loop that refreshes while the app is open. */
internal class CompanyModel(context: Context, private val scope: CoroutineScope) {
    @Volatile var openJob = ""
    val sync = CompanySync(context, openJob = { openJob })
    private val store = sync.store
    var state by mutableStateOf(store.state())
        private set
    private var waitingJobs by mutableStateOf(emptySet<String>())
    var busy by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    /** Why the last refresh failed, blank when it worked. */
    var problem by mutableStateOf("")
        private set
    var lastRefresh by mutableLongStateOf(0L)
        private set
    /** The answer to something the person asked for. */
    var message by mutableStateOf("")
    var phones by mutableStateOf<List<CompanyPhone>>(emptyList())
        private set
    var bin by mutableStateOf<List<DeletedJob>>(emptyList())
        private set
    var editing by mutableStateOf<CompanyPhone?>(null)
    var code by mutableStateOf<Pair<String, Long>?>(null)
    var picked by mutableStateOf(emptySet<String>())
    private var failures = 0
    private var lastTry = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun sharing(job: Job): JobSharing {
        val state = state
        if (!state.linked) return JobSharing()
        val company = state.isCompany(job.id)
        return JobSharing(company, job.id in state.private, state.hidden(job.id), !company || state.canEdit,
            job.id in waitingJobs, state.jobs[job.id]?.clashes()?.isNotEmpty() == true)
    }

    val clashing get() = state.jobs.filterValues { it.clashes().isNotEmpty() }.keys
    val waiting get() = waitingJobs.size + state.queue.size
    /** The one line on the home screen, only when something needs the person. */
    val note get() = when {
        state.removed -> "Removed from the company"
        state.relink -> "Link this phone again"
        state.choosing -> "Choose jobs to share"
        clashing.isNotEmpty() -> if (clashing.size == 1) "1 job has two versions" else "${clashing.size} jobs have two versions"
        state.notSent.isNotEmpty() -> "Changes not sent"
        else -> ""
    }

    /** Reads the saved state again. Working out what's unsent looks at photos, so it stays off the screen's thread. */
    suspend fun reload() {
        val (next, unsent) = withContext(Dispatchers.IO) {
            val now = store.state()
            val names = store.names
            now to if (!now.linked) emptySet() else store.jobs.jobs().filter { job ->
                job.id in now.sharing || now.jobs[job.id]?.let { unsentGroups(job, it, names).isNotEmpty() } == true
            }.map { it.id }.toSet()
        }
        state = next
        waitingJobs = unsent
    }

    /** Runs while the app is on screen. */
    suspend fun keepFresh() {
        while (true) {
            if (state.linked && !state.relink) {
                // Coming back to the app may try sooner than the wait, but not more than once a minute after a failure.
                val rest = 60_000 - (System.currentTimeMillis() - lastTry)
                if (failures > 0 && rest in 1..60_000) delay(rest)
                refresh()
            }
            withTimeoutOrNull(if (failures == 0) 60_000 + Random.nextLong(5_000) else BACKOFF[minOf(failures, BACKOFF.size) - 1] * 60_000L) { wake.receive() }
        }
    }

    /** Sends a change soon after it's made. While the server is refusing calls, changes wait for the next try. */
    fun changed() { scope.launch { reload(); if (failures == 0) wake.trySend(Unit) } }
    fun tryNow() { if (failures == 0 || System.currentTimeMillis() - lastTry >= 60_000) wake.trySend(Unit) }

    private suspend fun refresh() {
        refreshing = true
        lastTry = System.currentTimeMillis()
        try {
            sync.run()
            failures = 0
            problem = ""
            lastRefresh = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = (e as? CompanyException)?.message ?: "Couldn't refresh. Your changes are saved and will be sent later."
            // Being offline isn't the server's limit, so that just tries again in a minute.
            failures = if (e is CompanyException && (e.code == 429 || e.code >= 500)) failures + 1 else 0
        } finally {
            refreshing = false
            withContext(kotlinx.coroutines.NonCancellable) { reload() }
        }
    }

    /** Runs something the person tapped, and shows them if it fails. */
    fun ask(done: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block(); done() } catch (e: CancellationException) { throw e } catch (e: CompanyException) {
                message = when (e.error) {
                    "access_changed" -> "Another boss just changed this phone. Open it again to see the latest."
                    else -> e.message.orEmpty()
                }
            } catch (_: Exception) { message = "That didn't work. Try again." } finally {
                busy = false
                reload()
            }
        }
    }

    /** Every job starts ticked for a new boss. Anyone else, or a phone linking again, picks them one by one. */
    private suspend fun link(tickAll: Boolean, block: suspend () -> Unit) {
        val again = state.linked
        block()
        failures = 0
        picked = if (tickAll && !again) withContext(Dispatchers.IO) { store.jobs.jobs() }.map { it.id }.toSet() else emptySet()
        reload()
        wake.trySend(Unit)
    }
    fun setUpBoss(server: String, password: String, name: String, done: () -> Unit) = ask(done) {
        link(true) { sync.setUpBoss(server, password, name) }
    }
    fun join(server: String, code: String, done: () -> Unit) = ask(done) {
        link(false) { sync.join(server, code) }
    }
    fun loadBoss() {
        if (state.boss && !state.relink) ask {
            sync.boss { it.phones() to it.bin() }.let { (all, deleted) -> phones = all; bin = deleted }
        }
    }
    /** Saves a choice on this phone. It never waits for the server, so a tap during a refresh still counts. */
    fun local(block: suspend () -> Unit) {
        scope.launch {
            try { withContext(Dispatchers.IO) { block() } } catch (e: CancellationException) { throw e } catch (_: Exception) {
                message = "That didn't work. Try again."
            }
            changed()
        }
    }

    private companion object { val BACKOFF = listOf(2, 4, 8, 16, 30) }
}

@Composable
internal fun rememberCompanyModel(context: Context): CompanyModel {
    val scope = rememberCoroutineScope()
    return remember { CompanyModel(context.applicationContext, scope) }
}

@Composable
private fun Page(modifier: Modifier, title: String, subtitle: String = "", content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp)) { PageTitle(title, subtitle); content() }

@Composable
private fun Section(title: String) =
    Text(title, color = muted, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))

@Composable
private fun Info(content: @Composable ColumnScope.() -> Unit) = GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun Tick(label: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, onChange, enabled = enabled)
        Text(label, color = if (enabled) UiInk else muted)
    }

@Composable
internal fun CompanyScreen(company: CompanyModel, jobs: List<Job>, modifier: Modifier, serverUrl: String, serverKey: String,
    onScan: () -> Unit, onOpen: (String) -> Unit, onPick: () -> Unit, onPhone: (CompanyPhone?) -> Unit) {
    val state = company.state
    LaunchedEffect(state.linked, state.boss) { company.loadBoss() }
    Page(modifier, "Company phones", if (state.linked) "" else "Share jobs between the phones in your company.") {
        if (state.removed) Info {
            Text("This phone was removed from the company", color = UiInk, fontWeight = FontWeight.SemiBold)
            Text("The company's jobs were deleted from this phone. Your own jobs are still here.", color = muted)
            TextButton(onClick = { company.local { company.sync.store.change { this.state = this.state.copy(removed = false) } } }, enabled = !company.busy) { Text("OK") }
        }
        NotSentList(company)
        if (!state.linked || state.relink) LinkForm(company, serverUrl, serverKey, onScan, onPick)
        if (state.linked) Linked(company, jobs, onOpen, onPick, onPhone)
    }
}

@Composable
private fun ColumnScope.LinkForm(company: CompanyModel, serverUrl: String, serverKey: String, onScan: () -> Unit, onPick: () -> Unit) {
    val state = company.state
    var name by remember { mutableStateOf(phoneModel) }
    var server by remember { mutableStateOf(state.server.ifBlank { serverUrl.trim() }) }
    var code by remember { mutableStateOf("") }
    if (state.relink) Info { Text(RELINK, color = UiInk, fontWeight = FontWeight.SemiBold) }
    else Text("Your jobs, drafts and photos are copied on this phone first. You choose which jobs to share.", color = muted)
    Section("Join with a code")
    Info {
        Text("Ask your boss to tap Add a phone, then scan the code on their screen.", color = UiInk)
        MainButton(onClick = onScan, enabled = !company.busy, modifier = Modifier.fillMaxWidth()) { Text("Scan the code") }
        OutlinedTextField(server, { server = it }, label = { Text("Server address") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("https://requests.example.com") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(code, { code = it }, label = { Text("Code") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false))
        GlassButton(onClick = { company.join(server, cleanCode(code), onPick) }, enabled = !company.busy && cleanCode(code).length == 10 && isServerUrl(server),
            modifier = Modifier.fillMaxWidth()) { Text("Join with a code") }
    }
    Section("Boss")
    Info {
        Text("A boss phone sees every job and decides what the other phones see.", color = UiInk)
        if (!isServerUrl(serverUrl) || serverKey.isBlank()) Text("Add your server address and password in Settings first.", color = muted)
        else {
            OutlinedTextField(name, { name = it }, label = { Text("This phone's name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            GlassButton(onClick = { company.setUpBoss(serverUrl.trim(), serverKey.trim(), name.trim(), onPick) },
                enabled = !company.busy && name.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Set up as boss phone") }
        }
    }
    if (!state.linked) {
        val hasCopy = remember { company.sync.store.backup.latest() != null }
        if (hasCopy) Info {
            Text("This phone has a copy of its jobs from before it was linked.", color = UiInk)
            TextButton(onClick = { company.local {
                val count = company.sync.store.backup.restoreMissing()
                company.message = if (count == 0) "All of those jobs are already on this phone." else if (count == 1) "1 job was put back." else "$count jobs were put back."
            } }, enabled = !company.busy) { Text("Put back missing jobs") }
        }
    }
    if (company.busy) CircularProgressIndicator()
}

internal fun cleanCode(code: String) = code.filterNot { it.isWhitespace() || it == '-' }.uppercase()

@Composable
private fun ColumnScope.Linked(company: CompanyModel, jobs: List<Job>, onOpen: (String) -> Unit, onPick: () -> Unit, onPhone: (CompanyPhone?) -> Unit) {
    val state = company.state
    var leaving by remember { mutableStateOf(false) }
    var purge by remember { mutableStateOf<DeletedJob?>(null) }
    if (!state.relink) Info {
        Text(if (state.boss) "This is a boss phone" else if (state.canEdit) "This is a crew phone" else "This is a crew phone. View only.",
            color = UiInk, fontWeight = FontWeight.SemiBold)
        Text(when {
            company.refreshing -> "Refreshing…"
            company.problem.isNotBlank() -> company.problem
            company.lastRefresh > 0 -> "Up to date. Refreshes every minute while the app is open."
            else -> "Not refreshed yet"
        }, color = muted)
        if (company.waiting > 0) Text("Waiting to send: ${company.waiting}", color = UiInk)
        GlassButton(onClick = { company.tryNow() }, enabled = !company.refreshing) { Text("Refresh now") }
    }
    if (company.clashing.isNotEmpty()) {
        Section("Two versions")
        jobs.filter { it.id in company.clashing }.forEach { job ->
            GlassButton(onClick = { onOpen(job.id) }, modifier = Modifier.fillMaxWidth()) { Text("Choose for ${job.label}") }
        }
    }
    if (state.canEdit) {
        Spacer(Modifier.height(10.dp))
        GlassButton(onClick = { company.picked = emptySet(); onPick() }, modifier = Modifier.fillMaxWidth()) { Text("Choose jobs to share") }
    }
    if (state.boss && !state.relink) {
        Section("Phones")
        MainButton(onClick = { onPhone(null) }, enabled = !company.busy, modifier = Modifier.fillMaxWidth()) { Text("Add a phone") }
        Spacer(Modifier.height(10.dp))
        company.phones.forEach { phone ->
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp).clickable { onPhone(phone) }) {
                Column(Modifier.padding(16.dp)) {
                    Text(phone.name.ifBlank { "Phone" } + if (phone.id == state.phoneId) " (this phone)" else "", color = UiInk, fontWeight = FontWeight.SemiBold)
                    Text(phoneSummary(phone), color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (company.bin.isNotEmpty()) {
            Section("Deleted company jobs")
            company.bin.forEach { job ->
                Info {
                    Text(job.name.ifBlank { "Untitled job" }, color = UiInk, fontWeight = FontWeight.SemiBold)
                    if (job.deletedAt > 0) Text("Deleted ${ago(job.deletedAt)}", color = muted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton(onClick = { company.ask({ company.loadBoss() }) { company.binAction("restore", job.id) } }, enabled = !company.busy) { Text("Restore") }
                        TextButton(onClick = { purge = job }, enabled = !company.busy) { Text("Delete forever", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    Section("Leave")
    TextButton(onClick = { leaving = true }, enabled = !company.busy) { Text("Leave company", color = MaterialTheme.colorScheme.error) }
    purge?.let { job -> AlertDialog(onDismissRequest = { purge = null }, title = { Text("Delete ${job.name.ifBlank { "this job" }} forever?") },
        text = { Text("This removes the job and its photos for every phone in the company. You can't undo this.") },
        confirmButton = { TextButton(onClick = { purge = null; company.ask({ company.loadBoss() }) { company.binAction("purge", job.id) } }) {
            Text("Delete forever", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { purge = null }) { Text("Cancel") } }) }
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("Leave company?") },
        text = { Text((if (state.boss) "The company's jobs stay on this phone as your own copies, and stop updating."
            else "The company's jobs and photos are deleted from this phone. Jobs marked Only on this phone stay.") +
            if (company.waiting > 0) "\n\n${company.waiting} of your changes haven't been sent yet, so the company won't get them." else "") },
        confirmButton = { TextButton(onClick = { leaving = false; company.ask { company.sync.leave() } }) { Text("Leave company", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Stay") } })
}

/** Restores or purges right away, so the lists on screen are right afterwards. */
internal suspend fun CompanyModel.binAction(op: String, jobId: String) {
    withContext(Dispatchers.IO) { sync.queue(op, jobId) }
    sync.run()
}

private fun ago(time: Long) = DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

private fun phoneSummary(phone: CompanyPhone) = listOf(
    if (phone.role == "boss") "Boss" else "Crew, " + (if (phone.access.allJobs) "all jobs" else if (phone.access.jobs.size == 1) "1 job" else "${phone.access.jobs.size} jobs") +
        if (phone.access.canEdit) "" else ", view only",
    if (phone.lastSeen > 0) "last seen ${ago(phone.lastSeen)}" else "not seen yet").joinToString(" · ")

@Composable
private fun NotSentList(company: CompanyModel) {
    val entries = company.state.notSent
    if (entries.isEmpty()) return
    Section("Changes not sent")
    entries.forEach { entry ->
        Info {
            Text(entry.label, color = UiInk, fontWeight = FontWeight.SemiBold)
            Text(entry.reason, color = UiInk)
            entry.lines.forEach { Text(it, color = muted) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entry.job != null) GlassButton(onClick = { company.local { company.sync.dismiss(entry.id, true) } }, enabled = !company.busy) { Text("Keep on this phone") }
                TextButton(onClick = { company.local { company.sync.dismiss(entry.id, false) } }, enabled = !company.busy) { Text(if (entry.job != null) "Discard" else "OK") }
            }
        }
    }
}

internal fun hiddenWarning(groups: Collection<SyncCategory>): String {
    val words = groups.sorted().map { if (it == SyncCategory.COSTS) "prices" else it.label.lowercase() }
    val list = if (words.size < 2) words.joinToString() else words.dropLast(1).joinToString(", ") + " and " + words.last()
    return "Your boss will get the $list. They'll be hidden on this phone after you share."
}

@Composable
internal fun ShareJobsScreen(company: CompanyModel, jobs: List<Job>, modifier: Modifier, onDone: () -> Unit) {
    val choices = jobs.filter { !company.state.isCompany(it.id) && it.id !in company.state.sharing }
    val names = company.sync.store.names
    val hidden = choices.filter { it.id in company.picked }.flatMap { company.state.access.wouldHide(it, names) }.distinct()
    Page(modifier, "Choose jobs to share", "Jobs you don't tick stay private and are marked Only on this phone.") {
        if (choices.isEmpty()) Text("Every job on this phone is already shared.", color = muted)
        else {
            Row {
                TextButton(onClick = { company.picked = choices.map { it.id }.toSet() }) { Text("Select all") }
                TextButton(onClick = { company.picked = emptySet() }) { Text("Clear") }
            }
            Info { choices.forEach { job ->
                Tick(job.label, job.id in company.picked) { on -> company.picked = if (on) company.picked + job.id else company.picked - job.id }
            } }
        }
        if (hidden.isNotEmpty()) Text(hiddenWarning(hidden), color = UiInk, modifier = Modifier.padding(bottom = 10.dp))
        val count = choices.count { it.id in company.picked }
        MainButton(onClick = { company.local { company.sync.share(company.picked) }; onDone() }, enabled = !company.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (count == 0) "Keep all on this phone" else "Share with company ($count)")
        }
    }
}

/** Adds a phone when [CompanyModel.editing] has no id yet, otherwise changes one. */
@Composable
internal fun PhoneAccessScreen(company: CompanyModel, jobs: List<Job>, modifier: Modifier, onDone: () -> Unit) {
    val phone = company.editing ?: return
    val adding = phone.id.isBlank()
    val access = phone.access
    fun change(next: CompanyAccess) { company.editing = phone.copy(access = next) }
    var removing by remember { mutableStateOf(false) }
    company.code?.let { (code, expires) -> return AddPhoneCode(company.state.server, code, expires, phone, modifier) }
    Page(modifier, if (adding) "Add a phone" else phone.name.ifBlank { "Phone" }) {
        OutlinedTextField(phone.name, { company.editing = phone.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Section("Role")
        Info {
            val web = phone.platform == "web"
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Boss phone", color = UiInk)
                    Text(if (web) "This phone uses the web page, so it can't be a boss phone." else "Sees every job and manages phones", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(phone.role == "boss", { company.editing = phone.copy(role = if (it) "boss" else "crew",
                    access = if (it) phone.access else if (adding) phone.access else CompanyAccess()) }, enabled = !web)
            }
        }
        if (phone.role != "boss") {
            Section("Jobs this phone sees")
            Info {
                Tick("All jobs, including new ones", access.allJobs) { change(access.copy(allJobs = it)) }
                if (!access.allJobs) Text("This phone only keeps the jobs you tick, including ones it added itself.", color = muted, style = MaterialTheme.typography.bodySmall)
                if (!access.allJobs) jobs.filter { it.id in company.state.jobs }.forEach { job ->
                    Tick(job.label, job.id in access.jobs) { on -> change(access.copy(jobs = if (on) access.jobs + job.id else access.jobs - job.id)) }
                }
            }
            Section("Details this phone sees")
            Info { SyncCategory.entries.forEach { group -> Tick(group.label, group in access.groups) { change(access.withGroup(group, it)) } } }
            Info {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Can edit", color = UiInk, modifier = Modifier.weight(1f))
                    Switch(access.canEdit, { change(access.copy(canEdit = it)) })
                }
                Text(if (access.canEdit) "This phone can change what it sees and add new jobs." else "View only", color = muted)
            }
        }
        MainButton(onClick = {
            if (adding) company.ask { company.code = company.sync.boss { it.newCode(phone.name.trim(), phone.role, access) } }
            else company.ask({ onDone(); company.tryNow() }) { company.sync.boss { it.savePhone(phone.copy(name = phone.name.trim(),
                access = if (phone.role == "boss") CompanyAccess.everything else access)) } }
        }, enabled = !company.busy && phone.name.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (adding) "Make a code" else "Save") }
        if (!adding && phone.id != company.state.phoneId) TextButton(onClick = { removing = true }, enabled = !company.busy) {
            Text("Remove phone", color = MaterialTheme.colorScheme.error)
        }
    }
    if (removing) AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove ${phone.name.ifBlank { "this phone" }}?") },
        text = { Text("It loses access right away. The company's jobs are deleted from it the next time it connects.") },
        confirmButton = { TextButton(onClick = { removing = false; company.ask(onDone) { company.sync.boss { it.removePhone(phone.id) } } }) {
            Text("Remove phone", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } })
}

@Composable
private fun AddPhoneCode(server: String, code: String, expires: Long, phone: CompanyPhone, modifier: Modifier) {
    val bitmap = remember(code) { qrBitmap("$server/crew#code=$code") }
    var left by remember(code) { mutableLongStateOf(expires - System.currentTimeMillis()) }
    LaunchedEffect(code) { while (left > 0) { delay(1000); left = expires - System.currentTimeMillis() } }
    Page(modifier, "Add ${phone.name}", "On the other phone, open Company phones and tap Scan the code. An iPhone can also use its camera.") {
        if (left <= 0) Text("This code has expired. Go back and make a new one.", color = MaterialTheme.colorScheme.error)
        else {
            if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "Code to add a phone", modifier = Modifier.fillMaxWidth().height(300.dp))
            Spacer(Modifier.height(16.dp))
            Info {
                Text("Or type this in", color = muted)
                Text(code.chunked(5).joinToString(" "), color = UiInk, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("Server address: $server", color = UiInk)
                Text("Works once, for the next ${left / 60_000 + 1} min.", color = muted)
            }
        }
    }
}

@Composable
internal fun JobSharingCard(sharing: JobSharing, onShare: () -> Unit, onChoose: () -> Unit) {
    if (sharing.note.isBlank()) return
    GlassCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (sharing.clash) "Two phones changed this job" else sharing.note, color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (sharing.clash) TextButton(onClick = onChoose) { Text("Choose") }
            else if (sharing.private) TextButton(onClick = onShare) { Text("Share with company") }
        }
    }
}

@Composable
internal fun ClashScreen(company: CompanyModel, job: Job, modifier: Modifier, onDone: () -> Unit) {
    val link = company.state.jobs[job.id]
    val groups = link?.clashes().orEmpty()
    LaunchedEffect(groups.isEmpty()) { if (groups.isEmpty()) onDone() }
    if (link == null) return
    val names = company.sync.store.names
    val joining = link.joining
    Page(modifier, job.label, if (joining) "The company already has this job, and some details differ."
        else "Someone else changed the same details. Choose which version to keep.") {
        groups.forEach { group ->
            val next = link.groups.getValue(group).next!!.value
            val mine = job.group(group, names, link)
            val items = (job.inventory + (link.groups[SyncCategory.INVENTORY]?.next?.value as? List<*>).orEmpty().map { it as InventoryItem }).associate { it.id to it.name }
            Info {
                Text(group.label, color = UiInk, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Mine", color = muted, style = MaterialTheme.typography.labelLarge)
                Text(describeGroup(group, mine, items), color = UiInk)
                HorizontalDivider()
                Text(if (joining) "The company's" else "Theirs", color = muted, style = MaterialTheme.typography.labelLarge)
                Text(describeGroup(group, next, items), color = UiInk)
                if (!joining) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton(onClick = { company.local { company.sync.choose(job.id, listOf(group), Keep.MINE) } }, enabled = !company.busy) { Text("Keep mine") }
                    GlassButton(onClick = { company.local { company.sync.choose(job.id, listOf(group), Keep.THEIRS) } }, enabled = !company.busy) { Text("Keep theirs") }
                }
            }
        }
        if (joining) {
            MainButton(onClick = { company.local { company.sync.choose(job.id, groups, Keep.THEIRS) } }, enabled = !company.busy, modifier = Modifier.fillMaxWidth()) { Text("Use the company's copy") }
            if (company.state.canEdit) GlassButton(onClick = { company.local { company.sync.choose(job.id, groups, Keep.MINE) } }, enabled = !company.busy, modifier = Modifier.fillMaxWidth()) { Text("Use mine") }
        }
    }
}
