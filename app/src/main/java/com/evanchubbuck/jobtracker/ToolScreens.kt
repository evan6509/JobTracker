package com.evanchubbuck.jobtracker

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.evanchubbuck.jobtracker.ui.theme.LocalLook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val ToolDraftSaver = Saver<Tool?, String>(
    save = { it?.toJson()?.toString().orEmpty() },
    restore = { if (it.isBlank()) null else JSONObject(it).toTool() })

/** Everything the tools screens share. Changes are saved right away. */
internal class ToolsState(private val store: ToolStore, private val draftState: MutableState<Tool?>, private val artPickedState: MutableState<Boolean>) {
    var data by mutableStateOf(store.load())
        private set
    /** The tool open in the editor, which is only saved with the Save button. */
    var draft by draftState
    var artPicked by artPickedState
    var selection by mutableStateOf(emptySet<String>())
    /** Tools waiting for the user to pick where they go. */
    var moving by mutableStateOf<List<Tool>>(emptyList())
    var sendingToJob by mutableStateOf<String?>(null)
    var editingPlace by mutableStateOf<ToolPlace?>(null)
    var askDiscard by mutableStateOf(false)
    var problem by mutableStateOf("")

    fun toolsAt(placeId: String) = data.tools.filter { it.placeId == placeId }.sortedBy { it.name.lowercase() }
    val draftIsNew get() = data.tools.none { it.id == draft?.id }
    val draftChanged get() = draft.let { current ->
        current != null && if (draftIsNew) current.name.isNotBlank() || current.description.isNotBlank() || current.photo.isNotBlank() || artPicked
        else current != data.tools.firstOrNull { it.id == current.id }
    }

    private fun save(next: ToolData): Boolean {
        val saved = store.save(next)
        if (saved) data = next else problem = "Couldn't save your tools. Check that the phone has free space and try again."
        return saved
    }

    fun newTool(place: ToolPlace) { artPicked = false; draft = Tool().movedTo(place) }
    fun edit(tool: Tool) { artPicked = true; draft = tool }

    fun saveDraft(): Boolean {
        val tool = draft?.let { it.copy(name = it.name.trim(), description = it.description.trim()) } ?: return true
        if (tool.name.isBlank()) return false
        val tools = if (draftIsNew) data.tools + tool else data.tools.map { if (it.id == tool.id) tool else it }
        return save(data.copy(tools = tools)).also { if (it) closeDraft() }
    }

    fun deleteTool(id: String) = save(data.copy(tools = data.tools.filterNot { it.id == id })).also { if (it) closeDraft() }

    /** Leaves the editor, along with any photo that wasn't saved or was replaced. */
    fun closeDraft() {
        draft = null
        store.cleanPhotos(data.tools.map { it.photo }.toSet())
    }

    fun photoFile(tool: Tool): File? = tool.photo.takeIf { it.isNotBlank() }?.let { File(store.photoDir, it) }

    /** Puts the photo copied to [path] on the open tool. */
    suspend fun addPhoto(path: String?) {
        val id = draft?.id
        val photo = path?.let { withContext(Dispatchers.IO) { store.adoptPhoto(it) } }
        if (photo == null) problem = "Couldn't add that photo. Try another one."
        else if (id != null && draft?.id == id) draft = draft?.copy(photo = photo)
        else File(store.photoDir, photo).delete()
    }

    /** Moves the tools and returns how they were, for Undo. Empty when nothing moved. */
    fun move(ids: Set<String>, place: ToolPlace): List<Tool> {
        val before = data.tools.filter { it.id in ids && it.placeId != place.id }
        if (before.isEmpty()) return before
        val moved = before.map { it.id }.toSet()
        return if (save(data.copy(tools = data.tools.map { if (it.id in moved) it.movedTo(place) else it }))) before else emptyList()
    }

    /** Puts tools back where they were, keeping any other edits made since. */
    fun undoMove(before: List<Tool>) {
        val old = before.associateBy { it.id }
        save(data.copy(tools = data.tools.map { tool -> old[tool.id]?.let { tool.copy(stops = it.stops) } ?: tool }))
    }

    fun savePlace(place: ToolPlace) = save(data.copy(places =
        if (data.places.any { it.id == place.id }) data.places.map { if (it.id == place.id) place else it } else data.places + place))

    fun deletePlace(id: String) {
        if (data.places.size > 1 && toolsAt(id).isEmpty()) save(data.copy(places = data.places.filterNot { it.id == id }))
    }
}

@Composable
internal fun rememberToolsState(): ToolsState {
    val context = LocalContext.current.applicationContext
    val draft = rememberSaveable(stateSaver = ToolDraftSaver) { mutableStateOf<Tool?>(null) }
    val artPicked = rememberSaveable { mutableStateOf(false) }
    return remember { ToolsState(ToolStore(context), draft, artPicked) }
}

internal fun toolCount(count: Int) = if (count == 1) "1 tool" else "$count tools"

@Composable
internal fun ToolPicture(@DrawableRes image: Int, size: Dp, description: String? = null) =
    Image(painterResource(image), contentDescription = description, modifier = Modifier.size(size))

/** The tool's own photo, or its built-in picture if it has none or the file is gone. */
@Composable
private fun ToolImage(state: ToolsState, tool: Tool, size: Dp, modifier: Modifier = Modifier) {
    val file = state.photoFile(tool)
    val photo by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file) {
        value = file?.let { withContext(Dispatchers.IO) { sampledBitmap(it.path)?.asImageBitmap() } }
    }
    val art = ToolArt.of(tool.art)
    photo?.let { Image(it, contentDescription = "Your photo", contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(RoundedCornerShape(size * 0.23f))) } ?: ToolPicture(art.image, size, "${art.label} picture")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ToolsScreen(state: ToolsState, jobs: List<Job>, modifier: Modifier, onAdd: () -> Unit, onPlaces: () -> Unit,
    onOpen: (Tool) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val tools = state.data.tools
    val places = allPlaces(state.data.places, jobs, tools)
    val selection = state.selection
    fun toggle(ids: Set<String>) { state.selection = if (selection.containsAll(ids)) selection - ids else selection + ids }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "header") {
                Column {
                    PageTitle("Tools", if (tools.isEmpty()) "Keep track of what's where." else "${toolCount(tools.size)} · Hold one to pick several")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MainButton(onClick = onAdd, modifier = Modifier.weight(1f)) { Text("Add tool") }
                        GlassButton(onClick = onPlaces, modifier = Modifier.weight(1f)) { Text("Edit places") }
                    }
                    ToolSearch(search) { search = it }
                }
            }
            val query = search.trim()
            val groups = places.map { place ->
                place to state.toolsAt(place.id).filter { it.matches(query) }
            }.filter { (place, found) -> found.isNotEmpty() || (query.isBlank() && state.data.places.any { it.id == place.id }) }
            if (groups.isEmpty()) item(key = "none") { Text("No tools match “$query”.", color = muted) }
            items(groups, key = { it.first.id }) { (place, found) ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth()
                        .clickable(enabled = selection.isNotEmpty() && found.isNotEmpty(), onClickLabel = "Select all here") { toggle(found.map { it.id }.toSet()) }
                        .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        ToolPicture(PlaceKind.of(place.kind).image, 44.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(place.name, color = UiInk, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (found.isEmpty()) "Nothing here" else toolCount(found.size), color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selection.isNotEmpty() && found.isNotEmpty()) Text(if (selection.containsAll(found.map { it.id })) "Clear" else "Select all",
                            color = green, fontWeight = FontWeight.SemiBold)
                    }
                    found.forEach { tool ->
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = muted.copy(alpha = 0.2f))
                        ToolRow(state, tool, Modifier.combinedClickable(onLongClickLabel = "Select", onLongClick = { toggle(setOf(tool.id)) },
                            onClick = { if (selection.isEmpty()) onOpen(tool) else toggle(setOf(tool.id)) })) {
                            if (selection.isEmpty()) GlassButton(onClick = { state.moving = listOf(tool) },
                                contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Move") }
                            else Checkbox(tool.id in selection, onCheckedChange = { toggle(setOf(tool.id)) })
                        }
                    }
                }
            }
        }
        if (selection.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${selection.size} selected", color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { state.selection = emptySet() }) { Text("Cancel") }
                MainButton(onClick = { state.moving = tools.filter { it.id in selection } }) { Text("Move") }
            }
        }
    }
}

internal fun Tool.matches(query: String) = name.contains(query, true) || description.contains(query, true)

@Composable
private fun ToolSearch(value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, singleLine = true, label = { Text("Search tools") }, shape = RoundedCornerShape(18.dp),
        colors = LocalLook.current.let { OutlinedTextFieldDefaults.colors(unfocusedContainerColor = it.glass, focusedContainerColor = it.glass, unfocusedBorderColor = it.glassEdge) },
        modifier = modifier.fillMaxWidth().padding(top = 8.dp),
        trailingIcon = if (value.isEmpty()) null else ({ IconButton(onClick = { onChange("") }) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear search", modifier = Modifier.size(20.dp))
        } }))

@Composable
private fun ToolRow(state: ToolsState, tool: Tool, modifier: Modifier, action: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolImage(state, tool, 48.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(tool.name, color = UiInk, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (tool.description.isNotBlank()) Text(tool.description, color = muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        action()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolEditScreen(state: ToolsState, jobs: List<Job>, modifier: Modifier, onTakePhoto: () -> Unit, onPickPhoto: () -> Unit,
    onViewPhoto: (String) -> Unit, onSaved: () -> Unit, onDeleted: () -> Unit) {
    val tool = state.draft ?: return
    val isNew = state.draftIsNew
    var choosingPlace by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val places = allPlaces(state.data.places, jobs, state.data.tools + tool)
    val here = places.first { it.id == tool.placeId }
    Column(modifier) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 16.dp)) {
                ToolImage(state, tool, 88.dp, Modifier.clickable(onClickLabel = "View photo") { state.photoFile(tool)?.let { onViewPhoto(it.path) } })
                Text(if (isNew) "New tool" else "Edit tool", color = UiInk, style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp))
            }
            OutlinedTextField(tool.name, { name ->
                // The picture follows the name until the user picks one.
                state.draft = tool.copy(name = name, art = if (state.artPicked) tool.art else ToolArt.guess(name).key)
            }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            OutlinedTextField(tool.description, { state.draft = tool.copy(description = it) }, label = { Text("Description") },
                placeholder = { Text("Brand, size, serial number, what's in the case…") }, minLines = 3,
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
            Text("Where it is", color = UiInk, fontWeight = FontWeight.SemiBold)
            GlassCard(Modifier.fillMaxWidth().padding(vertical = 8.dp).clickable { choosingPlace = true }) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolPicture(PlaceKind.of(here.kind).image, 40.dp)
                    Text(here.name, color = UiInk, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                    Text("Change", color = green, fontWeight = FontWeight.SemiBold)
                }
            }
            Text("Picture", color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassButton(onClick = onTakePhoto, modifier = Modifier.weight(1f)) { Text("Take photo") }
                GlassButton(onClick = onPickPhoto, modifier = Modifier.weight(1f)) { Text("Choose photo") }
            }
            Text(if (tool.photo.isBlank()) "Or use one of these:" else "Using your photo. Tap one of these to use it instead:", color = muted,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ToolArt.entries.forEach { art ->
                    PictureChoice(art.image, art.label, tool.photo.isBlank() && tool.art == art.key) {
                        state.artPicked = true; state.draft = tool.copy(art = art.key, photo = "")
                    }
                }
            }
            if (!isNew) {
                Text("Where it's been", color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
                tool.stops.forEach { stop ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(places.firstOrNull { it.id == stop.placeId }?.name ?: stop.placeName, color = UiInk, modifier = Modifier.weight(1f))
                        Text(DateUtils.formatDateTime(LocalContext.current, stop.at, DateUtils.FORMAT_SHOW_DATE or
                            DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL), color = muted)
                    }
                }
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Delete tool", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        MainButton(onClick = { if (state.saveDraft()) onSaved() }, enabled = tool.name.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) { Text(if (isNew) "Add tool" else "Save") }
    }
    if (choosingPlace) PlaceSheet("Where is it?", movablePlaces(state.data.places, jobs), tool.placeId,
        onDismiss = { choosingPlace = false }) { place ->
        choosingPlace = false
        val saved = state.data.tools.firstOrNull { it.id == tool.id }
        // Changing your mind before saving shouldn't leave extra stops behind.
        state.draft = (saved?.let { tool.copy(stops = it.stops) } ?: tool.copy(stops = emptyList())).movedTo(place)
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${tool.name.ifBlank { "this tool" }}?") },
        text = { Text("This removes it, its photo and its history from the app. You can't undo this.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; if (state.deleteTool(tool.id)) onDeleted() }) {
            Text("Delete", color = MaterialTheme.colorScheme.error)
        } }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

@Composable
private fun PictureChoice(@DrawableRes image: Int, label: String, chosen: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.clip(shape).border(3.dp, if (chosen) green else Color.Transparent, shape).clickable(onClick = onClick)
        .semantics { selected = chosen; contentDescription = label }.padding(6.dp)) { ToolPicture(image, 50.dp) }
}

/** One tap picks a place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceSheet(title: String, places: List<ToolPlace>, currentId: String?, onDismiss: () -> Unit, onPick: (ToolPlace) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(title, color = UiInk, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        LazyColumn(contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp)) {
            items(places, key = { it.id }) { place ->
                val here = place.id == currentId
                Row(Modifier.fillMaxWidth().clickable(enabled = !here) { onPick(place) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ToolPicture(PlaceKind.of(place.kind).image, 48.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(place.name, color = if (here) muted else UiInk, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val note = if (here) "It's here now" else if (place.id.startsWith("job:")) "Job" else ""
                        if (note.isNotBlank()) Text(note, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlacesScreen(state: ToolsState, modifier: Modifier) {
    state.editingPlace?.let { PlaceEditor(state, it, modifier); return }
    LazyColumn(modifier, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            PageTitle("Places", "Your jobs are already in the list when you move a tool, so you don't need to add them here.")
            MainButton(onClick = { state.editingPlace = ToolPlace(kind = PlaceKind.VEHICLE.key) }, modifier = Modifier.fillMaxWidth()) { Text("Add place") }
        }
        items(state.data.places, key = { it.id }) { place ->
            GlassCard(Modifier.fillMaxWidth().clickable { state.editingPlace = place }) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolPicture(PlaceKind.of(place.kind).image, 52.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(place.name, color = UiInk, fontWeight = FontWeight.SemiBold)
                        Text(toolCount(state.toolsAt(place.id).size), color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("Edit", color = green, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceEditor(state: ToolsState, place: ToolPlace, modifier: Modifier) {
    val exists = state.data.places.any { it.id == place.id }
    val count = state.toolsAt(place.id).size
    val close = { state.editingPlace = null }
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
        PageTitle(if (exists) "Edit place" else "Add place", "")
        OutlinedTextField(place.name, { state.editingPlace = place.copy(name = it) }, label = { Text("Name") }, singleLine = true,
            placeholder = { Text("White van") }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        Text("Picture", color = UiInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PlaceKind.entries.forEach { kind ->
                PictureChoice(kind.image, kind.label, place.kind == kind.key) { state.editingPlace = place.copy(kind = kind.key) }
            }
        }
        MainButton(onClick = { if (state.savePlace(place.copy(name = place.name.trim()))) close() }, enabled = place.name.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) { Text("Save") }
        if (exists) when {
            count > 0 -> Text("To delete this place, move its ${toolCount(count)} first.", color = muted, modifier = Modifier.padding(top = 12.dp))
            state.data.places.size == 1 -> Text("Keep at least one place.", color = muted, modifier = Modifier.padding(top = 12.dp))
            else -> TextButton(onClick = { state.deletePlace(place.id); close() }) { Text("Delete place", color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** Tools card on a job's page. */
@Composable
internal fun JobToolsSection(state: ToolsState, job: Job) {
    val here = state.toolsAt(jobPlaceId(job.id))
    if (job.state == Job.COMPLETED && here.isEmpty()) return
    GlassCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text("Tools here", color = UiInk, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp))
        here.forEach { tool -> ToolRow(state, tool, Modifier) {
            GlassButton(onClick = { state.moving = listOf(tool) }, contentPadding = PaddingValues(horizontal = 16.dp)) { Text("Move") }
        } }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (job.state != Job.COMPLETED) GlassButton(onClick = { state.sendingToJob = job.id }, modifier = Modifier.weight(1f)) { Text("Bring tools here") }
            if (here.size > 1) GlassButton(onClick = { state.moving = here }, modifier = Modifier.weight(1f)) { Text("Move all") }
        }
    }
}

/** Sheets and dialogs shared by the tools screens and the job page. [onMoved] gets a message and what to undo. */
@Composable
internal fun ToolsOverlays(state: ToolsState, jobs: List<Job>, onDiscard: () -> Unit, onMoved: (String, List<Tool>) -> Unit) {
    fun move(tools: List<Tool>, place: ToolPlace) {
        val before = state.move(tools.map { it.id }.toSet(), place)
        state.selection = emptySet()
        if (before.isNotEmpty()) onMoved("${before.singleOrNull()?.name ?: toolCount(before.size)} moved to ${place.name}", before)
    }
    val moving = state.moving
    if (moving.isNotEmpty()) PlaceSheet("Move ${moving.singleOrNull()?.name ?: toolCount(moving.size)} to…",
        movablePlaces(state.data.places, jobs), moving.map { it.placeId }.distinct().singleOrNull(),
        onDismiss = { state.moving = emptyList() }) { place -> state.moving = emptyList(); move(moving, place) }
    jobs.firstOrNull { it.id == state.sendingToJob }?.let { job ->
        BringToolsSheet(state, jobs, job, onDismiss = { state.sendingToJob = null }) { tools ->
            state.sendingToJob = null
            move(tools, job.toToolPlace())
        }
    }
    if (state.askDiscard) AlertDialog(onDismissRequest = { state.askDiscard = false }, title = { Text("Leave without saving?") },
        text = { Text("Your changes to this tool will be lost.") },
        confirmButton = { TextButton(onClick = { state.askDiscard = false; onDiscard() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { state.askDiscard = false }) { Text("Keep editing") } })
    if (state.problem.isNotBlank()) AlertDialog(onDismissRequest = { state.problem = "" }, title = { Text("JobTracker") },
        text = { Text(state.problem) }, confirmButton = { TextButton(onClick = { state.problem = "" }) { Text("OK") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BringToolsSheet(state: ToolsState, jobs: List<Job>, job: Job, onDismiss: () -> Unit, onBring: (List<Tool>) -> Unit) {
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var search by remember { mutableStateOf("") }
    val placeNames = allPlaces(state.data.places, jobs, state.data.tools).associate { it.id to it.name }
    val elsewhere = state.data.tools.filter { it.placeId != jobPlaceId(job.id) }.sortedBy { it.name.lowercase() }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("Bring tools to ${job.label}", color = UiInk, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (elsewhere.isEmpty()) Text(if (state.data.tools.isEmpty()) "You haven't added any tools yet. Add them from Tools on the home screen."
            else "All your tools are already here.", color = muted, modifier = Modifier.padding(20.dp))
        val found = elsewhere.filter { it.matches(search.trim()) }
        if (elsewhere.isNotEmpty()) ToolSearch(search, Modifier.padding(horizontal = 20.dp)) { search = it }
        if (elsewhere.isNotEmpty() && found.isEmpty()) Text("No tools match “${search.trim()}”.", color = muted, modifier = Modifier.padding(20.dp))
        LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(vertical = 10.dp)) {
            items(found, key = { it.id }) { tool ->
                val toggle = { picked = if (tool.id in picked) picked - tool.id else picked + tool.id }
                ToolRow(state, tool.copy(description = placeNames[tool.placeId].orEmpty()), Modifier.clickable(onClick = toggle)) {
                    Checkbox(tool.id in picked, onCheckedChange = { toggle() })
                }
            }
        }
        if (elsewhere.isNotEmpty()) MainButton(onClick = { onBring(elsewhere.filter { it.id in picked }) }, enabled = picked.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(if (picked.isEmpty()) "Pick tools" else "Bring ${toolCount(picked.size)}")
        }
    }
}
