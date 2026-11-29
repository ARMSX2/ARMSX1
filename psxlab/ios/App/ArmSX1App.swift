import SwiftUI

@main
struct ArmSX1App: App {
    @StateObject private var library = GameLibrary()

    init() { AppLog.installCrashHandlers() }

    var body: some Scene {
        WindowGroup {
            LibraryView()
                .environmentObject(library)
                .preferredColorScheme(.dark)
        }
    }
}
