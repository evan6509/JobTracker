import PhotosUI
import QuickLook
import SwiftUI

struct ToolsView: View {
    @EnvironmentObject private var store: Store
    @State private var search = ""
    @State private var editing: Tool?
    /// The tools picked to move together, or nil when not picking.
    @State private var picked: Set<String>?

    var body: some View {
        NavigationStack {
            List {
                Group {
                    ForEach(groups, id: \.place.id) { place, tools in
                        Section {
                            if tools.isEmpty { Text("Nothing here").foregroundStyle(.secondary) }
                            ForEach(tools) { row($0) }
                        } header: { header(place, tools) }
                    }
                }
                .glassRows()
            }
            .backdrop()
            .overlay { if groups.isEmpty { ContentUnavailableView.search(text: search) } }
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Find a tool")
            .navigationTitle("Tools")
            .toolbar {
                if picked != nil {
                    Button("Cancel") { picked = nil }
                } else {
                    Menu("More", systemImage: "ellipsis.circle") {
                        if !store.data.tools.tools.isEmpty { Button("Select tools", systemImage: "checkmark.circle") { picked = [] } }
                        NavigationLink { PlacesView() } label: { Label("Edit places", systemImage: "mappin.and.ellipse") }
                    }
                    Button("Add tool", systemImage: "plus") {
                        var tool = Tool()
                        tool.move(to: store.data.tools.places[0])
                        editing = tool
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                if let picked {
                    HStack {
                        Text("\(picked.count) selected").fontWeight(.semibold)
                        Spacer()
                        Button("Move") { store.moving = store.data.tools.tools.filter { picked.contains($0.id) } }
                            .mainButton().disabled(picked.isEmpty)
                    }
                    .padding(.vertical, 10).padding(.horizontal).glass(in: Capsule()).padding(.horizontal).padding(.bottom, 8)
                }
            }
            .sheet(item: $editing) { ToolEditor(tool: $0) }
            .onChange(of: store.moved?.id) { if store.moved != nil { picked = nil } }
        }
    }

    private var groups: [(place: ToolPlace, tools: [Tool])] {
        store.data.allPlaces.map { place in (place, store.data.tools.at(place.id).filter { matches($0, search) }) }
        .filter { place, tools in !tools.isEmpty || (search.isBlank && store.data.tools.places.contains { $0.id == place.id }) }
    }

    private func toggle(_ ids: Set<String>) {
        guard let now = picked else { return }
        picked = ids.isSubset(of: now) ? now.subtracting(ids) : now.union(ids)
    }

    private func header(_ place: ToolPlace, _ tools: [Tool]) -> some View {
        HStack(spacing: 10) {
            Image(PlaceKind.of(place.kind).image).resizable().frame(width: 36, height: 36).accessibilityHidden(true)
            VStack(alignment: .leading) {
                Text(place.name).font(.headline).foregroundStyle(Color.primary)
                if !tools.isEmpty { Text(ToolData.count(tools.count)).font(.subheadline) }
            }
            Spacer()
            if let picked, !tools.isEmpty {
                let ids = Set(tools.map(\.id))
                Button(ids.isSubset(of: picked) ? "Clear" : "Select all") { toggle(ids) }.font(.subheadline)
            }
        }
        .textCase(nil).padding(.bottom, 4)
    }

    private func row(_ tool: Tool) -> some View {
        HStack {
            Button { if picked == nil { editing = tool } else { toggle([tool.id]) } } label: { ToolRow(tool: tool, note: tool.description, picked: picked?.contains(tool.id)) }
                .buttonStyle(.plain)
            if picked == nil { MoveButton(tool: tool) }
        }
        .contextMenu {
            if picked == nil {
                Button("Move", systemImage: "arrow.right.arrow.left") { store.moving = [tool] }
                Button("Select", systemImage: "checkmark.circle") { picked = [tool.id] }
            }
        }
    }
}

private func matches(_ tool: Tool, _ search: String) -> Bool {
    let query = search.trimmingCharacters(in: .whitespaces)
    return query.isEmpty || tool.name.localizedCaseInsensitiveContains(query) || tool.description.localizedCaseInsensitiveContains(query)
}

private struct MoveButton: View {
    @EnvironmentObject private var store: Store
    let tool: Tool

    var body: some View {
        Button("Move") { store.moving = [tool] }
            .glassButton().accessibilityLabel("Move \(tool.name)")
    }
}

/// The tool's own photo, or its built-in picture.
struct ToolImage: View {
    let tool: Tool
    var size: CGFloat = 48

    var body: some View {
        if tool.photo.isEmpty { Image(ToolArt.of(tool.art).image).resizable().frame(width: size, height: size) } else { SavedPhoto(name: tool.photo, size: size) }
    }
}

private struct ToolRow: View {
    let tool: Tool
    let note: String
    /// Whether it's ticked, or nil when tools aren't being picked.
    var picked: Bool?

    var body: some View {
        HStack(spacing: 12) {
            if let picked {
                Image(systemName: picked ? "checkmark.circle.fill" : "circle").font(.title2).foregroundStyle(picked ? Color.accentColor : .secondary)
            }
            ToolImage(tool: tool).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(tool.name).fontWeight(.semibold)
                if !note.isBlank { Text(note).font(.subheadline).foregroundStyle(.secondary) }
            }
            .lineLimit(2)
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(picked == true ? .isSelected : [])
    }
}

// MARK: Moving

extension View {
    /// The list of places for a move, and the Undo that follows it.
    func toolMoves() -> some View { modifier(ToolMoves()) }
}

private struct ToolMoves: ViewModifier {
    @EnvironmentObject private var store: Store

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: present($store.moving)) {
                if let tools = store.moving {
                    let spots = Set(tools.map(\.placeId))
                    PlacePicker(title: "Move \(tools.count == 1 ? tools[0].name : ToolData.count(tools.count)) to…", current: spots.count == 1 ? spots.first : nil) { store.move(tools, to: $0) }.environmentObject(store)
                }
            }
            .overlay(alignment: .bottom) {
                if let moved = store.moved {
                    HStack {
                        Text(moved.text).font(.subheadline).lineLimit(2)
                        Spacer()
                        Button("Undo") {
                            store.change { $0.tools.undo(moved.before) }
                            store.moved = nil
                        }
                        .fontWeight(.semibold)
                    }
                    .padding().glass(in: RoundedRectangle(cornerRadius: 20))
                    .padding(.horizontal).padding(.bottom, 62)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: moved.id) {
                        AccessibilityNotification.Announcement(moved.text).post()
                        try? await Task.sleep(for: .seconds(10))
                        if !Task.isCancelled { store.moved = nil }
                    }
                }
            }
            .animation(.default, value: store.moved?.id)
    }
}

/// One tap picks a place.
private struct PlacePicker: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    let title: String
    let current: String?
    let pick: (ToolPlace) -> Void

    var body: some View {
        NavigationStack {
            List(store.data.movablePlaces) { place in
                let here = place.id == current
                Button {
                    pick(place)
                    dismiss()
                } label: {
                    HStack(spacing: 14) {
                        Image(PlaceKind.of(place.kind).image).resizable().frame(width: 48, height: 48).accessibilityHidden(true)
                        VStack(alignment: .leading) {
                            Text(place.name).fontWeight(.semibold).foregroundStyle(here ? Color.secondary : Color.primary).lineLimit(2)
                            if here || place.isJob { Text(here ? "It's here now" : "Job").font(.subheadline).foregroundStyle(Color.secondary) }
                        }
                    }
                }
                .disabled(here)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// The tools at a job, on the job's page.
struct JobToolsSection: View {
    @EnvironmentObject private var store: Store
    let job: Job
    @State private var bringing = false

    var body: some View {
        let here = store.data.tools.at(ToolPlace.jobId(job.id))
        if job.state != .completed || !here.isEmpty {
            Section("Tools here") {
                ForEach(here) { tool in HStack { ToolRow(tool: tool, note: tool.description); MoveButton(tool: tool) } }
                if job.state != .completed {
                    Button("Bring tools here", systemImage: "plus") { bringing = true }.sheet(isPresented: $bringing) { BringTools(job: job) }
                }
                if here.count > 1 { Button("Move all", systemImage: "arrow.right.arrow.left") { store.moving = here } }
            }
        }
    }
}

private struct BringTools: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    let job: Job
    @State private var search = ""
    @State private var picked: Set<String> = []

    var body: some View {
        let place = job.toolPlace
        let elsewhere = store.data.allPlaces.filter { $0.id != place.id }.flatMap { spot in store.data.tools.at(spot.id).map { (tool: $0, spot: spot.name) } }
        NavigationStack {
            List(elsewhere.filter { matches($0.tool, search) }, id: \.tool.id) { tool, spot in
                Button { picked.formSymmetricDifference([tool.id]) } label: { ToolRow(tool: tool, note: spot, picked: picked.contains(tool.id)) }
                    .buttonStyle(.plain)
            }
            .overlay {
                if elsewhere.isEmpty {
                    let none = store.data.tools.tools.isEmpty
                    ContentUnavailableView(none ? "No tools yet" : "All your tools are here", systemImage: "wrench.and.screwdriver", description: none ? Text("Add them from the Tools tab.") : nil)
                }
            }
            .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: "Find a tool")
            .navigationTitle("Bring tools here")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(picked.isEmpty ? "Bring" : "Bring \(picked.count)") {
                        store.move(elsewhere.map(\.tool).filter { picked.contains($0.id) }, to: place)
                        dismiss()
                    }
                    .disabled(picked.isEmpty)
                }
            }
        }
    }
}

// MARK: Editing

private struct ToolEditor: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State var tool: Tool
    /// The picture follows the name until the user picks one.
    @State private var artPicked = false
    @State private var original: Tool?
    @State private var picked: PhotosPickerItem?
    @State private var importing = false
    /// Every photo this screen has copied in, so ones that end up unused can be deleted.
    @State private var added: [String] = []
    @State private var photo: URL?
    @State private var choosingPlace = false
    @State private var leaving = false
    @State private var deleting = false

    private var saved: Tool? { store.data.tools.tools.first { $0.id == tool.id } }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        Spacer()
                        if tool.photo.isEmpty { ToolImage(tool: tool, size: 112).accessibilityLabel("\(ToolArt.of(tool.art).label) picture") } else {
                            Button { photo = Store.url(tool.photo) } label: { ToolImage(tool: tool, size: 112) }.buttonStyle(.plain).accessibilityLabel("View your photo")
                        }
                        Spacer()
                    }
                    .listRowBackground(Color.clear)
                }
                Section {
                    TextField("Name", text: $tool.name)
                    TextField("Brand, size, serial number, what's in the case…", text: $tool.description, axis: .vertical).lineLimit(3...8).accessibilityLabel("Description")
                }
                Section("Where it is") {
                    Button { choosingPlace = true } label: {
                        HStack(spacing: 12) {
                            Image(PlaceKind.of(here?.kind ?? "").image).resizable().frame(width: 40, height: 40).accessibilityHidden(true)
                            Text(here?.name ?? "").foregroundStyle(Color.primary)
                            Spacer()
                            Text("Change")
                        }
                    }
                }
                Section {
                    if importing { ProgressView() } else {
                        CameraButton { data in
                            if let name = await store.add(data, pixels: 1000) { use(name) } else { store.message = "That photo couldn't be added. Try another one." }
                        }
                        PhotosPicker(selection: $picked, matching: .images) { Label("Choose photo", systemImage: "photo.on.rectangle") }
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 58))], spacing: 8) {
                        ForEach(ToolArt.allCases) { art in
                            PictureChoice(image: art.image, label: art.label, chosen: tool.photo.isEmpty && tool.art == art.rawValue) {
                                artPicked = true
                                tool.art = art.rawValue
                                tool.photo = ""
                            }
                        }
                    }
                    .padding(.vertical, 4)
                } header: { Text("Picture") } footer: { if !tool.photo.isEmpty { Text("Using your photo. Tap a picture to use it instead.") } }
                if saved != nil {
                    Section("Where it's been") {
                        ForEach(tool.stops, id: \.self) { stop in
                            LabeledContent(store.data.allPlaces.first { $0.id == stop.placeId }?.name ?? stop.placeName,
                                           value: Date(timeIntervalSince1970: Double(stop.at) / 1000).formatted(date: .abbreviated, time: .shortened))
                        }
                    }
                    Section { Button("Delete tool", role: .destructive) { deleting = true } }
                }
            }
            .navigationTitle(saved == nil ? "New tool" : "Edit tool")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { if changed { leaving = true } else { close() } } }
                ToolbarItem(placement: .confirmationAction) { Button(saved == nil ? "Add" : "Save") { save() }.disabled(tool.name.isBlank || importing) }
            }
            .interactiveDismissDisabled()
            .sheetMessages(store)
            .quickLookPreview($photo)
            .sheet(isPresented: $choosingPlace) {
                PlacePicker(title: "Where is it?", current: tool.placeId) { place in
                    // Changing your mind before saving shouldn't leave extra stops behind.
                    tool.stops = saved?.stops ?? []
                    tool.move(to: place)
                }
            }
            .alert("Leave without saving?", isPresented: $leaving) {
                Button("Leave", role: .destructive) { close() }
                Button("Keep editing", role: .cancel) {}
            } message: { Text("Your changes to this tool will be lost.") }
            .alert("Delete \(tool.name.isBlank ? "this tool" : tool.name)?", isPresented: $deleting) {
                Button("Delete", role: .destructive) {
                    let photo = saved?.photo ?? ""
                    store.change { $0.tools.tools.removeAll { $0.id == tool.id } }
                    store.discard(added + [photo])
                    dismiss()
                }
            } message: { Text("This removes it, its photo and its history from the app. You can't undo this.") }
            .onAppear {
                guard original == nil else { return }
                original = tool
                artPicked = saved != nil
            }
            .onChange(of: tool.name) { if !artPicked { tool.art = ToolArt.guess(tool.name).rawValue } }
            .onChange(of: picked) { _, item in
                guard let item else { return }
                picked = nil
                importing = true
                Task {
                    if let name = await store.add([item], pixels: 1000).first { use(name) }
                    importing = false
                }
            }
        }
    }

    private var here: ToolPlace? { (store.data.movablePlaces + store.data.allPlaces).first { $0.id == tool.placeId } }
    private var changed: Bool { original != nil && tool != original }

    private func use(_ name: String) {
        added.append(name)
        tool.photo = name
    }

    private func close() {
        store.discard(added)
        dismiss()
    }

    private func save() {
        let old = saved?.photo ?? ""
        tool.name = tool.name.trimmingCharacters(in: .whitespacesAndNewlines)
        tool.description = tool.description.trimmingCharacters(in: .whitespacesAndNewlines)
        store.change { $0.tools.save(tool) }
        store.discard(added + [old])
        dismiss()
    }
}

private struct PictureChoice: View {
    let image, label: String
    let chosen: Bool
    let pick: () -> Void

    var body: some View {
        Button(action: pick) {
            Image(image).resizable().aspectRatio(1, contentMode: .fit).frame(maxWidth: 52)
                .padding(4).overlay { if chosen { RoundedRectangle(cornerRadius: 16).stroke(.tint, lineWidth: 3) } }
        }
        .buttonStyle(.plain).accessibilityLabel(label).accessibilityAddTraits(chosen ? .isSelected : [])
    }
}

private struct PlacesView: View {
    @EnvironmentObject private var store: Store
    @State private var editing: ToolPlace?

    var body: some View {
        List {
            Group {
                Section {
                    ForEach(store.data.tools.places) { place in
                        Button { editing = place } label: {
                            HStack(spacing: 12) {
                                Image(PlaceKind.of(place.kind).image).resizable().frame(width: 48, height: 48).accessibilityHidden(true)
                                VStack(alignment: .leading) {
                                    Text(place.name).fontWeight(.semibold).foregroundStyle(Color.primary)
                                    Text(ToolData.count(store.data.tools.at(place.id).count)).font(.subheadline).foregroundStyle(Color.secondary)
                                }
                                Spacer()
                                Text("Edit")
                            }
                        }
                    }
                } footer: { Text("Your jobs are already in the list when you move a tool, so you don't need to add them here.") }
            }
            .glassRows()
        }
        .backdrop()
        .navigationTitle("Places")
        .toolbar { Button("Add place", systemImage: "plus") { editing = ToolPlace(kind: PlaceKind.vehicle.rawValue) } }
        .sheet(item: $editing) { PlaceEditor(place: $0) }
    }
}

private struct PlaceEditor: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State var place: ToolPlace

    var body: some View {
        let exists = store.data.tools.places.contains { $0.id == place.id }
        let count = store.data.tools.at(place.id).count
        NavigationStack {
            Form {
                Section("Name") { TextField("White van", text: $place.name) }
                Section("Picture") {
                    HStack {
                        ForEach(PlaceKind.allCases) { kind in
                            PictureChoice(image: kind.image, label: kind.label, chosen: place.kind == kind.rawValue) { place.kind = kind.rawValue }
                        }
                    }
                }
                if exists {
                    Section {
                        Button("Delete place", role: .destructive) {
                            store.change { $0.tools.deletePlace(place.id) }
                            dismiss()
                        }
                        .disabled(!store.data.tools.canDelete(place.id))
                    } footer: {
                        if count > 0 { Text("To delete this place, move its \(ToolData.count(count)) first.") } else if store.data.tools.places.count == 1 { Text("Keep at least one place.") }
                    }
                }
            }
            .navigationTitle(exists ? "Edit place" : "Add place")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        place.name = place.name.trimmingCharacters(in: .whitespacesAndNewlines)
                        store.change { $0.tools.save(place) }
                        dismiss()
                    }
                    .disabled(place.name.isBlank)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
