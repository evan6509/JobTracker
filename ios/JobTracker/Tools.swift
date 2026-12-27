import Foundation

/// The built-in pictures. The raw value is what gets saved, and matches the Android app, so never rename one.
enum ToolArt: String, CaseIterable, Identifiable {
    case toolbox, hammer, drill, screwdriver, wrench, pliers, tape_measure, level, utility_knife, circular_saw, miter_saw, hand_saw
    case nail_gun, grinder, sander, ladder, shovel, wheelbarrow, paint_roller, bucket, generator, compressor, vacuum, extension_cord, work_light

    var id: String { rawValue }
    var image: String { "tool_\(rawValue)" }
    var label: String { self == .vacuum ? "Shop vac" : rawValue.prefix(1).uppercased() + rawValue.dropFirst().replacingOccurrences(of: "_", with: " ") }

    private var words: [String] {
        switch self {
        case .toolbox: ["toolbox", "tool box", "tool bag"]
        case .hammer: ["hammer", "mallet"]
        case .drill: ["drill", "impact", "driver"]
        case .screwdriver: ["screwdriver", "screw driver"]
        case .wrench: ["wrench", "socket", "ratchet"]
        case .pliers: ["plier", "cutters", "snips", "clamp"]
        case .tape_measure: ["tape", "measure"]
        case .level: ["level", "laser"]
        case .utility_knife: ["knife", "box cutter"]
        case .circular_saw: ["circular saw", "skil saw", "skilsaw", "skill saw"]
        case .miter_saw: ["miter", "mitre", "chop saw", "table saw"]
        case .hand_saw: ["saw"]
        case .nail_gun: ["nail gun", "nailer", "stapler", "staple gun"]
        case .grinder: ["grinder"]
        case .sander: ["sander"]
        case .ladder: ["ladder", "scaffold"]
        case .shovel: ["shovel", "spade", "rake", "digger"]
        case .wheelbarrow: ["wheelbarrow", "wheel barrow", "dolly", "cart"]
        case .paint_roller: ["paint", "roller", "brush"]
        case .bucket: ["bucket", "pail"]
        case .generator: ["generator"]
        case .compressor: ["compressor"]
        case .vacuum: ["vac"]
        case .extension_cord: ["cord", "hose", "cable"]
        case .work_light: ["light", "lamp"]
        }
    }

    static func of(_ key: String) -> ToolArt { ToolArt(rawValue: key) ?? .toolbox }

    /// The picture whose word is the longest match in the name, so "circular saw" beats "saw".
    static func guess(_ name: String) -> ToolArt {
        let name = name.lowercased()
        return allCases.flatMap { art in art.words.map { ($0, art) } }.filter { name.contains($0.0) }.max { $0.0.count < $1.0.count }?.1 ?? .toolbox
    }
}

enum PlaceKind: String, CaseIterable, Identifiable {
    case house, storage, vehicle, jobsite, other

    var id: String { rawValue }
    var image: String { "place_\(rawValue)" }
    var label: String { self == .storage ? "Storage unit" : rawValue.capitalized }
    static func of(_ key: String) -> PlaceKind { PlaceKind(rawValue: key) ?? .other }
}

struct ToolPlace: Codable, Identifiable, Hashable {
    var id = UUID().uuidString
    var name = ""
    var kind = PlaceKind.house.rawValue

    var isJob: Bool { id.hasPrefix("job:") }
    static func jobId(_ job: String) -> String { "job:\(job)" }
}

/// Where a tool was, and when it got there. The name is kept because the place may be deleted later.
struct ToolStop: Codable, Hashable {
    var placeId, placeName: String
    var at: Int
}

struct Tool: Codable, Identifiable, Hashable {
    static let maxStops = 20
    var id = UUID().uuidString
    var name = ""
    var description = ""
    var art = ToolArt.toolbox.rawValue
    /// The user's own photo, shown instead of the picture unless it's empty.
    var photo = ""
    /// Newest first; the first one is where the tool is now.
    var stops: [ToolStop] = []

    var placeId: String { stops.first?.placeId ?? "" }

    mutating func move(to place: ToolPlace, at now: Int = Job.now) {
        guard place.id != placeId else { return }
        stops = Array(([ToolStop(placeId: place.id, placeName: place.name, at: now)] + stops).prefix(Self.maxStops))
    }
}

/// Saved in the same form as on Android.
struct ToolData: Codable, Equatable {
    var version = 1
    var places = [
        ToolPlace(id: "house", name: "House", kind: "house"),
        ToolPlace(id: "storage", name: "Storage unit", kind: "storage"),
        ToolPlace(id: "truck", name: "Truck", kind: "vehicle"),
    ]
    var tools: [Tool] = []

    func at(_ place: String) -> [Tool] {
        tools.filter { $0.placeId == place }.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    static func count(_ number: Int) -> String { number == 1 ? "1 tool" : "\(number) tools" }

    mutating func save(_ tool: Tool) {
        if let i = tools.firstIndex(where: { $0.id == tool.id }) { tools[i] = tool } else { tools.append(tool) }
    }

    /// Returns the tools as they were, for Undo. Empty when nothing moved.
    mutating func move(_ ids: Set<String>, to place: ToolPlace) -> [Tool] {
        let before = tools.filter { ids.contains($0.id) && $0.placeId != place.id }
        for tool in before {
            var tool = tool
            tool.move(to: place)
            save(tool)
        }
        return before
    }

    /// Puts tools back where they were, keeping any other edits made since.
    mutating func undo(_ before: [Tool]) {
        for old in before {
            if let i = tools.firstIndex(where: { $0.id == old.id }) { tools[i].stops = old.stops }
        }
    }

    mutating func save(_ place: ToolPlace) {
        if let i = places.firstIndex(where: { $0.id == place.id }) { places[i] = place } else { places.append(place) }
    }

    func canDelete(_ place: String) -> Bool { places.count > 1 && at(place).isEmpty }

    mutating func deletePlace(_ id: String) {
        if canDelete(id) { places.removeAll { $0.id == id } }
    }
}

extension Job {
    var toolPlace: ToolPlace { ToolPlace(id: ToolPlace.jobId(id), name: label, kind: PlaceKind.jobsite.rawValue) }
}

extension AppData {
    /// Places a tool can go: the user's own first, then unfinished jobs with the active one on top.
    var movablePlaces: [ToolPlace] {
        tools.places + (open.filter { $0.state == .active } + open.filter { $0.state != .active }).map(\.toolPlace)
    }

    /// Movable places plus any finished or deleted job that still holds tools, so no tool can drop out of sight.
    var allPlaces: [ToolPlace] {
        var places = movablePlaces
        for tool in tools.tools where !places.contains(where: { $0.id == tool.placeId }) {
            if var place = jobs.first(where: { ToolPlace.jobId($0.id) == tool.placeId })?.toolPlace {
                place.name += " (completed)"
                places.append(place)
            } else {
                let name = tool.stops.first?.placeName ?? ""
                places.append(ToolPlace(id: tool.placeId, name: name.isBlank ? "Unknown place" : name, kind: tool.placeId.hasPrefix("job:") ? "jobsite" : "other"))
            }
        }
        return places
    }

    /// Added to the questions asked before a job goes away.
    func toolsLeft(at job: String) -> String {
        let count = tools.at(ToolPlace.jobId(job)).count
        return count == 0 ? "" : "\n\n\(ToolData.count(count)) still at this job. You can move \(count == 1 ? "it" : "them") from Tools."
    }
}
