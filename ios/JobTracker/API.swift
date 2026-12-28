import Foundation
import ImageIO
import Security
import UniformTypeIdentifiers

struct APIError: LocalizedError {
    let errorDescription: String?
    let status: Int?
    init(_ message: String, status: Int? = nil) { (errorDescription, self.status) = (message, status) }
}

enum Keychain {
    private static func base(_ account: String) -> [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: "JobTracker", kSecAttrAccount: account] }

    static func load(_ account: String = "server-password") -> String? {
        var item: CFTypeRef?
        let query = base(account).merging([kSecReturnData: true]) { $1 }
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess, let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func save(_ password: String, _ account: String = "server-password") throws {
        delete(account)
        let item = base(account).merging([
            kSecValueData: Data(password.utf8), kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]) { $1 }
        guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else {
            throw APIError("The iPhone couldn't save the password.")
        }
    }

    static func delete(_ account: String = "server-password") { SecItemDelete(base(account) as CFDictionary) }
}

/// Redirects would carry the password header to another address, so none are followed.
final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}

@MainActor
final class Server: ObservableObject {
    @Published private(set) var password: String?
    @Published var signInMessage: String?
    @Published private(set) var requests: [Estimate]?
    @Published private(set) var requestsProblem: String?

    private static let address = Local.server
    // Ephemeral: customer details are never cached on disk.
    private let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)

    init() { password = Keychain.load() }

    func signIn(_ typed: String) async throws {
        _ = try await send("GET", "/api/estimates", password: typed)
        try Keychain.save(typed)
        signInMessage = nil
        password = typed
        await refreshRequests()
    }

    func signOut(message: String? = nil) {
        Keychain.delete()
        signInMessage = message
        password = nil
        (requests, requestsProblem) = (nil, nil)
    }

    func estimates() async throws -> [Estimate] {
        struct Reply: Decodable { let estimates: [Estimate] }
        return try decode(Reply.self, await call("GET", "/api/estimates")).estimates
    }

    func refreshRequests() async {
        guard password != nil else { return }
        do {
            requests = try await estimates().sorted { $0.receivedAt > $1.receivedAt }
            requestsProblem = nil
        } catch { if let text = shown(error) { requestsProblem = text } }
    }

    func deleteEstimate(_ id: String) async throws {
        _ = try await call("DELETE", "/api/estimates/\(id)")
        requests?.removeAll { $0.id == id }
    }

    func jobs() async throws -> [JobSummary] {
        struct Reply: Decodable { let jobs: [JobSummary] }
        return try decode(Reply.self, await call("GET", "/api/jobs")).jobs
    }

    func job(_ token: String) async throws -> JobDetail { try decode(JobDetail.self, await call("GET", "/api/jobs/\(token)")) }

    func deleteJob(_ token: String) async throws { _ = try await call("DELETE", "/api/jobs/\(token)") }

    /// Turning the link on with a new token also creates the job. Returns the page's address.
    @discardableResult
    func setLink(_ token: String, on: Bool, title: String) async throws -> URL? {
        struct Reply: Decodable { let link: String? }
        struct Body: Encodable { let on: Bool; let jobTitle: String }
        let reply = try decode(Reply.self, await call("POST", "/api/jobs/\(token)/link", json: Body(on: on, jobTitle: title)))
        return reply.link.flatMap(URL.init(string:))
    }

    func upload(_ file: Data, name: String, token: String) async throws {
        _ = try await call("PUT", "/api/jobs/\(token)/photos/\(name)", body: file, type: Rules.isVideo(name) ? "video/mp4" : "image/jpeg")
    }

    func deleteUpdate(_ id: String, token: String) async throws { _ = try await call("DELETE", "/api/jobs/\(token)/logs/\(id)") }

    func post(_ log: JobLog, token: String, title: String) async throws {
        struct Body: Encodable { let jobTitle: String; let log: JobLog }
        _ = try await call("POST", "/api/jobs/\(token)/logs", json: Body(jobTitle: title, log: log))
    }

    static func pageFile(_ name: String, token: String) -> URL? { URL(string: address + "/j/\(token)/p/\(name)") }

    func photo(_ name: String, token: String) async throws -> Data {
        guard let url = Self.pageFile(name, token: token) else { throw APIError("That photo can't be shown.") }
        let (data, response) = try await session.data(from: url)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw APIError("That photo can't be shown.") }
        return data
    }

    private func call(_ method: String, _ path: String, json: some Encodable) async throws -> Data {
        try await call(method, path, body: JSONEncoder().encode(json), type: "application/json")
    }

    private func call(_ method: String, _ path: String, body: Data? = nil, type: String? = nil) async throws -> Data {
        guard let password else { throw CancellationError() }
        return try await send(method, path, password: password, body: body, type: type)
    }

    /// Never retries: 20 wrong passwords an hour lock this phone out, even with the right one.
    private func send(_ method: String, _ path: String, password sent: String, body: Data? = nil, type: String? = nil) async throws -> Data {
        guard let url = URL(string: Self.address + path) else { throw APIError("That request isn't valid.") }
        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod = method
        request.httpBody = body
        request.setValue(sent, forHTTPHeaderField: "X-Upload-Key")
        if let type { request.setValue(type, forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await session.data(for: request)
        switch (response as? HTTPURLResponse)?.statusCode ?? 0 {
        case 200..<300: return data
        case 401:
            let message = "The server didn't accept the password. After 20 wrong tries, wait an hour."
            if password == sent { signOut(message: message) }
            throw APIError(message)
        case 404: throw APIError("The server can't find that. It may have been deleted.", status: 404)
        case 413: throw APIError("A photo or video is too big for the client page.", status: 413)
        case 507: throw APIError("The client pages are out of storage. Delete old pages or updates to make room.", status: 507)
        case 429: throw APIError("Too many tries. Wait an hour, then try again.")
        case let code: throw APIError("The server couldn't do that (error \(code)).")
        }
    }

    private func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        do { return try JSONDecoder().decode(type, from: data) } catch { throw APIError("The server sent something this app can't read.") }
    }
}

enum Photo {
    /// Photos saved with a job are larger than a client's page needs. Ones that already fit are sent as they are.
    static func forClient(_ jpeg: Data) throws -> Data {
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
              let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int,
              max(width, height) <= 1600 else { return try prepare(jpeg) }
        return jpeg
    }

    /// Shrinks to fit and writes a new JPEG without the original's location or camera details.
    static func prepare(_ original: Data, pixels: Int = 1600) throws -> Data {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels,
        ]
        let output = NSMutableData()
        guard let source = CGImageSourceCreateWithData(original as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              let destination = CGImageDestinationCreateWithData(output, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw APIError("One of those photos couldn't be read.") }
        CGImageDestinationAddImage(destination, image, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { throw APIError("One of those photos couldn't be read.") }
        return output as Data
    }
}
