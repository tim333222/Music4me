import SwiftUI

@main
struct MyMusicMacApp: App {
    @StateObject private var hub = Hub()
    @StateObject private var player = Player()

    var body: some Scene {
        WindowGroup("MyMusic") {
            Group {
                if hub.isConfigured { MainView() } else { ConnectView() }
            }
            .environmentObject(hub).environmentObject(player)
            .frame(minWidth: 820, minHeight: 520)
            .task { await hub.sync() }
        }
    }
}

/** First start: connect to the MyMusic Hub on the NAS (same address and key as on the phone). */
struct ConnectView: View {
    @EnvironmentObject var hub: Hub
    @State private var url = ""
    @State private var key = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Mit deinem MyMusic Hub verbinden").font(.title2).bold()
            Text("IP-Adresse deines NAS und der Kopplungsschlüssel aus dem Protokoll des Hub-Containers.").foregroundStyle(.secondary)
            TextField("NAS-Adresse, z. B. 192.168.1.20", text: $url).textFieldStyle(.roundedBorder)
            SecureField("Kopplungsschlüssel", text: $key).textFieldStyle(.roundedBorder)
            Button("Verbinden") { hub.configure(url: url, key: key); Task { await hub.sync() } }
                .keyboardShortcut(.defaultAction).disabled(url.isEmpty || key.count < 16)
            Text(hub.status).foregroundStyle(.secondary)
        }.padding(32).frame(maxWidth: 520)
    }
}

enum SortOrder: String, CaseIterable, Identifiable {
    case added = "Zuletzt hinzugefügt", title = "A–Z", artist = "Künstler", album = "Album"
    var id: String { rawValue }
}

enum Place: Hashable { case songs, albums, artists, favorites, album(String), artist(String), playlist(String) }

struct Album: Identifiable, Hashable { let id: String; let name: String; let artist: String; let cover: Track? }

/** Sidebar like the Music app: songs, albums, artists, favourites, playlists from the phone. */
struct MainView: View {
    @EnvironmentObject var hub: Hub
    @State private var place: Place? = .songs
    var body: some View {
        NavigationSplitView {
            List(selection: $place) {
                Section("Bibliothek") {
                    Label("Alle Titel", systemImage: "music.note").tag(Place.songs)
                    Label("Alben", systemImage: "square.stack").tag(Place.albums)
                    Label("Künstler", systemImage: "music.mic").tag(Place.artists)
                    Label("Favoriten", systemImage: "heart").tag(Place.favorites)
                }
                if !hub.playlists.isEmpty {
                    Section("Playlists") {
                        ForEach(hub.playlists.sorted { $0.value.name < $1.value.name }, id: \.key) { id, p in
                            Label(p.name, systemImage: "music.note.list").tag(Place.playlist(id))
                        }
                    }
                }
            }.navigationSplitViewColumnWidth(min: 180, ideal: 210)
        } detail: {
            switch place ?? .songs {
            case .songs: LibraryView(source: hub.tracks, title: "Alle Titel")
            case .favorites: LibraryView(source: hub.tracks.filter(\.starred), title: "Favoriten")
            case .albums: AlbumsView(place: $place)
            case .artists: ArtistsView(place: $place)
            case .album(let key): LibraryView(source: hub.tracks.filter { "\($0.albumArtist ?? $0.artist)\u{0}\($0.album)" == key }
                .sorted { (($0.disc ?? 1), ($0.track ?? 0)) < (($1.disc ?? 1), ($1.track ?? 0)) }, title: key.components(separatedBy: "\u{0}").last ?? "", keepOrder: true)
            case .artist(let name): LibraryView(source: hub.tracks.filter { $0.artist == name || $0.albumArtist == name }, title: name)
            case .playlist(let id):
                let p = hub.playlists[id]
                let byId = Dictionary(uniqueKeysWithValues: hub.tracks.map { ($0.id, $0) })
                LibraryView(source: (p?.tracks ?? []).compactMap { byId[$0] }, title: p?.name ?? "Playlist", keepOrder: true)
            }
        }
    }
}

struct AlbumsView: View {
    @EnvironmentObject var hub: Hub
    @Binding var place: Place?
    var body: some View {
        let albums = Dictionary(grouping: hub.tracks) { "\($0.albumArtist ?? $0.artist)\u{0}\($0.album)" }
            .map { key, ts in Album(id: key, name: ts[0].album, artist: ts[0].albumArtist ?? ts[0].artist, cover: ts.first { $0.cover == true }) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 18)], spacing: 18) {
                ForEach(albums) { a in
                    VStack(alignment: .leading, spacing: 4) {
                        AsyncImage(url: a.cover.flatMap(hub.coverURL)) { img in img.resizable().scaledToFill() } placeholder: { Color.secondary.opacity(0.15) }
                            .frame(width: 150, height: 150).clipShape(RoundedRectangle(cornerRadius: 8))
                        Text(a.name).bold().lineLimit(1)
                        Text(a.artist).foregroundStyle(.secondary).lineLimit(1)
                    }.frame(width: 150).onTapGesture { place = .album(a.id) }
                }
            }.padding(20)
        }.navigationTitle("Alben · \(albums.count)")
    }
}

struct ArtistsView: View {
    @EnvironmentObject var hub: Hub
    @Binding var place: Place?
    var body: some View {
        let artists = Set(hub.tracks.map { $0.albumArtist ?? $0.artist }).filter { !$0.isEmpty }.sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }
        List(artists, id: \.self) { a in Text(a).onTapGesture { place = .artist(a) } }.navigationTitle("Künstler · \(artists.count)")
    }
}

struct LibraryView: View {
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var player: Player
    let source: [Track]
    var title: String = "MyMusic"
    var keepOrder: Bool = false
    @State private var search = ""
    @State private var sort: SortOrder = .added
    @State private var onlyFavorites = false
    @State private var selection = Set<Track.ID>()

    private var shown: [Track] {
        let q = search.lowercased()
        let list = source.filter { t in
            (!onlyFavorites || t.starred) && (q.isEmpty || t.title.lowercased().contains(q) || t.artist.lowercased().contains(q) || t.album.lowercased().contains(q))
        }
        if keepOrder && sort == .added { return list }
        switch sort {
        case .added: return list.sorted { ($0.mtime ?? 0) > ($1.mtime ?? 0) }
        case .title: return list.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        case .artist: return list.sorted { ($0.artist.lowercased(), $0.album.lowercased(), $0.disc ?? 1, $0.track ?? 0) < ($1.artist.lowercased(), $1.album.lowercased(), $1.disc ?? 1, $1.track ?? 0) }
        case .album: return list.sorted { ($0.album.lowercased(), $0.disc ?? 1, $0.track ?? 0) < ($1.album.lowercased(), $1.disc ?? 1, $1.track ?? 0) }
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Picker("Sortierung", selection: $sort) { ForEach(SortOrder.allCases) { Text($0.rawValue).tag($0) } }.frame(width: 260)
                Toggle("Nur ♥", isOn: $onlyFavorites).toggleStyle(.button)
                Spacer()
                Text(hub.status).foregroundStyle(.secondary).font(.caption)
                Button { Task { await hub.sync() } } label: { Image(systemName: "arrow.clockwise") }.help("Mit dem Hub synchronisieren")
            }.padding(10)
            let list = shown
            Table(list, selection: $selection) {
                TableColumn("") { t in
                    AsyncImage(url: hub.coverURL(t)) { img in img.resizable().scaledToFill() } placeholder: { Color.secondary.opacity(0.15) }
                        .frame(width: 32, height: 32).clipShape(RoundedRectangle(cornerRadius: 4))
                }.width(40)
                TableColumn("Titel") { t in Text(t.title).fontWeight(player.current?.id == t.id ? .bold : .regular) }
                TableColumn("Künstler", value: \.artist)
                TableColumn("Album", value: \.album)
                TableColumn("♥") { t in Button(t.starred ? "♥" : "♡") { hub.toggleStar(t) }.buttonStyle(.plain) }.width(30)
            }
            .contextMenu(forSelectionType: Track.ID.self) { _ in } primaryAction: { ids in
                if let id = ids.first, let i = list.firstIndex(where: { $0.id == id }) { player.play(list, at: i, hub: hub) }
            }
            NowPlayingBar()
        }
        .searchable(text: $search, prompt: "Titel, Künstler, Album")
        .navigationTitle("\(title) · \(source.count) Titel")
    }
}

struct NowPlayingBar: View {
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var player: Player
    var body: some View {
        HStack(spacing: 14) {
            if let t = player.current {
                AsyncImage(url: hub.coverURL(t)) { img in img.resizable().scaledToFill() } placeholder: { Color.secondary.opacity(0.15) }
                    .frame(width: 44, height: 44).clipShape(RoundedRectangle(cornerRadius: 6))
                VStack(alignment: .leading) { Text(t.title).bold().lineLimit(1); Text(t.artist).foregroundStyle(.secondary).lineLimit(1) }.frame(width: 220, alignment: .leading)
            } else { Text("Doppelklick auf einen Titel zum Abspielen").foregroundStyle(.secondary) }
            Button { player.previous() } label: { Image(systemName: "backward.fill") }
            Button { player.toggle() } label: { Image(systemName: player.isPlaying ? "pause.fill" : "play.fill") }.keyboardShortcut(.space, modifiers: [])
            Button { player.next() } label: { Image(systemName: "forward.fill") }
            Slider(value: Binding(get: { player.position }, set: { player.seek($0) }), in: 0...max(player.duration, 1))
        }
        .buttonStyle(.borderless).padding(12).background(.bar)
    }
}
