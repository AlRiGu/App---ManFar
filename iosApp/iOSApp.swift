import SwiftUI
import FirebaseCore

@main
struct iOSApp: App {
    init() {
        // Lee GoogleService-Info.plist; tiene que ejecutarse antes de crear la interfaz
        FirebaseApp.configure()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .ignoresSafeArea(.all)
        }
    }
}
