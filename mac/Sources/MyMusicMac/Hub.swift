import Foundation

/** One song as the hub describes it (the "track" records of the home sync). */
struct Track: Codable, Identifiable, Hashable {
    let id: String
    var path: String
    var title: String
    var artist: String
    var album: String
    var albumArtist: String?
    var track: Int?
    var disc: Int?
    var year: Int?
    var genre: String?
    var duration: Int?
    var cover: Bool?
    var mtime: Int64?
    var starred: Bool = false

    enum CodingKeys: String, CodingKey { case id, path, title, artist, album, albumArtist, track, disc, year, genre, duration, cover, mtime, starred }
    init(from d: Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        path = try c.decodeIfPresent(String.self, forKey: .path) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        artist = try c.decodeIfPresent(String.self, forKey: .artist) ?? ""
        album = try c.decodeIfPresent(String.self, forKey: .album) ?? ""
        albumArtist = try c.decodeIfPresent(String.self, forKey: .albumArtist)
        track = try c.decodeIfPresent(Int.self, forKey: .track)
        disc = try c.decodeIfPresent(Int.self, forKey: .disc)
        year = try c.decodeIfPresent(Int.self, forKey: .year)
        genre = try c.decodeIfPresent(String.self, forKey: .genre)
        duration = try c.decodeIfPresent(Int.self, forKey: .duration)
        cover = try c.decodeIfPresent(Bool.self, forKey: .cover)
        mtime = try c.decodeIfPresent(Int64.self, forKey: .mtime)
        starred = try c.decodeIfPresent(Bool.self, forKey: .starred) ?? false
    }
}

/** Talks to the MyMusic Hub: the same sync protocol as the Android app. */
@MainActor
final class Hub: ObservableObject {
    @Published var tracks: [Track] = []
    /** Playlists from the home sync (same as on the phone): id → (name, song IDs). */
    @Published var playlists: [String: Playlist] = [:]
    struct Playlist: Codable, Hashable { var name: String; var tracks: [String] }
    @Published var status = ""
    @Published var url: String = UserDefaults.standard.string(forKey: "hubURL") ?? ""
    @Published var key: String = UserDefaults.standard.string(forKey: "hubKey") ?? ""

    private var since: Int64 = Int64(UserDefaults.standard.integer(forKey: "hubSeq"))
    private var pending: [[String: Any]] = []
    private let deviceId: String = {
        if let id = UserDefaults.standard.string(forKey: "deviceId") { return id }
        let id = "mac-" + UUID().uuidString
        UserDefaults.standard.set(id, forKey: "deviceId")
        return id
    }()
    private let store: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("MyMusic", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("library.json")
    }()

    private var playlistStore: URL { store.deletingLastPathComponent().appendingPathComponent("playlists.json") }

    var isConfigured: Bool { !url.isEmpty && key.count >= 16 }

    init() {
        if let data = try? Data(contentsOf: store), let saved = try? JSONDecoder().decode([Track].self, from: data) { tracks = saved }
        if let data = try? Data(contentsOf: playlistStore), let saved = try? JSONDecoder().decode([String: Playlist].self, from: data) { playlists = saved }
    }

    func configure(url raw: String, key: String) {
        var u = raw.trimmingCharacters(in: .whitespaces)
        if !u.contains("://") { u = "http://" + u }
        if u.range(of: ":\\d+$", options: .regularExpression) == nil { u += ":8723" }
        url = u; self.key = key.trimmingCharacters(in: .whitespaces)
        UserDefaults.standard.set(url, forKey: "hubURL"); UserDefaults.standard.set(self.key, forKey: "hubKey")
    }

    private var enc: String { key.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? key }
    func streamURL(_ t: Track) -> URL? { URL(string: "\(url)/api/v1/stream?id=\(t.id)&key=\(enc)") }
    func coverURL(_ t: Track) -> URL? { t.cover == true ? URL(string: "\(url)/api/v1/cover?id=\(t.id)&key=\(enc)") : nil }

    /** ♥ on the Mac: changes here, sent with the next sync (every device gets it). */
    func toggleStar(_ t: Track) {
        guard let i = tracks.firstIndex(where: { $0.id == t.id }) else { return }
        tracks[i].starred.toggle()
        var change: [String: Any] = ["c": "star", "id": t.id, "t": Int64(Date().timeIntervalSince1970 * 1000)]
        if tracks[i].starred { change["d"] = "1" } else { change["d"] = NSNull() }
        pending.append(change)
        Task { await sync() }
    }

    /** Sends what's pending, fetches what's new (in pages), keeps the library on disk. */
    func sync() async {
        guard isConfigured, let endpoint = URL(string: "\(url)/api/v1/sync") else { return }
        status = "Synchronisiere …"
        var byId = Dictionary(uniqueKeysWithValues: tracks.map { ($0.id, $0) })
        var stars: [String: Bool] = [:]
        do {
            while true {
                var req = URLRequest(url: endpoint)
                req.httpMethod = "POST"
                req.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
                req.setValue("application/json", forHTTPHeaderField: "Content-Type")
                let sending = pending
                req.httpBody = try JSONSerialization.data(withJSONObject: ["deviceId": deviceId, "since": since, "changes": sending])
                let (data, response) = try await URLSession.shared.data(for: req)
                let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                if code == 401 { status = "Kopplungsschlüssel stimmt nicht"; return }
                guard code == 200, let o = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { status = "Hub antwortet mit HTTP \(code)"; return }
                pending.removeFirst(min(sending.count, pending.count))
                for c in (o["changes"] as? [[String: Any]]) ?? [] {
                    guard let col = c["c"] as? String, let id = c["id"] as? String else { continue }
                    let d = c["d"] as? String
                    switch col {
                    case "track":
                        if let d, let t = try? JSONDecoder().decode(Track.self, from: Data(d.utf8)) { var n = t; n.starred = byId[id]?.starred ?? false; byId[id] = n } else { byId[id] = nil }
                    case "star": stars[id] = d != nil
                    case "meta":
                        if let d, let m = try? JSONSerialization.jsonObject(with: Data(d.utf8)) as? [String: Any], var t = byId[id] {
                            if let v = m["title"] as? String, !v.isEmpty { t.title = v }
                            if let v = m["artist"] as? String, !v.isEmpty { t.artist = v }
                            if let v = m["album"] as? String, !v.isEmpty { t.album = v }
                            if let v = m["year"] as? Int, v > 0 { t.year = v }
                            byId[id] = t
                        }
                    case "deleted": byId[id] = nil
                    case "playlist":
                        if let d, let o = try? JSONSerialization.jsonObject(with: Data(d.utf8)) as? [String: Any] {
                            playlists[id] = Playlist(name: o["name"] as? String ?? "Playlist", tracks: o["tracks"] as? [String] ?? [])
                        } else { playlists[id] = nil }
                    default: break
                    }
                }
                since = (o["seq"] as? NSNumber)?.int64Value ?? since
                if !((o["more"] as? Bool) ?? false) && pending.isEmpty { break }
            }
            for (id, s) in stars { byId[id]?.starred = s }
            UserDefaults.standard.set(since, forKey: "hubSeq")
            tracks = Array(byId.values)
            if let data = try? JSONEncoder().encode(tracks) { try? data.write(to: store) }
            if let data = try? JSONEncoder().encode(playlists) { try? data.write(to: playlistStore) }
            status = "Synchronisiert ✓ · \(tracks.count) Titel"
        } catch {
            status = "Hub nicht erreichbar – bist du im Heimnetz? (\(error.localizedDescription))"
        }
    }
}
