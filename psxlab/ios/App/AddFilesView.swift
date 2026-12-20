#if os(tvOS)
import SwiftUI
import UIKit
import CoreImage.CIFilterBuiltins

/// Add Files from a Computer (Apple TV): runs the upload page while open and shows its address and a QR code
/// for a phone. The library refreshes as each file arrives.
struct AddFilesView: View {
    @EnvironmentObject private var library: GameLibrary
    @Environment(\.dismiss) private var dismiss
    @StateObject private var server: UploadServer

    init(folders: GameLibrary) {
        _server = StateObject(wrappedValue: UploadServer(games: folders.gamesFolder, bios: folders.biosFolder,
                                                         saves: folders.savesFolder, logs: folders.logsFolder))
    }

    var body: some View {
        ZStack {
            Arms.background.ignoresSafeArea()
            HStack(alignment: .center, spacing: 70) {
                VStack(alignment: .leading, spacing: 26) {
                    Text("Add Files from a Computer").font(.system(size: 52, weight: .bold)).foregroundColor(Arms.text)
                    Text("On a computer or phone on the same network as this Apple TV, open:")
                        .font(.system(size: 30)).foregroundColor(Arms.textMuted)
                    if let problem = server.problem {
                        Text(problem).font(.system(size: 32, weight: .semibold)).foregroundColor(Arms.gold)
                    } else if server.addresses.isEmpty {
                        ProgressView()
                    }
                    ForEach(server.addresses, id: \.self) { address in
                        Text(address).font(.system(size: 46, weight: .bold, design: .monospaced)).foregroundColor(Arms.primary)
                    }
                    Text("Upload games (CHD, CUE with its BIN files, ISO, PBP, M3U with its discs), a BIOS from your own console, and memory cards. Keep this screen open until the uploads finish.")
                        .font(.system(size: 26)).foregroundColor(Arms.text).fixedSize(horizontal: false, vertical: true)
                    Text("tvOS may delete app files when the Apple TV runs short of storage: download your saves from the same page now and then.")
                        .font(.system(size: 24)).foregroundColor(Arms.textMuted).fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 30) {
                        Label("\(library.games.count) game\(library.games.count == 1 ? "" : "s")", systemImage: "opticaldisc")
                        Label(library.biosFiles.isEmpty ? "No BIOS yet" : "BIOS: \(library.biosFiles.joined(separator: ", "))", systemImage: "cpu")
                    }
                    .font(.system(size: 26, weight: .medium)).foregroundColor(Arms.text)
                    if let name = server.lastReceived {
                        Text("Received \(name)").font(.system(size: 26)).foregroundColor(Arms.gold).lineLimit(1)
                    }
                    Button("Done") { dismiss() }
                }
                .frame(maxWidth: 1050, alignment: .leading)
                if let address = server.addresses.first, let code = Self.qrCode(address) {
                    VStack(spacing: 16) {
                        Image(uiImage: code).interpolation(.none).resizable().frame(width: 380, height: 380)
                            .padding(20).background(RoundedRectangle(cornerRadius: 24).fill(Color.white))
                        Text("Scan with a phone").font(.system(size: 24)).foregroundColor(Arms.textMuted)
                    }
                }
            }
            .padding(80)
        }
        .onAppear {
            let library = library   // the app-wide library outlives this screen and its server
            server.changed = { library.refresh() }
            server.start()
        }
        .onDisappear {
            server.stop()
            library.refresh()
        }
    }

    static func qrCode(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: image)
    }
}
#endif
