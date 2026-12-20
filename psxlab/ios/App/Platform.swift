import SwiftUI

/// The few places where the iPhone/iPad app and the Apple TV app (the same target, built for tvOS) differ.
enum Platform {
    #if os(tvOS)
    static let isTV = true
    #else
    static let isTV = false
    #endif

    /// Where Games, BIOS, Saves and Logs live. tvOS gives apps no Documents folder, only Caches, which the system
    /// may clear when the Apple TV runs short of space; the Add Files page lets players download their saves.
    static var dataFolder: URL {
        #if os(tvOS)
        return FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("ArmSX1", isDirectory: true)
        #else
        return FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        #endif
    }
}

extension View {
    /// iOS's compact navigation title; tvOS has a single title style.
    @ViewBuilder func inlineNavigationTitle() -> some View {
        #if os(tvOS)
        self
        #else
        self.navigationBarTitleDisplayMode(.inline)
        #endif
    }

    /// A Done button in a sheet's toolbar on iOS; on the Apple TV the remote's Back (Menu) button closes sheets.
    @ViewBuilder func doneButton(_ action: @escaping () -> Void) -> some View {
        #if os(tvOS)
        self
        #else
        self.toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: action) } }
        #endif
    }

    /// Box art buttons: the lifted focus card on the Apple TV, undecorated on iOS.
    @ViewBuilder func coverButtonStyle() -> some View {
        #if os(tvOS)
        self.buttonStyle(.card)
        #else
        self.buttonStyle(.plain)
        #endif
    }

    /// The game screen without the status bar and home indicator (iOS only).
    @ViewBuilder func hidesSystemOverlays() -> some View {
        #if os(tvOS)
        self
        #else
        self.statusBarHidden(true).persistentSystemOverlays(.hidden)
        #endif
    }
}
