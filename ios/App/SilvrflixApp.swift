import SwiftUI
import Security
#if canImport(SilvrCore)
import SilvrCore
#endif

@main struct SilvrflixApp: App {
    @StateObject private var store = AppSession()
    var body: some Scene {
        WindowGroup {
            Group {
                if let api = store.api { MainTabs(api: api).id(store.session?.userID) }
                else { SignInScreen() }
            }
            .environmentObject(store)
            .preferredColorScheme(.dark)
            .tint(Palette.accent)
        }
    }
}
enum Palette {
    static let navy = Color(red: 6/255, green: 19/255, blue: 40/255)
    static let card = Color(red: 16/255, green: 43/255, blue: 77/255)
    static let accent = Color(red: 142/255, green: 196/255, blue: 1)
}
@MainActor final class AppSession: ObservableObject {
    @Published private(set) var session: Session?
    @Published private(set) var api: JellyfinAPI?
    @Published var error: String?
    private let service = "com.modealpha88.silvrflix.ios.session"
    private let account = "active"
    private var device: String {
        if let value = UserDefaults.standard.string(forKey: "silvrDeviceID") { return value }
        let value = UUID().uuidString
        UserDefaults.standard.set(value, forKey: "silvrDeviceID")
        return value
    }
    init() {
        var query = keyQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var raw: CFTypeRef?
        if SecItemCopyMatching(query as CFDictionary, &raw) == errSecSuccess,
           let data = raw as? Data, let value = try? JSONDecoder().decode(Session.self, from:data) {
            assign(value)
        }
    }
    private var keyQuery: [String:Any] { [kSecClass as String:kSecClassGenericPassword,kSecAttrService as String:service,kSecAttrAccount as String:account] }
    private func assign(_ value: Session) {
        session = value; api = JellyfinAPI(address:value.server,session:value,device:value.deviceID)
    }
    func signIn(server:String,name:String,password:String) async throws {
        let address = try ServerAddress(server)
        let value = try await JellyfinAPI(address:address,device:device).login(username:name,password:password)
        let data = try JSONEncoder().encode(value)
        let status = SecItemUpdate(keyQuery as CFDictionary,[kSecValueData as String:data] as CFDictionary)
        if status == errSecItemNotFound {
            var insert = keyQuery
            insert[kSecValueData as String] = data
            insert[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            guard SecItemAdd(insert as CFDictionary,nil) == errSecSuccess else { throw SilvrError.invalidResponse }
        } else if status != errSecSuccess { throw SilvrError.invalidResponse }
        UserDefaults.standard.set(address.base.absoluteString, forKey:"lastServer")
        assign(value)
    }
    func signOut() async {
        let old = api
        SecItemDelete(keyQuery as CFDictionary)
        await PluginBrowserStore.clear()
        session = nil; api = nil
        try? await old?.logout()
    }
}
struct SignInScreen: View {
    @EnvironmentObject var store: AppSession
    @State private var server = UserDefaults.standard.string(forKey:"lastServer") ?? "https://silvrflix.devs.surf"
    @State private var name = ""
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?
    var body: some View {
        ZStack {
            Palette.navy.ignoresSafeArea()
            ScrollView {
                VStack(spacing:24) {
                    Image("Brand").resizable().scaledToFit().frame(width:112,height:112)
                    Text("Silvrflix").font(.largeTitle.bold())
                    Text("Your cinema, everywhere.").foregroundStyle(.secondary)
                    VStack(alignment:.leading,spacing:14) {
                        Text("Server").font(.caption.bold()).foregroundStyle(.secondary)
                        TextField("https://silvrflix.devs.surf",text:$server).keyboardType(.URL).textContentType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled().padding(14).background(Palette.card,in:RoundedRectangle(cornerRadius:12))
                        TextField("Username",text:$name).textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled().padding(14).background(Palette.card,in:RoundedRectangle(cornerRadius:12))
                        SecureField("Password",text:$password).textContentType(.password).padding(14).background(Palette.card,in:RoundedRectangle(cornerRadius:12))
                        Button { Task { await submit() } } label: {
                            HStack { if busy { ProgressView() }; Text("Sign in").bold() }.frame(maxWidth:.infinity).padding(.vertical,5)
                        }.buttonStyle(.borderedProminent).disabled(busy || name.trimmingCharacters(in:.whitespaces).isEmpty)
                        if let error { Text(error).foregroundStyle(.red).font(.footnote) }
                    }
                    Text("Use your existing Jellyfin account.").font(.footnote).foregroundStyle(.secondary)
                }.padding(28).frame(maxWidth:500).frame(maxWidth:.infinity).padding(.top,32)
            }
        }
    }
    private func submit() async {
        busy = true; error = nil
        defer { busy = false; password = "" }
        do { try await store.signIn(server:server,name:name,password:password) }
        catch { self.error = error.localizedDescription }
    }
}
struct MainTabs: View {
    let api: JellyfinAPI
    var body: some View {
        TabView {
            NavigationStack { HomeScreen(api:api) }.tabItem { Label("Home",systemImage:"house.fill") }
            NavigationStack { LibrariesScreen(api:api) }.tabItem { Label("Library",systemImage:"rectangle.stack") }
            NavigationStack { SearchScreen(api:api) }.tabItem { Label("Search",systemImage:"magnifyingglass") }
            NavigationStack { CollectionScreen(api:api,title:"My List",favorite:true) }.tabItem { Label("My List",systemImage:"heart") }
            NavigationStack { SettingsScreen(api:api) }.tabItem { Label("Settings",systemImage:"gearshape") }
        }
    }
}
