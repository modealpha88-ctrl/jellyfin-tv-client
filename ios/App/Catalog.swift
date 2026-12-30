import SwiftUI
#if canImport(SilvrCore)
import SilvrCore
#endif

struct Poster: View {
    let api: JellyfinAPI; let item: MediaItem
    @State private var picture: UIImage?
    var body: some View {
        ZStack {
            Palette.card
            if let picture { Image(uiImage:picture).resizable().scaledToFill() }
            else { Image(systemName:"film").font(.largeTitle).foregroundStyle(.secondary) }
        }.aspectRatio(2/3,contentMode:.fit).clipped().clipShape(RoundedRectangle(cornerRadius:10))
        .task(id:item.id) {
            picture = nil
            if let data = try? await api.image(item.id), !Task.isCancelled { picture = UIImage(data:data) }
        }
        .accessibilityHidden(true)
    }
}
struct PosterCard: View {
    let api:JellyfinAPI; let item:MediaItem
    var body: some View {
        NavigationLink { DetailScreen(api:api,initial:item) } label: {
            VStack(alignment:.leading,spacing:6) {
                Poster(api:api,item:item)
                if item.progress > 0 { ProgressView(value:item.progress).tint(Palette.accent) }
                Text(item.Name).font(.subheadline.weight(.semibold)).lineLimit(2)
                if !item.subtitle.isEmpty { Text(item.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }.frame(maxWidth:.infinity,alignment:.leading)
        }.buttonStyle(.plain)
    }
}
struct ErrorPanel: View {
    let text:String; let retry:()->Void
    var body: some View {
        VStack(spacing:10) { Image(systemName:"exclamationmark.triangle").font(.title); Text(text).multilineTextAlignment(.center); Button("Retry",action:retry).buttonStyle(.bordered) }.padding()
    }
}
struct HomeScreen: View {
    let api:JellyfinAPI
    @State private var resume:[MediaItem] = []
    @State private var recent:[MediaItem] = []
    @State private var error:String?
    @State private var loading = true
    @State private var plugin = false
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:24) {
                VStack(alignment:.leading,spacing:8) {
                    Text("Welcome back\(api.session.map { ", " + $0.name } ?? "")").font(.title2.bold())
                    Text("Pick up where you left off.").foregroundStyle(.secondary)
                }.padding(.horizontal)
                if loading { ProgressView().frame(maxWidth:.infinity) }
                if let error { ErrorPanel(text:error){ Task { await load() } } }
                if !resume.isEmpty { shelf("Continue Watching",items:resume) }
                if !recent.isEmpty { shelf("Recently Added",items:recent) }
                Button { plugin = true } label: {
                    HStack { Image(systemName:"play.rectangle.on.rectangle").font(.title2); VStack(alignment:.leading){ Text("Silvrflix Web").bold(); Text("Anime Hub · MegaPlay · SyncPlay · subtitles").font(.caption).foregroundStyle(.secondary) }; Spacer(); Image(systemName:"chevron.right") }.padding().background(Palette.card,in:RoundedRectangle(cornerRadius:15))
                }.buttonStyle(.plain).padding(.horizontal)
            }.padding(.vertical)
        }.background(Palette.navy).navigationTitle("Silvrflix").refreshable { await load() }.task { await load() }.sheet(isPresented:$plugin) { PluginBrowser(api:api) }
    }
    private func shelf(_ title:String,items:[MediaItem])->some View {
        VStack(alignment:.leading,spacing:11) {
            Text(title).font(.title3.bold()).padding(.horizontal)
            ScrollView(.horizontal,showsIndicators:false) {
                LazyHStack(alignment:.top,spacing:14) { ForEach(items) { item in PosterCard(api:api,item:item).frame(width:132) } }.padding(.horizontal)
            }
        }
    }
    private func load() async {
        loading = true; error = nil
        defer { loading = false }
        async let r = api.resume()
        async let l = api.recent()
        do { resume = try await r; recent = try await l }
        catch { if !Task.isCancelled { self.error = error.localizedDescription } }
    }
}
struct LibrariesScreen: View {
    let api:JellyfinAPI
    @State private var items:[MediaItem]=[]
    @State private var error:String?
    @State private var loading=true
    var body: some View {
        List {
            if loading { ProgressView() }
            if let error { ErrorPanel(text:error){ Task { await load() } } }
            ForEach(items) { item in NavigationLink { CollectionScreen(api:api,title:item.Name,parent:item.id) } label:{ Label(item.Name,systemImage:"folder.fill").padding(.vertical,12) } }
        }.scrollContentBackground(.hidden).background(Palette.navy).navigationTitle("Library").refreshable { await load() }.task { await load() }
    }
    private func load() async { loading=true;error=nil;defer{loading=false};do { items=try await api.libraries() } catch { self.error=error.localizedDescription } }
}
struct CollectionScreen: View {
    let api:JellyfinAPI; let title:String
    var parent:String?=nil; var favorite=false
    @State private var items:[MediaItem]=[]
    @State private var error:String?
    @State private var loading=false
    @State private var next=false
    var body: some View {
        ScrollView {
            VStack(spacing:16) {
                LazyVGrid(columns:[GridItem(.adaptive(minimum:115),spacing:14)],spacing:18) { ForEach(items) { PosterCard(api:api,item:$0) } }
                if loading { ProgressView() }
                if let error { ErrorPanel(text:error){ Task { await load(reset:items.isEmpty) } } }
                if next && !loading { Button("Load more"){ Task{await load(reset:false)} }.buttonStyle(.bordered) }
                if items.isEmpty && !loading && error == nil { Text("Nothing here yet.").foregroundStyle(.secondary).padding() }
            }.padding()
        }.background(Palette.navy).navigationTitle(title).refreshable { await load(reset:true) }.task { await load(reset:true) }
    }
    private func load(reset:Bool) async {
        guard !loading else{return}
        loading=true;error=nil;defer{loading=false}
        do {
            let page = try await api.items(parent:parent,favorite:favorite,start:reset ? 0:items.count)
            if reset {items=page.Items} else { let existing=Set(items.map(\.id));items += page.Items.filter{ !existing.contains($0.id) } }
            next = !page.Items.isEmpty && items.count < (page.TotalRecordCount ?? (page.Items.count == 60 ? items.count+1:items.count))
        }catch{self.error=error.localizedDescription}
    }
}
struct SearchScreen: View {
    let api:JellyfinAPI
    @State private var term=""
    @State private var results:[MediaItem]=[]
    @State private var loading=false
    @State private var error:String?
    @State private var plugin=false
    var body: some View {
        ScrollView {
            VStack(spacing:16) {
                if loading { ProgressView() }
                if let error { Text(error).foregroundStyle(.secondary) }
                if term.isEmpty { Text("Search your movies, series and episodes.").foregroundStyle(.secondary).padding() }
                LazyVGrid(columns:[GridItem(.adaptive(minimum:115),spacing:14)],spacing:18) { ForEach(results){ PosterCard(api:api,item:$0) } }
                if !term.isEmpty && !loading && results.isEmpty { Text("No library results.").foregroundStyle(.secondary) }
                Button("Open Silvrflix web search"){plugin=true}.buttonStyle(.bordered)
            }.padding()
        }.background(Palette.navy).navigationTitle("Search").searchable(text:$term,prompt:"Movies, series, episodes")
        .task(id:term) {
            let input=term.trimmingCharacters(in:.whitespacesAndNewlines)
            results=[];error=nil;loading=false
            guard input.count>1 else{return}
            loading=true
            do { try await Task.sleep(nanoseconds:350_000_000);let page=try await api.items(search:input);guard !Task.isCancelled else{return};results=page.Items;loading=false }
            catch { if !Task.isCancelled { self.error=error.localizedDescription;loading=false } }
        }.sheet(isPresented:$plugin){PluginBrowser(api:api)}
    }
}
struct DetailScreen: View {
    let api:JellyfinAPI; let initial:MediaItem
    @State private var item: MediaItem?
    @State private var children:[MediaItem]=[]
    @State private var error:String?
    @State private var play:MediaItem?
    @State private var web=false
    @State private var favoriteBusy=false
    var shown: MediaItem { item ?? initial }
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:18) {
                HStack(alignment:.top,spacing:16) {
                    Poster(api:api,item:shown).frame(width:124)
                    VStack(alignment:.leading,spacing:10) {
                        Text(shown.Name).font(.title2.bold())
                        Text(shown.subtitle).foregroundStyle(.secondary)
                        if shown.playable {
                            Button { play=shown } label: { Label(shown.resumeTicks>0 ? "Resume":"Play",systemImage:"play.fill").frame(maxWidth:.infinity) }.buttonStyle(.borderedProminent)
                            if shown.progress>0 { ProgressView(value:shown.progress) }
                        }
                        Button { Task { await toggleFavorite() } } label: { Label(shown.UserData?.IsFavorite == true ? "Remove from My List":"Add to My List",systemImage:shown.UserData?.IsFavorite == true ? "heart.fill":"heart") }.buttonStyle(.bordered).disabled(favoriteBusy)
                    }
                }
                Button { web=true } label: { Label("Open in Silvrflix Web",systemImage:"play.rectangle.on.rectangle").frame(maxWidth:.infinity) }.buttonStyle(.bordered)
                if let description=shown.Overview,!description.isEmpty { Text(description).foregroundStyle(.secondary) }
                if let error { Text(error).font(.footnote).foregroundStyle(.orange) }
                ForEach(children) { child in
                    NavigationLink {
                        if child.Type == "Season" { SeasonScreen(api:api,series:shown.id,season:child) } else { DetailScreen(api:api,initial:child) }
                    } label:{ HStack{Image(systemName:"film.stack");Text(child.Name);Spacer();Image(systemName:"chevron.right")} .padding(12).background(Palette.card,in:RoundedRectangle(cornerRadius:10)) }.buttonStyle(.plain)
                }
            }.padding()
        }.background(Palette.navy).navigationTitle(shown.Name).navigationBarTitleDisplayMode(.inline)
        .task{await load()}
        .fullScreenCover(item:$play,onDismiss:{Task{await load()}}){ media in NativePlayer(api:api,item:media) }
        .sheet(isPresented:$web){PluginBrowser(api:api,itemID:shown.id)}
    }
    private func load() async {
        do { item=try await api.detail(initial.id);if shown.Type=="Series"{children=try await api.seasons(shown.id)} }catch{self.error=error.localizedDescription}
    }
    private func toggleFavorite() async {
        favoriteBusy=true;defer{favoriteBusy=false}
        do { try await api.favorite(shown.id,enabled:shown.UserData?.IsFavorite != true);item=try await api.detail(shown.id) } catch{self.error=error.localizedDescription}
    }
}
struct SeasonScreen:View {
    let api:JellyfinAPI;let series:String;let season:MediaItem
    @State private var episodes:[MediaItem]=[]
    @State private var error:String?
    @State private var loading=true
    var body:some View {
        List {
            if loading { ProgressView() }
            if let error { Text(error) }
            ForEach(episodes){ ep in NavigationLink{DetailScreen(api:api,initial:ep)}label:{VStack(alignment:.leading){Text(ep.Name).bold();Text(ep.subtitle).font(.caption).foregroundStyle(.secondary);if ep.progress>0{ProgressView(value:ep.progress)}}.padding(.vertical,8)} }
        }.scrollContentBackground(.hidden).background(Palette.navy).navigationTitle(season.Name).task{do{episodes=try await api.episodes(series,season:season.id)}catch{self.error=error.localizedDescription};loading=false}
    }
}
struct SettingsScreen:View {
    let api:JellyfinAPI
    @EnvironmentObject var store:AppSession
    @AppStorage("streamBitrate") var bitrate=12_000_000
    @State private var logout=false
    @State private var plugin=false
    var body:some View {
        Form {
            Section("Account"){Text(api.session?.name ?? "");Text(api.address.base.absoluteString).font(.caption).foregroundStyle(.secondary);Button("Sign out",role:.destructive){logout=true}}
            Section("Playback"){Picker("Max streaming quality",selection:$bitrate){Text("Data saver · 3 Mbps").tag(3_000_000);Text("HD · 8 Mbps").tag(8_000_000);Text("High · 12 Mbps").tag(12_000_000);Text("Full · 20 Mbps").tag(20_000_000)};Button("Open Silvrflix Web"){plugin=true}}
            Section("About"){Text("Silvrflix for iOS · 1.0.0");Text("Personal signing: renew through your sideloading tool every 7 days.").font(.footnote).foregroundStyle(.secondary)}
        }.scrollContentBackground(.hidden).background(Palette.navy).navigationTitle("Settings").confirmationDialog("Sign out of Silvrflix?",isPresented:$logout,titleVisibility:.visible){Button("Sign out",role:.destructive){Task{await store.signOut()}}}.sheet(isPresented:$plugin){PluginBrowser(api:api)}
    }
}
