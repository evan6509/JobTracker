// Self-check for Logic.swift and Model.swift: swiftc JobTracker/Logic.swift JobTracker/Model.swift JobTracker/Tools.swift check.swift -parse-as-library -o /tmp/check && /tmp/check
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
        print("all checks passed")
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
