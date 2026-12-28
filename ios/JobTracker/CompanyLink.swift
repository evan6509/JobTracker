import CryptoKit
import Foundation

struct CompanyPhone: Decodable, Identifiable {
    let id, name, role: String
    let access: Access
    let accessVersion: Int
    let platform: String?
    let lastSeen: Int?
}

struct DeletedJob: Decodable, Identifiable {
    let jobId, name: String
    let deletedAt: Int
    var id: String { jobId }
}

struct PhoneCode: Decodable {
    let code: String
    let expiresAt: Int
}

private struct CompanyError: LocalizedError {
    let status: Int
    let code: String
    let message: String?
    /// Only the server's own words end the link. Any other failure leaves this phone's jobs alone.
    var removed: Bool { status == 403 && code == "phone_removed" }
    var unknown: Bool { (status == 401 || status == 403) && !removed }
    var busy: Bool { status == 429 || status >= 500 }
    var errorDescription: String? {
        switch code {
        case "bad_code": "That code doesn't work. Codes can be used once and last 10 minutes. Ask for a new one."
        case "too_many_codes": "Too many wrong codes. Wait an hour, then try again."
        case "last_boss": "This is the only boss phone. Set up another boss phone first."
        case "access_changed": "Someone else just changed this phone. Open it again to see the latest."
        case "daily_limit": "The free daily limit is used up. It starts again tomorrow."
        default: message ?? "The company's server couldn't do that (error \(status))."
        }
    }
}

/// Talks to the company's server with this phone's own key. The key is only ever sent to the server that gave it.
@MainActor
final class CompanyLink: ObservableObject {
    @Published private(set) var busy = false
    @Published private(set) var problem: String?
    private let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
    private var failures = 0
    private var (triedAt, retryAt, photosAt) = (Date.distantPast, Date.distantPast, Date.distantPast)
    private var missing: Set<String> = []

    // MARK: Joining

    private struct Joined: Decodable { let phoneId, key, role: String }

    func setUpBoss(name: String, password: String, store: Store) async throws {
        struct Body: Encodable { let name: String; let platform = "ios" }
        try await join(Local.server, "/api/company/boss", Body(name: name), ["X-Upload-Key": password], name, store)
    }

    func join(server: String, code: String, store: Store) async throws {
        struct Body: Encodable { let code: String; let platform = "ios" }
        try await join(server, "/api/company/join", Body(code: code), [:], "", store)
    }

    private func join(_ server: String, _ path: String, _ body: some Encodable, _ headers: [String: String], _ name: String, _ store: Store) async throws {
        try store.backUp()
        let joined: Joined = try await call(server, "POST", path, body: JSONEncoder().encode(body), headers: headers)
        try Keychain.save(joined.key, "phone-key")
        store.companyChange { $0.link(Company(server: server, phoneId: joined.phoneId, name: name, role: joined.role)) }
        (failures, problem, missing) = (0, nil, [])
        await refresh(store, now: true)
    }

    func leave(_ store: Store) async throws {
        let _: JSON = try await ask(store, "POST", "/api/company/leave")
        end(store, keepJobs: store.data.company?.isBoss == true)
    }

    private func end(_ store: Store, keepJobs: Bool) {
        store.companyChange { $0.unlink(keepJobs: keepJobs) }
        Keychain.delete("phone-key")
    }

    // MARK: Phones, for bosses

    func phones(_ store: Store) async throws -> [CompanyPhone] {
        struct Reply: Decodable { let phones: [CompanyPhone] }
        let reply: Reply = try await ask(store, "GET", "/api/company/phones")
        return reply.phones
    }
    func makeCode(_ store: Store, name: String, role: String, access: Access) async throws -> PhoneCode {
        struct Body: Encodable { let name, role: String; let access: Access }
        return try await ask(store, "POST", "/api/company/codes", Body(name: name, role: role, access: access))
    }
    func save(_ store: Store, _ phone: CompanyPhone, name: String, role: String, access: Access) async throws {
        struct Body: Encodable { let name, role: String; let access: Access; let accessVersion: Int }
        let _: JSON = try await ask(store, "PATCH", "/api/company/phones/\(phone.id)", Body(name: name, role: role, access: access, accessVersion: phone.accessVersion))
    }
    func remove(_ store: Store, _ phone: CompanyPhone) async throws { let _: JSON = try await ask(store, "DELETE", "/api/company/phones/\(phone.id)") }

    func bin(_ store: Store) async throws -> [DeletedJob] {
        struct Reply: Decodable { let jobs: [DeletedJob] }
        let reply: Reply = try await ask(store, "GET", "/api/company/bin")
        return reply.jobs
    }
    func settle(_ store: Store, _ job: String, op: String) async throws {
        let results = try await send(store, [CompanyChange(op: op, jobId: job)])
        guard let status = results.first?.status, status == "saved" || status == "gone" else { throw APIError("The company's server couldn't do that.") }
        if op == "purge" { store.companyChange { $0.purged(job) } }
        await refresh(store, now: true)
    }

    // MARK: Refresh

    /// Sends what's waiting, then asks what's new. Never while a company job is being edited, so nothing changes under someone's fingers.
    func refresh(_ store: Store, now: Bool = false) async {
        guard let company = store.data.company, !company.lost, !busy, !store.editingCompanyJob else { return }
        guard Date() >= retryAt || (now && Date().timeIntervalSince(triedAt) > 60) else { return }
        busy = true
        triedAt = Date()
        defer { busy = false }
        do {
            try await sendChanges(store)
            try await fetch(store)
            (failures, problem, retryAt) = (0, nil, .distantPast)
            if await sendPhotos(store) { try await sendChanges(store) }
            await getPhotos(store)
        } catch let error as CompanyError where error.removed {
            end(store, keepJobs: false)
            store.message = "This phone was removed from the company, so its company jobs are gone from here. Your own jobs are still here." + (store.data.notSent.isEmpty ? "" : " Changes that weren't sent are in Settings, under Company phones.")
        } catch let error as CompanyError where error.unknown {
            store.companyChange { $0.company?.lost = true }
        } catch let error as CompanyError where error.busy {
            let minutes = [2, 4, 8, 16, 30][min(failures, 4)]
            failures += 1
            retryAt = Date().addingTimeInterval(Double(minutes) * 60)
            problem = "The company's server is busy or its free daily limit is used up. Trying again at \(retryAt.formatted(date: .omitted, time: .shortened)). Your changes are saved on this phone."
        } catch is Paused {} catch {
            if let text = shown(error) { problem = error is URLError ? "This phone is offline. Your changes are saved and will be sent later." : text }
        }
    }

    private struct Paused: Error {}
    private func checkpoint(_ store: Store) throws { if store.editingCompanyJob || store.data.company == nil { throw Paused() } }

    private func send(_ store: Store, _ changes: [CompanyChange]) async throws -> [CompanyResult] {
        struct Body: Encodable { let changes: [CompanyChange] }
        struct Reply: Decodable { let results: [CompanyResult] }
        let reply: Reply = try await ask(store, "POST", "/api/company/changes", Body(changes: changes))
        return reply.results
    }

    private func sendChanges(_ store: Store) async throws {
        await nameHiddenPhotos(store)
        // Enough for 300 new jobs at once. Anything beyond that goes a minute later.
        for _ in 0..<30 {
            try checkpoint(store)
            let changes = store.data.companyChanges()
            if changes.isEmpty { return }
            if store.data.company?.sending != changes { store.companyChange { $0.company?.sending = changes; $0.company?.sendingAt = Job.now } }
            let results = try await send(store, changes)
            // Edited meanwhile: the same batch goes again later, and the server gives the same answers.
            try checkpoint(store)
            store.companyChange { $0.apply(results) }
        }
    }

    private func fetch(_ store: Store) async throws {
        guard let company = store.data.company else { return }
        var (after, version, all) = (company.cursor, company.accessVersion, CompanyPage?.none)
        repeat {
            let page: CompanyPage = try await ask(store, "GET", "/api/company/sync?after=\(after)&access=\(version)")
            if var sofar = all, !page.reset {
                sofar.groups += page.groups
                sofar.deleted += page.deleted
                (sofar.cursor, sofar.accessVersion, sofar.access, sofar.role, sofar.more) = (page.cursor, page.accessVersion, page.access, page.role, page.more)
                all = sofar
            } else { all = page }
            (after, version) = (page.cursor, page.accessVersion)
        } while all!.more
        try checkpoint(store)
        store.companyChange { $0.apply(all!) }
    }

    // MARK: Photos

    /// The same photo gets the same name on every phone.
    private nonisolated static func serverName(_ file: String) async -> String? {
        await Task.detached {
            guard let data = try? Data(contentsOf: Store.url(file), options: .mappedIfSafe) else { return nil }
            var b = Array(SHA256.hash(data: data).prefix(16))
            b[6] = b[6] & 0x0F | 0x80
            b[8] = b[8] & 0x3F | 0x80
            let hex = b.map { String(format: "%02x", $0) }.joined()
            func part(_ from: Int, _ to: Int) -> Substring { hex.dropFirst(from).prefix(to - from) }
            return "\(part(0, 8))-\(part(8, 12))-\(part(12, 16))-\(part(16, 20))-\(part(20, 32)).jpg"
        }.value
    }

    /// A phone that can't see photos can still give the company the ones on a job it made, but only along with the job.
    private func nameHiddenPhotos(_ store: Store) async {
        guard let company = store.data.company, !company.shows(.photos) else { return }
        for job in store.data.jobs where company.jobs[job.id]?.saved.isEmpty == true {
            for file in job.photos where !Rules.isVideo(file) && !company.hiddenPhotos.contains(where: { $0.job == job.id && $0.file == file }) {
                guard let name = await Self.serverName(file) else { continue }
                store.companyChange {
                    $0.company?.uploaded[file] = name
                    $0.company?.hiddenPhotos.append(HiddenPhoto(job: job.id, file: file, name: name))
                }
            }
        }
    }

    /// True when a job has new photo names to send.
    private func sendPhotos(_ store: Store) async -> Bool {
        guard let company = store.data.company, Date() > photosAt else { return false }
        var sent = false
        for photo in company.hiddenPhotos where company.jobs[photo.job]?.saved.isEmpty == false {
            guard await put(store, photo.file, photo.name, photo.job) else { return sent }
            store.companyChange { $0.company?.hiddenPhotos.removeAll { $0 == photo } }
        }
        guard company.canEdit, company.shows(.photos) else { return sent }
        for job in store.data.jobs where company.jobs[job.id]?.saved.isEmpty == false {
            for file in job.photos where !Rules.isVideo(file) && store.data.company?.uploaded[file] == nil {
                guard let name = await Self.serverName(file) else { continue }
                guard await put(store, file, name, job.id) else { return sent }
                store.companyChange { $0.company?.uploaded[file] = name }
                sent = true
            }
        }
        return sent
    }

    private func put(_ store: Store, _ file: String, _ name: String, _ job: String) async -> Bool {
        do {
            let data = try await Task.detached {
                let original = try Data(contentsOf: Store.url(file))
                let small = try Photo.forClient(original)
                return small.count <= 2_000_000 ? small : try Photo.prepare(original, pixels: 1000)
            }.value
            let _: JSON = try await ask(store, "PUT", "/api/company/photos/\(name)?job=\(job)", raw: data)
            return true
        } catch {
            photosAt = Date().addingTimeInterval(3600)
            if let error = error as? CompanyError { problem = error.status == 507 ? "Company photos are out of storage. Delete old jobs or client pages to make room." : "Some photos haven't been sent yet. \(error.localizedDescription)" }
            return false
        }
    }

    private func getPhotos(_ store: Store) async {
        guard let company = store.data.company, company.shows(.photos) else { return }
        for job in store.data.jobs where company.jobs[job.id] != nil {
            for file in job.photos where company.uploaded[file] == file && !missing.contains(file) && !FileManager.default.fileExists(atPath: Store.url(file).path) {
                do {
                    let data = try await bytes(store, "GET", "/api/company/photos/\(file)?job=\(job.id)")
                    try store.saveCompanyPhoto(data, file)
                } catch let error as CompanyError where error.status == 404 { continue } catch let error as CompanyError where error.busy || error.unknown || error.removed { return } catch {
                    if error is URLError { return }
                    missing.insert(file)
                }
            }
        }
    }

    // MARK: Requests

    private func ask<T: Decodable>(_ store: Store, _ method: String, _ path: String, _ json: some Encodable) async throws -> T {
        try decode(await bytes(store, method, path, JSONEncoder().encode(json), "application/json"))
    }
    private func ask<T: Decodable>(_ store: Store, _ method: String, _ path: String, raw: Data? = nil) async throws -> T {
        try decode(await bytes(store, method, path, raw, "image/jpeg"))
    }
    private func bytes(_ store: Store, _ method: String, _ path: String, _ body: Data? = nil, _ type: String = "") async throws -> Data {
        guard let company = store.data.company else { throw CancellationError() }
        guard let key = Keychain.load("phone-key") else { throw CompanyError(status: 401, code: "unknown_key", message: nil) }
        return try await send(company.server, method, path, body, type, ["X-Phone-Key": key])
    }
    private func call<T: Decodable>(_ server: String, _ method: String, _ path: String, body: Data, headers: [String: String]) async throws -> T {
        try decode(await send(server, method, path, body, "application/json", headers))
    }
    private func decode<T: Decodable>(_ data: Data) throws -> T {
        do { return try JSONDecoder().decode(T.self, from: data) } catch { throw APIError("The company's server sent something this app can't read.") }
    }
    private func send(_ server: String, _ method: String, _ path: String, _ body: Data?, _ type: String, _ headers: [String: String]) async throws -> Data {
        guard let url = URL(string: server + path) else { throw APIError("That request isn't valid.") }
        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod = method
        request.httpBody = body
        if body != nil { request.setValue(type, forHTTPHeaderField: "Content-Type") }
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        let (data, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            let reply = try? JSONDecoder().decode(JSON.self, from: data)
            throw CompanyError(status: status, code: reply?["error"] ?? "", message: (reply?["message"]).flatMap { $0.isBlank ? nil : $0 })
        }
        return data
    }
}
