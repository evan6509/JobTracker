import Foundation

/// Jobs shared between a company's phones. The server gives every part of every job a version. This phone keeps the server's last
/// value of each part, so an unsent change is simply a part that differs from it.

indirect enum JSON: Codable, Hashable {
    case null, bool(Bool), number(Double), text(String), list([JSON]), object([String: JSON])

    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { self = .null } else if let v = try? c.decode(Bool.self) { self = .bool(v) } else if let v = try? c.decode(Double.self) { self = .number(v) }
        else if let v = try? c.decode(String.self) { self = .text(v) } else if let v = try? c.decode([JSON].self) { self = .list(v) } else { self = .object(try c.decode([String: JSON].self)) }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .null: try c.encodeNil()
        case .bool(let v): try c.encode(v)
        case .number(let v): try c.encode(v)
        case .text(let v): try c.encode(v)
        case .list(let v): try c.encode(v)
        case .object(let v): try c.encode(v)
        }
    }
    var string: String { if case .text(let v) = self { v } else { "" } }
    var items: [JSON] { if case .list(let v) = self { v } else { [] } }
    var fields: [String: JSON] { if case .object(let v) = self { v } else { [:] } }
    subscript(_ key: String) -> String { fields[key]?.string ?? "" }
}

struct Access: Codable, Equatable {
    var allJobs = false
    var jobs: [String] = []
    var groups = SyncField.allCases.filter { $0 != .prices }.map(\.rawValue)
    var canEdit = true
}

struct ServerValue: Codable, Equatable {
    var version: Int
    var value: JSON
}

struct LinkedJob: Codable {
    var saved: [String: ServerValue] = [:]
    /// Someone else's newer value for a part that also has an unsent change here.
    var theirs: [String: ServerValue] = [:]
    /// The company already had this job with other details, so the person picks one copy of the whole job.
    var wholeJob = false
    /// Deleted here by a boss, and not on the server yet.
    var delete = false
}

struct CompanyChange: Codable, Equatable {
    var changeId = UUID().uuidString.lowercased()
    var op: String
    var jobId: String
    var group: String?
    var base: Int?
    var value: JSON?
    var groups: [String: JSON]?
}

struct HiddenPhoto: Codable, Equatable { let job, file, name: String }

struct Company: Codable {
    var server: String
    var phoneId: String
    var name = ""
    var role: String
    var access = Access()
    var accessVersion = 0
    var cursor = 0
    var jobs: [String: LinkedJob] = [:]
    /// Sent, or about to be. Kept until the server answers, so a retry has the same ids and can't apply twice.
    var sending: [CompanyChange] = []
    var sendingAt = 0
    /// Job photos the server has: the file on this phone, and its name there. Others, and all videos, are only on this phone.
    var uploaded: [String: String] = [:]
    /// Photos for jobs this phone made but can't see the photos of.
    var hiddenPhotos: [HiddenPhoto] = []
    /// Files only this phone has, for company jobs that were deleted or taken away, in case the job comes back.
    // shortcut: kept until this phone leaves when another boss purges the job, clean up if they ever use much space
    var kept: [String: [String]] = [:]
    var refreshedAt: Int?
    /// The server doesn't know this phone's key anymore.
    var lost = false

    var isBoss: Bool { role == "boss" }
    var canEdit: Bool { isBoss || access.canEdit }
    func shows(_ field: SyncField) -> Bool { isBoss || access.groups.contains(field.rawValue) }
}

/// A change the server refused or that no longer has a job, kept until the person has read it.
struct NotSent: Codable, Identifiable {
    var id = UUID().uuidString
    var job: String
    var part: String
    var text: String
    var reason: String
    var at = Job.now
    /// The job as it was on this phone, when the person may keep it.
    var copy: Job?
}

struct CompanyPage: Decodable {
    struct Item: Decodable { let jobId, group: String; let version: Int; let value: JSON }
    var cursor, accessVersion: Int
    var access: Access
    var role: String
    var reset, more: Bool
    var groups: [Item]
    var deleted: [String]
}

struct CompanyResult: Decodable {
    let changeId, status: String
    let version: Int?
    let value: JSON?
    let groups: [CompanyPage.Item]?
    let ignored: [String]?
    let reason: String?
    let state: String?
}

extension SyncField {
    var title: String {
        switch self {
        case .name: "Job title"
        case .status: "Status"
        case .clients: "Clients"
        case .site: "Job site"
        case .schedule: "Schedule"
        case .work: "Work details"
        case .inventory: "Materials"
        case .workers: "External contractors"
        case .photos: "Photos"
        case .prices: "Prices"
        }
    }
    /// Lists where changes to different items can both be kept.
    var merges: Bool { [.inventory, .photos, .prices].contains(self) }
}

extension Job {
    /// A part of the job in the shape the server keeps.
    func shared(_ field: SyncField, uploaded: [String: String]) -> JSON {
        func rows(_ people: [Person]) -> JSON { .list(people.filter { !$0.isBlank }.map { .object(["name": .text($0.name), "phone": .text($0.phone), "work": .text($0.work)]) }) }
        switch field {
        case .name: return .text(title)
        case .status: return .text(state.rawValue)
        case .clients: return rows(clients)
        case .site: return .text(address)
        case .schedule: return .object(["startDate": .text(startDate), "startTime": .text(startTime), "endDate": .text(endDate), "timeZone": .text(timeZone)])
        case .work: return .text(description)
        case .inventory:
            return .list(inventory.filter { !$0.isBlank }.map { .object(["id": .text($0.id), "name": .text($0.name), "quantity": .text($0.quantity), "notes": .text($0.notes)]) })
        case .workers: return rows(workers)
        case .photos: return .list(photos.compactMap { uploaded[$0] }.reduce(into: [String]()) { if !$0.contains($1) { $0.append($1) } }.map { .text($0) })
        case .prices: return .object(Dictionary(inventory.filter { !$0.priceText.isBlank }.map { ($0.id, .text($0.priceText)) }, uniquingKeysWith: { first, _ in first }))
        }
    }

    mutating func take(_ field: SyncField, _ value: JSON, uploaded: [String: String], prices: JSON? = nil) {
        func people() -> [Person] { value.items.map { Person(name: $0["name"], phone: $0["phone"], work: $0["work"]) } }
        switch field {
        case .name: title = value.string
        case .status: state = State(rawValue: value.string) ?? .planned
        case .clients: clients = people().isEmpty ? [Person()] : people()
        case .site: address = value.string
        case .schedule:
            (startDate, startTime, endDate) = (value["startDate"], value["startTime"], value["endDate"])
            if TimeZone(identifier: value["timeZone"]) != nil { timeZone = value["timeZone"] }
        case .work: description = value.string
        case .inventory:
            let known = Dictionary(inventory.map { ($0.id, $0.priceText) }, uniquingKeysWith: { first, _ in first })
            inventory = value.items.filter { !$0["id"].isBlank }.map {
                var item = Material(name: $0["name"], quantity: $0["quantity"], notes: $0["notes"], price: known[$0["id"]] ?? prices?[$0["id"]] ?? "")
                item.id = $0["id"]
                return item
            }
        case .workers: workers = people()
        case .photos: 
            let files = Dictionary(uploaded.map { ($1, $0) }, uniquingKeysWith: min)
            photos = Self.photoNames(value).map { files[$0] ?? $0 } + photos.filter { uploaded[$0] == nil }
        case .prices: for i in inventory.indices { inventory[i].price = value[inventory[i].id] }
        }
    }

    /// Names from the server become file names here, so anything but a plain photo name is ignored.
    static func photoNames(_ value: JSON) -> [String] {
        value.items.map(\.string).filter { $0.range(of: #"\A[A-Za-z0-9-]{1,64}\.jpg\z"#, options: .regularExpression) != nil }
    }
}

enum Merge {
    /// Keeps both sides' changes item by item. `clash` is true when the same item changed on both.
    static func lists(_ field: SyncField, base: JSON?, mine: JSON, theirs: JSON, preferMine: Bool) -> (value: JSON, clash: Bool, clashes: [(key: String, mine: JSON?, theirs: JSON?)]) {
        func rows(_ value: JSON) -> [(String, JSON)] {
            switch field {
            case .prices: value.fields.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
            case .photos: value.items.map { ($0.string, $0) }
            default: value.items.map { ($0["id"], $0) }
            }
        }
        func byKey(_ value: JSON) -> [String: JSON] { Dictionary(rows(value), uniquingKeysWith: { first, _ in first }) }
        let (b, m, t) = (base.map(byKey) ?? [:], byKey(mine), byKey(theirs))
        var merged: [(String, JSON)] = []
        var clashes: [(key: String, mine: JSON?, theirs: JSON?)] = []
        for key in rows(theirs).map(\.0) + rows(mine).map(\.0).filter({ t[$0] == nil }) {
            var kept = m[key] == b[key] ? t[key] : m[key]
            if m[key] != t[key] && m[key] != b[key] && t[key] != b[key] {
                clashes.append((key, m[key], t[key]))
                kept = preferMine ? m[key] : t[key]
            }
            if let kept { merged.append((key, kept)) }
        }
        let value: JSON = field == .prices ? .object(Dictionary(merged, uniquingKeysWith: { first, _ in first })) : .list(merged.map(\.1))
        return (value, !clashes.isEmpty, clashes)
    }
}

// MARK: - What this phone does with the server's answers

extension AppData {
    func isCompany(_ id: String) -> Bool { company?.jobs[id] != nil }
    /// Private jobs and drafts have nothing hidden, and can always be changed.
    func shows(_ id: String, _ field: SyncField) -> Bool { !isCompany(id) || company!.shows(field) }
    func canEdit(_ id: String, _ field: SyncField) -> Bool { !isCompany(id) || (company!.canEdit && company!.shows(field)) }
    func canDelete(_ id: String) -> Bool { company?.isBoss == true || company?.jobs[id]?.saved.isEmpty != false }

    private func index(_ id: String) -> Int? { jobs.firstIndex { $0.id == id } }

    /// The server's value as this app would store it, so that odd extras never look like a change made here.
    private func plain(_ field: SyncField, _ value: JSON, in job: Job) -> JSON {
        var copy = Job()
        copy.timeZone = job.timeZone
        if field == .prices { copy.inventory = job.inventory.map { var item = $0; item.price = ""; return item } }
        let names = Dictionary((field == .photos ? Job.photoNames(value) : []).map { ($0, $0) }, uniquingKeysWith: { $1 })
        copy.take(field, value, uploaded: names)
        return copy.shared(field, uploaded: names)
    }
    private func mine(_ field: SyncField, _ job: Job) -> JSON { job.shared(field, uploaded: company?.uploaded ?? [:]) }
    private func isBlank(_ field: SyncField, _ value: JSON) -> Bool {
        field == .status || (field == .schedule ? value["startDate"].isBlank && value["endDate"].isBlank : [.text(""), .list([]), .object([:])].contains(value))
    }
    private mutating func take(_ field: SyncField, _ value: JSON, for id: String) {
        guard let company, let i = index(id) else { return }
        jobs[i].take(field, value, uploaded: company.uploaded, prices: company.jobs[id]?.saved[SyncField.prices.rawValue]?.value)
    }

    /// Parts of a job with a change the server doesn't have yet.
    func unsent(_ id: String) -> [SyncField] {
        guard let company, let link = company.jobs[id], !link.saved.isEmpty, let i = index(id) else { return [] }
        return SyncField.allCases.filter { field in
            guard company.shows(field), let saved = link.saved[field.rawValue] else { return link.theirs[field.rawValue] != nil }
            return link.theirs[field.rawValue] != nil || mine(field, jobs[i]) != plain(field, saved.value, in: jobs[i])
        }
    }
    func isWaiting(_ id: String) -> Bool { isCompany(id) && (company!.jobs[id]!.saved.isEmpty || !unsent(id).isEmpty) }
    func conflicts(_ id: String) -> [SyncField] { SyncField.allCases.filter { company?.jobs[id]?.theirs[$0.rawValue] != nil } }
    var jobsToSettle: [Job] { company == nil ? [] : jobs.filter { !conflicts($0.id).isEmpty } }

    /// What a job has that this phone will stop seeing once it's shared.
    func hiddenWhenShared(_ job: Job) -> [SyncField] {
        guard let company else { return [] }
        return SyncField.allCases.filter { !company.shows($0) && ($0 == .photos ? !job.photos.filter { !Rules.isVideo($0) }.isEmpty : !isBlank($0, job.shared($0, uploaded: [:]))) }
    }

    /// The next batch to send. A batch without an answer is sent again as it was.
    func companyChanges() -> [CompanyChange] {
        guard let company else { return [] }
        if !company.sending.isEmpty && Job.now - company.sendingAt < 29 * 86_400_000 { return company.sending }
        var changes: [CompanyChange] = []
        for (id, link) in company.jobs.sorted(by: { $0.key < $1.key }) {
            if link.delete { changes.append(CompanyChange(op: "delete", jobId: id)) } else if let i = index(id), company.canEdit {
                if link.saved.isEmpty {
                    if !link.theirs.isEmpty { continue }
                    let groups = SyncField.allCases.filter { field in field != .photos || !company.shows(.photos) }.map { ($0.rawValue, mine($0, jobs[i])) }
                    changes.append(CompanyChange(op: "create", jobId: id, groups: Dictionary(uniqueKeysWithValues: groups)))
                } else {
                    for field in unsent(id) where link.theirs[field.rawValue] == nil {
                        changes.append(CompanyChange(op: "set", jobId: id, group: field.rawValue, base: link.saved[field.rawValue]?.version, value: mine(field, jobs[i])))
                    }
                }
            }
        }
        // The server takes 50 changes and 512 KB at a time, and about 10 new jobs.
        var (creates, bytes) = (0, 0)
        return Array(changes.prefix(50).prefix { change in
            creates += change.op == "create" ? 1 : 0
            let size = (try? JSONEncoder().encode(change).count) ?? 0
            bytes += size
            return creates <= 10 && (bytes < 480_000 || bytes == size)
        })
    }

    /// Takes a newer value from the server. An unsent change is merged where both can be kept, and otherwise waits for the person to choose.
    private mutating func receive(_ field: SyncField, _ new: ServerValue, for id: String, blank: Bool = false) {
        guard company?.jobs[id] != nil, let i = index(id) else { return }
        if field == .photos { for name in Job.photoNames(new.value) where !company!.uploaded.values.contains(name) { company!.uploaded[name] = name } }
        let key = field.rawValue, job = jobs[i], mine = mine(field, job), theirs = plain(field, new.value, in: job)
        let base = company!.jobs[id]!.saved[key].map { plain(field, $0.value, in: job) }
        var kept = theirs
        if !blank && mine != theirs && mine != base {
            if theirs == base { kept = mine } else {
                let merged = field.merges ? Merge.lists(field, base: base, mine: mine, theirs: theirs, preferMine: true) : nil
                guard let merged, !merged.clash else {
                    company!.jobs[id]!.theirs[key] = new
                    return
                }
                kept = merged.value
            }
        }
        company!.jobs[id]!.saved[key] = new
        company!.jobs[id]!.theirs[key] = nil
        if kept != mine { take(field, kept, for: id) }
    }

    /// Both versions of a part, for the person to compare. Lists show only the items that clash.
    func sides(_ field: SyncField, of id: String) -> (mine: String, theirs: String)? {
        guard let link = company?.jobs[id], let new = link.theirs[field.rawValue], let i = index(id) else { return nil }
        let job = jobs[i], mine = mine(field, job), theirs = plain(field, new.value, in: job)
        guard field.merges, !link.wholeJob else { return (describe(field, mine, job), describe(field, theirs, job)) }
        let clashes = Merge.lists(field, base: link.saved[field.rawValue].map { plain(field, $0.value, in: job) }, mine: mine, theirs: theirs, preferMine: true).clashes
        func lines(_ side: (String, JSON?)) -> String {
            guard let value = side.1 else { return field == .prices ? describe(field, .object([side.0: .text("")]), job) : "Removed" }
            return describe(field, field == .prices ? .object([side.0: value]) : .list([value]), job)
        }
        return (clashes.map { lines(($0.key, $0.mine)) }.joined(separator: "\n"), clashes.map { lines(($0.key, $0.theirs)) }.joined(separator: "\n"))
    }

    mutating func choose(mine keepMine: Bool, _ field: SyncField, for id: String) {
        guard let link = company?.jobs[id], let new = link.theirs[field.rawValue], let i = index(id) else { return }
        let job = jobs[i], base = link.saved[field.rawValue].map { plain(field, $0.value, in: job) }
        company!.jobs[id]!.saved[field.rawValue] = new
        company!.jobs[id]!.theirs[field.rawValue] = nil
        if field.merges && !link.wholeJob {
            take(field, Merge.lists(field, base: base, mine: mine(field, job), theirs: plain(field, new.value, in: job), preferMine: keepMine).value, for: id)
        } else if !keepMine { take(field, new.value, for: id) }
        if company!.jobs[id]!.theirs.isEmpty { company!.jobs[id]!.wholeJob = false }
    }

    func describe(_ field: SyncField, _ value: JSON, _ job: Job) -> String {
        let text: String
        switch field {
        case .name, .site, .work: text = value.string
        case .status: text = value.string == "Planned" ? "Planning" : value.string
        case .clients, .workers: text = value.items.map { [$0["name"], $0["work"], Phone.display($0["phone"])].filter { !$0.isBlank }.joined(separator: " · ") }.joined(separator: "\n")
        case .schedule:
            var copy = Job()
            copy.take(.schedule, value, uploaded: [:])
            text = copy.scheduleSummary
        case .inventory: text = value.items.map { Material(name: $0["name"], quantity: $0["quantity"], notes: $0["notes"]).summary }.joined(separator: "\n")
        case .photos: text = Rules.mediaCount(value.items.map(\.string))
        case .prices:
            text = value.fields.sorted { $0.key < $1.key }.map { id, price in "\(job.inventory.first { $0.id == id }?.name ?? "Item"): \(price.string.isBlank ? "No price" : Price.display(price.string))" }.joined(separator: "\n")
        }
        return text.isBlank ? "Blank" : text
    }

    private mutating func note(_ id: String, _ field: SyncField, _ reason: String, value: JSON? = nil, copy: Bool = false) {
        guard let i = index(id) else { return }
        notSent.append(NotSent(job: jobs[i].label, part: field.title, text: describe(field, value ?? mine(field, jobs[i]), jobs[i]), reason: reason, copy: copy ? jobs[i] : nil))
    }

    /// Puts aside files the server doesn't have, so a job that comes back still has its videos.
    private mutating func remove(_ id: String) {
        guard let i = index(id), let company else { return }
        let files = jobs[i].photos.filter { company.uploaded[$0] == nil }
        if !files.isEmpty { self.company!.kept[id] = files }
        jobs.remove(at: i)
    }

    /// The company job was deleted, or this phone may not see it anymore. Unsent edits are kept to read, and can become a private job if it was deleted.
    private mutating func lose(_ id: String, deleted: Bool) {
        guard isCompany(id) else { return }
        for (n, field) in unsent(id).enumerated() { note(id, field, deleted ? "The job was deleted." : "This phone can't see that job anymore.", copy: deleted && n == 0) }
        remove(id)
        company!.jobs[id] = nil
    }

    /// A boss deletes a company job on every phone.
    mutating func deleteCompanyJob(_ id: String) {
        remove(id)
        company!.jobs[id]!.theirs = [:]
        company!.jobs[id]!.delete = true
    }
    /// The server deleted the job for good.
    mutating func purged(_ id: String) {
        company?.kept[id] = nil
        if let page = pages.removeValue(forKey: id), page.linkOn || !page.logs.isEmpty { pagesToClose.append(page.token) }
    }

    /// Everything one refresh brought, all of its pages together.
    mutating func apply(_ page: CompanyPage) {
        guard company != nil else { return }
        company!.role = page.role
        company!.access = page.access
        company!.accessVersion = page.accessVersion
        company!.cursor = page.cursor
        company!.refreshedAt = Job.now
        let groups = Dictionary(grouping: page.groups, by: \.jobId).filter { !$0.key.isBlank && company!.jobs[$0.key]?.delete != true }
        for (id, items) in groups.sorted(by: { $0.key < $1.key }) {
            let isNew = index(id) == nil
            if isNew {
                var job = Job()
                job.id = id
                job.priority = (jobs.map(\.priority).max() ?? -1) + 1
                job.photos = company!.kept.removeValue(forKey: id) ?? []
                jobs.append(job)
            }
            if company!.jobs[id] == nil { company!.jobs[id] = LinkedJob() }
            if !isNew && company!.jobs[id]!.saved.isEmpty { join(id, items) } else {
                for field in SyncField.allCases {
                    guard let item = items.last(where: { $0.group == field.rawValue }) else { continue }
                    let saved = company!.jobs[id]!.saved[field.rawValue]
                    if item.version > saved?.version ?? -1 { receive(field, ServerValue(version: item.version, value: item.value), for: id, blank: saved == nil && company!.jobs[id]!.theirs[field.rawValue] == nil) }
                }
            }
        }
        for id in page.deleted where company!.jobs[id]?.saved.isEmpty == false { lose(id, deleted: true) }
        guard page.reset else { return }
        for (id, link) in company!.jobs where !link.saved.isEmpty && !link.delete {
            if groups[id] == nil { lose(id, deleted: false) } else { hide(id) }
        }
    }

    /// A job this phone already had is also a company job. Equal parts are taken silently, and the rest is one question.
    private mutating func join(_ id: String, _ items: [CompanyPage.Item]) {
        guard let i = index(id) else { return }
        for item in items {
            guard let field = SyncField(rawValue: item.group) else { continue }
            let new = ServerValue(version: item.version, value: item.value)
            // Photos that aren't uploaded yet are only added to the company's.
            if field == .photos || mine(field, jobs[i]) == plain(field, item.value, in: jobs[i]) { receive(field, new, for: id) } else {
                company!.jobs[id]!.theirs[item.group] = new
                company!.jobs[id]!.wholeJob = true
            }
        }
    }

    /// Clears the parts this phone isn't allowed to see.
    private mutating func hide(_ id: String) {
        for field in SyncField.allCases where !company!.shows(field) {
            company!.jobs[id]!.saved[field.rawValue] = nil
            company!.jobs[id]!.theirs[field.rawValue] = nil
            take(field, Job().shared(field, uploaded: [:]), for: id)
        }
    }

    mutating func apply(_ results: [CompanyResult]) {
        guard let sent = company?.sending else { return }
        company!.sending = []
        for change in sent {
            let id = change.jobId, field = change.group.flatMap(SyncField.init)
            guard let result = results.first(where: { $0.changeId == change.changeId }), company!.jobs[id] != nil else { continue }
            switch (change.op, result.status) {
            case ("create", "saved"):
                for field in SyncField.allCases { company!.jobs[id]!.saved[field.rawValue] = ServerValue(version: result.version ?? 0, value: change.groups?[field.rawValue] ?? .list([])) }
                hide(id)
            case ("create", "exists"):
                if let i = index(id), !(Set(result.ignored ?? []).isDisjoint(with: hiddenWhenShared(jobs[i]).map(\.rawValue))) {
                    // The company didn't take the hidden parts, so this phone's own version stays as a private job.
                    keepCopy(jobs[i])
                }
                company!.hiddenPhotos.removeAll { $0.job == id }
                join(id, result.groups ?? [])
                hide(id)
            case ("create", "refused"):
                if let i = index(id) { notSent.append(NotSent(job: jobs[i].label, part: "Whole job", text: "It's only on this phone.", reason: Self.why(result.reason))) }
                company!.hiddenPhotos.removeAll { $0.job == id }
                company!.jobs[id] = nil
            case ("set", "saved"):
                if let group = change.group, let value = change.value { company!.jobs[id]!.saved[group] = ServerValue(version: result.version ?? 0, value: value) }
            case ("set", "conflict"):
                if let field, let version = result.version, let value = result.value { receive(field, ServerValue(version: version, value: value), for: id) }
            case ("set", "refused"):
                if let field {
                    note(id, field, Self.why(result.reason), value: change.value)
                    if let saved = company!.jobs[id]!.saved[field.rawValue] { take(field, saved.value, for: id) }
                }
            case ("set", "gone"), ("create", "gone"): lose(id, deleted: true)
            case ("delete", "saved"), ("delete", "gone"), ("delete", "refused"): company!.jobs[id] = nil
            default: break
            }
        }
    }

    private static func why(_ reason: String?) -> String {
        switch reason {
        case "view_only": "This phone can only view company jobs."
        case "hidden_group": "Your boss hid this part on this phone."
        case "not_found": "This phone can't see that job anymore."
        case "exists_hidden": "The company already has this job. Ask your boss to show it on this phone."
        case "boss_only": "Only a boss phone can do that."
        default: "The company's server didn't accept it. It may be too long."
        }
    }

    mutating func keepCopy(_ job: Job) {
        var copy = job
        copy.id = UUID().uuidString
        copy.priority = (jobs.map(\.priority).max() ?? -1) + 1
        jobs.append(copy)
    }

    mutating func share(_ ids: some Sequence<String>) { for id in ids where company?.canEdit == true && !isCompany(id) { company!.jobs[id] = LinkedJob() } }

    /// Linking again keeps what's here, unsent changes included, and asks the server for everything from the start.
    mutating func link(_ new: Company) {
        var next = new
        if let old = company, old.server == new.server {
            (next.jobs, next.sending, next.sendingAt, next.uploaded, next.hiddenPhotos, next.kept) = (old.jobs, old.sending, old.sendingAt, old.uploaded, old.hiddenPhotos, old.kept)
        }
        company = next
    }

    /// Ends the link. Company jobs go, unless this phone keeps them. Jobs that never reached the company always stay.
    mutating func unlink(keepJobs: Bool) {
        guard let company else { return }
        for (id, link) in company.jobs where !keepJobs && !link.saved.isEmpty {
            for field in unsent(id) { note(id, field, "This phone was removed from the company.") }
            jobs.removeAll { $0.id == id }
        }
        self.company = nil
    }
}

/// The text in a company QR code: https://<server>/crew#code=XXXXXXXXXX
enum JoinCode {
    static func clean(_ typed: String) -> String { typed.uppercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) } }
    static func read(_ text: String, home: String) -> (server: String, code: String)? {
        guard let url = URLComponents(string: text), let scheme = url.scheme, let host = url.host, !host.isEmpty, url.user == nil, url.path == "/crew",
              let part = url.fragment, part.hasPrefix("code=") else { return nil }
        let server = "\(scheme)://\(host)" + (url.port.map { ":\($0)" } ?? "")
        let code = clean(String(part.dropFirst(5)))
        return code.count == 10 && (scheme == "https" || server == home) ? (server, code) : nil
    }
}
