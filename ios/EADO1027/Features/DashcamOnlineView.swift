import AVKit
import Combine
import SwiftUI

struct DashcamOnlineView: View {
    private enum PlaybackState { case idle, loading, ready, failed }

    private static let demoURL = URL(string:
        "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8"
    )!

    @Environment(\.dismiss) private var dismiss
    @FocusState private var editingURL: Bool
    @State private var address = ""
    @State private var player: AVPlayer?
    @State private var playbackState: PlaybackState = .idle
    @State private var sourceLabel = ""
    @State private var addressError = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    preview
                } footer: {
                    if playbackState == .failed {
                        Label("无法播放。请检查网络，或确认链接可直接播放且未过期。", systemImage: "exclamationmark.circle")
                    } else if !sourceLabel.isEmpty {
                        Text(sourceLabel)
                    }
                }
                Section {
                    Button {
                        load(Self.demoURL, title: "Apple 公开 HLS 样片 · 非实车录像", muted: true)
                    } label: {
                        Label("加载线上示例", systemImage: "play.circle.fill")
                    }
                } footer: {
                    Text("从网络读取并播放公开样片，不导入文件，也不向车辆发请求。")
                }
                Section {
                    TextField("HTTPS 播放地址", text: $address, axis: .vertical)
                        .lineLimit(1...3)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($editingURL)
                        .onChange(of: address) { addressError = false }
                    Button("在线播放链接", action: playAddress)
                        .disabled(address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    if addressError {
                        Text("请输入有效的 HTTPS 视频地址。")
                            .font(.footnote)
                            .foregroundStyle(.red)
                    }
                } header: {
                    Text("测试视频地址")
                } footer: {
                    Text("可测试你有权访问的 HLS 或 MP4 直链。本试用未接入长安云盘账号，链接不保存在 App。")
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("行车记录仪")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
        .onDisappear(perform: stop)
    }

    private var preview: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 12).fill(.black)
            if let player, let item = player.currentItem {
                VideoPlayer(player: player)
                    .onReceive(item.publisher(for: \.status, options: [.initial, .new]).receive(on: RunLoop.main)) { status in
                        guard self.player?.currentItem === item else { return }
                        switch status {
                        case .readyToPlay: playbackState = .ready
                        case .failed: playbackState = .failed
                        default: break
                        }
                    }
                    .onReceive(NotificationCenter.default.publisher(for: .AVPlayerItemFailedToPlayToEndTime, object: item)
                        .receive(on: RunLoop.main)) { _ in
                        if self.player?.currentItem === item { playbackState = .failed }
                    }
            }
            switch playbackState {
            case .idle:
                VStack(spacing: 8) {
                    Image(systemName: "video").font(.title2)
                    Text("在线视频预览").font(.subheadline.weight(.medium))
                }
                .foregroundStyle(.white)
            case .loading:
                ProgressView("正在读取线上视频…")
                    .tint(.white)
                    .foregroundStyle(.white)
                    .allowsHitTesting(false)
            case .failed:
                Image(systemName: "exclamationmark.triangle")
                    .font(.title2)
                    .foregroundStyle(.white)
                    .accessibilityHidden(true)
            case .ready:
                EmptyView()
            }
        }
        .aspectRatio(16.0 / 9.0, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .listRowInsets(EdgeInsets(top: 8, leading: 8, bottom: 8, trailing: 8))
    }

    private func playAddress() {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parts = URLComponents(string: trimmed),
              parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, let url = parts.url else {
            addressError = true
            return
        }
        load(url, title: "自定义线上视频", muted: false)
    }

    private func load(_ url: URL, title: String, muted: Bool) {
        editingURL = false
        stop()
        sourceLabel = title
        playbackState = .loading
        let newPlayer = AVPlayer(playerItem: AVPlayerItem(url: url))
        newPlayer.isMuted = muted
        player = newPlayer
        newPlayer.play()
    }

    private func stop() {
        player?.pause()
        player?.replaceCurrentItem(with: nil)
        player = nil
        playbackState = .idle
        sourceLabel = ""
    }
}
