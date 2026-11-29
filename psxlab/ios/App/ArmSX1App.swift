import SwiftUI

@main
struct ArmSX1App: App {
    @StateObject private var library = GameLibrary()

    var body: some Scene {
        WindowGroup {
            LibraryView()
                .environmentObject(library)
                .preferredColorScheme(.dark)
        }
    }
}
