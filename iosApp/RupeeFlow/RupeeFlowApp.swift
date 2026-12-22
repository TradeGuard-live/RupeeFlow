import SwiftUI
import GoogleSignIn

@main struct RupeeFlowApp: App {
    @StateObject private var store = CloudStore()
    @State private var token = ""
    @State private var selectedTab = 0
    @Environment(\.scenePhase) private var scenePhase
    var body: some Scene {
        WindowGroup {
            TabView(selection: $selectedTab) {
                OfflineGroupsView().environmentObject(store).tabItem { Label("Offline", systemImage: "iphone") }.tag(0)
                RootView(token: $token).environmentObject(store).tabItem { Label("Shared", systemImage: "person.3") }.tag(1)
            }
                .onOpenURL { url in
                    if GIDSignIn.sharedInstance.handle(url) { return }
                    let host = Bundle.main.object(forInfoDictionaryKey: "SharedLinkHost") as? String
                    let parts = url.pathComponents.filter { $0 != "/" }
                    if url.scheme == "https", url.host == host, parts.count == 2, parts[0] == "join", parts[1].range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil { token = parts[1]; selectedTab = 1 }
                }
                .onChange(of: scenePhase) { phase in if phase == .active { Task { await store.flush() } } }
                .privacySensitive()
                .overlay { if scenePhase != .active { Color(.systemBackground).ignoresSafeArea().overlay(Text("RupeeFlow")) } }
        }
    }
}
