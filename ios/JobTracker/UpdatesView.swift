import PhotosUI
import SwiftUI

/// The job's client page: a new update, the link, and earlier updates.
struct UpdatesSection: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    let id: String
    @Binding var photo: URL?
    @State private var editing: ClientUpdate?
    @State private var deleting: ClientUpdate?
    @State private var confirmOff = false
    @State private var busy = false
    @State private var link: SharedLink?

    private struct SharedLink: Identifiable {
        let url: URL
        var id: URL { url }
    }

    private var page: ClientPage? { store.data.pages[id] }
    private var logs: [ClientUpdate] { page?.logs ?? [] }

    var body: some View {
        Section {
            Button("New update", systemImage: "square.and.pencil") { editing = ClientUpdate(date: Rules.day(), percent: logs.first?.percent ?? 0) }
            .sheet(item: $editing) { UpdateEditor(id: id, update: $0) }
            Button("Send client link", systemImage: "paperplane") {
                run { if let url = await store.setLink(id, on: true, server: server) { link = SharedLink(url: url) } }
            }
            .sheet(item: $link) { ShareSheet(items: ["Follow the progress on \(store.data.find(id)?.label ?? "your job") here: \($0.url.absoluteString)"]).presentationDetents([.medium, .large]) }
            if page?.linkOn == true {
                Button("Turn off client link", systemImage: "xmark.circle", role: .destructive) { confirmOff = true }
                    .confirmationDialog("Are you sure?", isPresented: $confirmOff, titleVisibility: .visible) {
                        Button("Turn off", role: .destructive) { run { _ = await store.setLink(id, on: false, server: server) } }
                        Button("Keep it on", role: .cancel) {}
                    } message: { Text("Your client won't be able to open this job's page anymore. Sending the link again turns it back on.") }
            }
            if store.sending == id {
                HStack { ProgressView(); Text("Sending to client page…").foregroundStyle(.secondary) }
            } else if logs.contains(where: { !$0.uploaded }) {
                Button("Retry upload", systemImage: "arrow.clockwise") { Task { await store.sendUpdates(id, server: server) } }
            }
            ForEach(logs) { update in
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text(JobLog.when(update.date, update.at)).fontWeight(.semibold)
                        Spacer()
                        Text("\(update.percent)%").foregroundStyle(.tint).fontWeight(.bold)
                        Menu {
                            Button("Edit", systemImage: "pencil") { editing = update }
                            Button("Delete", systemImage: "trash", role: .destructive) { deleting = update }.disabled(server.password == nil)
                        } label: { Image(systemName: "ellipsis.circle").font(.title3).frame(minWidth: 44, minHeight: 32) }
                            .buttonStyle(.borderless).disabled(store.sending == id)
                            .accessibilityLabel("Options for \(JobLog.when(update.date, update.at))")
                    }
                    ProgressView(value: Double(update.percent), total: 100).accessibilityHidden(true)
                    if !update.notes.isBlank { Text(update.notes).textSelection(.enabled) }
                    if !update.photos.isEmpty { PhotoStrip(photos: update.photos, showing: $photo) }
                    if !update.uploaded { Text("Not sent yet").font(.caption).foregroundStyle(Color.planning) }
                }
            }
        } header: { Text("Client updates") } footer: {
            if server.password == nil { Text("Sign in to your website in Settings to send updates.") } else if logs.isEmpty {
                Text("Clients open the link without a login, and see only the updates you post.")
            }
        }
        .disabled(busy)
        .confirmationDialog("Are you sure?", isPresented: present($deleting), titleVisibility: .visible, presenting: deleting) { update in
            Button("Delete update", role: .destructive) { run { await store.deleteUpdate(update, for: id, server: server) } }
        } message: { _ in Text("It will be gone from your client's page for good, with its photos and videos. Photos saved in the job stay.") }
    }

    private func run(_ work: @escaping () async -> Void) {
        busy = true
        Task {
            await work()
            busy = false
        }
    }
}

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

struct UpdateEditor: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State var update: ClientUpdate
    @State private var picked: [PhotosPickerItem] = []
    @State private var importing = false
    @State private var choosing = false
    /// Videos a client's page can't take whole, waiting to be trimmed or left out.
    @State private var tooLong: [String] = []
    @State private var trimming: String?
    @State private var asking = false
    /// Every photo this screen has copied in, so ones that end up unused can be deleted.
    @State private var added: [String] = []
    @State private var photo: URL?

    var body: some View {
        NavigationStack {
            Form {
                Section("Progress") {
                    LabeledContent("Percent complete", value: "\(update.percent)%")
                    Slider(value: Binding { Double(update.percent) } set: { update.percent = Int($0.rounded()) }, in: 0...100, step: 5) { Text("Percent complete") }
                }
                Section {
                    TextField("What got done today?", text: $update.notes, axis: .vertical).lineLimit(4...12)
                } header: { Text("Notes") } footer: {
                    if !Rules.notesFit(update.notes) { Text("Notes can be up to \(Rules.maxNotes) characters.").foregroundStyle(.red) }
                }
                Section {
                    PhotoRows(photos: update.photos, showing: $photo) { name in update.photos.removeAll { $0 == name } }
                    if importing { ProgressView() } else if room > 0 {
                        if !jobPhotos.isEmpty {
                            Button("Choose from this job", systemImage: "square.grid.2x2") { choosing = true }
                                .sheet(isPresented: $choosing) { JobPhotoPicker(photos: jobPhotos, room: room) { names in Task { await attach(names, new: false) } } }
                        }
                        CameraButton(title: "Take photo or video", onVideo: { video in await add { await store.addVideo(video) } }) { data in
                            if let name = await store.add(data, pixels: 1600) { await attach([name]) }
                        }
                        PhotosPicker(selection: $picked, maxSelectionCount: room, matching: .any(of: [.images, .videos])) { Label("Choose photos or videos", systemImage: "photo.on.rectangle") }
                    }
                } header: { Text("Photos and videos (\(update.photos.count) of \(Rules.maxPhotos))") } footer: {
                    Text("Your client sees this on the job's link, along with every earlier update.")
                }
            }
            .navigationTitle(isNew ? "New update" : "Edit update")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { close() } }
                ToolbarItem(placement: .confirmationAction) { Button("Post") { post() }.disabled(importing || !tooLong.isEmpty || !Rules.notesFit(update.notes)) }
            }
            .interactiveDismissDisabled()
            .sheetMessages(store)
            .mediaPreview($photo)
            .onChange(of: picked) { _, items in
                guard !items.isEmpty else { return }
                picked = []
                importing = true
                Task {
                    await attach(await store.add(items, pixels: 1600))
                    importing = false
                }
            }
            .alert("This video is too long for clients", isPresented: $asking, presenting: tooLong.first) { name in
                Button("Trim it") { trimming = name }
                Button("Leave it out", role: .cancel) {
                    tooLong.removeFirst()
                    askNext()
                }
            } message: { _ in Text("Videos on a client's page can be up to 1 minute 40 seconds. Trimming makes a copy and keeps your original.") }
            .fullScreenCover(isPresented: present($trimming)) {
                if let name = trimming {
                    VideoTrimmer(url: Store.url(name)) { range in
                        trimming = nil
                        guard let range else { return askNext() }
                        tooLong.removeFirst()
                        Task { await add { await store.copyVideo(Store.url(name), range: range) } }
                    }
                }
            }
        }
    }

    private var room: Int { Rules.maxPhotos - update.photos.count }
    /// Saved with the job and not in this update yet. An update shares the job's file, so nothing is copied.
    private var jobPhotos: [String] { (store.data.find(id)?.photos ?? []).filter { !update.photos.contains($0) } }
    private var savedPhotos: [String] { store.data.pages[id]?.logs.first { $0.id == update.id }?.photos ?? [] }
    private var isNew: Bool { store.data.pages[id]?.logs.contains { $0.id == update.id } != true }

    // Photos removed here are only dropped from the list, so a cancelled edit keeps the saved ones.
    private func attach(_ names: [String], new: Bool = true) async {
        if new { added += names }
        for name in names {
            if Rules.isVideo(name), await ClientVideo.isTooLong(Store.url(name)) { tooLong.append(name) } else { update.photos.append(name) }
        }
        askNext()
    }

    private func add(_ save: () async -> String?) async {
        importing = true
        if let name = await save() { await attach([name]) } else { store.message = "That video could not be added." }
        importing = false
    }

    /// The question can only appear once the screen before it has gone.
    private func askNext() {
        guard !tooLong.isEmpty else { return }
        Task {
            try? await Task.sleep(for: .seconds(0.7))
            asking = !tooLong.isEmpty && trimming == nil
        }
    }

    private func close() {
        store.discard(added)
        dismiss()
    }

    private func post() {
        let old = savedPhotos
        update.notes = update.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        update.uploaded = false
        if isNew { update.at = Rules.now() }
        update.nameFiles()
        store.change { $0.saveUpdate(update, for: id) }
        store.discard(old + added)
        dismiss()
        Task { await store.sendUpdates(id, server: server) }
    }
}

/// Picks from the photos and videos already saved in the job.
private struct JobPhotoPicker: View {
    @Environment(\.dismiss) private var dismiss
    let photos: [String]
    let room: Int
    let add: ([String]) -> Void
    @State private var picked: [String] = []

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 100))], spacing: 12) {
                    ForEach(Array(photos.enumerated()), id: \.element) { index, name in
                        let order = picked.firstIndex(of: name)
                        Button { if let order { picked.remove(at: order) } else { picked.append(name) } } label: {
                            SavedPhoto(name: name, size: 100)
                                .overlay { if order != nil { RoundedRectangle(cornerRadius: 10).stroke(.tint, lineWidth: 4) } }
                                .overlay(alignment: .topTrailing) {
                                    if order != nil { Image(systemName: "checkmark.circle.fill").font(.title2).foregroundStyle(.white, .tint).padding(5) }
                                }
                        }
                        .buttonStyle(.plain).disabled(order == nil && picked.count >= room)
                        .accessibilityLabel("\(Rules.isVideo(name) ? "Video" : "Photo") \(index + 1)").accessibilityAddTraits(order != nil ? .isSelected : [])
                    }
                }
                .padding()
                if picked.count >= room { Text("That's the most this update can hold.").font(.footnote).foregroundStyle(.secondary) }
            }
            .navigationTitle("Choose from this job")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(picked.isEmpty ? "Add" : "Add \(picked.count)") { add(picked); dismiss() }.disabled(picked.isEmpty)
                }
            }
        }
    }
}

struct PhotoRows: View {
    let photos: [String]
    @Binding var showing: URL?
    let remove: (String) -> Void

    var body: some View {
        ForEach(Array(photos.enumerated()), id: \.element) { index, name in
            HStack {
                Button { showing = Store.url(name) } label: {
                    HStack { SavedPhoto(name: name, size: 64); Text("\(Rules.isVideo(name) ? "Video" : "Photo") \(index + 1)").foregroundStyle(Color.primary) }
                }
                .buttonStyle(.borderless)
                Spacer()
                Button("Remove \(Rules.isVideo(name) ? "video" : "photo") \(index + 1)", systemImage: "xmark.circle.fill") { remove(name) }
                    .labelStyle(.iconOnly).buttonStyle(.borderless).foregroundStyle(.secondary)
            }
        }
    }
}
