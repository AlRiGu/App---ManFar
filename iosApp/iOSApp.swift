import SwiftUI
import FirebaseCore
import Shared

@main
struct iOSApp: App {
    init() {
        // Lee GoogleService-Info.plist; tiene que ejecutarse antes de crear la interfaz
        let env = ProcessInfo.processInfo.environment
        if env["MANFAR_EMU"] != nil {
            let o = FirebaseOptions(googleAppID: "1:154605544913:ios:899a8236d35d6329cc6cf0", gcmSenderID: "154605544913")
            o.projectID = "demo-manfar"
            o.apiKey = "AIza" + String(repeating: "x", count: 35)
            FirebaseApp.configure(options: o)
            TmpSelfTestKt.useEmulators()
            if env["MANFAR_EMU"] == "test" { TmpSelfTestKt.runSelfTest() }
        } else {
            FirebaseApp.configure()
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .ignoresSafeArea(.all)
        }
    }
}
