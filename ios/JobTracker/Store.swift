import AVFoundation
import PhotosUI
import SwiftUI

/// Tools that just moved, so the move can be undone.
struct MovedTools: Identifiable {
    let id = UUID()
    let text: String
    let before: [Tool]
}

/// A video copied out of the photo library as a file, so long ones don't fill the memory.
struct PickedVideo: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .movie) { PickedVideo(url: try keepTemporarily($0.file, moving: false)) }
    }
}

/// The system deletes its own temporary files, so this keeps one until it's been saved.
func keepTemporarily(_ file: URL, moving: Bool) throws -> URL {
    let kept = URL.temporaryDirectory.appending(path: UUID().uuidString + "." + file.pathExtension)
    if moving { try FileManager.default.moveItem(at: file, to: kept) } else { try FileManager.default.copyItem(at: file, to: kept) }
    return kept
}

struct EditorTarget: Identifiable {
    let id: String
    var section = 0
}

/// Jobs live only on this phone: one JSON file and a folder of photos.
@MainActor
final class Store: ObservableObject {
    enum Tab { case jobs, tools, requests, history, settings }

    @Published private(set) var data = AppData()
    /// The saved file exists but couldn't be read. Nothing is written, so it can't be overwritten.
    @Published private(set) var unreadable = false
    @Published private(set) var sending: String?
    @Published var message: String?
    @Published var tab = Tab.jobs
    @Published var path: [String] = []
    @Published var editor: EditorTarget?
    @Published var activating: String?
    /// Tools waiting for the user to pick where they go.
    @Published var moving: [Tool]?
    @Published var moved: MovedTools?
    /// A sheet is showing messages itself, so the main screen shouldn't.
    @Published var sheetOpen = false
    /// Goes up with every change made on this phone, so company changes can be sent.
    @Published private(set) var edits = 0
    /// Goes up when a company photo arrives.
    @Published private(set) var photosArrived = 0

    private nonisolated static let folder = URL.applicationSupportDirectory
    private static let file = folder.appending(path: "jobs.json")
    private nonisolated static let photos = folder.appending(path: "photos")
    private nonisolated static let backups = folder.appending(path: "backups")

    init() { load() }

    func load() {
        guard FileManager.default.fileExists(atPath: Self.file.path) else { return }
        do {
            data = try JSONDecoder().decode(AppData.self, from: Data(contentsOf: Self.file))
            unreadable = false
        } catch { unreadable = true }
    }

    @discardableResult
    func change<T>(_ edit: (inout AppData) -> T) -> T {
        var next = data
        let result = edit(&next)
        guard !unreadable else { return result }
        edits += 1
        next.recordChanges(since: data)
        data = next
        do {
            try FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
            try JSONEncoder().encode(next).write(to: Self.file, options: .atomic)
        } catch { message = "Your last change couldn't be saved. Check that your iPhone has free space." }
        return result
    }

    // MARK: Company

    /// For what the server sent, which can leave photos nothing uses anymore.
    func companyChange(_ edit: (inout AppData) -> Void) {
        let photos = data.usedPhotos
        change(edit)
        discard(photos)
    }

    var editingCompanyJob: Bool { editor.map { data.isCompany($0.id) } ?? false }

    func saveCompanyPhoto(_ jpeg: Data, _ name: String) throws {
        try FileManager.default.createDirectory(at: Self.photos, withIntermediateDirectories: true)
        try Photo.prepare(jpeg).write(to: Self.url(name), options: .atomic)
        photosArrived += 1
    }

    /// Copies everything before a phone is linked. The copies share their storage with the originals.
    func backUp() throws {
        guard data.company == nil, !unreadable, FileManager.default.fileExists(atPath: Self.file.path) else { return }
        let copy = Self.backups.appending(path: "before-company-\(Job.now)")
        try FileManager.default.createDirectory(at: copy, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: Self.file, to: copy.appending(path: "jobs.json"))
        if FileManager.default.fileExists(atPath: Self.photos.path) { try FileManager.default.copyItem(at: Self.photos, to: copy.appending(path: "photos")) }
    }

    func binding(_ id: String) -> Binding<Job> {
        Binding { self.data.find(id) ?? Job() } set: { new in self.change { $0.update(id) { $0 = new } } }
    }

    // MARK: Jobs

    func newDraft(_ draft: Job = Job()) {
        if change({ $0.addDraft(draft) }) { editor = EditorTarget(id: draft.id) } else {
            message = "You already have three drafts. Finish or delete one, then try again."
        }
    }

    func open(_ id: String) {
        tab = .jobs
        path = [id]
    }

    func activate(_ id: String) {
        if !data.isCompany(id), data.jobs.contains(where: { $0.state == .active && $0.id != id && !data.isCompany($0.id) }) { activating = id } else { change { $0.setState(id, .active) } }
    }

    func restore(_ entry: String) {
        switch change({ $0.restore(entry) }) {
        case .restored: break
        case .draftLimit: message = "You already have three drafts. Finish or delete one, then try again."
        case .alreadyExists: message = "This job or draft is already on this phone. The deleted copy has been kept."
        }
    }

    func deleteForever(_ entries: Set<String>, server: Server) {
        let photos = data.usedPhotos
        change { $0.deleteForever(entries) }
        discard(photos)
        Task { await closePages(server) }
    }

    func clearAll() {
        try? FileManager.default.removeItem(at: Self.photos)
        try? FileManager.default.removeItem(at: Self.file)
        try? FileManager.default.removeItem(at: Self.backups)
        Keychain.delete("phone-key")
        data = AppData()
        unreadable = false
        path = []
        moved = nil
        if let settings = Bundle.main.bundleIdentifier { UserDefaults.standard.removePersistentDomain(forName: settings) }
    }

    // MARK: Tools

    func move(_ tools: [Tool], to place: ToolPlace) {
        let before = change { $0.tools.move(Set(tools.map(\.id)), to: place) }
        guard !before.isEmpty else { return }
        moved = MovedTools(text: "\(before.count == 1 ? before[0].name : ToolData.count(before.count)) moved to \(place.name)", before: before)
    }

    // MARK: Photos

    nonisolated static func url(_ photo: String) -> URL { photos.appending(path: photo) }

    /// Deletes the photos in the list that nothing uses anymore.
    func discard(_ names: some Collection<String>) {
        guard !unreadable else { return }
        // An empty name would point at the whole photos folder.
        for name in Set(names).subtracting(data.usedPhotos) where !name.isEmpty { try? FileManager.default.removeItem(at: Self.url(name)) }
    }

    /// Copies picked photos into the app. Unreadable ones are skipped with a message.
    func add(_ items: [PhotosPickerItem], pixels: Int) async -> [String] {
        var added: [String] = []
        for item in items {
            if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                if let video = try? await item.loadTransferable(type: PickedVideo.self), let name = await addVideo(video.url) { added.append(name) }
            } else if let original = try? await item.loadTransferable(type: Data.self), let name = await add(original, pixels: pixels) { added.append(name) }
        }
        if added.count < items.count { message = "Some items could not be added." }
        return added
    }

    func add(_ original: Data, pixels: Int) async -> String? {
        await Task.detached {
            let name = UUID().uuidString + ".jpg"
            do {
                try FileManager.default.createDirectory(at: Self.photos, withIntermediateDirectories: true)
                try Photo.prepare(original, pixels: pixels).write(to: Self.url(name), options: .atomic)
                return name
            } catch { return nil }
        }.value
    }

    /// Saves a smaller copy without the location, and deletes the temporary original.
    func addVideo(_ original: URL) async -> String? {
        defer { try? FileManager.default.removeItem(at: original) }
        return await copyVideo(original)
    }

    /// Leaves the original alone. With a range, only that part is copied.
    func copyVideo(_ original: URL, range: CMTimeRange? = nil) async -> String? {
        let name = UUID().uuidString + ".mp4"
        try? FileManager.default.createDirectory(at: Self.photos, withIntermediateDirectories: true)
        guard let export = AVAssetExportSession(asset: AVURLAsset(url: original), presetName: AVAssetExportPreset1280x720) else { return nil }
        export.outputURL = Self.url(name)
        export.outputFileType = .mp4
        export.metadataItemFilter = .forSharing()
        if let range { export.timeRange = range }
        await export.export()
        guard export.status == .completed else {
            try? FileManager.default.removeItem(at: Self.url(name))
            return nil
        }
        return name
    }

    // MARK: Client pages

    /// Sends the updates that aren't on the client's page yet, oldest first. They stay on the phone if this fails.
    func sendUpdates(_ id: String, server: Server) async {
        guard sending == nil, let job = data.find(id), let page = data.pages[id] else { return }
        sending = id
        defer { sending = nil }
        do {
            // Read again each time, so an update posted while another is sending goes out too. The oldest is last.
            while let update = data.pages[id]?.logs.last(where: { !$0.uploaded }) {
                let there = try await posted(update, page.token, server)
                if update.isOld && there == nil {
                    change { $0.giveNewId(update, for: id) }
                    continue
                }
                var names: [String] = []
                for (index, photo) in update.photos.enumerated() {
                    let video = Rules.isVideo(photo), url = Self.url(photo)
                    guard let file = try? Data(contentsOf: url) else { throw APIError("A \(video ? "video" : "photo") in this update is missing.") }
                    names.append(update.names[photo] ?? Rules.photoName(day: update.date, index: index, file: file, video: video))
                    if there?.photos.contains(names[index]) == true { continue }
                    let copy = try await Task.detached { video ? try await ClientVideo.make(url) : try Photo.forClient(file) }.value
                    try await server.upload(copy, name: names[index], token: page.token)
                }
                try await server.post(JobLog(id: there?.id ?? update.id, at: update.at, date: update.date, percent: update.percent, notes: update.notes, photos: names), token: page.token, title: job.label)
                change { $0.markUploaded(update, for: id) }
            }
        } catch {
            guard let problem = shown(error) else { return }
            let full = [413, 507].contains((error as? APIError)?.status ?? 0)
            message = "\(problem) The update is saved on this phone." + (full ? "" : " Tap Retry upload when you're online.")
        }
    }

    /// The client page's copy of an update, so editing it doesn't send its videos again.
    private func posted(_ update: ClientUpdate, _ token: String, _ server: Server) async throws -> JobLog? {
        do {
            return try await server.job(token).updates.first { update.isOld ? $0.isOld && $0.date == update.date : $0.id == update.id }
        } catch let error as APIError where error.status == 404 { return nil }
    }

    /// Removes an update from the client's page, then from this phone. It stays in both if the page can't be reached.
    func deleteUpdate(_ update: ClientUpdate, for id: String, server: Server) async {
        guard sending == nil, let page = data.pages[id] else { return }
        do {
            if let there = try await posted(update, page.token, server) {
                do { try await server.deleteUpdate(there.id, token: page.token) } catch let error as APIError where error.status == 404 {}
            }
            change { $0.removeUpdate(update, for: id) }
            discard(update.photos)
        } catch { if let problem = shown(error) { message = "\(problem) The update wasn't deleted." } }
    }

    func setLink(_ id: String, on: Bool, server: Server) async -> URL? {
        guard let job = data.find(id) else { return nil }
        let token = change { data in
            data.pages[id] = data.pages[id] ?? ClientPage()
            return data.pages[id]!.token
        }
        do {
            let link = try await server.setLink(token, on: on, title: job.label)
            change { $0.pages[id]?.linkOn = on }
            return link
        } catch {
            message = shown(error)
            return nil
        }
    }

    /// Turns off the pages of jobs deleted for good. Any that can't be reached are tried again at the next start.
    func closePages(_ server: Server) async {
        guard server.password != nil else { return }
        for token in data.pagesToClose {
            do { try await server.setLink(token, on: false, title: "") } catch {
                guard (error as? APIError)?.status == 404 else { return }
            }
            change { $0.pagesToClose.removeAll { $0 == token } }
        }
    }
}
