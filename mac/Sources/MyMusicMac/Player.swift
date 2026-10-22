import AVFoundation
import Foundation
import MediaPlayer

/** Plays songs straight from the hub (AVPlayer: MP3, AAC/M4A, FLAC, WAV …). */
@MainActor
final class Player: ObservableObject {
    @Published var current: Track?
    @Published var isPlaying = false
    @Published var position: Double = 0
    @Published var duration: Double = 0

    private let player = AVPlayer()
    private var queue: [Track] = []
    private var index = 0
    private var observer: Any?
    private weak var hub: Hub?

    init() {
        observer = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] t in
            Task { @MainActor in
                guard let self else { return }
                self.position = t.seconds
                if let d = self.player.currentItem?.duration.seconds, d.isFinite { self.duration = d }
            }
        }
        NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.next() }
        }
        // Media keys, headphones and the Control Center control MyMusic.
        let rc = MPRemoteCommandCenter.shared()
        rc.togglePlayPauseCommand.addTarget { [weak self] _ in Task { @MainActor in self?.toggle() }; return .success }
        rc.playCommand.addTarget { [weak self] _ in Task { @MainActor in if self?.isPlaying == false { self?.toggle() } }; return .success }
        rc.pauseCommand.addTarget { [weak self] _ in Task { @MainActor in if self?.isPlaying == true { self?.toggle() } }; return .success }
        rc.nextTrackCommand.addTarget { [weak self] _ in Task { @MainActor in self?.next() }; return .success }
        rc.previousTrackCommand.addTarget { [weak self] _ in Task { @MainActor in self?.previous() }; return .success }
    }

    func play(_ list: [Track], at i: Int, hub: Hub) {
        self.hub = hub; queue = list; index = i; start()
    }

    private func start() {
        guard queue.indices.contains(index), let hub, let url = hub.streamURL(queue[index]) else { return }
        current = queue[index]
        player.replaceCurrentItem(with: AVPlayerItem(url: url))
        player.play(); isPlaying = true
        let t = queue[index]
        MPNowPlayingInfoCenter.default().nowPlayingInfo = [MPMediaItemPropertyTitle: t.title, MPMediaItemPropertyArtist: t.artist,
                                                          MPMediaItemPropertyAlbumTitle: t.album, MPMediaItemPropertyPlaybackDuration: Double(t.duration ?? 0)]
        MPNowPlayingInfoCenter.default().playbackState = .playing
    }

    func toggle() {
        if isPlaying { player.pause() } else { player.play() }
        isPlaying.toggle()
        MPNowPlayingInfoCenter.default().playbackState = isPlaying ? .playing : .paused
    }
    func next() { if index + 1 < queue.count { index += 1; start() } else { isPlaying = false } }
    func previous() { if position > 3 { seek(0) } else if index > 0 { index -= 1; start() } }
    func seek(_ s: Double) { player.seek(to: CMTime(seconds: s, preferredTimescale: 600)) }
}
