// Self-check for Logic.swift and Model.swift: swiftc JobTracker/Logic.swift JobTracker/Model.swift JobTracker/Tools.swift JobTracker/Company.swift check.swift -parse-as-library -o /tmp/check && /tmp/check
import Foundation

@main struct Check {
    static func main() throws {
        for _ in 0..<1000 {
            precondition(Rules.newToken().wholeMatch(of: #/[A-Za-z0-9_-]{22}/#) != nil)
            precondition(Rules.photoName(day: "2026-12-26", index: 9).wholeMatch(of: #/2026-12-26-9-[0-9a-f]{8}\.jpg/#) != nil)
        }
        let late = Date(timeIntervalSince1970: 1_798_268_400) // 2026-12-26 07:00 UTC
        precondition(Rules.day(late, in: TimeZone(identifier: "UTC")!) == "2026-12-26")
        precondition(Rules.day(late, in: TimeZone(identifier: "America/Los_Angeles")!) == "2026-12-25")
        precondition(Rules.dialable("(555) 010-1234") == "5550101234")
        precondition(!Rules.notesFit(String(repeating: "😀", count: 2501)))
        let job = try JSONDecoder().decode(JobSummary.self, from: Data(#"{"token":"t","title":"Test","date":null,"percent":null,"on":true}"#.utf8))
        precondition(job.percent == nil && job.on)
        precondition(Rules.mediaCount([]) == "0 photos" && Rules.mediaCount(["a.jpg", "b.mp4"]) == "1 photo, 1 video" && Rules.mediaCount(["b.mp4", "c.mp4"]) == "2 videos")
        try schedule()
        try records()
        try tools()
        try company()
        print("all checks passed")
    }

    /// A tiny server that keeps the contract, and phones that talk to it.
    final class Hub {
        var version = 0, jobs: [String: [String: ServerValue]] = [:], deleted: Set<String> = [], done: [String: CompanyResult] = [:]
        func handle(_ c: CompanyChange, _ who: inout Access, _ boss: Bool) -> CompanyResult {
            func reply(_ status: String, _ version: Int? = nil, _ value: JSON? = nil, _ groups: [CompanyPage.Item]? = nil, ignored: [String]? = nil, _ reason: String? = nil) -> CompanyResult {
                CompanyResult(changeId: c.changeId, status: status, version: version, value: value, groups: groups, ignored: ignored, reason: reason, state: nil)
            }
            if let old = done[c.changeId] { return old }
            let sees = jobs[c.jobId] != nil && (boss || who.allJobs || who.jobs.contains(c.jobId)), known = jobs[c.jobId] != nil
            func shown(_ group: String) -> Bool { boss || who.groups.contains(group) }
            switch c.op {
            case "create" where !boss && !who.canEdit: return reply("refused", nil, nil, nil, "view_only")
            case "create" where known && !sees: return reply("refused", nil, nil, nil, "exists_hidden")
            case "create" where known:
                return reply("exists", nil, nil, jobs[c.jobId]!.filter { shown($0.key) }.map { .init(jobId: c.jobId, group: $0.key, version: $0.value.version, value: $0.value.value) }, ignored: c.groups!.keys.filter { !shown($0) })
            case "create":
                jobs[c.jobId] = [:]
                for field in SyncField.allCases { jobs[c.jobId]![field.rawValue] = ServerValue(version: version + 1, value: c.groups![field.rawValue] ?? .list([])) }
                if !boss && !who.allJobs { who.jobs.append(c.jobId) }
            case "set":
                if deleted.contains(c.jobId) { return reply("gone") }
                if !sees { return reply("refused", nil, nil, nil, "not_found") }
                if !boss && !who.canEdit { return reply("refused", nil, nil, nil, "view_only") }
                if !shown(c.group!) { return reply("refused", nil, nil, nil, "hidden_group") }
                let now = jobs[c.jobId]![c.group!]!
                if now.version != c.base { return reply("conflict", now.version, now.value) }
                jobs[c.jobId]![c.group!] = ServerValue(version: version + 1, value: c.value!)
            case "delete": deleted.insert(c.jobId)
            default: deleted.remove(c.jobId); jobs[c.jobId] = jobs[c.jobId]!.mapValues { ServerValue(version: version + 1, value: $0.value) }
            }
            version += 1
            done[c.changeId] = reply("saved", version)
            return done[c.changeId]!
        }
        /// `lose` drops the server's answer after it has done the work.
        func sync(_ phone: inout AppData, access: Access? = nil, lose: Bool = false) {
            let boss = phone.company!.isBoss
            var now = access ?? phone.company!.access
            while true {
                let changes = phone.companyChanges()
                if changes.isEmpty { break }
                phone.company!.sending = changes
                phone.company!.sendingAt = Job.now
                let results = changes.map { handle($0, &now, boss) }
                if lose { return }
                phone.apply(results)
            }
            let reset = now != phone.company!.access || phone.company!.cursor == 0
            let groups = jobs.filter { !deleted.contains($0.key) && (boss || now.allJobs || now.jobs.contains($0.key)) }.flatMap { id, parts in
                parts.filter { (boss || now.groups.contains($0.key)) && (reset || $0.value.version > phone.company!.cursor) }.map { CompanyPage.Item(jobId: id, group: $0.key, version: $0.value.version, value: $0.value.value) }
            }
            phone.apply(CompanyPage(cursor: version, accessVersion: 1, access: now, role: phone.company!.role, reset: reset, more: false, groups: groups, deleted: Array(deleted)))
        }
    }

    static func again(_ data: AppData) throws -> AppData { try JSONDecoder().decode(AppData.self, from: JSONEncoder().encode(data)) }

    static func company() throws {
        let hub = Hub()
        var boss = AppData(), crew = AppData()
        var job = Job()
        job.title = "Kitchen"; job.clients = [Person(name: "Ann", phone: "5550101234")]; job.photos = ["v.mp4", "p.jpg"]
        job.inventory = [Material(name: "Nails", quantity: "2", price: "5"), Material(name: "Wood", price: "9.50")]
        let id = job.id
        boss.jobs = [job]
        boss.company = Company(server: "s", phoneId: "b", role: "boss")
        crew.company = Company(server: "s", phoneId: "c", role: "crew", access: Access(allJobs: true))
        var own = Job()
        own.title = "Private"
        crew.jobs = [own]
        boss.share([id])
        precondition(boss.isWaiting(id) && boss.companyChanges()[0].groups!["PHOTOS"] == nil)
        hub.sync(&boss)
        precondition(!boss.isWaiting(id) && boss.companyChanges().isEmpty && boss.jobs[0].photos == ["v.mp4", "p.jpg"])
        func both() { hub.sync(&boss); hub.sync(&crew); hub.sync(&boss) }

        // Hidden prices never arrive, and editing materials without them keeps them.
        both()
        precondition(crew.jobs.count == 2 && crew.find(id)!.title == "Kitchen" && !crew.find(id)!.hasPrices && crew.companyChanges().isEmpty && !crew.isCompany(own.id))
        precondition(!crew.shows(id, .prices) && !crew.canDelete(id) && crew.canDelete(own.id) && boss.canDelete(id))
        crew.update(id) { $0.inventory[0].quantity = "3" }
        both()
        precondition(boss.find(id)!.inventory[0].quantity == "3" && boss.find(id)!.inventory.map(\.priceText) == ["5", "9.50"])

        // Different parts, then different items: both kept, and nothing is asked.
        boss.update(id) { $0.address = "1 Test St"; $0.inventory.append(Material(name: "Glue", price: "1")) }
        crew.update(id) { $0.description = "Tiles"; $0.inventory[1].notes = "Oak" }
        both(); both()
        for phone in [boss, crew] {
            let now = phone.find(id)!
            precondition(now.address == "1 Test St" && now.description == "Tiles" && now.inventory.map(\.name) == ["Nails", "Wood", "Glue"] && now.inventory[1].notes == "Oak")
        }
        precondition(boss.find(id)!.total == 15.5 && boss.jobsToSettle.isEmpty && crew.jobsToSettle.isEmpty)

        // The same part: nothing is replaced until the person chooses, even after a restart.
        boss.update(id) { $0.title = "Boss title" }
        crew.update(id) { $0.title = "Crew title" }
        both()
        precondition(crew.find(id)!.title == "Crew title" && crew.conflicts(id) == [.name] && crew.companyChanges().isEmpty)
        crew = try again(crew)
        precondition(crew.sides(.name, of: id)! == ("Crew title", "Boss title"))
        var other = crew
        other.choose(mine: false, .name, for: id)
        precondition(other.find(id)!.title == "Boss title" && other.companyChanges().isEmpty)
        crew.choose(mine: true, .name, for: id)
        both()
        precondition(boss.find(id)!.title == "Crew title" && crew.jobsToSettle.isEmpty)

        // The same item: only that item is asked about.
        boss.update(id) { $0.inventory[0].quantity = "7"; $0.inventory[1].quantity = "4" }
        crew.update(id) { $0.inventory[0].quantity = "8" }
        both()
        precondition(crew.conflicts(id) == [.inventory] && crew.sides(.inventory, of: id)! == ("8 × Nails", "7 × Nails"))
        crew.choose(mine: true, .inventory, for: id)
        both()
        precondition(boss.find(id)!.inventory.map(\.quantity) == ["8", "4", ""] && boss.find(id)!.total == 15.5)

        // A lost reply: the same change again, with a later edit on top.
        crew.update(id) { $0.address = "2 Test St" }
        hub.sync(&crew, lose: true)
        crew = try again(crew)
        crew.update(id) { $0.address = "3 Test St" }
        both(); both()
        precondition(boss.find(id)!.address == "3 Test St" && crew.jobsToSettle.isEmpty && !crew.isWaiting(id))

        // A new crew job reaches the boss with the price the crew phone then stops seeing. Several company jobs can be active.
        var made = Job()
        made.title = "Deck"; made.clients = [Person(name: "Bo")]; made.inventory = [Material(name: "Screws", price: "3")]
        precondition(crew.hiddenWhenShared(made) == [.prices] && crew.hiddenWhenShared(own).isEmpty)
        _ = crew.addDraft(made)
        crew.finishDraft(made.id)
        crew.share([made.id])
        crew.setState(id, .active); crew.setState(made.id, .active); crew.setState(own.id, .active)
        precondition(crew.jobs.allSatisfy { $0.state == .active })
        both()
        precondition(boss.find(made.id)!.total == 3 && !crew.find(made.id)!.hasPrices && boss.find(id)!.state == .active)

        // Photos: a file keeps its name here and gets the server's there. Other phones never take a name that could leave the photo folder.
        boss.company!.uploaded["p.jpg"] = "00-aa.jpg"
        both()
        precondition(crew.find(id)!.photos == ["00-aa.jpg"] && boss.find(id)!.photos.sorted() == ["p.jpg", "v.mp4"] && boss.companyChanges().isEmpty)
        precondition(Job.photoNames(.list([.text("../jobs.json"), .text("a/b.jpg"), .text("ok-1.jpg")])) == ["ok-1.jpg"])

        // Delete against an offline edit, then restore. The boss's video comes back with the job.
        boss.recycle(id)
        precondition(boss.find(id) == nil && boss.recycled.isEmpty && boss.usedPhotos.contains("v.mp4"))
        crew.update(id) { $0.description = "Offline note" }
        hub.sync(&boss); hub.sync(&crew)
        precondition(crew.find(id) == nil && crew.notSent.last!.text == "Offline note" && crew.notSent.last!.copy!.description == "Offline note")
        _ = { var any = Access(); _ = hub.handle(CompanyChange(op: "restore", jobId: id), &any, true) }()
        both()
        precondition(crew.find(id)!.title == "Crew title" && boss.find(id)!.photos.sorted() == ["p.jpg", "v.mp4"])

        // View only: an edit made before finding out is kept to read.
        crew.update(id) { $0.description = "Too late" }
        hub.sync(&crew, access: Access(allJobs: true, canEdit: false))
        precondition(crew.find(id)!.description == "Tiles" && crew.notSent.last!.text == "Too late" && !crew.canEdit(id, .work) && crew.canEdit(own.id, .work))
        // A job taken away, and hidden clients.
        var fewer = Access(jobs: [made.id])
        fewer.groups.removeAll { $0 == "CLIENTS" }
        hub.sync(&crew, access: fewer)
        precondition(crew.find(id) == nil && crew.find(made.id)!.clients.allSatisfy(\.isBlank) && crew.find(own.id) != nil && crew.companyChanges().isEmpty)
        // Seeing them again isn't a change made here.
        hub.sync(&crew, access: Access(allJobs: true))
        precondition(crew.find(made.id)!.clients[0].name == "Bo" && crew.companyChanges().isEmpty && crew.jobsToSettle.isEmpty)

        // The same job already on another phone: one question for the whole job, and hidden prices stay in a private copy.
        var third = AppData()
        third.jobs = [boss.find(id)!]
        third.jobs[0].title = "My title"; third.jobs[0].address = "9 Test St"; third.jobs[0].photos = ["v.mp4"]
        third.company = Company(server: "s", phoneId: "d", role: "crew", access: Access(allJobs: true))
        third.share([id])
        hub.sync(&third)
        precondition(third.conflicts(id) == [.name, .site] && third.company!.jobs[id]!.wholeJob && third.find(id)!.title == "My title" && third.companyChanges().isEmpty)
        precondition(third.jobs.contains { $0.id != id && $0.title == "My title" && $0.total == 15.5 } && !third.find(id)!.hasPrices)
        for field in third.conflicts(id) { third.choose(mine: true, field, for: id) }
        hub.sync(&third); hub.sync(&boss)
        precondition(boss.find(id)!.title == "My title" && boss.find(id)!.address == "9 Test St" && !third.company!.jobs[id]!.wholeJob)

        // Linked again: unsent changes survive the full reload.
        third.update(id) { $0.description = "Before relink" }
        third.link(Company(server: "s", phoneId: "e", role: "crew"))
        precondition(third.company!.cursor == 0 && third.company!.accessVersion == 0)
        hub.sync(&third, access: Access(allJobs: true)); hub.sync(&boss)
        precondition(boss.find(id)!.description == "Before relink")

        // Removed: company jobs go, private ones stay. A boss who leaves keeps everything.
        third.update(id) { $0.title = "Never sent" }
        let mine = third.jobs.filter { $0.id != id && !third.isCompany($0.id) }.map(\.id)
        third.unlink(keepJobs: false)
        precondition(third.jobs.map(\.id) == mine && !mine.isEmpty && third.company == nil && third.notSent.last!.text == "Never sent")
        boss.unlink(keepJobs: true)
        precondition(boss.find(id) != nil)

        // A big first upload goes in small batches.
        var big = AppData()
        big.jobs = (0..<25).map { _ in Job() }
        big.company = Company(server: "s", phoneId: "f", role: "boss")
        big.share(big.jobs.map(\.id))
        precondition(big.companyChanges().count == 10)
        hub.sync(&big)
        precondition(big.companyChanges().isEmpty && big.jobs.count == hub.jobs.count)

        precondition(JoinCode.read("https://a.example/crew#code=abcde-23456", home: "x")! == ("https://a.example", "ABCDE23456"))
        for bad in ["http://a.example/crew#code=ABCDE23456", "https://a.example/x#code=ABCDE23456", "https://me@a.example/crew#code=ABCDE23456", "https://a.example/crew#code=AB"] { precondition(JoinCode.read(bad, home: "x") == nil) }
    }

    // These follow the Android app's own tests.
    static func schedule() throws {
        var job = Job()
        job.clients = [Person(name: "Client")]
        job.timeZone = "America/Chicago"
        (job.startDate, job.endDate) = ("2026-09-24", "2026-09-26")
        precondition(job.scheduleSummary == "September 24, 2026 – September 26, 2026")
        precondition(job.calendarRange!.allDay && job.problem == nil)
        job.endDate = "2026-09-23"
        precondition(job.calendarRange == nil && job.problem?.section == 2)
        precondition(Job.parseDay("2026-02-30", in: job.zone) == nil)
        (job.endDate, job.startTime) = ("", "09:30")
        let range = job.calendarRange!
        precondition(!range.allDay && range.end.timeIntervalSince(range.start) == 3600)
        let start = job.start!
        precondition(!job.startIsPast(now: start.addingTimeInterval(59)) && job.startIsPast(now: start.addingTimeInterval(60)))
        job.startTime = ""
        precondition(!job.startIsPast(now: start) && job.startIsPast(now: start.addingTimeInterval(86400)))
        (job.startTime, job.endDate) = ("09:00", "2026-09-25")
        job.setStartDay("2026-09-28")
        precondition(job.endDate.isEmpty && job.startTime == "09:00" && job.timeZone == "America/Chicago")
        job.setStartDay("")
        precondition(job.startTime.isEmpty && job.calendarRange == nil)
    }

    static func tools() throws {
        var data = try JSONDecoder().decode(AppData.self, from: Data(#"{"jobs":[]}"#.utf8))
        precondition(data.tools.places.map(\.name) == ["House", "Storage unit", "Truck"])
        let (house, storage, truck) = (data.tools.places[0], data.tools.places[1], data.tools.places[2])
        func add(_ name: String, _ place: ToolPlace, photo: String = "") -> Tool {
            var tool = Tool(name: name, photo: photo)
            tool.move(to: place)
            data.tools.save(tool)
            return tool
        }
        let (drill, saw, ladder) = (add("Drill", house, photo: "t.jpg"), add("Saw", storage), add("Ladder", truck))
        precondition(data.usedPhotos.contains("t.jpg"))
        let before = data.tools.move([drill.id, saw.id, ladder.id], to: truck)
        precondition(before.map(\.id) == [drill.id, saw.id] && data.tools.at("truck").count == 3)
        var renamed = data.tools.tools[0]
        renamed.name = "Hammer drill"
        data.tools.save(renamed)
        data.tools.undo(before)
        precondition(data.tools.at("house").map(\.name) == ["Hammer drill"] && data.tools.at("storage")[0].stops.count == 1)
        precondition(data.tools.move([ladder.id], to: truck).isEmpty)

        var moved = Tool()
        for i in 0...50 { moved.move(to: i % 2 == 0 ? house : truck, at: i) }
        precondition(moved.stops.count == 20 && moved.stops[0].at == 50 && moved.placeId == "house")

        let jobs = [Job.State.planned, .active, .completed].enumerated().map { index, state in
            var job = Job()
            (job.id, job.title, job.state, job.priority) = (state.rawValue, "\(state)", state, index)
            return job
        }
        data.jobs = jobs
        precondition(data.movablePlaces.dropFirst(3).map(\.name) == ["active", "planned"])
        _ = add("Level", jobs[2].toolPlace)
        _ = add("Bucket", ToolPlace(id: "job:gone", name: "Old kitchen"))
        precondition(data.allPlaces.dropFirst(5).map(\.name) == ["completed (completed)", "Old kitchen"])
        precondition(data.toolsLeft(at: jobs[2].id).contains("1 tool still") && data.toolsLeft(at: jobs[0].id).isEmpty)

        let again = try JSONDecoder().decode(AppData.self, from: JSONEncoder().encode(data))
        precondition(again.tools == data.tools)
        let android = #"{"version":1,"places":[{"id":"house","name":"House","kind":"house"}],"tools":[{"id":"t","name":"Saw","description":"Old","art":"hand_saw","photo":"","stops":[{"placeId":"house","placeName":"House","at":5}]}]}"#
        var read = try JSONDecoder().decode(ToolData.self, from: Data(android.utf8))
        precondition(read.at("house")[0].stops[0].at == 5)
        read.places.append(truck)
        read.deletePlace("house")
        precondition(read.places.count == 2)
        read.deletePlace("truck")
        read.tools = []
        read.deletePlace("house")
        precondition(read.places.map(\.id) == ["house"])

        for (name, art) in ["DeWalt circular saw": ToolArt.circular_saw, "Hand saw": .hand_saw, "impact driver": .drill, "Screwdriver set": .screwdriver,
                            "12ft Ladder": .ladder, "Shop Vac": .vacuum, "Thing": .toolbox] { precondition(ToolArt.guess(name) == art, name) }
    }

    static func records() throws {
        for ok in ["", "0", "0.00", "12", "12.3", "12.34", ".50"] { precondition(Price.valid(ok), ok) }
        for bad in ["-1", "hello", "1.234", "1e3", "$12", "1,000", "12\n"] { precondition(!Price.valid(bad), bad) }
        precondition(Phone.display("5550101234") == "555-010-1234" && Phone.stored("555-010-1234") == "5550101234")
        precondition(!Phone.valid("12") && Phone.valid("+1 (555) 010-1234"))

        var data = AppData()
        var draft = Job()
        draft.clients = [Person(name: "Ann"), Person()]
        draft.inventory = [Material(name: "Tiles", quantity: "24", price: "100.25"), Material(name: "Grout", price: "4.75"), Material()]
        draft.photos = ["a.jpg"]
        precondition(draft.problem == nil && Price.money(draft.total) == "$105.00")
        precondition(data.addDraft(draft) && data.addDraft(Job()) && data.addDraft(Job()) && !data.addDraft(Job()))
        data.recordChanges(since: AppData())
        data.finishDraft(draft.id)
        data.saveUpdate(ClientUpdate(date: "2026-12-26", percent: 40, photos: ["b.jpg"]), for: draft.id)
        let token = data.pages[draft.id]!.token
        precondition(data.jobs[0].clients.count == 1 && data.jobs[0].inventory.count == 2 && data.drafts.count == 2)

        let code = try JobCode.make(data.jobs[0], prices: false)
        precondition(!code.contains("100.25") && !code.contains("a.jpg") && !code.contains(token) && !code.contains("b.jpg"))
        let read = JobCode.read(code)!
        let copy = data.importCopy(read.job, source: read.source)
        precondition(data.jobs[1].id == copy && data.jobs[1].inventory[0].name == "Tiles" && data.jobs[1].priority == 1)
        let priced = try JobCode.make(data.jobs[0], prices: true)
        precondition(priced.contains("100.25"))
        precondition(JobCode.read(#"{"format":"other"}"#) == nil)
        let android = #"{"format":"jobtracker-v1","source":"x:1","job":{"title":"","clients":[{"name":"Bo","phone":"","work":""}],"address":"","startDate":"","startTime":"","endDate":"","timeZone":"America/Chicago","description":"","inventory":[{"id":"1","name":"Nails","quantity":"","notes":""}],"workers":[]}}"#
        precondition(JobCode.read(android)?.job.label == "Bo")

        data.setState(draft.id, .active)
        data.setState(copy, .active)
        precondition(data.jobs.map(\.state) == [.planned, .active])
        data.reorder([copy, draft.id])
        precondition(data.open.map(\.id) == [copy, draft.id])
        data.recycle(copy)
        precondition(data.jobs.count == 1 && data.restore(data.recycled[0].id) == .restored && data.jobs[1].state == .planned)
        data.recycle(data.drafts[0].id)
        precondition(data.addDraft(Job()) && data.addDraft(Job()) && data.restore(data.recycled[0].id) == .draftLimit)

        let again = try JSONDecoder().decode(AppData.self, from: JSONEncoder().encode(data))
        precondition(again.pages[draft.id]?.token == token && again.jobs[0].inventory[0].priceText == "100.25" && again.usedPhotos == ["a.jpg", "b.jpg"])

        // Change stamps move only for the parts that changed.
        let saved = data
        data.update(draft.id) { $0.inventory[0].price = "30" }
        data.recordChanges(since: saved)
        let (old, new) = (saved.stamps[draft.id]!, data.stamps[draft.id]!)
        precondition(new.fields["COSTS"]! > old.fields["COSTS"]! && new.fields["INVENTORY"] == old.fields["INVENTORY"])
        precondition(new.prices[data.jobs[0].inventory[0].id] == data.jobs[0].updatedAt && new.prices[data.jobs[0].inventory[1].id] == old.prices[data.jobs[0].inventory[1].id])

        // Editing an update while it's being sent leaves the new version waiting.
        let sent = data.pages[draft.id]!.logs[0]
        data.saveUpdate(ClientUpdate(date: sent.date, percent: 50), for: draft.id)
        data.markUploaded(sent, for: draft.id)
        precondition(data.pages[draft.id]!.logs.count == 2)
        data.removeUpdate(data.pages[draft.id]!.logs.first { $0.percent == 50 }!, for: draft.id)
        var corrected = sent
        (corrected.percent, corrected.uploaded) = (60, false)
        data.saveUpdate(corrected, for: draft.id)
        precondition(data.pages[draft.id]!.logs[0].percent == 60)
        // An update saved before ids existed still opens, and is marked as old.
        let early = try! JSONDecoder().decode(ClientUpdate.self, from: Data(#"{"date":"2026-12-26","notes":"n","photos":["a.jpg"],"uploaded":true,"percent":40}"#.utf8))
        precondition(early.isOld && early.uploaded && early.photos == ["a.jpg"] && early.at == nil)
        precondition(try! JSONDecoder().decode(ClientUpdate.self, from: JSONEncoder().encode(corrected)) == corrected && !corrected.isOld)
        var files = ClientUpdate(date: "2026-12-26", photos: ["a.jpg", "b.mp4"])
        files.nameFiles()
        let video = files.names["b.mp4"]!
        precondition(video.wholeMatch(of: #/2026-12-26-1-[0-9a-f]{8}\.mp4/#) != nil)
        files.photos = ["b.mp4"]
        files.nameFiles()
        precondition(files.names == ["b.mp4": video])
        precondition(data.pages[draft.id]!.logs.count == 1 && !data.pages[draft.id]!.logs[0].uploaded)
        data.markUploaded(data.pages[draft.id]!.logs[0], for: draft.id)
        precondition(data.pages[draft.id]!.logs[0].uploaded)

        data.recycle(draft.id)
        precondition(data.pages[draft.id] != nil && data.usedPhotos.contains("a.jpg"))
        data.deleteForever(Set(data.recycled.map(\.id)))
        precondition(data.pages.isEmpty && data.pagesToClose == [token] && data.usedPhotos.isEmpty)
        precondition(Rules.photoName(day: "2026-12-26", index: 0, file: Data("123456789".utf8)) == "2026-12-26-0-cbf43926.jpg")
        precondition(Rules.photoName(day: "2026-12-26", index: 24, file: Data("123456789".utf8), video: true) == "2026-12-26-24-cbf43926.mp4")

        let estimate = try JSONDecoder().decode(Estimate.self, from: Data(#"{"id":"1","receivedAt":1,"name":"Cy","phone":"1 (555) 010-1234","email":"","address":"1 Test St","project":"Deck","timing":"Soon","details":"Big"}"#.utf8))
        precondition(estimate.draft.title == "Deck, Cy" && estimate.draft.clients[0].phone == "5550101234" && estimate.draft.description == "Big\nTiming: Soon")
    }
}
