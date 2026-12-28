import Foundation

struct Person: Codable, Identifiable {
    var id = UUID()
    var name = "", phone = "", work = ""

    init(name: String = "", phone: String = "", work: String = "") { (self.name, self.phone, self.work) = (name, phone, work) }

    private enum CodingKeys: String, CodingKey { case name, phone, work }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = c.text(.name); phone = c.text(.phone); work = c.text(.work)
    }
    var isBlank: Bool { name.isBlank && phone.isBlank && work.isBlank }
}

struct Material: Codable, Identifiable {
    var id = UUID().uuidString
    var name = "", quantity = "", notes = ""
    /// The price of the whole entry. The quantity never multiplies it.
    var price: String? = ""

    init(name: String = "", quantity: String = "", notes: String = "", price: String = "") {
        (self.name, self.quantity, self.notes, self.price) = (name, quantity, notes, price)
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let saved = c.text(.id)
        id = saved.isBlank ? UUID().uuidString : saved
        name = c.text(.name); quantity = c.text(.quantity); notes = c.text(.notes); price = c.text(.price)
    }
    var priceText: String { price ?? "" }
    var summary: String {
        "\(quantity.isBlank ? "1" : quantity) × \(name.isBlank ? "Unnamed item" : name)" + (notes.isBlank ? "" : " · \(notes)") + (priceText.isBlank ? "" : " · \(Price.display(priceText))")
    }
    var isBlank: Bool { name.isBlank && quantity.isBlank && notes.isBlank && priceText.isBlank }
}

/// Field names match the Android app, so QR codes work between the two.
struct Job: Codable, Identifiable {
    enum State: String, Codable { case planned = "Planned", active = "Active", completed = "Completed" }

    var id = UUID().uuidString
    var title = ""
    var state = State.planned
    var priority = 0
    var createdAt = Job.now
    var updatedAt = Job.now
    var clients = [Person()]
    var address = ""
    var startDate = "", startTime = "", endDate = ""
    var timeZone = TimeZone.current.identifier
    var description = ""
    var inventory: [Material] = []
    var workers: [Person] = []
    var photos: [String] = []
    var importedSource = ""

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let saved = c.text(.id)
        id = saved.isBlank ? UUID().uuidString : saved
        title = c.text(.title)
        state = (try? c.decode(State.self, forKey: .state)) ?? .planned
        priority = (try? c.decode(Int.self, forKey: .priority)) ?? 0
        createdAt = (try? c.decode(Int.self, forKey: .createdAt)) ?? Job.now
        updatedAt = (try? c.decode(Int.self, forKey: .updatedAt)) ?? Job.now
        clients = (try? c.decode([Person].self, forKey: .clients)) ?? []
        if clients.isEmpty { clients = [Person()] }
        address = c.text(.address)
        startDate = c.text(.startDate); startTime = c.text(.startTime); endDate = c.text(.endDate)
        let zone = c.text(.timeZone)
        timeZone = TimeZone(identifier: zone) == nil ? TimeZone.current.identifier : zone
        description = c.text(.description)
        inventory = (try? c.decode([Material].self, forKey: .inventory)) ?? []
        workers = (try? c.decode([Person].self, forKey: .workers)) ?? []
        photos = (try? c.decode([String].self, forKey: .photos)) ?? []
        importedSource = c.text(.importedSource)
    }

    static var now: Int { Int(Date().timeIntervalSince1970 * 1000) }
    var label: String {
        if !title.isBlank { return title }
        let name = clients.first?.name ?? ""
        return name.isBlank ? "Untitled job" : name
    }
    var zone: TimeZone { TimeZone(identifier: timeZone) ?? .current }
    var total: Decimal { inventory.filter { Price.valid($0.priceText) }.compactMap { Price.value($0.priceText) }.reduce(0, +) }
    var hasPrices: Bool { inventory.contains { !$0.priceText.isBlank } }
}

private extension KeyedDecodingContainer {
    func text(_ key: Key) -> String { (try? decode(String.self, forKey: key)) ?? "" }
}

extension String {
    var isBlank: Bool { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

enum Price {
    static func valid(_ text: String) -> Bool {
        text.isBlank || text.range(of: #"\A(?:[0-9]+(?:\.[0-9]{0,2})?|\.[0-9]{1,2})\z"#, options: .regularExpression) != nil
    }
    static func value(_ text: String) -> Decimal? { text.isBlank ? nil : Decimal(string: text, locale: Locale(identifier: "en_US_POSIX")) }
    static func money(_ value: Decimal) -> String { value.formatted(.currency(code: "USD").locale(Locale(identifier: "en_US"))) }
    static func display(_ text: String) -> String {
        guard valid(text), let value = value(text) else { return "\(text) (check price)" }
        return money(value)
    }
}

enum Phone {
    static func valid(_ text: String) -> Bool {
        text.isBlank || ((3...15).contains(text.filter(isDigit).count) && text.allSatisfy { isDigit($0) || "+-(). ".contains($0) })
    }
    /// Keeps up to ten plain digits as digits, so they can be shown with dashes.
    static func stored(_ text: String) -> String {
        let digits = text.filter(isDigit)
        return digits.count <= 10 && text.allSatisfy { isDigit($0) || $0 == "-" || $0 == " " } ? digits : text
    }
    static func display(_ text: String) -> String {
        guard text.count > 3, text.count <= 10, text.allSatisfy(isDigit) else { return text }
        let d = Array(text)
        return [String(d[0..<3]), String(d[3..<min(6, d.count)]), d.count > 6 ? String(d[6...]) : ""].filter { !$0.isEmpty }.joined(separator: "-")
    }
    private static func isDigit(_ c: Character) -> Bool { c.isASCII && c.isNumber }
}

// MARK: - Schedule. Dates are calendar days and times are wall-clock times in the job's own time zone.

extension Job {
    private static func formatter(_ format: String, _ zone: TimeZone) -> DateFormatter {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = format
        f.isLenient = false
        return f
    }
    static func parseDay(_ day: String, in zone: TimeZone) -> Date? {
        day.range(of: #"\A\d{4}-\d{2}-\d{2}\z"#, options: .regularExpression) == nil ? nil : formatter("yyyy-MM-dd", zone).date(from: day)
    }
    static func dayText(_ date: Date, in zone: TimeZone) -> String { formatter("yyyy-MM-dd", zone).string(from: date) }
    static func timeText(_ date: Date, in zone: TimeZone) -> String { formatter("HH:mm", zone).string(from: date) }

    var startDay: Date? { Self.parseDay(startDate, in: zone) }
    var endDay: Date? { Self.parseDay(endDate, in: zone) }
    var start: Date? { startTime.isBlank ? startDay : Self.moment(startDate, startTime, zone) }

    private static func moment(_ day: String, _ time: String, _ zone: TimeZone) -> Date? {
        guard parseDay(day, in: zone) != nil, time.range(of: #"\A\d{2}:\d{2}\z"#, options: .regularExpression) != nil else { return nil }
        return formatter("yyyy-MM-dd HH:mm", zone).date(from: "\(day) \(time)")
    }

    static func displayDay(_ day: String) -> String {
        let utc = TimeZone(identifier: "UTC")!
        guard let date = parseDay(day, in: utc) else { return day }
        let f = formatter("MMMM d, yyyy", utc)
        return f.string(from: date)
    }
    /// Shows a stored time the way the phone shows times, without moving it to the phone's time zone.
    static func displayTime(_ time: String) -> String {
        let utc = TimeZone(identifier: "UTC")!
        guard let date = moment("2000-01-01", time, utc) else { return time }
        let f = DateFormatter()
        f.timeZone = utc
        f.dateStyle = .none
        f.timeStyle = .short
        return f.string(from: date)
    }
    var scheduleSummary: String {
        if startDate.isBlank { return "Date not set" }
        let first = Self.displayDay(startDate)
        let time = startTime.isBlank ? "" : Self.displayTime(startTime)
        if endDate.isBlank || endDate == startDate { return time.isEmpty ? first : "\(first) at \(time)" }
        return "\(first) – \(Self.displayDay(endDate))" + (time.isEmpty ? "" : " · starts \(time)")
    }

    var scheduleProblem: String? {
        if !startDate.isBlank && startDay == nil { return "Choose a valid start date." }
        if !endDate.isBlank && endDay == nil { return "Choose a valid end date." }
        if !startTime.isBlank && start == nil { return "Set a start date and choose a valid time." }
        if !endDate.isBlank && startDate.isBlank { return "Choose a start date before the end date." }
        if let startDay, let endDay, endDay < startDay { return "End date must be on or after the start date." }
        return nil
    }

    /// The first start date takes the phone's time zone, and later edits keep it.
    mutating func setStartDay(_ day: String) {
        if startDate.isBlank && !day.isBlank { timeZone = TimeZone.current.identifier }
        startDate = day
        if day.isBlank { startTime = "" }
        if day.isBlank || (startDay != nil && endDay != nil && endDay! < startDay!) { endDate = "" }
    }

    func startIsPast(now: Date = Date()) -> Bool {
        guard let start else { return false }
        if !startTime.isBlank { return floor(start.timeIntervalSince1970 / 60) < floor(now.timeIntervalSince1970 / 60) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return start < calendar.startOfDay(for: now)
    }

    /// The times for a calendar event. A timed job without a later end gets one hour.
    var calendarRange: (start: Date, end: Date, allDay: Bool)? {
        guard scheduleProblem == nil, let start else { return nil }
        let lastDay = endDate.isBlank ? startDate : endDate
        if startTime.isBlank {
            // All-day events belong to a day, not a moment, so they use the phone's own zone.
            guard let first = Self.parseDay(startDate, in: .current), let last = Self.parseDay(lastDay, in: .current) else { return nil }
            return (first, last, true)
        }
        guard let end = Self.moment(lastDay, startTime, zone) else { return nil }
        return (start, end <= start ? start.addingTimeInterval(3600) : end, false)
    }
}

// MARK: - Rules

struct Problem: Equatable {
    let message: String
    let section: Int
}

extension Job {
    var problem: Problem? {
        if clients.allSatisfy({ $0.name.isBlank }) { return Problem(message: "Enter at least one client name.", section: 0) }
        if clients.contains(where: { $0.name.isBlank && !$0.phone.isBlank }) { return Problem(message: "Enter a name for every client with a phone number.", section: 0) }
        if clients.contains(where: { !Phone.valid($0.phone) }) { return Problem(message: "Check the client phone numbers.", section: 0) }
        if workers.contains(where: { $0.name.isBlank && !$0.isBlank }) { return Problem(message: "Enter a name for each external contractor.", section: 5) }
        if workers.contains(where: { !$0.name.isBlank && $0.work.isBlank }) { return Problem(message: "Enter assigned work for each external contractor.", section: 5) }
        if workers.contains(where: { !Phone.valid($0.phone) }) { return Problem(message: "Check the contractor phone numbers.", section: 5) }
        if let scheduleProblem { return Problem(message: scheduleProblem, section: 2) }
        if inventory.contains(where: { $0.name.isBlank && !$0.isBlank }) { return Problem(message: "Name every material you add.", section: 4) }
        if inventory.contains(where: { !Price.valid($0.priceText) }) { return Problem(message: "Enter material prices of zero or more, with up to two decimal places.", section: 4) }
        return nil
    }
}

struct RecycledJob: Codable, Identifiable {
    var id = UUID().uuidString
    let job: Job
    let draft: Bool
    var step = 0
    var deletedAt = Job.now
}

/// One update per job per day, saved here before it goes to the client's page.
struct ClientUpdate: Codable, Identifiable, Equatable {
    var id = Rules.newUpdateId()
    var date: String
    /// When it was posted, in milliseconds.
    var at: Int?
    var percent = 0
    var notes = ""
    var photos: [String] = []
    var uploaded = false
    /// What each photo or video is called on the server, so a retry or an edit doesn't send it again under another name.
    var names: [String: String] = [:]

    mutating func nameFiles() {
        guard !isOld else { return }
        let known = names
        names = [:]
        for (index, photo) in photos.enumerated() { names[photo] = known[photo] ?? Rules.photoName(day: date, index: index, video: Rules.isVideo(photo)) }
    }

    /// Saved before updates had ids. The server gave it one of its own, which is looked up when it's edited or deleted.
    var isOld: Bool { id.hasPrefix("d-") }
}

extension ClientUpdate {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let date = try c.decode(String.self, forKey: .date)
        self.init(id: try c.decodeIfPresent(String.self, forKey: .id) ?? "d-" + date, date: date, at: try c.decodeIfPresent(Int.self, forKey: .at),
                  percent: try c.decode(Int.self, forKey: .percent), notes: try c.decode(String.self, forKey: .notes),
                  photos: try c.decode([String].self, forKey: .photos), uploaded: try c.decode(Bool.self, forKey: .uploaded),
                  names: try c.decodeIfPresent([String: String].self, forKey: .names) ?? [:])
    }
}

struct ClientPage: Codable {
    var token = Rules.newToken()
    var linkOn = false
    var logs: [ClientUpdate] = []
}

struct Stamps: Codable {
    var fields: [String: Int] = [:]
    var prices: [String: Int] = [:]
}

/// The Android app's sync categories, by the same names.
enum SyncField: String, CaseIterable {
    case name = "NAME", status = "STATUS", clients = "CLIENTS", site = "SITE", schedule = "SCHEDULE"
    case work = "WORK", inventory = "INVENTORY", workers = "WORKERS", photos = "PHOTOS", prices = "COSTS"
}

extension Job {
    func value(_ field: SyncField) -> AnyHashable {
        func rows(_ people: [Person]) -> [[String]] { people.map { [$0.name, $0.phone, $0.work] } }
        switch field {
        case .name: return title
        case .status: return [state.rawValue, String(priority)]
        case .clients: return rows(clients)
        case .site: return address
        case .schedule: return [startDate, startTime, endDate, timeZone]
        case .work: return description
        case .inventory: return inventory.map { [$0.id, $0.name, $0.quantity, $0.notes] }
        case .workers: return rows(workers)
        case .photos: return photos
        case .prices: return inventory.map { [$0.id, $0.priceText] }
        }
    }
}

enum RestoreResult { case restored, draftLimit, alreadyExists }

/// Everything the app keeps on the phone, apart from photo files.
struct AppData: Codable {
    static let maxDrafts = 3
    var jobs: [Job] = []
    var drafts: [Job] = []
    var draftSteps: [String: Int] = [:]
    var recycled: [RecycledJob] = []
    /// Client updates and links, by job id. Kept apart from jobs so QR codes and PDFs never carry them.
    var pages: [String: ClientPage] = [:]
    /// Pages of jobs deleted for good, until the server confirms their links are off.
    var pagesToClose: [String] = []
    var stamps: [String: Stamps] = [:]
    var tools = ToolData()
    var company: Company?
    var notSent: [NotSent] = []

    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        jobs = try c.decodeIfPresent([Job].self, forKey: .jobs) ?? []
        drafts = try c.decodeIfPresent([Job].self, forKey: .drafts) ?? []
        draftSteps = try c.decodeIfPresent([String: Int].self, forKey: .draftSteps) ?? [:]
        recycled = try c.decodeIfPresent([RecycledJob].self, forKey: .recycled) ?? []
        pages = try c.decodeIfPresent([String: ClientPage].self, forKey: .pages) ?? [:]
        pagesToClose = try c.decodeIfPresent([String].self, forKey: .pagesToClose) ?? []
        stamps = try c.decodeIfPresent([String: Stamps].self, forKey: .stamps) ?? [:]
        tools = try c.decodeIfPresent(ToolData.self, forKey: .tools) ?? ToolData()
        company = try c.decodeIfPresent(Company.self, forKey: .company)
        notSent = try c.decodeIfPresent([NotSent].self, forKey: .notSent) ?? []
    }

    var open: [Job] { jobs.filter { $0.state != .completed }.sorted { $0.priority < $1.priority } }
    var completed: [Job] { jobs.filter { $0.state == .completed }.sorted { $0.updatedAt > $1.updatedAt } }
    private var everyJob: [Job] { jobs + drafts + recycled.map(\.job) }
    private var companyFiles: [String] {
        (company?.kept.values.flatMap { $0 } ?? []) + (company?.hiddenPhotos.map(\.file) ?? []) + notSent.compactMap(\.copy).flatMap(\.photos)
    }
    var usedPhotos: Set<String> { Set(everyJob.flatMap(\.photos) + pages.values.flatMap(\.logs).flatMap(\.photos) + tools.tools.map(\.photo).filter { !$0.isEmpty } + companyFiles) }

    func find(_ id: String) -> Job? { (jobs + drafts).first { $0.id == id } }

    mutating func update(_ id: String, _ edit: (inout Job) -> Void) {
        if let i = jobs.firstIndex(where: { $0.id == id }) { edit(&jobs[i]) } else if let i = drafts.firstIndex(where: { $0.id == id }) { edit(&drafts[i]) }
    }
    private var nextPriority: Int { (jobs.map(\.priority).max() ?? -1) + 1 }

    /// Only one private job is active at a time. Crews can work on several company jobs at once.
    mutating func setState(_ id: String, _ state: Job.State) {
        for i in jobs.indices {
            if jobs[i].id == id {
                jobs[i].state = state
            } else if state == .active && jobs[i].state == .active && !isCompany(id) && !isCompany(jobs[i].id) {
                jobs[i].state = .planned
            }
        }
    }

    mutating func reorder(_ ids: [String]) {
        for (rank, id) in ids.enumerated() {
            if let i = jobs.firstIndex(where: { $0.id == id }) { jobs[i].priority = rank }
        }
    }

    mutating func addDraft(_ draft: Job) -> Bool {
        guard drafts.count < Self.maxDrafts else { return false }
        drafts.append(draft)
        return true
    }

    /// Turns a draft into a saved job. The draft must have no problems.
    mutating func finishDraft(_ id: String) {
        guard var job = drafts.first(where: { $0.id == id }) else { return }
        job.clients.removeAll { $0.name.isBlank }
        job.workers.removeAll(where: \.isBlank)
        job.inventory.removeAll { $0.name.isBlank }
        job.priority = nextPriority
        drafts.removeAll { $0.id == id }
        draftSteps[id] = nil
        jobs.append(job)
    }

    mutating func importCopy(_ shared: Job, source: String) -> String {
        var job = shared
        job.id = UUID().uuidString
        job.state = .planned
        job.priority = nextPriority
        job.createdAt = Job.now
        job.photos = []
        job.importedSource = source
        jobs.append(job)
        return job.id
    }

    mutating func recycle(_ id: String) {
        if company?.jobs[id]?.saved.isEmpty == false { return deleteCompanyJob(id) }
        company?.jobs[id] = nil
        if let i = jobs.firstIndex(where: { $0.id == id }) {
            recycled.append(RecycledJob(job: jobs.remove(at: i), draft: false))
        } else if let i = drafts.firstIndex(where: { $0.id == id }) {
            recycled.append(RecycledJob(job: drafts.remove(at: i), draft: true, step: draftSteps[id] ?? 0))
            draftSteps[id] = nil
        }
    }

    mutating func restore(_ entryId: String) -> RestoreResult {
        guard let i = recycled.firstIndex(where: { $0.id == entryId }) else { return .alreadyExists }
        let entry = recycled[i]
        var job = entry.job
        if (jobs + drafts).contains(where: { $0.id == job.id }) { return .alreadyExists }
        if entry.draft {
            guard drafts.count < Self.maxDrafts else { return .draftLimit }
            drafts.append(job)
            draftSteps[job.id] = entry.step
        } else {
            if job.state == .active { job.state = .planned }
            job.priority = nextPriority
            jobs.append(job)
        }
        recycled.remove(at: i)
        return .restored
    }

    /// Empties bin entries for good. Client pages that reached the server are queued to be turned off.
    mutating func deleteForever(_ entryIds: Set<String>) {
        let gone = recycled.filter { entryIds.contains($0.id) }.map(\.job.id)
        recycled.removeAll { entryIds.contains($0.id) }
        let kept = Set(everyJob.map(\.id))
        for id in gone where !kept.contains(id) {
            if let page = pages.removeValue(forKey: id), page.linkOn || !page.logs.isEmpty { pagesToClose.append(page.token) }
        }
    }

    /// Adds an update, or replaces the one with the same id. Newest first.
    mutating func saveUpdate(_ update: ClientUpdate, for id: String) {
        var page = pages[id] ?? ClientPage()
        page.logs = (page.logs.filter { $0.id != update.id } + [update]).sorted { ($0.date, $0.at ?? 0) > ($1.date, $1.at ?? 0) }
        pages[id] = page
    }

    mutating func removeUpdate(_ update: ClientUpdate, for id: String) { pages[id]?.logs.removeAll { $0.id == update.id } }

    /// For an old update the server doesn't have.
    mutating func giveNewId(_ update: ClientUpdate, for id: String) {
        guard let i = pages[id]?.logs.firstIndex(of: update) else { return }
        pages[id]?.logs[i].id = Rules.newUpdateId()
        pages[id]?.logs[i].nameFiles()
    }

    /// Marks only the exact version that was sent, so an edit made meanwhile still goes out.
    mutating func markUploaded(_ update: ClientUpdate, for id: String) {
        if let i = pages[id]?.logs.firstIndex(of: update) { pages[id]?.logs[i].uploaded = true }
    }

    /// Notes when each part of a job last changed, as the Android app does, so phones can merge jobs later.
    mutating func recordChanges(since old: AppData) {
        let before = Dictionary(old.everyJob.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        for id in (jobs + drafts).map(\.id) {
            let prior = before[id]
            var stamp = stamps[id] ?? Stamps()
            update(id) { job in
                let changed = SyncField.allCases.filter { prior == nil || prior!.value($0) != job.value($0) }
                guard !changed.isEmpty else { return }
                let last = ([prior?.updatedAt ?? 0] + stamp.fields.values + stamp.prices.values).max()!
                job.updatedAt = max(Job.now, last + 1)
                for field in changed { stamp.fields[field.rawValue] = job.updatedAt }
                stamp.prices = Dictionary(job.inventory.map { item in
                    let same = prior?.inventory.first { $0.id == item.id }?.priceText == item.priceText
                    return (item.id, same ? stamp.prices[item.id] ?? 0 : job.updatedAt)
                }, uniquingKeysWith: { first, _ in first })
            }
            stamps[id] = stamp
        }
        let kept = Set(everyJob.map(\.id))
        stamps = stamps.filter { kept.contains($0.key) }
    }
}

// MARK: - QR codes, in the Android app's format

enum JobCode {
    static let maxBytes = 1800

    private struct Payload: Codable {
        let format, source: String
        let job: Shared
    }
    /// Leaves out ids, status, photos and the client page.
    private struct Shared: Codable {
        let title, address, startDate, startTime, endDate, timeZone, description: String
        let clients, workers: [Person]
        let inventory: [Material]
    }

    static func make(_ job: Job, prices: Bool) throws -> String {
        let items = job.inventory.filter { !$0.name.isBlank }.map { item in
            var copy = item
            if !prices { copy.price = nil }
            return copy
        }
        let shared = Shared(title: job.title, address: job.address, startDate: job.startDate, startTime: job.startTime, endDate: job.endDate,
                            timeZone: job.timeZone, description: job.description, clients: job.clients, workers: job.workers, inventory: items)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.withoutEscapingSlashes, .sortedKeys]
        return String(decoding: try encoder.encode(Payload(format: "jobtracker-v1", source: "\(job.id):\(job.updatedAt)\(prices ? ":prices" : "")", job: shared)), as: UTF8.self)
    }

    static func read(_ text: String) -> (job: Job, source: String)? {
        struct Incoming: Decodable { let format, source: String; let job: Job }
        guard let incoming = try? JSONDecoder().decode(Incoming.self, from: Data(text.utf8)), incoming.format == "jobtracker-v1",
              !incoming.source.isBlank, incoming.job.clients.contains(where: { !$0.name.isBlank }) else { return nil }
        return (incoming.job, incoming.source)
    }
}

extension Estimate {
    /// A draft with the customer's answers. A phone number the editor would reject goes in the description.
    var draft: Job {
        var digits = phone.filter { $0.isASCII && $0.isNumber }
        if digits.count == 11 && digits.hasPrefix("1") { digits.removeFirst() }
        let usable = digits.count == 10 ? digits : Phone.valid(phone) ? phone : ""
        var job = Job()
        job.title = jobTitle
        job.clients = [Person(name: name, phone: usable)]
        job.address = address
        job.description = [details, (timing ?? "").isBlank ? "" : "Timing: \(timing!)", (email ?? "").isBlank ? "" : "Email: \(email!)",
                           usable.isBlank && !phone.isBlank ? "Phone: \(phone)" : ""].filter { !$0.isBlank }.joined(separator: "\n")
        return job
    }
}
