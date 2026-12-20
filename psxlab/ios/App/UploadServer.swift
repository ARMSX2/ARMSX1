#if os(tvOS)
import Foundation
import Network

/// The Apple TV has no Files app and no document picker, so ArmSX1 serves a small web page instead: while the
/// Add Files screen is open, a browser on the same network can upload games, BIOS files and saves, and download
/// saves and logs. Uploads stream straight to disk (discs are hundreds of megabytes). Main thread for the
/// published state; connections and file work run on the server's own queue.
final class UploadServer: ObservableObject {
    enum Folder: String, CaseIterable {
        case games, bios, saves, logs
        var title: String {
            switch self {
            case .games: return "Games"
            case .bios: return "BIOS"
            case .saves: return "Memory cards and save states"
            case .logs: return "Logs"
            }
        }
        var uploads: Bool { self != .logs }
    }

    @Published private(set) var addresses: [String] = []
    @Published private(set) var problem: String?
    @Published private(set) var lastReceived: String?
    /// Called on the main thread after each finished upload or deletion.
    var changed: (() -> Void)?

    private let folders: [Folder: URL]
    private let queue = DispatchQueue(label: "armsx1.upload-server")
    private var listener: NWListener?
    private static let preferredPort: NWEndpoint.Port = 8080

    init(games: URL, bios: URL, saves: URL, logs: URL) {
        folders = [.games: games, .bios: bios, .saves: saves, .logs: logs]
    }

    func start() {
        guard listener == nil else { return }
        listen(on: Self.preferredPort)
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }

    private func listen(on port: NWEndpoint.Port) {
        let parameters = NWParameters.tcp
        parameters.allowLocalEndpointReuse = true
        guard let listener = try? NWListener(using: parameters, on: port) else {
            problem = "The upload page could not start."
            return
        }
        self.listener = listener
        listener.newConnectionHandler = { [weak self] connection in self?.accept(connection) }
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            DispatchQueue.main.async {
                guard let self, let listener, self.listener === listener else { return }
                switch state {
                case .ready:
                    let number = listener.port?.rawValue ?? port.rawValue
                    self.addresses = Self.localAddresses().map { "http://\($0):\(number)" }
                    self.problem = self.addresses.isEmpty ? "The Apple TV is not connected to a network." : nil
                    AppLog.write("upload page on port \(number)")
                case .failed(let error):
                    listener.cancel()
                    self.listener = nil
                    if port == Self.preferredPort {
                        self.listen(on: .any)   // 8080 is taken: any free port will do
                    } else {
                        self.problem = "The upload page stopped: \(error.localizedDescription)"
                    }
                default:
                    break
                }
            }
        }
        listener.start(queue: queue)
    }

    /// The Apple TV's IPv4 addresses on Wi-Fi and Ethernet.
    static func localAddresses() -> [String] {
        var found: [String] = []
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(list) }
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let entry = pointer.pointee
            guard let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
                  entry.ifa_flags & UInt32(IFF_UP) != 0, entry.ifa_flags & UInt32(IFF_LOOPBACK) == 0,
                  String(cString: entry.ifa_name).hasPrefix("en") else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                found.append(String(cString: host))
            }
        }
        return Array(Set(found)).sorted()
    }

    // MARK: HTTP

    private struct Request {
        let method: String
        let path: String
        let query: [String: String]
        let headers: [String: String]
    }

    private func accept(_ connection: NWConnection) {
        connection.start(queue: queue)
        readHead(connection, buffer: Data())
    }

    private func readHead(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, complete, error in
            guard let self else { connection.cancel(); return }
            var buffer = buffer
            if let data { buffer.append(data) }
            if let end = buffer.range(of: Data("\r\n\r\n".utf8)) {
                let head = String(decoding: buffer[buffer.startIndex..<end.lowerBound], as: UTF8.self)
                let body = Data(buffer[end.upperBound...])
                guard let request = Self.parse(head) else { self.respond(connection, "400 Bad Request", text: "Bad request"); return }
                self.route(request, body: body, connection: connection)
            } else if error != nil || complete || buffer.count > 65536 {
                connection.cancel()
            } else {
                self.readHead(connection, buffer: buffer)
            }
        }
    }

    private static func parse(_ head: String) -> Request? {
        let lines = head.components(separatedBy: "\r\n")
        let parts = lines.first?.split(separator: " ") ?? []
        guard parts.count >= 2, let url = URLComponents(string: "http://tv" + parts[1]) else { return nil }
        var query: [String: String] = [:]
        for item in url.queryItems ?? [] { query[item.name] = item.value ?? "" }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            headers[line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        return Request(method: String(parts[0]).uppercased(), path: url.path, query: query, headers: headers)
    }

    private func route(_ request: Request, body: Data, connection: NWConnection) {
        switch (request.method, request.path) {
        case ("GET", "/"): respond(connection, "200 OK", type: "text/html; charset=utf-8", body: Data(page().utf8))
        case ("GET", "/download"): download(request, connection: connection)
        case ("POST", "/upload"): upload(request, body: body, connection: connection)
        case ("POST", "/delete"): delete(request, connection: connection)
        default: respond(connection, "404 Not Found", text: "Not found")
        }
    }

    /// The folder and file a request names. Only plain names inside the app's own folders are accepted.
    private func target(_ request: Request) -> (Folder, URL)? {
        guard let folder = Folder(rawValue: request.query["folder"] ?? ""), let directory = folders[folder],
              let name = request.query["name"], !name.isEmpty, name.count <= 255, !name.hasPrefix("."),
              !name.contains("/"), !name.contains("\\"), !name.contains("\0") else { return nil }
        return (folder, directory.appendingPathComponent(name))
    }

    private func upload(_ request: Request, body: Data, connection: NWConnection) {
        guard case let (folder, destination)? = target(request), folder.uploads,
              let length = Int(request.headers["content-length"] ?? ""), length >= 0 else {
            respond(connection, "400 Bad Request", text: "Choose a file to upload.")
            return
        }
        if folder == .bios && length != 512 * 1024 {
            respond(connection, "400 Bad Request", text: "A PlayStation BIOS is exactly 512 KB; \(destination.lastPathComponent) is not.")
            return
        }
        let directory = destination.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // tvOS lacks the "important usage" figure iOS has; the plain free space is what it offers.
        if let free = (try? directory.resourceValues(forKeys: [.volumeAvailableCapacityKey]))?.volumeAvailableCapacity,
           free > 0, length > free {
            respond(connection, "507 Insufficient Storage", text: "The Apple TV does not have room for \(destination.lastPathComponent).")
            return
        }
        let partial = directory.appendingPathComponent(".upload-\(UUID().uuidString)")
        guard FileManager.default.createFile(atPath: partial.path, contents: nil), let file = try? FileHandle(forWritingTo: partial) else {
            respond(connection, "500 Internal Server Error", text: "Could not create \(destination.lastPathComponent).")
            return
        }
        Upload(server: self, connection: connection, file: file, partial: partial, destination: destination, length: length).begin(with: body)
    }

    /// One file arriving: the body is written as it is received.
    private final class Upload {
        let server: UploadServer
        let connection: NWConnection
        let file: FileHandle
        let partial: URL
        let destination: URL
        let length: Int
        var received = 0

        init(server: UploadServer, connection: NWConnection, file: FileHandle, partial: URL, destination: URL, length: Int) {
            self.server = server; self.connection = connection; self.file = file
            self.partial = partial; self.destination = destination; self.length = length
        }

        func begin(with first: Data) {
            guard store(first) else { return fail("Could not write \(destination.lastPathComponent).") }
            next()
        }

        private func store(_ data: Data) -> Bool {
            let wanted = data.prefix(length - received)
            guard !wanted.isEmpty else { return true }
            do { try file.write(contentsOf: wanted) } catch { return false }
            received += wanted.count
            return true
        }

        private func next() {
            if received >= length { return finish() }
            connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [self] data, _, complete, error in
                if let data, !data.isEmpty, !store(data) { return fail("Could not write \(destination.lastPathComponent); the Apple TV may be full.") }
                if received >= length { return finish() }
                if error != nil || complete {
                    try? file.close()
                    try? FileManager.default.removeItem(at: partial)
                    AppLog.write("upload of \(destination.lastPathComponent) interrupted after \(received) of \(length) bytes")
                    connection.cancel()
                    return
                }
                next()
            }
        }

        private func finish() {
            try? file.close()
            do {
                if FileManager.default.fileExists(atPath: destination.path) { try FileManager.default.removeItem(at: destination) }
                try FileManager.default.moveItem(at: partial, to: destination)
            } catch {
                try? FileManager.default.removeItem(at: partial)
                return server.respond(connection, "500 Internal Server Error", text: "Could not save \(destination.lastPathComponent).")
            }
            AppLog.write("received \(destination.lastPathComponent) (\(length) bytes)")
            let name = destination.lastPathComponent
            DispatchQueue.main.async { [server] in
                server.lastReceived = name
                server.changed?()
            }
            server.respond(connection, "200 OK", text: "Uploaded \(name).")
        }

        private func fail(_ message: String) {
            try? file.close()
            try? FileManager.default.removeItem(at: partial)
            server.respond(connection, "500 Internal Server Error", text: message)
        }
    }

    private func download(_ request: Request, connection: NWConnection) {
        guard case let (folder, file)? = target(request), folder != .games,
              let size = (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.intValue,
              let handle = try? FileHandle(forReadingFrom: file) else {
            respond(connection, "404 Not Found", text: "Not found")
            return
        }
        let name = file.lastPathComponent
        let plain = String(name.unicodeScalars.map { $0.isASCII && $0 != "\"" && $0.value >= 32 ? Character($0) : "_" })
        let encoded = name.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? plain
        let head = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: \(size)\r\n" +
            "Content-Disposition: attachment; filename=\"\(plain)\"; filename*=UTF-8''\(encoded)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        func sendRest() {
            let chunk = (try? handle.read(upToCount: 1 << 20)) ?? Data()
            if chunk.isEmpty {
                try? handle.close()
                connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in connection.cancel() })
                return
            }
            connection.send(content: chunk, completion: .contentProcessed { error in
                if error == nil { sendRest() } else { try? handle.close(); connection.cancel() }
            })
        }
        connection.send(content: Data(head.utf8), completion: .contentProcessed { error in
            if error == nil { sendRest() } else { try? handle.close(); connection.cancel() }
        })
    }

    private func delete(_ request: Request, connection: NWConnection) {
        guard case let (folder, file)? = target(request), folder != .logs, FileManager.default.fileExists(atPath: file.path) else {
            respond(connection, "404 Not Found", text: "Not found")
            return
        }
        do { try FileManager.default.removeItem(at: file) } catch {
            respond(connection, "500 Internal Server Error", text: "Could not delete \(file.lastPathComponent).")
            return
        }
        AppLog.write("deleted \(folder.rawValue)/\(file.lastPathComponent) from the upload page")
        DispatchQueue.main.async { [weak self] in self?.changed?() }
        respond(connection, "200 OK", text: "Deleted.")
    }

    fileprivate func respond(_ connection: NWConnection, _ status: String, type: String = "text/plain; charset=utf-8", text: String) {
        respond(connection, status, type: type, body: Data(text.utf8))
    }

    private func respond(_ connection: NWConnection, _ status: String, type: String, body: Data) {
        let head = "HTTP/1.1 \(status)\r\nContent-Type: \(type)\r\nContent-Length: \(body.count)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        connection.send(content: Data(head.utf8) + body, contentContext: .finalMessage, isComplete: true,
                        completion: .contentProcessed { _ in connection.cancel() })
    }

    // MARK: the page

    private func files(in folder: Folder) -> [(name: String, size: Int)] {
        guard let directory = folders[folder],
              let names = try? FileManager.default.contentsOfDirectory(atPath: directory.path) else { return [] }
        let found: [(name: String, size: Int)] = names.filter { !$0.hasPrefix(".") }.compactMap { name -> (name: String, size: Int)? in
            let path = directory.appendingPathComponent(name).path
            var isFolder: ObjCBool = false
            guard FileManager.default.fileExists(atPath: path, isDirectory: &isFolder), !isFolder.boolValue else { return nil }
            let size = (try? FileManager.default.attributesOfItem(atPath: path)[.size] as? NSNumber)?.intValue ?? 0
            return (name: name, size: size)
        }
        return found.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private static func escape(_ text: String) -> String {
        text.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;").replacingOccurrences(of: "'", with: "&#39;")
    }

    private func page() -> String {
        let sizes = ByteCountFormatter()
        var sections = ""
        for folder in Folder.allCases {
            let list = files(in: folder)
            if folder == .logs && list.isEmpty { continue }
            var rows = ""
            for file in list {
                // Percent-encoded, so only letters, digits, % and the & that HTML wants escaped.
                let query = "folder=\(folder.rawValue)&amp;name=\(file.name.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "")"
                var actions = ""
                if folder != .games { actions += "<a href=\"/download?\(query)\">Download</a>" }
                if folder != .logs { actions += "<button class=\"link\" onclick=\"removeFile('\(query)', this)\">Delete</button>" }
                rows += "<li><span>\(Self.escape(file.name))</span><small>\(sizes.string(fromByteCount: Int64(file.size)))</small>\(actions)</li>"
            }
            if rows.isEmpty { rows = "<li class=\"empty\">Nothing yet</li>" }
            var form = ""
            if folder.uploads {
                let accept = folder == .games ? ".chd,.cue,.bin,.img,.iso,.pbp,.m3u,.jpg,.jpeg,.png" : folder == .bios ? ".bin,.BIN,.rom" : ""
                form = "<div class=\"upload\"><input type=\"file\" id=\"\(folder.rawValue)\" multiple accept=\"\(accept)\"><button onclick=\"send('\(folder.rawValue)')\">Upload</button></div>"
            }
            sections += "<section><h2>\(folder.title)</h2>\(form)<ul>\(rows)</ul></section>"
        }
        return """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
        <title>ArmSX1 on Apple TV</title><style>
        body{font-family:-apple-system,system-ui,sans-serif;background:#0A1C36;color:#F2F6FF;margin:0;padding:24px;max-width:860px;margin:auto}
        h1{font-size:26px;margin:0 0 6px}p{color:#9BAAC0;line-height:1.45}section{background:#13284A;border:1px solid #2F4E76;border-radius:18px;padding:16px 18px;margin:16px 0}
        h2{font-size:18px;margin:0 0 10px}ul{list-style:none;padding:0;margin:10px 0 0}li{display:flex;gap:12px;align-items:center;padding:7px 0;border-top:1px solid #2F4E7655}
        li span{flex:1;word-break:break-all}li small{color:#9BAAC0;white-space:nowrap}li.empty{color:#9BAAC0}a,.link{color:#73A8FF;background:none;border:0;font:inherit;cursor:pointer;padding:0}
        .upload{display:flex;gap:10px;flex-wrap:wrap;align-items:center}button{background:#73A8FF;color:#0A1C36;border:0;border-radius:10px;padding:8px 16px;font-weight:600;cursor:pointer}
        #status{position:sticky;top:0;background:#183B73;border-radius:12px;padding:10px 14px;display:none}
        </style></head><body>
        <h1>ArmSX1 on Apple TV</h1>
        <p>Upload PlayStation games (CHD, CUE with its BIN files, ISO, PBP or M3U with its discs) and a BIOS from your own console. Keep this page and the Add Files screen on the Apple TV open until the uploads finish.</p>
        <p>tvOS may delete app files when the Apple TV runs short of storage, so download your memory cards and save states now and then.</p>
        <div id="status"></div>
        \(sections)
        <script>
        const status=document.getElementById('status');
        function show(text){status.style.display='block';status.textContent=text;}
        function post(url,file,progress){return new Promise((ok,fail)=>{const x=new XMLHttpRequest();x.open('POST',url);
          if(progress)x.upload.onprogress=e=>{if(e.lengthComputable)progress(e.loaded/e.total);};
          x.onload=()=>x.status==200?ok(x.responseText):fail(x.responseText||('error '+x.status));x.onerror=()=>fail('The connection to the Apple TV was lost.');x.send(file);});}
        async function send(folder){const files=[...document.getElementById(folder).files];if(!files.length){show('Choose files first.');return;}
          for(let i=0;i<files.length;i++){const f=files[i];
            try{await post('/upload?folder='+folder+'&name='+encodeURIComponent(f.name),f,p=>show('Uploading '+f.name+' ('+(i+1)+' of '+files.length+'): '+Math.floor(p*100)+'%'));}
            catch(e){show(f.name+': '+e);return;}}
          show('Uploaded '+files.length+' file'+(files.length==1?'':'s')+'.');setTimeout(()=>location.reload(),700);}
        async function removeFile(query,button){if(!confirm('Delete this file from the Apple TV?'))return;
          try{await post('/delete?'+query,null);location.reload();}catch(e){show(e);}}
        </script></body></html>
        """
    }
}
#endif
