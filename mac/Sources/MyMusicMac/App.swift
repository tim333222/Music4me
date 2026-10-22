import SwiftUI

@main
struct MyMusicMacApp: App {
    @StateObject private var hub = Hub()
    @StateObject private var player = Player()

    var body: some Scene {
        WindowGroup("MyMusic") {
            Group {
                if hub.isConfigured { LibraryView() } else { ConnectView() }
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

struct LibraryView: View {
    @EnvironmentObject var hub: Hub
    @EnvironmentObject var player: Player
    @State private var search = ""
    @State private var sort: SortOrder = .added
    @State private var onlyFavorites = false
    @State private var selection = Set<Track.ID>()

    private var shown: [Track] {
        let q = search.lowercased()
        let list = hub.tracks.filter { t in
            (!onlyFavorites || t.starred) && (q.isEmpty || t.title.lowercased().contains(q) || t.artist.lowercased().contains(q) || t.album.lowercased().contains(q))
        }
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
        .navigationTitle("MyMusic · \(hub.tracks.count) Titel")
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
