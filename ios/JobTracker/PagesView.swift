import PhotosUI
import SwiftUI

/// Pages on the server that no job on this phone owns, such as ones started in the first version of this app.
struct PagesView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @State private var jobs: [JobSummary]?
    @State private var error: String?

    var body: some View {
        List {
            Group {
                Section {
                    ForEach(others) { job in
                        NavigationLink { JobView(token: job.token, title: job.title) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(job.title).font(.headline)
                                Text([job.percent.map { "\($0)%" }, job.date, job.on ? "Link on" : "Link off"].compactMap { $0 }.joined(separator: " · "))
                                    .font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: { if !others.isEmpty { Text("These pages don't belong to a job on this iPhone. Another phone may be using them.") } }
            }
            .glassRows()
        }
        .backdrop()
        .overlay {
            if jobs == nil { ProgressView() } else if others.isEmpty { ContentUnavailableView("No other client pages", systemImage: "link") }
        }
        .navigationTitle("Other client pages")
        .refreshable { await load() }
        .onAppear { Task { await load() } }
        .errorAlert($error)
    }

    private var others: [JobSummary] {
        let mine = Set(store.data.pages.values.map(\.token))
        return (jobs ?? []).filter { !mine.contains($0.token) }
    }

    private func load() async {
        do { jobs = try await server.jobs() } catch {
            self.error = shown(error)
            if jobs == nil, self.error != nil { jobs = [] }
        }
    }
}

struct JobView: View {
    @EnvironmentObject private var server: Server
    @Environment(\.dismiss) private var dismiss
    let token: String
    let title: String
    @State private var job: JobDetail?
    @State private var error: String?
    @State private var busy = false
    @State private var editing: JobLog?
    @State private var deleting: JobLog?
    @State private var confirmOff = false
    @State private var confirmDelete = false

    var body: some View {
        List {
            Group {
                if let job {
                    Section {
                        Button("New update", systemImage: "square.and.pencil") {
                            editing = JobLog(id: Rules.newUpdateId(), date: Rules.day(), percent: job.updates.first?.percent ?? 0, notes: "", photos: [])
                        }
                    }
                    Section("Client link") {
                        if job.on {
                            if let link = job.link, let url = URL(string: link) { ShareLink("Share link", item: url) }
                            Button("Turn off link", systemImage: "xmark.circle", role: .destructive) { confirmOff = true }
                        } else {
                            Text("The link is off, so your client can't see this job.").foregroundStyle(.secondary)
                            Button("Turn on link", systemImage: "link") { setLink(true) }
                        }
                    }
                    ForEach(job.updates) { log in
                        Section(JobLog.when(log.date, log.at)) {
                            ProgressView(value: Double(min(max(log.percent, 0), 100)), total: 100) { Text("\(log.percent)% done") }
                            if !log.notes.isEmpty { Text(log.notes).textSelection(.enabled) }
                            if !log.photos.isEmpty {
                                if job.on {
                                    ScrollView(.horizontal) {
                                        HStack { ForEach(log.photos, id: \.self) { ServerPhoto(name: $0, token: token) } }
                                    }
                                } else {
                                    Text("\(Rules.mediaCount(log.photos)), hidden while the link is off").foregroundStyle(.secondary)
                                }
                            }
                            Button("Edit", systemImage: "pencil") { editing = log }
                            Button("Delete", systemImage: "trash", role: .destructive) { deleting = log }
                        }
                    }
                    Section { Button("Delete page", systemImage: "trash", role: .destructive) { confirmDelete = true } }
                }
            }
            .glassRows()
        }
        .backdrop()
        .disabled(busy)
        .overlay { if job == nil && error == nil { ProgressView() } }
        .navigationTitle(job?.title ?? title)
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task { await load() }
        .errorAlert($error)
        .sheet(item: $editing) { log in
            UpdateView(token: token, title: job?.title ?? title, linkOn: job?.on ?? false, log: log) { Task { await load() } }
        }
        .confirmationDialog("Are you sure?", isPresented: $confirmOff, titleVisibility: .visible) {
            Button("Turn off link", role: .destructive) { setLink(false) }
        } message: { Text("Your client won't be able to see this job until you turn the link back on.") }
        .confirmationDialog("Are you sure?", isPresented: present($deleting), titleVisibility: .visible, presenting: deleting) { log in
            Button("Delete update", role: .destructive) {
                run {
                    try await server.deleteUpdate(log.id, token: token)
                    await load()
                }
            }
        } message: { _ in Text("It will be gone from your client's page for good, with its photos and videos.") }
        .confirmationDialog("Delete this page?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete page", role: .destructive) { run { try await server.deleteJob(token); dismiss() } }
        } message: { Text("All its updates and photos will be gone for good.") }
    }

    private func load() async {
        do { job = try await server.job(token) } catch { self.error = shown(error) }
    }

    private func setLink(_ on: Bool) {
        run {
            try await server.setLink(token, on: on, title: job?.title ?? title)
            await load()
        }
    }

    private func run(_ work: @escaping () async throws -> Void) {
        busy = true
        Task {
            do { try await work() } catch { self.error = shown(error) }
            busy = false
        }
    }
}

struct ServerPhoto: View {
    @EnvironmentObject private var server: Server
    let name: String
    let token: String
    @State private var image: UIImage?
    @State private var failed = false
    @State private var playing: URL?

    var body: some View {
        Group {
            if Rules.isVideo(name) {
                Button { playing = Server.pageFile(name, token: token) } label: { Image(systemName: "play.fill").font(.title2).frame(maxWidth: .infinity, maxHeight: .infinity) }
                    .buttonStyle(.borderless)
            } else if let image { Image(uiImage: image).resizable().scaledToFill() } else if failed { Image(systemName: "photo").foregroundStyle(.secondary) } else { ProgressView() }
        }
        .frame(width: 110, height: 110)
        .background(.quaternary)
        .clipShape(RoundedRectangle(cornerRadius: 8)).contentShape(Rectangle())
        .accessibilityLabel(Rules.isVideo(name) ? "Play job video" : "Job photo")
        .mediaPreview($playing)
        .task {
            guard image == nil, !Rules.isVideo(name) else { return }
            if let data = try? await server.photo(name, token: token) { image = UIImage(data: data) }
            failed = image == nil && !Task.isCancelled
        }
    }
}

struct UpdateView: View {
    struct NewPhoto: Identifiable {
        let id = UUID()
        let jpeg: Data
        let image: UIImage
        var uploadedAs: String?
    }

    @EnvironmentObject private var server: Server
    @Environment(\.dismiss) private var dismiss
    let token: String
    let title: String
    let linkOn: Bool
    let onDone: () -> Void
    @State private var log: JobLog
    @State private var added: [NewPhoto] = []
    @State private var picked: [PhotosPickerItem] = []
    @State private var preparing = false
    @State private var saving = false
    @State private var error: String?

    init(token: String, title: String, linkOn: Bool, log: JobLog, onDone: @escaping () -> Void) {
        self.token = token
        self.title = title
        self.linkOn = linkOn
        self.onDone = onDone
        _log = State(initialValue: log)
    }

    private var room: Int { Rules.maxPhotos - log.photos.count - added.count }

    var body: some View {
        NavigationStack {
            Form {
                Section("Progress") {
                    Stepper("\(log.percent)% done", value: $log.percent, in: 0...100, step: 5)
                    Slider(value: Binding(get: { Double(log.percent) }, set: { log.percent = Int($0.rounded()) }), in: 0...100)
                        .accessibilityLabel("Percent done")
                }
                Section {
                    TextField("What got done today?", text: $log.notes, axis: .vertical).lineLimit(4...12)
                } header: { Text("Notes") } footer: {
                    if !Rules.notesFit(log.notes) { Text("Notes can be up to \(Rules.maxNotes) characters.").foregroundStyle(.red) }
                }
                Section("Photos (\(Rules.maxPhotos - room) of \(Rules.maxPhotos))") {
                    ForEach(log.photos, id: \.self) { name in
                        HStack {
                            if linkOn { ServerPhoto(name: name, token: token) } else { Text("Saved photo") }
                            Spacer()
                            remove { log.photos.removeAll { $0 == name } }
                        }
                    }
                    ForEach(added) { photo in
                        HStack {
                            Image(uiImage: photo.image).resizable().scaledToFill().frame(width: 110, height: 110)
                                .clipShape(RoundedRectangle(cornerRadius: 8)).accessibilityLabel("New photo")
                            Spacer()
                            remove { added.removeAll { $0.id == photo.id } }
                        }
                    }
                    if preparing { ProgressView() } else if room > 0 {
                        PhotosPicker("Add photos", selection: $picked, maxSelectionCount: room, matching: .images)
                    }
                }
            }
            .disabled(saving)
            .navigationTitle(JobLog.when(log.date, log.at))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(saving ? "Saving…" : "Save") { save() }.disabled(saving || preparing || !Rules.notesFit(log.notes))
                }
            }
            .interactiveDismissDisabled()
            .onChange(of: picked) { _, items in if !items.isEmpty { prepare(items) } }
            .errorAlert($error)
        }
    }

    private func remove(_ action: @escaping () -> Void) -> some View {
        Button("Remove", role: .destructive, action: action).buttonStyle(.borderless)
    }

    private func prepare(_ items: [PhotosPickerItem]) {
        preparing = true
        picked = []
        Task {
            for item in items {
                do {
                    guard let original = try await item.loadTransferable(type: Data.self) else { throw APIError("One of those photos couldn't be read.") }
                    let jpeg = try await Task.detached { try Photo.prepare(original) }.value
                    guard let image = UIImage(data: jpeg) else { throw APIError("One of those photos couldn't be read.") }
                    added.append(NewPhoto(jpeg: jpeg, image: image))
                } catch { self.error = shown(error) }
            }
            preparing = false
        }
    }

    /// Photos go first. The names of finished uploads are kept, so trying again only sends what's missing.
    private func save() {
        saving = true
        if log.at == nil, !log.isOld { log.at = Rules.now() }
        Task {
            do {
                for i in added.indices where added[i].uploadedAs == nil {
                    let name = Rules.photoName(day: log.date, index: log.photos.count + i)
                    try await server.upload(added[i].jpeg, name: name, token: token)
                    added[i].uploadedAs = name
                }
                var finished = log
                finished.photos += added.compactMap(\.uploadedAs)
                try await server.post(finished, token: token, title: title)
                onDone()
                dismiss()
            } catch { self.error = shown(error) }
            saving = false
        }
    }
}
