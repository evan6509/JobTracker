import Foundation
import zlib

struct Estimate: Decodable, Identifiable, Hashable {
    let id: String
    let receivedAt: Double
    let name, phone, address, project, details: String
    let email, timing: String?
    var date: Date { Date(timeIntervalSince1970: receivedAt / 1000) }
    var jobTitle: String { [project, name].filter { !$0.isEmpty }.joined(separator: ", ") }
}

struct JobSummary: Decodable, Identifiable, Hashable {
    let token, title: String
    let date: String?
    let percent: Int?
    let on: Bool
    var id: String { token }
}

struct JobLog: Codable, Identifiable, Hashable {
    var id: String
    var at: Int?
    var date: String
    var percent: Int
    var notes: String
    var photos: [String]
}

extension JobLog {
    var isOld: Bool { id.hasPrefix("d-") }
    /// The day, and the time when it's known.
    static func when(_ date: String, _ at: Int?) -> String {
        guard let day = Job.parseDay(date, in: .current) else { return date }
        let text = day.formatted(.dateTime.weekday().month().day().year())
        return at.map { "\(text), \(Date(timeIntervalSince1970: Double($0) / 1000).formatted(date: .omitted, time: .shortened))" } ?? text
    }
}

struct JobDetail: Decodable {
    let token, title: String
    let on: Bool
    let link: String?
    /// Newest first, with any number for one day.
    let updates: [JobLog]
}

enum Rules {
    /// Photos and videos together.
    static let maxPhotos = 25
    static let maxNotes = 5000

    /// Videos sit in the same list and folder as photos.
    static func isVideo(_ name: String) -> Bool { name.hasSuffix(".mp4") }

    static func mediaCount(_ names: [String]) -> String {
        let videos = names.filter(isVideo).count
        let photos = names.count - videos
        let parts = [photos > 0 || videos == 0 ? "\(photos) \(photos == 1 ? "photo" : "photos")" : nil, videos > 0 ? "\(videos) \(videos == 1 ? "video" : "videos")" : nil]
        return parts.compactMap { $0 }.joined(separator: ", ")
    }

    /// The server wants the phone's own calendar day, always written as YYYY-MM-DD.
    static func day(_ date: Date = Date(), in zone: TimeZone = .current) -> String {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: date)
    }

    /// 16 secure random bytes as base64url without padding.
    static func newToken() -> String {
        var random = SystemRandomNumberGenerator()
        let bytes = (0..<16).map { _ in UInt8.random(in: .min ... .max, using: &random) }
        return Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// The server keeps ids starting with "d-" for updates made before the app gave them ids.
    static func newUpdateId() -> String {
        let id = newToken()
        return id.hasPrefix("d-") ? newUpdateId() : id
    }

    static func now() -> Int { Int(Date().timeIntervalSince1970 * 1000) }

    static func photoName(day: String, index: Int, video: Bool = false) -> String {
        String(format: "%@-%d-%08x.%@", day, index, UInt32.random(in: .min ... .max), video ? "mp4" : "jpg")
    }

    /// How files were named before each update saved its own names. The same file always gets the same name.
    static func photoName(day: String, index: Int, file: Data, video: Bool = false) -> String {
        let sum = file.withUnsafeBytes { crc32(0, $0.bindMemory(to: UInt8.self).baseAddress, uInt(file.count)) }
        return String(format: "%@-%d-%08x.%@", day, index, UInt32(sum), video ? "mp4" : "jpg")
    }

    /// The server counts notes the way JavaScript does, in UTF-16 units.
    static func notesFit(_ notes: String) -> Bool { notes.utf16.count <= maxNotes }

    static func dialable(_ phone: String) -> String { phone.filter { $0.isASCII && ($0.isNumber || $0 == "+") } }
}
