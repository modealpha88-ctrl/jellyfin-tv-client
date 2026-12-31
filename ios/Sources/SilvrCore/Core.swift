import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum SilvrError: LocalizedError {
    case badServer, untrustedStream, invalidResponse, status(Int), noPlayback
    public var errorDescription: String? {
        switch self {
        case .badServer: return "Enter a valid HTTPS Jellyfin server address."
        case .untrustedStream: return "The server returned a playback address outside this server."
        case .invalidResponse: return "The server returned an unexpected response."
        case .status(401), .status(403): return "Your account is not authorized. Sign in again or ask the server administrator."
        case .status(let code): return "The server returned HTTP \(code)."
        case .noPlayback: return "Native playback is unavailable. Try the Silvrflix web player."
        }
    }
}
public struct ServerAddress: Codable, Hashable, Sendable {
    public let base: URL
    public init(_ value: String) throws {
        guard var c = URLComponents(string: value.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme?.lowercased() == "https", let host = c.host, !host.isEmpty,
              c.user == nil, c.password == nil, c.query == nil, c.fragment == nil else { throw SilvrError.badServer }
        c.scheme = "https"
        while c.path.hasSuffix("/") { c.path.removeLast() }
        guard let url = c.url else { throw SilvrError.badServer }
        base = url
    }
    public func url(_ endpoint: String, query: [String:String] = [:]) -> URL {
        var c = URLComponents(url: base, resolvingAgainstBaseURL: false)!
        c.path += "/" + endpoint.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        c.queryItems = query.isEmpty ? nil : query.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        return c.url!
    }
    public func owns(_ value: URL) -> Bool {
        value.scheme == "https" && value.host?.lowercased() == base.host?.lowercased() && (value.port ?? 443) == (base.port ?? 443) && value.user == nil && value.password == nil
    }
    public func streamURL(_ value: String, token: String) throws -> URL {
        guard !value.hasPrefix("//"), let input = URLComponents(string: value) else { throw SilvrError.untrustedStream }
        let resolved: URL?
        if input.scheme != nil { resolved = input.url }
        else {
            guard value.hasPrefix("/") else { throw SilvrError.untrustedStream }
            var c = URLComponents(url: base, resolvingAgainstBaseURL: false)!
            let root = c.path
            c.percentEncodedPath = (root.isEmpty || input.path.hasPrefix(root + "/") ? "" : c.percentEncodedPath) + input.percentEncodedPath
            c.percentEncodedQuery = input.percentEncodedQuery
            resolved = c.url
        }
        guard let resolved, owns(resolved), var c = URLComponents(url: resolved, resolvingAgainstBaseURL: false) else { throw SilvrError.untrustedStream }
        var items = c.queryItems ?? []
        items.removeAll { ["api_key","apikey"].contains($0.name.lowercased()) }
        items.append(URLQueryItem(name: "ApiKey", value: token))
        c.queryItems = items
        guard let url = c.url else { throw SilvrError.untrustedStream }
        return url
    }
}
public struct Session: Codable, Hashable, Sendable {
    public let server: ServerAddress
    public let token: String
    public let userID: String
    public let name: String
    public let deviceID: String
    public init(server: ServerAddress, token: String, userID: String, name: String, deviceID: String) {
        self.server = server; self.token = token; self.userID = userID; self.name = name; self.deviceID = deviceID
    }
}
public struct UserData: Codable, Hashable, Sendable {
    public let PlaybackPositionTicks: Int64?
    public let IsFavorite: Bool?
    public let Played: Bool?
}
public struct MediaItem: Codable, Identifiable, Hashable, Sendable {
    public let Id: String
    public let Name: String
    public let type: String?
    public let Overview: String?
    public let ProductionYear: Int?
    public let RunTimeTicks: Int64?
    public let UserData: UserData?
    public let SeriesName: String?
    public let IndexNumber: Int?
    public let ParentIndexNumber: Int?
    public let IsFolder: Bool?
    public let ImageTags: [String:String]?
    private enum CodingKeys: String, CodingKey {
        case Id, Name, Overview, ProductionYear, RunTimeTicks, UserData, SeriesName
        case IndexNumber, ParentIndexNumber, IsFolder, ImageTags
        case type = "Type"
    }
    public var id: String { Id }
    public var resumeTicks: Int64 { max(0, UserData?.PlaybackPositionTicks ?? 0) }
    public var progress: Double { guard let duration = RunTimeTicks, duration > 0 else { return 0 }; return min(1, Double(resumeTicks) / Double(duration)) }
    public var playable: Bool { ["Movie","Episode","Video","MusicVideo"].contains(type ?? "") }
    public var subtitle: String { [SeriesName, IndexNumber.map { "Episode \($0)" }, ProductionYear.map { String($0) }].compactMap { $0 }.joined(separator: " · ") }
}
public struct ItemPage: Codable, Sendable { public let Items: [MediaItem]; public let TotalRecordCount: Int? }
private struct LoginResult: Decodable {
    struct AuthenticatedUser: Decodable { let Id: String; let Name: String }
    let AccessToken: String; let User: AuthenticatedUser
}
public struct Playback: Sendable {
    public let url: URL
    public let mediaSourceID: String
    public let playSessionID: String
}
private struct PlaybackInfo: Decodable {
    struct Source: Decodable { let Id: String; let TranscodingUrl: String? }
    let MediaSources: [Source]?
    let PlaySessionId: String?
}
public struct PositionGuard: Sendable {
    public private(set) var ticks: Int64
    private var started = false
    public init(resume: Int64) { ticks = max(0,resume) }
    public mutating func record(seconds: Double, actuallyStarted: Bool) -> Int64 {
        started = started || actuallyStarted
        guard started, seconds.isFinite, seconds >= 0, seconds < Double(Int64.max) / 10_000_000 else { return ticks }
        ticks = Int64(seconds * 10_000_000)
        return ticks
    }
}
private final class SameOriginDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let address: ServerAddress
    init(_ address: ServerAddress) { self.address = address }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(request.url.map(address.owns) == true ? request : nil)
    }
}
public final class JellyfinAPI: @unchecked Sendable {
    public let address: ServerAddress
    public let session: Session?
    let device: String
    private let transport: URLSession
    public init(address: ServerAddress, session: Session? = nil, device: String, configuration: URLSessionConfiguration = .ephemeral) {
        self.address = address; self.session = session; self.device = device
        configuration.timeoutIntervalForRequest = 30
        transport = URLSession(configuration: configuration, delegate: SameOriginDelegate(address), delegateQueue: nil)
    }
    deinit { transport.finishTasksAndInvalidate() }
    private func auth() -> String {
        let safe: (String) -> String = { $0.replacingOccurrences(of: "\\", with: "").replacingOccurrences(of: "\"", with: "").replacingOccurrences(of: "\r", with: "").replacingOccurrences(of: "\n", with: "") }
        var header = "MediaBrowser Client=\"Silvrflix iOS\", Device=\"iPhone/iPad\", DeviceId=\"\(safe(device))\", Version=\"1.0.0\""
        if let token = session?.token { header += ", Token=\"\(safe(token))\"" }
        return header
    }
    private func data(_ path: String, query: [String:String] = [:], method: String = "GET", body: [String:Any]? = nil) async throws -> Data {
        var req = URLRequest(url: address.url(path, query: query))
        req.httpMethod = method
        req.setValue(auth(), forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let body { req.httpBody = try JSONSerialization.data(withJSONObject: body); req.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await transport.data(for: req)
        guard let response = response as? HTTPURLResponse else { throw SilvrError.invalidResponse }
        guard (200..<300).contains(response.statusCode) else { throw SilvrError.status(response.statusCode) }
        return data
    }
    private func get<T: Decodable>(_ type: T.Type, _ path: String, query: [String:String] = [:]) async throws -> T {
        try JSONDecoder().decode(type, from: await data(path, query: query))
    }
    private var user: String { session?.userID ?? "" }
    public func login(username: String, password: String) async throws -> Session {
        let result = try JSONDecoder().decode(LoginResult.self, from: await data("/Users/AuthenticateByName", method: "POST", body: ["Username":username,"Pw":password]))
        return Session(server: address, token: result.AccessToken, userID: result.User.Id, name: result.User.Name, deviceID: device)
    }
    public func libraries() async throws -> [MediaItem] { try await get(ItemPage.self, "/Users/\(user)/Views").Items }
    private let fields = "Overview,PrimaryImageAspectRatio,ParentId,MediaSources"
    public func items(parent: String? = nil, search: String? = nil, favorite: Bool = false, start: Int = 0) async throws -> ItemPage {
        var q = ["UserId":user,"Recursive":"true","IncludeItemTypes":"Movie,Series,Video","Limit":"60","StartIndex":String(start),"Fields":fields,"SortBy":"SortName","SortOrder":"Ascending"]
        if let parent { q["ParentId"] = parent }
        if let search { q["SearchTerm"] = search; q["IncludeItemTypes"] = "Movie,Series,Episode,Video" }
        if favorite { q["Filters"] = "IsFavorite"; q["IncludeItemTypes"] = "Movie,Series,Episode,Video" }
        return try await get(ItemPage.self,"/Items",query:q)
    }
    public func recent() async throws -> [MediaItem] {
        try await get(ItemPage.self,"/Items",query:["UserId":user,"Recursive":"true","IncludeItemTypes":"Movie,Series","SortBy":"DateCreated","SortOrder":"Descending","Limit":"24","Fields":fields]).Items
    }
    public func resume() async throws -> [MediaItem] { try await get(ItemPage.self,"/Users/\(user)/Items/Resume",query:["UserId":user,"Limit":"24","MediaTypes":"Video","Fields":fields]).Items }
    public func detail(_ id: String) async throws -> MediaItem { try await get(MediaItem.self,"/Users/\(user)/Items/\(id)") }
    public func seasons(_ id: String) async throws -> [MediaItem] { try await get(ItemPage.self,"/Shows/\(id)/Seasons",query:["UserId":user,"Fields":fields]).Items }
    public func episodes(_ series: String, season: String) async throws -> [MediaItem] { try await get(ItemPage.self,"/Shows/\(series)/Episodes",query:["UserId":user,"SeasonId":season,"Fields":fields]).Items }
    public func favorite(_ id: String, enabled: Bool) async throws { _ = try await data("/Users/\(user)/FavoriteItems/\(id)",method:enabled ? "POST":"DELETE") }
    public func image(_ id: String) async throws -> Data { try await data("/Items/\(id)/Images/Primary",query:["MaxWidth":"500","Quality":"85"]) }
    public func playback(_ id: String, bitrate: Int = 12_000_000) async throws -> Playback {
        guard let session else { throw SilvrError.noPlayback }
        let profile: [String:Any] = [
            "Name":"Silvrflix iOS HLS",
            "MaxStreamingBitrate":bitrate, "MaxStaticBitrate":bitrate,
            "DirectPlayProfiles": [],
            "TranscodingProfiles":[["Container":"ts","Type":"Video","VideoCodec":"h264","AudioCodec":"aac","Protocol":"hls","Context":"Streaming","MaxAudioChannels":"2","MinSegments":1,"BreakOnNonKeyFrames":true]],
            "SubtitleProfiles":[["Format":"vtt","Method":"Hls"],["Format":"srt","Method":"Encode"],["Format":"ass","Method":"Encode"]]
        ]
        let body: [String:Any] = ["UserId":user,"StartTimeTicks":0,"IsPlayback":true,"AutoOpenLiveStream":false,"EnableDirectPlay":false,"EnableDirectStream":false,"EnableTranscoding":true,"MaxStreamingBitrate":bitrate,"DeviceProfile":profile]
        let info = try JSONDecoder().decode(PlaybackInfo.self, from: await data("/Items/\(id)/PlaybackInfo",query:["UserId":user],method:"POST",body:body))
        guard let source = info.MediaSources?.first(where: { $0.TranscodingUrl != nil }),let stream = source.TranscodingUrl,let sid = info.PlaySessionId else { throw SilvrError.noPlayback }
        return Playback(url:try address.streamURL(stream, token:session.token),mediaSourceID:source.Id,playSessionID:sid)
    }
    public func report(_ operation: String, item: String, playback: Playback, ticks: Int64, paused: Bool) async throws {
        guard ["Playing","Playing/Progress","Playing/Stopped"].contains(operation) else { throw SilvrError.invalidResponse }
        _ = try await data("/Sessions/\(operation)",method:"POST", body:["ItemId":item,"MediaSourceId":playback.mediaSourceID,"PlaySessionId":playback.playSessionID,"PositionTicks":ticks,"IsPaused":paused,"CanSeek":true,"PlayMethod":"Transcode"])
    }
    public func logout() async throws { _ = try await data("/Sessions/Logout",method:"POST") }
}
