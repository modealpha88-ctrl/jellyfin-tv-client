import SwiftUI
import AVKit
#if canImport(SilvrCore)
import SilvrCore
#endif

@MainActor final class PlaybackController: ObservableObject {
    @Published var player: AVPlayer?
    @Published var error: String?
    @Published var busy = true
    private let api:JellyfinAPI
    private let item:MediaItem
    private var playing:Playback?
    private var observer:Any?
    private var status:NSKeyValueObservation?
    private var ready=false
    private var started=false
    private var stopped=false
    private var position:PositionGuard
    private var lastReport=Date.distantPast
    private var reporting:Task<Void,Never>?
    init(api:JellyfinAPI,item:MediaItem) {self.api=api;self.item=item;position=PositionGuard(resume:item.resumeTicks)}
    func start(bitrate:Int) async {
        guard !stopped && player == nil else{return}
        do {
            let info=try await api.playback(item.id,bitrate:bitrate)
            guard !Task.isCancelled && !stopped else{return}
            playing=info
            let av=AVPlayer(url:info.url)
            player=av
            status=av.currentItem?.observe(\.status,options:[.initial,.new]) { [weak self] _,_ in Task { @MainActor in self?.checkStatus() } }
            observer=av.addPeriodicTimeObserver(forInterval:CMTime(seconds:1,preferredTimescale:600),queue:.main){[weak self] _ in Task{ @MainActor in self?.tick() }}
        } catch { self.error=error.localizedDescription;busy=false }
    }
    private func checkStatus() {
        guard !stopped,let player,let current=player.currentItem else{return}
        if current.status == .failed {
            error="Native playback could not start. Try Silvrflix Web."
            busy=false;return
        }
        guard current.status == .readyToPlay,!ready else{return}
        ready=true
        Task { @MainActor in
            if item.resumeTicks>0 {
                let seconds=Double(item.resumeTicks)/10_000_000
                let duration=current.duration.seconds
                let target=duration.isFinite ? min(seconds,max(0,duration-1)):seconds
                let sought = await player.seek(to:CMTime(seconds:target,preferredTimescale:600))
                guard sought else { error="Resume position could not be restored. Try Silvrflix Web.";busy=false;return }
            }
            guard !stopped else{return}
            player.play();busy=false
        }
    }
    private func tick() {
        guard !stopped,ready,let player,let playing else{return}
        let now=Date()
        let active=player.timeControlStatus == .playing
        if active && !started {
            started=true
            let ticks=position.record(seconds:player.currentTime().seconds,actuallyStarted:true)
            lastReport=now
            enqueue("Playing",playback:playing,ticks:ticks,paused:false)
        } else if started {
            let ticks=position.record(seconds:player.currentTime().seconds,actuallyStarted:false)
            if now.timeIntervalSince(lastReport)>=10 {
                lastReport=now
                enqueue("Playing/Progress",playback:playing,ticks:ticks,paused:!active)
            }
        }
    }
    private func enqueue(_ operation:String,playback:Playback,ticks:Int64,paused:Bool) {
        let previous=reporting
        let api=self.api,id=item.id
        reporting=Task { await previous?.value;try? await api.report(operation,item:id,playback:playback,ticks:ticks,paused:paused) }
    }
    func stop() {
        guard !stopped else{return}
        stopped=true
        if let player {
            if started,let playing {
                let ticks=position.record(seconds:player.currentTime().seconds,actuallyStarted:false)
                enqueue("Playing/Stopped",playback:playing,ticks:ticks,paused:true)
            }
            if let observer{player.removeTimeObserver(observer)}
            player.pause()
        }
        status?.invalidate();observer=nil;status=nil;player=nil
    }
}

struct NativePlayer:View {
    let api:JellyfinAPI;let item:MediaItem
    @StateObject private var controller:PlaybackController
    @AppStorage("streamBitrate") private var bitrate=12_000_000
    @Environment(\.dismiss) private var dismiss
    @State private var web=false
    init(api:JellyfinAPI,item:MediaItem){self.api=api;self.item=item;_controller=StateObject(wrappedValue:PlaybackController(api:api,item:item))}
    var body:some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player=controller.player { PlayerView(player:player).ignoresSafeArea(edges:.bottom) }
            if controller.busy { ProgressView("Preparing playback…").padding().background(.ultraThinMaterial,in:RoundedRectangle(cornerRadius:12)) }
            if let error=controller.error {
                VStack(spacing:15){Text(error).multilineTextAlignment(.center);Button("Open Silvrflix Web"){controller.stop();web=true}.buttonStyle(.borderedProminent)}.padding()
            }
            VStack { HStack { Button { controller.stop();dismiss() } label:{Image(systemName:"xmark").font(.headline).padding(12).background(.ultraThinMaterial,in:Circle())}.accessibilityLabel("Close player");Spacer() };Spacer() }.padding()
        }.task{await controller.start(bitrate:bitrate)}.onDisappear{controller.stop()}.sheet(isPresented:$web){PluginBrowser(api:api,itemID:item.id)}
    }
}
struct PlayerView:UIViewControllerRepresentable {
    let player:AVPlayer
    func makeUIViewController(context:Context)->AVPlayerViewController {let c=AVPlayerViewController();c.player=player;c.showsPlaybackControls=true;c.allowsPictureInPicturePlayback=true;return c}
    func updateUIViewController(_ controller:AVPlayerViewController,context:Context){if controller.player !== player{controller.player=player}}
}
