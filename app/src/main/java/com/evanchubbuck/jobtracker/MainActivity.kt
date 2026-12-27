package com.evanchubbuck.jobtracker

import android.content.ActivityNotFoundException
import android.content.Intent
import android.Manifest
import android.app.ActivityManager
import android.os.Build
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import com.evanchubbuck.jobtracker.ui.theme.LocalLook
import com.evanchubbuck.jobtracker.ui.theme.backdrop
import com.evanchubbuck.jobtracker.ui.theme.JobTrackerTheme
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** Set when a new-request notification is tapped. */
    private var openRequests by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRequests = intent.getBooleanExtra(EstimateAlerts.OPEN_REQUESTS, false)
        addOnNewIntentListener { if (it.getBooleanExtra(EstimateAlerts.OPEN_REQUESTS, false)) openRequests = true }
        val prefs = getSharedPreferences("job_tracker_settings", MODE_PRIVATE)
        val initialAppearance = Appearance.load(prefs)
        val initialDarkMode = initialAppearance.look(phoneIsDark()).dark
        enableEdgeToEdge(
            statusBarStyle = if (initialDarkMode) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = if (initialDarkMode) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        setContent {
            var appearance by remember { mutableStateOf(initialAppearance) }
            val look = appearance.look(androidx.compose.foundation.isSystemInDarkTheme())
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !look.dark
                    isAppearanceLightNavigationBars = !look.dark
                }
            }
            PhoneTimeFormat {
                JobTrackerTheme(look = look) {
                    JobTrackerApp(appearance) { choice -> appearance = choice; choice.save(prefs) }
                }
            }
        }
    }

    @Composable
    private fun JobTrackerApp(appearance: Appearance, onAppearance: (Appearance) -> Unit) {
        val store = remember { JobStore(this) }
        val settings = remember { getSharedPreferences("job_tracker_settings", MODE_PRIVATE) }
        var companyName by remember { mutableStateOf(settings.getString("company_name", "").orEmpty()) }
        var qrSharing by remember { mutableStateOf(settings.getBoolean("share_qr", true)) }
        var pdfSharing by remember { mutableStateOf(settings.getBoolean("share_pdf", true)) }
        var instantDeleteOnLongSwipe by remember { mutableStateOf(settings.getBoolean("instant_draft_delete", false)) }
        var serverUrl by remember { mutableStateOf(settings.getString("requests_server_url", "").orEmpty()) }
        var serverKey by remember { mutableStateOf(settings.getString("requests_server_key", "").orEmpty()) }
        var requests by remember { mutableStateOf(emptyList<EstimateRequest>()) }
        var requestsLoading by remember { mutableStateOf(false) }
        var requestsError by remember { mutableStateOf("") }
        var requestAlertsOn by remember { mutableStateOf(EstimateAlerts.enabled(this)) }
        var deleteRequest by remember { mutableStateOf<EstimateRequest?>(null) }
        val progress = remember { ProgressStore(this) }
        var progressRevision by remember { mutableIntStateOf(0) }
        var uploadingJobId by remember { mutableStateOf("") }
        var changingLink by remember { mutableStateOf(false) }
        var linkOffJobId by remember { mutableStateOf<String?>(null) }
        val serverReady = isServerUrl(serverUrl) && serverKey.isNotBlank()
        var deleteUpdateKey by remember { mutableStateOf<String?>(null) }
        // The new update's id, or which saved one is being corrected.
        var progressKey by rememberSaveable { mutableStateOf("") }
        var progressDate by rememberSaveable { mutableStateOf("") }
        var progressNotes by rememberSaveable { mutableStateOf("") }
        var progressPercent by rememberSaveable { mutableIntStateOf(0) }
        // Newline-joined so the unsaved photo list survives rotation.
        var progressPhotosRaw by rememberSaveable { mutableStateOf("") }
        fun currentProgressPhotos() = progressPhotosRaw.lines().filter { it.isNotBlank() }
        val progressPhotos = currentProgressPhotos()
        fun setProgressPhotos(paths: List<String>) { progressPhotosRaw = paths.joinToString("\n") }
        val sync = remember { WifiDirectSync(this, store) }
        val company = rememberCompanyModel(this)
        val tools = rememberToolsState()
        val videos = remember { VideoStore(this) }
        fun videosOf(jobId: String): List<String> { VideoImports.revision; return videos.videos(jobId) }
        var recordJobId by rememberSaveable { mutableStateOf("") }
        var recordPath by rememberSaveable { mutableStateOf("") }
        var videoForUpdate by rememberSaveable { mutableStateOf(false) }
        val releaseUpdatesEnabled = remember { resources.getBoolean(R.bool.release_updates_enabled) }
        val installedVersion = remember {
            runCatching { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }.getOrDefault("")
        }
        val nearbyPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        var nearbyAllowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(this, nearbyPermission) == PackageManager.PERMISSION_GRANTED) }
        var networkAllowed by remember { mutableStateOf(Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) }
        val nearbyRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            nearbyAllowed = grants[nearbyPermission] == true
            if (Build.VERSION.SDK_INT >= 37) networkAllowed = grants[Manifest.permission.ACCESS_LOCAL_NETWORK] == true
        }
        var jobs by remember { mutableStateOf(store.jobs()) }
        var drafts by remember { mutableStateOf(store.drafts()) }
        var recycled by remember { mutableStateOf(store.recycled()) }
        var screen by rememberSaveable { mutableStateOf("home") }
        var selectedId by rememberSaveable { mutableStateOf("") }
        var editingId by rememberSaveable { mutableStateOf("") }
        var activeDraftId by rememberSaveable { mutableStateOf("") }
        var editor by remember { mutableStateOf<Job?>(null) }
        var step by rememberSaveable { mutableIntStateOf(0) }
        var error by remember { mutableStateOf("") }
        var message by remember { mutableStateOf("") }
        var deleteDraftId by remember { mutableStateOf<String?>(null) }
        var clearAllData by remember { mutableStateOf(false) }
        var menuExpanded by remember { mutableStateOf(false) }
        var activateId by remember { mutableStateOf<String?>(null) }
        var completeId by remember { mutableStateOf<String?>(null) }
        var deleteJobId by remember { mutableStateOf<String?>(null) }
        var photoPath by remember { mutableStateOf<String?>(null) }
        var cameraJobId by rememberSaveable { mutableStateOf("") }
        var pdfPath by rememberSaveable { mutableStateOf("") }
        var pdfSubject by rememberSaveable { mutableStateOf("") }
        var pdfReturnScreen by rememberSaveable { mutableStateOf("detail") }
        var pdfOptions by rememberSaveable(stateSaver = JobPdfOptionsSaver) { mutableStateOf(JobPdfOptions()) }
        var creatingPdf by remember { mutableStateOf(false) }
        var joinWith by remember { mutableStateOf<Pair<String, String>?>(null) }
        var shareId by remember { mutableStateOf<String?>(null) }
        var saves by remember { mutableIntStateOf(0) }
        var scanRaw by rememberSaveable { mutableStateOf("") }
        var checkingUpdate by remember { mutableStateOf(false) }
        var latestRelease by remember { mutableStateOf<GitHubRelease?>(null) }
        val releaseDownloads = remember { ReleaseDownloadStore(this) }
        var releaseDownload by remember {
            mutableStateOf(if (releaseUpdatesEnabled) releaseDownloads.load() else null)
        }
        val download = releaseDownload
        var downloadReady by remember(download?.id) { mutableStateOf(false) }
        var startupCheck by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        val updateSnackbar = remember { SnackbarHostState() }
        fun trackDownload(value: ReleaseDownload?) {
            releaseDownloads.save(value)
            releaseDownload = value
        }
        val scanPreview = remember(scanRaw) { runCatching { if (scanRaw.isBlank()) null else JSONObject(scanRaw).getJSONObject("job").toJob() }.getOrNull() }
        val scanSource = remember(scanRaw) { runCatching { JSONObject(scanRaw).getString("source") }.getOrDefault("") }
        val scope = rememberCoroutineScope()
        fun discardDownload(id: Long) {
            if (releaseDownload?.id != id) return
            updateSnackbar.currentSnackbarData?.dismiss()
            trackDownload(null)
        }
        LaunchedEffect(releaseUpdatesEnabled, download?.id) {
            if (releaseUpdatesEnabled) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                releaseDownloads.removePendingDownloads()
            }
        }
        DisposableEffect(releaseUpdatesEnabled) {
            fun checkOnOpen() {
                val pending = releaseDownload?.takeIf { isNewerRelease(it.tag, installedVersion) }
                if (releaseUpdatesEnabled && pending?.deferred != false &&
                    !checkingUpdate && latestRelease == null && startupCheck?.isActive != true
                ) {
                    startupCheck = scope.launch {
                        val release = startupUpdate(installedVersion)
                        if (release != null && release.tag != releaseDownload?.tag) {
                            latestRelease = release
                        }
                    }
                }
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> checkOnOpen()
                    Lifecycle.Event.ON_STOP -> startupCheck?.cancel()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) checkOnOpen()
            onDispose {
                lifecycle.removeObserver(observer)
                startupCheck?.cancel()
            }
        }

        LaunchedEffect(download?.id) {
            if (download == null) return@LaunchedEffect
            if (!isNewerRelease(download.tag, installedVersion)) {
                discardDownload(download.id)
                return@LaunchedEffect
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val ready = try {
                    awaitReleaseDownload(this@MainActivity, download.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (releaseDownload?.id != download.id) return@repeatOnLifecycle
                downloadReady = ready
                if (ready) {
                    updateSnackbar.currentSnackbarData?.dismiss()
                } else {
                    val deferred = releaseDownload?.deferred == true
                    discardDownload(download.id)
                    if (!deferred) {
                        message = "Couldn't finish downloading ${download.tag}. Check for updates to try again."
                    }
                }
            }
        }

        LaunchedEffect(download?.id, downloadReady) {
            if (download != null && !downloadReady && !download.deferred &&
                isNewerRelease(download.tag, installedVersion)
            ) {
                updateSnackbar.showSnackbar("Downloading ${download.tag}…")
            }
        }

        DisposableEffect(screen, nearbyAllowed, networkAllowed) {
            if (screen == "sync" && nearbyAllowed && networkAllowed) sync.start()
            onDispose { if (screen == "sync") sync.stop() }
        }
        // Storage changes remain observable even when the sync screen's scope is canceled.
        DisposableEffect(store) {
            val prefs = getSharedPreferences("job_tracker", MODE_PRIVATE)
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key in setOf("jobs", "drafts", "recycle_bin")) scope.launch {
                    jobs = store.jobs()
                    drafts = store.drafts()
                    recycled = store.recycled()
                    // Another phone's change may have reached the job on screen.
                    if (editingId.isNotBlank() && editor != null) jobs.firstOrNull { it.id == editingId }?.let { editor = it }
                    if (key == "jobs" && company.state.linked) saves++
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            jobs = store.jobs()
            drafts = store.drafts()
            recycled = store.recycled()
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

        fun persist(list: List<Job>) {
            store.applyJobChanges(jobs, list, company.state.linked)
            jobs = store.jobs()
        }
        fun deleteUnusedPhotos(paths: List<String>) = store.transaction {
            deleteUnreferencedJobPhotos(this@MainActivity, paths, company.sync.store.usedPhotos())
        }
        fun discardDraft(id: String) {
            if (!store.recycle(id, draft = true)) return
            drafts = store.drafts()
            recycled = store.recycled()
        }
        fun askToDelete(id: String) {
            if (company.state.isCompany(id) && !company.state.boss) message = "Only a boss phone can delete company jobs."
            else deleteJobId = id
        }
        fun deleteSavedJob(id: String) {
            if (company.state.isCompany(id)) {
                if (!company.state.boss) return askToDelete(id)
                selectedId = ""
                screen = "home"
                return company.local { company.sync.delete(id) }
            }
            if (jobs.none { it.id == id && it.state != Job.COMPLETED } || !store.recycle(id, draft = false)) return
            jobs = store.jobs()
            recycled = store.recycled()
            selectedId = ""
            screen = "home"
        }
        fun restoreRecycled(id: String) {
            when (store.restoreRecycled(id)) {
                RecycleRestoreResult.RESTORED -> {
                    jobs = store.jobs()
                    drafts = store.drafts()
                    recycled = store.recycled()
                }
                RecycleRestoreResult.DRAFT_LIMIT -> message = "You already have three drafts. Finish a draft or move one to the Recycle bin, then try again."
                RecycleRestoreResult.ALREADY_EXISTS -> message = "This job or draft is already on this phone. The copy in the Recycle bin has been kept."
                RecycleRestoreResult.MISSING -> recycled = store.recycled()
            }
        }
        /** Turns off the client links of jobs deleted for good. Any that can't be reached are tried again at the next start. */
        fun closeDeletedLinks() {
            if (!isServerUrl(serverUrl) || serverKey.isBlank()) return
            scope.launch {
                progress.linksToClose().forEach { token ->
                    try {
                        setClientLink(serverUrl, serverKey, token, "", false)
                        progress.linkClosed(token)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                }
            }
        }
        fun deleteRecycledForever(ids: Set<String>) {
            val removed = store.deleteRecycled(ids)
            recycled = store.recycled()
            deleteUnusedPhotos(removed.flatMap { it.job.photos })
            val remaining = (store.jobs() + store.drafts() + recycled.map { it.job }).map { it.id }.toSet()
            removed.map { it.job.id }.filter { it !in remaining }.forEach { progress.delete(it); videos.delete(it) }
            closeDeletedLinks()
        }
        fun uploadPending(job: Job) {
            if (uploadingJobId.isNotBlank()) return
            fun next() = progress.logs(job.id).lastOrNull { !it.uploaded }
            if (next() == null) return
            uploadingJobId = job.id
            scope.launch {
                try {
                    // Asks again each time, so an update posted while another is sending goes too.
                    while (true) {
                        var log = next() ?: break
                        val token = progress.token(job.id)
                        if (log.id.isBlank()) log = progress.setId(job.id, log, findUpdateId(serverUrl, serverKey, token, log) ?: newUpdateId())
                        uploadProgressLog(serverUrl, serverKey, token, job.label, log)
                        progress.markUploaded(job.id, log)
                        progressRevision++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProgressUploadException) {
                    message = "${e.message} The update is saved on this phone."
                } catch (_: Exception) {
                    message = "Couldn't reach the server. The update is saved on this phone; tap Retry upload when you're online."
                } finally {
                    uploadingJobId = ""
                    progressRevision++
                }
            }
        }
        /** Opens a blank new update, or [edit] to correct one. */
        fun openProgress(job: Job, edit: ProgressLog? = null) {
            progressKey = edit?.key ?: newUpdateId()
            // A corrected update keeps its own day.
            progressDate = edit?.date ?: todayDate()
            progressNotes = edit?.notes.orEmpty()
            progressPercent = edit?.percent ?: progress.logs(job.id).firstOrNull()?.percent ?: 0
            setProgressPhotos(edit?.photos.orEmpty())
            screen = "progress"
        }
        /** Which update is being written, so a slow photo or video never lands in another one. Blank on other screens. */
        fun openUpdate() = if (screen == "progress") "$selectedId/$progressKey" else ""
        fun savedProgressPhotos() = progress.logs(selectedId).flatMap { it.photos }.toSet()
        fun discardProgressDraft() {
            val kept = savedProgressPhotos()
            currentProgressPhotos().filter { it !in kept }.forEach { File(it).delete() }
            setProgressPhotos(emptyList())
        }
        fun postProgress(job: Job) {
            if (screen != "progress") return
            try {
                val saved = progress.logs(job.id).firstOrNull { it.key == progressKey } ?: ProgressLog(progressDate, "", 0, emptyList(), id = progressKey)
                progress.save(job.id, saved.copy(notes = progressNotes.trim(), percent = progressPercent, photos = currentProgressPhotos(), uploaded = false))
                    .forEach { File(it).delete() }
            } catch (_: Exception) {
                message = "Couldn't save the update. Try again."
                return
            }
            setProgressPhotos(emptyList())
            progressRevision++
            screen = "detail"
            uploadPending(job)
        }
        fun deleteProgress(job: Job, log: ProgressLog) {
            if (uploadingJobId.isNotBlank()) { message = "An update is still being sent. Try again in a moment."; return }
            uploadingJobId = job.id
            scope.launch {
                try {
                    // Without a server, an unsent update is only on this phone.
                    if (serverReady || log.uploaded) deleteUpdate(serverUrl, serverKey, progress.token(job.id), log)
                    progress.remove(job.id, log.key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProgressUploadException) {
                    message = "${e.message} The update hasn't been deleted."
                } catch (_: Exception) {
                    message = "Couldn't reach the server, so the update hasn't been deleted. Try again when you're online."
                } finally {
                    uploadingJobId = ""
                    progressRevision++
                }
            }
        }
        fun loadRequests() {
            if (requestsLoading) return
            requestsLoading = true
            scope.launch {
                try {
                    requests = fetchEstimates(serverUrl, serverKey)
                    EstimateAlerts.markSeen(this@MainActivity, requests)
                    requestsError = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EstimateException) {
                    requestsError = e.message.orEmpty()
                } catch (_: Exception) {
                    requestsError = "Couldn't reach the server. Check your connection and try again."
                } finally {
                    requestsLoading = false
                    requestAlertsOn = EstimateAlerts.enabled(this@MainActivity)
                }
            }
        }
        fun turnOnRequestAlerts() {
            EstimateAlerts.turnOn(this)
            requestAlertsOn = EstimateAlerts.enabled(this)
            if (!requestAlertsOn) message = "Notifications are off for this app. Allow them in Android Settings."
        }
        fun changeEditor(before: Job, value: Job): Job? {
            val changed = value.copy(updatedAt = System.currentTimeMillis())
            val draft = editingId.isBlank()
            val applied = store.applyEditorChange(before, changed, draft)
            editor = applied?.job
            if (draft) drafts = store.drafts() else jobs = store.jobs()
            if (applied == null) {
                message = "This job or draft is no longer available."
            } else if (applied.conflicts.isNotEmpty()) {
                val sections = applied.conflicts.joinToString(", ") { it.label }
                message = "$sections changed during sync. Review the latest details and try your edit again."
            }
            return editor
        }
        fun editorError(job: Job, problem: String) {
            error = problem
            step = when {
                (SyncCategory.CLIENTS !in company.state.hidden(job.id) && job.clients.none { it.name.isNotBlank() }) || job.clients.any { !validPhone(it.phone) || (it.name.isBlank() && it.phone.isNotBlank()) } -> 0
                job.workers.any { !validPhone(it.phone) || (it.name.isBlank() && (it.phone.isNotBlank() || it.work.isNotBlank())) || (it.name.isNotBlank() && it.work.isBlank()) } -> 5
                job.inventory.any { !validMaterialPrice(it.price) || (it.name.isBlank() && (it.quantity.isNotBlank() || it.notes.isNotBlank() || it.price.isNotBlank())) } -> 4
                else -> 2
            }
            if (editingId.isBlank()) store.saveDraftStep(job.id, step)
        }
        fun openEditor(id: String = "", section: Int = 0) {
            editingId = id
            if (id.isBlank()) {
                val newDraft = store.createDraft()
                drafts = store.drafts()
                if (newDraft == null) {
                    screen = "drafts"
                    return
                }
                activeDraftId = newDraft.id
                editor = newDraft
                step = 0
            } else {
                activeDraftId = ""
                editor = jobs.firstOrNull { it.id == id }
                step = section
            }
            error = ""; screen = "editor"
        }
        fun openDraft(id: String) {
            val draft = drafts.firstOrNull { it.id == id } ?: return
            editingId = ""
            activeDraftId = id
            editor = draft
            step = store.draftStep(id)
            error = ""; screen = "editor"
        }
        fun setState(id: String, state: String) {
            persist(changeJobState(jobs, id, state, severalActive = company.state.linked))
        }
        fun closeEditor() {
            editor = null
            screen = if (editingId.isBlank()) "drafts" else "detail"
        }
        fun back() {
            when (screen) {
                "editor" -> closeEditor()
                "share", "client_pdf" -> screen = "detail"
                "progress" -> { discardProgressDraft(); screen = "detail" }
                "recycle_bin" -> screen = "settings"
                "company_jobs", "company_phone" -> { company.code = null; company.editing = null; company.loadBoss(); screen = "company" }
                "clash" -> screen = "detail"
                "tool" -> if (tools.draftChanged) tools.askDiscard = true else { tools.closeDraft(); screen = "tools" }
                "places" -> if (tools.editingPlace != null) tools.editingPlace = null else screen = "tools"
                "tools" -> if (tools.selection.isNotEmpty()) tools.selection = emptySet() else screen = "home"
                "pdf" -> { screen = pdfReturnScreen; pdfPath = ""; pdfSubject = "" }
                else -> screen = "home"
            }
        }
        fun launch(intent: Intent, failure: String) {
            try { startActivity(intent) } catch (_: ActivityNotFoundException) { message = failure }
        }
        fun changeClientLink(job: Job, on: Boolean) {
            if (changingLink) return
            changingLink = true
            scope.launch {
                try {
                    val link = setClientLink(serverUrl, serverKey, progress.token(job.id), job.label, on)
                    progress.setLinkOn(job.id, on)
                    if (on) launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "${job.label}: progress updates")
                        .putExtra(Intent.EXTRA_TEXT, "Follow the progress on ${job.label} here: $link"), "Send client link"),
                        "No app is available to send the link.")
                    else message = "The client link is off, so the page no longer opens. Send the link again to turn it back on."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProgressUploadException) {
                    message = e.message.orEmpty()
                } catch (_: Exception) {
                    message = "Couldn't reach the server, so the client link hasn't changed. Try again when you're online."
                } finally {
                    changingLink = false
                    progressRevision++
                }
            }
        }
        fun navigate(address: String) {
            if (address.isNotBlank()) launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(address)}")), "No map app is available.")
        }
        fun calendar(job: Job) {
            val range = calendarRange(job)
            if (range == null) { message = "Choose a valid start date first."; return }
            launch(Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, job.label)
                .putExtra(CalendarContract.Events.EVENT_LOCATION, job.address)
                .putExtra(CalendarContract.Events.DESCRIPTION, job.description)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, range.allDay)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, range.start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, range.end), "No calendar app is available.")
        }
        fun sharePdf(file: File, subject: String) {
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    clipData = android.content.ClipData.newUri(contentResolver, "JobTracker PDF", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                launch(Intent.createChooser(intent, "Send PDF"), "No app is available to send the PDF.")
            } catch (_: Exception) { message = "Could not share the PDF. Try again." }
        }
        fun previewPdf(job: Job, options: JobPdfOptions = JobPdfOptions.forJob(job)) {
            if (creatingPdf) return
            val returnScreen = screen
            val exportCompanyName = companyName.trim()
            creatingPdf = true
            scope.launch {
                try {
                    val file = withContext(Dispatchers.IO) {
                        createJobPdf(this@MainActivity, job, options, exportCompanyName)
                    }
                    if (screen == returnScreen && selectedId == job.id) {
                        pdfPath = file.absolutePath
                        pdfSubject = "${clientPdfTitle(job, options)} - Job summary"
                        pdfReturnScreen = returnScreen
                        screen = "pdf"
                    } else file.delete()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: PdfPhotoUnavailableException) {
                    message = "A selected photo is unavailable. Uncheck it and try again."
                } catch (_: Exception) { message = "Could not create the PDF. Try again." }
                finally { creatingPdf = false }
            }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            val current = editor ?: if (editingId.isBlank()) drafts.firstOrNull { it.id == activeDraftId }
                else jobs.firstOrNull { it.id == editingId }
            if (current != null && uris.isNotEmpty()) {
                val editSession = editingId
                scope.launch {
                    val count = importJobPhotos(uris, { copyPhoto(this@MainActivity, it) }) { paths ->
                        if (paths.isEmpty() || current.id != editingId.ifBlank { activeDraftId } ||
                            editingId != editSession || screen != "editor") return@importJobPhotos false
                        store.transaction {
                            val records = if (editSession.isBlank()) store.drafts() else store.jobs()
                            val latest = records.firstOrNull { it.id == current.id } ?: return@transaction false
                            val updated = changeEditor(latest, latest.copy(photos = latest.photos + paths))
                            updated?.photos?.containsAll(paths) == true
                        }
                    }
                    if (count != uris.size) message = "Some photos could not be added."
                }
            }
        }
        val alertsRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) turnOnRequestAlerts()
            else message = "Notifications are off for this app. Allow them in Android Settings."
        }
        LaunchedEffect(Unit) {
            EstimateAlerts.schedule(this@MainActivity)
            closeDeletedLinks()
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (isServerUrl(serverUrl) && serverKey.isNotBlank()) loadRequests()
            }
        }
        LaunchedEffect(openRequests, screen) {
            if (openRequests) {
                openRequests = false
                editor = null
                screen = "requests"
                loadRequests()
            }
        }
        val photosDir = File(filesDir, "photos")
        fun updateRoom() = (UPDATE_MEDIA_MAX - currentProgressPhotos().size - (VideoImports.saving[VideoImports.updateKey(openUpdate())] ?: 0)).coerceAtLeast(0)
        fun addToUpdate(update: String, paths: List<String>) {
            if (update == openUpdate()) setProgressPhotos(currentProgressPhotos() + paths) else paths.forEach { File(it).delete() }
        }
        fun useSavedInUpdate(picked: List<String>) {
            val update = openUpdate()
            val (clips, paths) = picked.take(updateRoom()).partition(::isVideo)
            clips.forEach { VideoImports.add(this, update, Uri.fromFile(File(it)), forUpdate = true, name = updateCopyName(it)) }
            if (paths.isNotEmpty()) scope.launch {
                val added = withContext(Dispatchers.IO) { paths.mapNotNull(progress::copyFromJob) }
                addToUpdate(update, added)
                if (added.size != paths.size) message = "Some photos could not be added."
            }
        }
        LaunchedEffect(VideoImports.readyForUpdate) {
            // A video finished after leaving the update has nowhere to go.
            VideoImports.takeReadyForUpdate().forEach { (update, path) -> addToUpdate(if (currentProgressPhotos().size < UPDATE_MEDIA_MAX) update else "full", listOf(path)) }
        }
        val progressPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            val update = openUpdate()
            scope.launch {
                val wanted = uris.take(updateRoom())
                val added = withContext(Dispatchers.IO) {
                    wanted.mapNotNull { uri -> copyPhoto(this@MainActivity, uri)?.let { progress.adopt(it, photosDir) } }
                }
                addToUpdate(update, added)
                if (added.size != uris.size) message = if (wanted.size < uris.size) "Up to $UPDATE_MEDIA_MAX photos and videos fit in one update." else "Some photos could not be added."
            }
        }
        val progressCamera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val path = if (result.resultCode == RESULT_OK) result.data?.getStringExtra(PhotoCaptureActivity.PHOTO_PATH) else null
            val adopted = path?.let { progress.adopt(it, photosDir) }
            if (adopted != null) setProgressPhotos(currentProgressPhotos() + adopted)
            else if (path != null) message = "The photo wasn't added. Try again."
        }
        val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            val wanted = if (videoForUpdate) uris.take(updateRoom()) else uris
            wanted.forEach { VideoImports.add(this, recordJobId, it, forUpdate = videoForUpdate) }
            if (wanted.size < uris.size) message = "Up to $UPDATE_MEDIA_MAX photos and videos fit in one update."
        }
        val videoCamera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val file = File(recordPath)
            // Most camera apps fill the file they were given; a few return their own.
            val source = if (file.length() > 0) Uri.fromFile(file) else result.data?.data
            if (result.resultCode == RESULT_OK && source != null) VideoImports.add(this, recordJobId, source, file, videoForUpdate) else file.delete()
        }
        fun openVideoCamera() {
            val file = File(VideoImports.workFolder(this), "${UUID.randomUUID()}.mp4")
            recordPath = file.path
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                videoCamera.launch(Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE)
                    .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            } catch (_: ActivityNotFoundException) { message = "No camera app is available to record a video." }
        }
        val videoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) openVideoCamera() else message = "Allow the camera for this app in Android Settings to record a video."
        }
        fun recordVideo(jobId: String, forUpdate: Boolean = false) {
            recordJobId = jobId
            videoForUpdate = forUpdate
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openVideoCamera()
            else videoPermission.launch(Manifest.permission.CAMERA)
        }
        fun playVideo(path: String) = startActivity(VideoPlayerActivity.intent(this, path))
        LaunchedEffect(Unit) { VideoImports.clearOld(this@MainActivity) }
        LaunchedEffect(VideoImports.problem) {
            if (VideoImports.problem.isNotBlank()) { message = VideoImports.problem; VideoImports.problem = "" }
        }
        val toolPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) scope.launch { tools.addPhoto(withContext(Dispatchers.IO) { copyPhoto(this@MainActivity, uri) }) }
        }
        val toolCamera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) scope.launch { tools.addPhoto(result.data?.getStringExtra(PhotoCaptureActivity.PHOTO_PATH)) }
        }
        val photoCamera = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) result.data?.getStringExtra(PhotoCaptureActivity.PHOTO_PATH)?.let { path ->
                val updated = attachCapturedPhoto(this@MainActivity, store, cameraJobId, path)
                if (updated == null) {
                    deleteUnusedPhotos(listOf(path))
                    message = "This job or draft is no longer available. The photo wasn't added."
                } else {
                    jobs = store.jobs()
                    drafts = store.drafts()
                    if ((editingId.ifBlank { activeDraftId }) == updated.id) editor = updated
                }
            }
            cameraJobId = ""
        }
        val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
            if (result.contents != null && parseCrewLink(result.contents) != null) {
                val (server, code) = parseCrewLink(result.contents)!!
                if (company.state.linked && !company.state.relink) message = "This phone is already linked to a company."
                else { joinWith = server to code; screen = "company" }
            } else if (result.contents != null) {
                try {
                    val data = JSONObject(result.contents)
                    require(data.optString("format") == "jobtracker-v1")
                    val imported = data.getJSONObject("job").toJob()
                    require(imported.clients.any { it.name.isNotBlank() })
                    require(data.getString("source").isNotBlank())
                    scanRaw = result.contents
                    screen = "preview"
                } catch (_: Exception) { message = "This is not a valid JobTracker QR code." }
            }
        }
        fun scan(prompt: String = "Scan a JobTracker job QR code") { scanner.launch(ScanOptions().setCaptureActivity(JobScannerActivity::class.java).setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(prompt).setBeepEnabled(false).setOrientationLocked(false)) }
        fun checkForUpdate() {
            if (!releaseUpdatesEnabled || checkingUpdate) return
            if (releaseDownload != null && !downloadReady) {
                if (updateSnackbar.currentSnackbarData == null) {
                    scope.launch { updateSnackbar.showSnackbar("The update is downloading.") }
                }
                return
            }
            startupCheck?.cancel()
            checkingUpdate = true
            scope.launch {
                try {
                    val release = fetchLatestRelease()
                    val saved = releaseDownload
                    if (saved != null && downloadReady && release.tag == saved.tag) {
                        if (downloadedReleaseUri(this@MainActivity, saved.id) != null && releaseDownload?.id == saved.id) {
                            trackDownload(saved.copy(deferred = false))
                        } else {
                            discardDownload(saved.id)
                            latestRelease = release
                        }
                    } else {
                        latestRelease = release
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = updateCheckErrorMessage(e)
                } finally {
                    checkingUpdate = false
                }
            }
        }

        SideEffect { company.openJob = if (screen == "editor") editingId else "" }
        LaunchedEffect(Unit) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { company.keepFresh() }
        }
        // A short wait gathers quick changes into one send. Closing the editor sends what was typed there.
        LaunchedEffect(saves, screen == "editor") {
            if (company.state.linked) { delay(2_000); company.changed() }
        }
        LaunchedEffect(company.state.linked, screen) { if (screen == "sync" && company.state.linked) screen = "company" }

        BackHandler(screen != "home") { back() }
        Scaffold(modifier = Modifier.backdrop(LocalLook.current), containerColor = androidx.compose.ui.graphics.Color.Transparent, snackbarHost = {
            SnackbarHost(updateSnackbar) {
                Snackbar(it, shape = RoundedCornerShape(24.dp), containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    contentColor = UiInk, actionColor = green, dismissActionContentColor = muted)
            }
        }, topBar = {
            Surface(color = androidx.compose.ui.graphics.Color.Transparent, contentColor = UiInk) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (screen == "home") {
                        Box {
                            val menuColor = UiInk
                            val menuInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier.size(48.dp).clip(CircleShape)
                                    .clickable(interactionSource = menuInteraction,
                                        indication = ripple(color = menuColor),
                                        onClick = { menuExpanded = true })
                                    .semantics { contentDescription = "Open menu" },
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(Modifier.size(22.dp)) {
                                    for (fraction in listOf(0.22f, 0.5f, 0.78f)) {
                                        val y = size.height * fraction
                                        drawLine(menuColor, Offset(0f, y), Offset(size.width, y),
                                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                                    }
                                }
                            }
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Settings") }, onClick = {
                                    menuExpanded = false; screen = "settings"
                                })
                                DropdownMenuItem(text = { Text("Company phones") }, onClick = {
                                    menuExpanded = false; screen = "company"
                                })
                                if (releaseUpdatesEnabled) {
                                    DropdownMenuItem(text = { Text("Check for updates") }, onClick = {
                                        menuExpanded = false; checkForUpdate()
                                    })
                                    if (download != null) {
                                        if (downloadReady && download.deferred) {
                                            DropdownMenuItem(text = { Text("Install downloaded update") }, onClick = {
                                                menuExpanded = false
                                                trackDownload(download.copy(deferred = false))
                                            })
                                        } else if (!downloadReady && !download.deferred) {
                                            DropdownMenuItem(text = { Text("Cancel update download") }, onClick = {
                                                menuExpanded = false
                                                discardDownload(download.id)
                                            })
                                        }
                                    }
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Clear all data", color = MaterialTheme.colorScheme.error) }, onClick = {
                                    menuExpanded = false; clearAllData = true
                                })
                            }
                        }
                        Text(stringResource(R.string.app_name), color = UiInk, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { screen = "history" }) {
                            Icon(painterResource(R.drawable.ic_history), contentDescription = "History", tint = UiInk)
                        }
                    } else if (screen == "editor") {
                        IconButton(onClick = { back() }) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back", tint = UiInk)
                        }
                        Text(if (editingId.isBlank()) "Create job" else "Edit job", color = UiInk,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { closeEditor() }) {
                            Text(if (editingId.isBlank()) "Save & exit" else "Close", color = UiInk)
                        }
                    } else {
                        TextButton(onClick = { back() }) { Text("‹ Back", color = UiInk) }
                        Spacer(Modifier.weight(1f))
                        if (screen == "detail") {
                            val job = jobs.firstOrNull { it.id == selectedId }
                            if (job != null && calendarRange(job) != null) {
                                IconButton(onClick = { calendar(job) }) {
                                    Icon(painterResource(R.drawable.ic_calendar_add),
                                        contentDescription = "Add to calendar", tint = UiInk)
                                }
                            }
                        }
                    }
                }
            }
        }) { padding ->
            val area = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
            when (screen) {
                "home" -> HomeScreen(jobs, drafts.size, area, onNew = { openEditor() }, onDrafts = { screen = "drafts" },
                    onOpen = { selectedId = it; screen = "detail" }, onNavigate = { navigate(it) }, onScan = { scan() },
                    onSync = { sync.resetSelection(); screen = "sync" },
                    onReorder = { from, to ->
                        persist(reorderVisibleJobs(jobs, from, to))
                    }, onDeleteJob = { askToDelete(it) }, onDeleteJobImmediately = { if (company.state.isCompany(it)) askToDelete(it) else deleteSavedJob(it) },
                    instantDeleteOnLongSwipe = instantDeleteOnLongSwipe,
                    requestCount = if (isServerUrl(serverUrl) && serverKey.isNotBlank()) requests.size else null,
                    onRequests = { screen = "requests"; loadRequests() },
                    toolTotal = tools.data.tools.size, onTools = { screen = "tools" }, companyNote = company.note, linked = company.state.linked,
                    onCompany = { screen = "company" }, sharing = company::sharing)
                "company" -> CompanyScreen(company, jobs, area, serverUrl, serverKey, onScan = { scan("Scan the code on your boss's phone") },
                    onOpen = { selectedId = it; screen = "clash" }, onPick = { screen = "company_jobs" },
                    onPhone = { phone ->
                        company.editing = phone ?: CompanyPhone("", "", "crew", CompanyAccess(), 0, 0, "")
                        company.code = null
                        screen = "company_phone"
                    })
                "company_jobs" -> ShareJobsScreen(company, jobs, area) { screen = "company" }
                "company_phone" -> if (company.editing == null) LaunchedEffect(Unit) { screen = "company" }
                    else PhoneAccessScreen(company, jobs, area) { back() }
                "clash" -> jobs.firstOrNull { it.id == selectedId }?.let { job -> ClashScreen(company, job, area) { screen = "detail" } }
                "tools" -> ToolsScreen(tools, jobs, area, onAdd = { tools.newTool(tools.data.places.first()); screen = "tool" },
                    onPlaces = { tools.selection = emptySet(); screen = "places" }, onOpen = {
                        // An Undo after this would be reversed again by saving the older copy in the editor.
                        updateSnackbar.currentSnackbarData?.dismiss()
                        tools.edit(it); screen = "tool"
                    })
                "tool" -> ToolEditScreen(tools, jobs, area,
                    onTakePhoto = { toolCamera.launch(Intent(this@MainActivity, PhotoCaptureActivity::class.java)) },
                    onPickPhoto = { toolPicker.launch("image/*") }, onViewPhoto = { photoPath = it }, onSaved = { screen = "tools" },
                    onDeleted = { tools.closeDraft(); screen = "tools" })
                "places" -> PlacesScreen(tools, area)
                "requests" -> RequestsScreen(requests, requestsLoading, requestsError, requestAlertsOn, area,
                    onAlerts = {
                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                            PackageManager.PERMISSION_GRANTED) alertsRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else turnOnRequestAlerts()
                    }, onRefresh = { loadRequests() },
                    onCall = { phone -> launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}")), "No phone app is available.") },
                    onMakeJob = { request ->
                        if (store.drafts().size >= 3) message = "You already have three drafts. Finish or delete one, then try again."
                        else {
                            val draft = request.toDraftJob()
                            store.saveDraft(draft)
                            drafts = store.drafts()
                            openDraft(draft.id)
                        }
                    }, onDelete = { deleteRequest = it })
                "drafts" -> DraftsScreen(drafts, area, onNew = { openEditor() }, onOpen = { openDraft(it) },
                    onDelete = { deleteDraftId = it }, onDeleteImmediately = { discardDraft(it) },
                    instantDeleteOnLongSwipe = instantDeleteOnLongSwipe)
                "settings" -> SettingsScreen(appearance, onAppearance,
                    qrSharing, { enabled ->
                        if (enabled || pdfSharing) {
                            qrSharing = enabled
                            settings.edit().putBoolean("share_qr", enabled).apply()
                        }
                    }, pdfSharing, { enabled ->
                        if (enabled || qrSharing) {
                            pdfSharing = enabled
                            settings.edit().putBoolean("share_pdf", enabled).apply()
                        }
                    }, instantDeleteOnLongSwipe, { enabled ->
                        instantDeleteOnLongSwipe = enabled
                        settings.edit().putBoolean("instant_draft_delete", enabled).apply()
                    }, installedVersion, area, onRecycleBin = { recycled = store.recycled(); screen = "recycle_bin" },
                    companyName = companyName, onCompanyName = { value ->
                        companyName = value
                        settings.edit().putString("company_name", value).apply()
                    }, serverUrl = serverUrl, onServerUrl = { value ->
                        serverUrl = value
                        settings.edit().putString("requests_server_url", value.trim()).apply()
                    }, serverKey = serverKey, onServerKey = { value ->
                        serverKey = value
                        settings.edit().putString("requests_server_key", value.trim()).apply()
                    }, onCompanyPhones = { screen = "company" })
                "recycle_bin" -> RecycleBinScreen(recycled, area, onRestore = { restoreRecycled(it) },
                    onDeleteForever = { deleteRecycledForever(it) })
                "history" -> HistoryScreen(jobs.filter { it.state == Job.COMPLETED }, area,
                    onOpen = { selectedId = it; screen = "detail" }, onNavigate = { navigate(it) })
                "sync" -> SyncScreen(sync, jobs, drafts, nearbyAllowed && networkAllowed, {
                    nearbyRequest.launch(if (Build.VERSION.SDK_INT in 31..32)
                        arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                    else if (Build.VERSION.SDK_INT >= 37)
                        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_LOCAL_NETWORK)
                    else arrayOf(nearbyPermission))
                }, area)
                "detail" -> jobs.firstOrNull { it.id == selectedId }?.let { job ->
                    DetailScreen(job, area, onEdit = { openEditor(job.id, it) },
                        onCall = { phone -> launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}")), "No phone app is available.") },
                        onPhoto = { photoPath = it }, onShare = { screen = "share" }, onPdf = {
                            pdfOptions = JobPdfOptions.forJob(job); screen = "client_pdf"
                        },
                        qrSharing = qrSharing, pdfSharing = pdfSharing,
                        onActivate = { if (!company.state.linked && jobs.any { it.state == Job.ACTIVE && it.id != job.id }) activateId = job.id else setState(job.id, Job.ACTIVE) },
                        onPlan = { setState(job.id, Job.PLANNED) }, onComplete = { completeId = job.id },
                        videos = videosOf(job.id), onVideo = { playVideo(it) }, sharing = company.sharing(job),
                        onShareWithCompany = { shareId = job.id }, onChoose = { screen = "clash" }) {
                        val logs = remember(job.id, progressRevision) { progress.logs(job.id) }
                        val linkOn = remember(job.id, progressRevision) { progress.linkOn(job.id) }
                        if (serverReady || logs.isNotEmpty()) ProgressSection(logs, uploadingJobId == job.id, linkOn, changingLink,
                            onPost = { openProgress(job) }, onEdit = { openProgress(job, it) }, onDelete = { deleteUpdateKey = it.key },
                            onRetry = { uploadPending(job) }, onPhoto = { if (isVideo(it)) playVideo(it) else photoPath = it },
                            onSendLink = { changeClientLink(job, true) }, onLinkOff = { linkOffJobId = job.id })
                        JobToolsSection(tools, job)
                    }
                }
                "progress" -> jobs.firstOrNull { it.id == selectedId }?.let { job ->
                    ProgressPostScreen(job, progress.logs(job.id).any { it.key == progressKey }, progressDate, progressNotes, progressPercent, progressPhotos, job.photos + videosOf(job.id),
                        VideoImports.saving[VideoImports.updateKey(openUpdate())] ?: 0, area, onUseSaved = { useSavedInUpdate(it) },
                        onPickVideos = { recordJobId = openUpdate(); videoForUpdate = true; videoPicker.launch("video/*") },
                        onRecordVideo = { recordVideo(openUpdate(), forUpdate = true) },
                        onNotes = { progressNotes = it }, onPercent = { progressPercent = it },
                        onPickPhotos = { progressPicker.launch("image/*") },
                        onTakePhoto = { progressCamera.launch(Intent(this@MainActivity, PhotoCaptureActivity::class.java)) },
                        onRemove = { path ->
                            setProgressPhotos(currentProgressPhotos() - path)
                            if (path !in savedProgressPhotos()) File(path).delete()
                        }, onOpen = { if (isVideo(it)) playVideo(it) else photoPath = it }, onPost = { postProgress(job) })
                }
                "editor" -> {
                    val current = editor ?: if (editingId.isBlank()) drafts.firstOrNull { it.id == activeDraftId } else jobs.firstOrNull { it.id == editingId }
                    if (current != null) EditorScreen(current, step, editingId.isNotBlank(), error, area,
                        onChange = { changeEditor(current, it); error = "" }, onStep = { step = it; if (editingId.isBlank()) store.saveDraftStep(activeDraftId, step); error = "" },
                        onPickPhotos = { picker.launch("image/*") }, onPhoto = { photoPath = it },
                        onTakePhoto = { cameraJobId = current.id; photoCamera.launch(Intent(this@MainActivity, PhotoCaptureActivity::class.java)) },
                        onRemovePhoto = { path ->
                            store.transaction {
                                changeEditor(current, current.copy(photos = current.photos - path))
                                deleteUnusedPhotos(listOf(path))
                            }
                        }, onNavigate = { navigate(current.address) },
                        onFinish = {
                            if (editingId.isBlank()) {
                                val finished = store.finishDraft(current.id)
                                jobs = store.jobs()
                                drafts = store.drafts()
                                when (finished) {
                                    is DraftFinishResult.Invalid -> {
                                        editor = finished.draft
                                        editorError(finished.draft, finished.message)
                                    }
                                    is DraftFinishResult.Saved -> {
                                        activeDraftId = ""; editor = null
                                        selectedId = current.id; screen = "detail"
                                        val hides = company.state.let { it.linked && it.canEdit && it.access.wouldHide(current, company.sync.store.names).isNotEmpty() }
                                        if (hides) shareId = current.id
                                        else if (finished.suggestActivation) activateId = current.id
                                    }
                                    DraftFinishResult.Missing -> {
                                        activeDraftId = ""; editor = null
                                        screen = "drafts"
                                        message = "This draft is no longer available."
                                    }
                                }
                            } else {
                                val problem = validationError(current, SyncCategory.CLIENTS in company.state.hidden(current.id))
                                if (problem != null) editorError(current, problem)
                                else { editor = null; selectedId = editingId; screen = "detail" }
                            }
                        }, videoCount = videosOf(current.id).size, hidden = if (editingId.isBlank()) emptySet() else company.state.hidden(current.id)) {
                            VideoEditor(videosOf(current.id), VideoImports.saving[current.id] ?: 0, onRecord = { recordVideo(current.id) },
                                onPick = { recordJobId = current.id; videoForUpdate = false; videoPicker.launch("video/*") }, onPlay = { playVideo(it) },
                                onRemove = { videos.remove(current.id, it); VideoImports.revision++ })
                        }
                }
                "share" -> jobs.firstOrNull { it.id == selectedId }?.let { ShareScreen(it, area) }
                "client_pdf" -> jobs.firstOrNull { it.id == selectedId }?.let { job ->
                    JobPdfOptionsScreen(job, pdfOptions, area, creatingPdf,
                        onChange = { pdfOptions = it }, onPreview = { previewPdf(job, pdfOptions) })
                }
                "pdf" -> PdfPreviewScreen(File(pdfPath), pdfSubject, area, onShare = { sharePdf(File(pdfPath), pdfSubject) })
                "preview" -> scanPreview?.let { incoming -> PreviewScreen(incoming, jobs.any { it.importedSource == scanSource }, area,
                    onCancel = { scanRaw = ""; screen = "home" }, onImport = {
                        val now = System.currentTimeMillis()
                        val copy = incoming.copy(id = UUID.randomUUID().toString(), state = Job.PLANNED,
                            priority = (jobs.maxOfOrNull { it.priority } ?: -1) + 1, createdAt = now, updatedAt = now,
                            photos = emptyList(), importedSource = scanSource)
                        persist(jobs + copy); scanRaw = ""; selectedId = copy.id; screen = "detail"
                    }) }
            }
        }

        ToolsOverlays(tools, jobs, onDiscard = { tools.closeDraft(); screen = "tools" }) { text, before ->
            updateSnackbar.currentSnackbarData?.dismiss()
            scope.launch {
                if (updateSnackbar.showSnackbar(text, "Undo", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) tools.undoMove(before)
            }
        }
        /** Added to the questions asked before a job goes away. */
        fun toolsLeft(jobId: String) = tools.toolsAt(jobPlaceId(jobId)).size.let {
            if (it == 0) "" else "\n\n${toolCount(it)} still at this job. You can move ${if (it == 1) "it" else "them"} from Tools."
        }
        activateId?.let { id ->
            val previous = if (company.state.linked) null else jobs.firstOrNull { it.state == Job.ACTIVE && it.id != id }
            AlertDialog(onDismissRequest = { activateId = null }, title = { Text(if (previous == null) "Activate this job now?" else "Make this the active job?") },
                text = { Text(if (previous == null) "You can keep it planned and activate it later." else "${previous.label} will move back to planned. Only one job can be active.") },
                confirmButton = { TextButton(onClick = { setState(id, Job.ACTIVE); activateId = null }) { Text("Activate") } },
                dismissButton = { TextButton(onClick = { activateId = null }) { Text(if (previous == null) "Keep planned" else "Cancel") } })
        }
        deleteDraftId?.let { id -> AlertDialog(onDismissRequest = { deleteDraftId = null },
            title = { Text("Delete ${drafts.firstOrNull { it.id == id }?.label ?: "draft"}?") },
            text = { Text("This moves the draft and its photos and videos to the Recycle bin in Settings. You can restore it later.") },
            confirmButton = { TextButton(onClick = { discardDraft(id); deleteDraftId = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteDraftId = null }) { Text("Cancel") } }) }
        if (clearAllData) AlertDialog(onDismissRequest = { clearAllData = false },
            title = { Text("Clear all JobTracker data?") },
            text = { Text("This erases all jobs, drafts, the Recycle bin, photos and videos saved in JobTracker, material prices, tools, settings, and app permissions on this phone. Copies exported elsewhere remain." +
                (if (serverReady) " Client pages stay online, so turn off their links first if you don't want them." else "") + " The app will close.") },
            confirmButton = { TextButton(onClick = {
                clearAllData = false
                val cleared = runCatching {
                    (getSystemService(ACTIVITY_SERVICE) as ActivityManager).clearApplicationUserData()
                }.getOrDefault(false)
                if (!cleared) message = "Could not clear app data. Try again from Android Settings."
            }) { Text("Clear all data") } },
            dismissButton = { TextButton(onClick = { clearAllData = false }) { Text("Cancel") } })
        completeId?.let { id -> AlertDialog(onDismissRequest = { completeId = null }, title = { Text("Mark job completed?") },
            text = { Text("It will move to History and can be restored later." + toolsLeft(id)) },
            confirmButton = { TextButton(onClick = { setState(id, Job.COMPLETED); completeId = null; screen = "home" }) { Text("Complete") } },
            dismissButton = { TextButton(onClick = { completeId = null }) { Text("Cancel") } }) }
        deleteJobId?.let { id -> AlertDialog(onDismissRequest = { deleteJobId = null },
            title = { Text("Delete ${jobs.firstOrNull { it.id == id }?.label ?: "job"}?") },
            text = { Text((if (company.state.isCompany(id)) "This deletes the job from every phone in the company. A boss can restore it from Company phones."
                else "This moves the job, its materials, prices, photos, and videos to the Recycle bin in Settings. You can restore it later.") + toolsLeft(id)) },
            confirmButton = { TextButton(onClick = { deleteSavedJob(id); deleteJobId = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteJobId = null }) { Text("Cancel") } }) }
        joinWith?.let { (server, code) -> AlertDialog(onDismissRequest = { joinWith = null },
            title = { Text("Join this company?") },
            text = { Text("Server: ${server.removePrefix("https://")}\n\nYour jobs are copied on this phone first, and stay private until you choose which to share.") },
            confirmButton = { TextButton(onClick = { joinWith = null; company.join(server, code) { screen = "company_jobs" } }) { Text("Join") } },
            dismissButton = { TextButton(onClick = { joinWith = null }) { Text("Cancel") } }) }
        shareId?.let { id -> jobs.firstOrNull { it.id == id }?.let { job ->
            val hides = company.state.access.wouldHide(job, company.sync.store.names)
            AlertDialog(onDismissRequest = { shareId = null }, title = { Text("Share ${job.label} with the company?") },
                text = { Text(if (!company.state.canEdit) "This phone can only view company jobs, so it can't share this one."
                    else if (hides.isEmpty()) "Your boss will see it, and can show it on other phones." else hiddenWarning(hides)) },
                confirmButton = { if (company.state.canEdit) TextButton(onClick = { shareId = null; company.local { company.sync.share(setOf(id)) } }) { Text("Share with company") } },
                dismissButton = { TextButton(onClick = { shareId = null; company.local { company.sync.keepHere(id) } }) { Text("Only on this phone") } })
        } }
        if (company.message.isNotBlank()) AlertDialog(onDismissRequest = { company.message = "" }, title = { Text("Company phones") },
            text = { Text(company.message) }, confirmButton = { TextButton(onClick = { company.message = "" }) { Text("OK") } })
        linkOffJobId?.let { id -> AlertDialog(onDismissRequest = { linkOffJobId = null },
            title = { Text("Are you sure?") },
            text = { Text("Your client won't be able to open the page for ${jobs.firstOrNull { it.id == id }?.label ?: "this job"} anymore. Sending the link again turns it back on.") },
            confirmButton = { TextButton(onClick = {
                linkOffJobId = null
                jobs.firstOrNull { it.id == id }?.let { changeClientLink(it, false) }
            }) { Text("Turn off", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { linkOffJobId = null }) { Text("Keep it on") } }) }
        deleteUpdateKey?.let { key -> AlertDialog(onDismissRequest = { deleteUpdateKey = null },
            title = { Text("Are you sure?") },
            text = { Text("This update, with its photos and videos, is deleted from this phone and your client's page. This can't be undone. Photos saved in the job stay.") },
            confirmButton = { TextButton(onClick = {
                deleteUpdateKey = null
                jobs.firstOrNull { it.id == selectedId }?.let { job -> progress.logs(job.id).firstOrNull { it.key == key }?.let { deleteProgress(job, it) } }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteUpdateKey = null }) { Text("Keep it") } }) }
        deleteRequest?.let { request -> AlertDialog(onDismissRequest = { deleteRequest = null },
            title = { Text("Delete ${request.name}'s request?") },
            text = { Text("This removes it from the server for every phone and can't be undone. Jobs you made from it stay.") },
            confirmButton = { TextButton(onClick = {
                deleteRequest = null
                scope.launch {
                    try {
                        deleteEstimate(serverUrl, serverKey, request.id)
                        requests = requests.filterNot { it.id == request.id }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        message = (e as? EstimateException)?.message ?: "Couldn't delete the request. Try again when you're online."
                    }
                }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteRequest = null }) { Text("Cancel") } }) }
        photoPath?.let { path -> AlertDialog(onDismissRequest = { photoPath = null },
            text = { PhotoImage(path, Modifier.fillMaxWidth().height(350.dp)) },
            confirmButton = { TextButton(onClick = { photoPath = null }) { Text("Close") } }) }
        if (checkingUpdate) AlertDialog(onDismissRequest = {}, title = { Text("Checking for updates") },
            text = { CircularProgressIndicator() }, confirmButton = {})
        if (creatingPdf) AlertDialog(onDismissRequest = {}, title = { Text("Creating PDF preview") },
            text = { CircularProgressIndicator() }, confirmButton = {})
        latestRelease?.let { release ->
            val newer = isNewerRelease(release.tag, installedVersion)
            AlertDialog(onDismissRequest = { latestRelease = null },
                title = { Text(if (newer) "Update available" else "JobTracker is up to date") },
                text = { Text("Installed: v$installedVersion\nLatest release: ${release.tag}" +
                    if (newer) "\n\nJobTracker will show what's new when the update is ready to install." else "") },
                confirmButton = {
                    TextButton(onClick = {
                        if (newer) {
                            try {
                                val id = downloadRelease(this@MainActivity, release)
                                trackDownload(ReleaseDownload(id, release.tag, release.highlights))
                            } catch (_: Exception) {
                                message = "Couldn't start the update download. Please try again."
                            }
                        }
                        latestRelease = null
                    }) { Text(if (newer) "Download APK" else "OK") }
                },
                dismissButton = if (newer) ({ TextButton(onClick = { latestRelease = null }) { Text("Cancel") } }) else null)
        }
        if (download != null && downloadReady && !download.deferred && screen == "home" &&
            !checkingUpdate && latestRelease == null && message.isBlank() && !menuExpanded &&
            activateId == null && deleteDraftId == null && !clearAllData &&
            completeId == null && deleteJobId == null && photoPath == null && !creatingPdf
        ) {
            val dismiss = { trackDownload(download.copy(deferred = true)) }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("What's new in ${download.tag}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(download.highlights.ifBlank { "The update is ready to install." })
                        TextButton(onClick = {
                            val url = Uri.parse("https://github.com/evan6509/JobTracker/releases/tag/${download.tag}")
                            launch(Intent(Intent.ACTION_VIEW, url), "Couldn't open the release notes.")
                        }) { Text("Full release notes") }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        dismiss()
                        scope.launch {
                            try {
                                installRelease(this@MainActivity, download.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: UpdateApkUnavailableException) {
                                discardDownload(download.id)
                                message = "The update file is missing. Check for updates to download it again."
                            } catch (_: Exception) {
                                message = "Couldn't open the installer. Open Install downloaded update from the menu to try again."
                            }
                        }
                    }) { Text("Install now") }
                },
                dismissButton = { TextButton(onClick = dismiss) { Text("Later") } }
            )
        }
        if (message.isNotBlank()) AlertDialog(onDismissRequest = { message = "" }, title = { Text("JobTracker") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { message = "" }) { Text("OK") } })
    }
}
