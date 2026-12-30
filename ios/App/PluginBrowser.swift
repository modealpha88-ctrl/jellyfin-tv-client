import SwiftUI
import WebKit
#if canImport(SilvrCore)
import SilvrCore
#endif

@MainActor enum PluginBrowserStore {
    static func clear() async {
        let store=WKWebsiteDataStore.default()
        await store.removeData(ofTypes:WKWebsiteDataStore.allWebsiteDataTypes(),modifiedSince:.distantPast)
    }
}
struct PluginBrowser:View {
    let api:JellyfinAPI
    var itemID:String?=nil
    @Environment(\.dismiss) private var dismiss
    @State private var showHelp=true
    var body:some View {
        NavigationStack {
            VStack(spacing:0) {
                if showHelp {
                    HStack(alignment:.top) {
                        Text("Use your same Jellyfin account if prompted. Web-only plugins keep their existing server controls.").font(.caption).foregroundStyle(.secondary)
                        Spacer()
                        Button{showHelp=false}label:{Image(systemName:"xmark")}.accessibilityLabel("Dismiss hint")
                    }.padding(10)
                }
                JellyfinWebView(address:api.address,itemID:itemID)
            }.navigationTitle("Silvrflix Web").navigationBarTitleDisplayMode(.inline).toolbar{ToolbarItem(placement:.navigationBarLeading){Button("Done"){dismiss()}}}
        }
    }
}
struct JellyfinWebView:UIViewRepresentable {
    let address:ServerAddress;let itemID:String?
    func makeCoordinator()->Coordinator{Coordinator(address:address)}
    func makeUIView(context:Context)->WKWebView {
        let config=WKWebViewConfiguration()
        config.websiteDataStore=WKWebsiteDataStore.default()
        config.allowsInlineMediaPlayback=true
        config.allowsPictureInPictureMediaPlayback=true
        config.mediaTypesRequiringUserActionForPlayback=[]
        let view=WKWebView(frame:.zero,configuration:config)
        view.navigationDelegate=context.coordinator
        view.uiDelegate=context.coordinator
        view.allowsBackForwardNavigationGestures=true
        var url=address.url("/web/index.html")
        if let itemID,var c=URLComponents(url:url,resolvingAgainstBaseURL:false) {
            c.fragment="/details?id="+itemID.addingPercentEncoding(withAllowedCharacters:.alphanumerics)!
            if let direct=c.url {url=direct}
        }
        view.load(URLRequest(url:url))
        return view
    }
    func updateUIView(_ view:WKWebView,context:Context){}
    final class Coordinator:NSObject,WKNavigationDelegate,WKUIDelegate {
        let address:ServerAddress
        init(address:ServerAddress){self.address=address}
        func webView(_ webView:WKWebView,decidePolicyFor action:WKNavigationAction,decisionHandler:@escaping(WKNavigationActionPolicy)->Void){
            guard let url=action.request.url else{decisionHandler(.cancel);return}
            if action.targetFrame?.isMainFrame != false {
                decisionHandler(address.owns(url) ? .allow:.cancel)
            }else{
                decisionHandler(["https","about","blob","data"].contains(url.scheme ?? "") ? .allow:.cancel)
            }
        }
        func webView(_ webView:WKWebView,createWebViewWith configuration:WKWebViewConfiguration,for navigationAction:WKNavigationAction,windowFeatures:WKWindowFeatures)->WKWebView?{
            if let url=navigationAction.request.url,address.owns(url){webView.load(navigationAction.request)}
            return nil
        }
    }
}
