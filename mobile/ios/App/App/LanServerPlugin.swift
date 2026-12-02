import Foundation
import Capacitor
import Network

@objc(LanServerPlugin)
public class LanServerPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "LanServerPlugin"
    public let jsName = "LanServer"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "start", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "stop", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "getNetworkInfo", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "sendToClient", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "broadcast", returnType: CAPPluginReturnPromise)
    ]

    private var httpListener: NWListener?
    private var wsListener: NWListener?
    private let serverQueue = DispatchQueue(label: "it.arco2121.cucuridu.lanserver", qos: .userInitiated)

    private var clients: [String: NWConnection] = [:]
    private var connectionToId: [ObjectIdentifier: String] = [:]
    private let clientsLock = NSLock()

    @objc func start(_ call: CAPPluginCall) {
        let httpPortValue = UInt16(call.getInt("httpPort") ?? 3000)
        let wsPortValue = UInt16(call.getInt("wsPort") ?? 3001)

        do {
            if httpListener == nil || wsListener == nil {
                stopServers()
                try startHttpServer(port: httpPortValue)
                try startWsServer(port: wsPortValue)
            }

            var res = getNetworkInfoInternal(httpPort: Int(httpPortValue), wsPort: Int(wsPortValue))
            res["started"] = true
            call.resolve(res)
        } catch {
            stopServers()
            call.reject("Errore avvio server LAN: \(error.localizedDescription)", nil, error)
        }
    }

    @objc func stop(_ call: CAPPluginCall) {
        stopServers()
        call.resolve(["stopped": true])
    }

    @objc func getNetworkInfo(_ call: CAPPluginCall) {
        let httpPort = call.getInt("httpPort") ?? 3000
        let wsPort = call.getInt("wsPort") ?? 3001
        call.resolve(getNetworkInfoInternal(httpPort: httpPort, wsPort: wsPort))
    }

    @objc func sendToClient(_ call: CAPPluginCall) {
        guard let clientId = call.getString("clientId"),
              let payload = call.getString("payload") else {
            call.resolve()
            return
        }

        clientsLock.lock()
        let conn = clients[clientId]
        clientsLock.unlock()

        if let conn = conn {
            sendWsText(payload, to: conn)
        }
        call.resolve()
    }

    @objc func broadcast(_ call: CAPPluginCall) {
        guard let payload = call.getString("payload") else {
            call.resolve()
            return
        }

        clientsLock.lock()
        let activeConnections = Array(clients.values)
        clientsLock.unlock()

        for conn in activeConnections {
            sendWsText(payload, to: conn)
        }
        call.resolve()
    }

    deinit {
        stopServers()
    }

    private func stopServers() {
        httpListener?.cancel()
        httpListener = nil

        wsListener?.cancel()
        wsListener = nil

        clientsLock.lock()
        for conn in clients.values {
            conn.cancel()
        }
        clients.removeAll()
        connectionToId.removeAll()
        clientsLock.unlock()
    }

    // MARK: - HTTP Static Server

    private func startHttpServer(port: UInt16) throws {
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw NSError(domain: "LanServer", code: 1, userInfo: [NSLocalizedDescriptionKey: "Porta HTTP non valida"])
        }

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true

        let listener = try NWListener(using: params, on: nwPort)
        listener.newConnectionHandler = { [weak self] connection in
            self?.handleHttpConnection(connection)
        }
        listener.start(queue: serverQueue)
        self.httpListener = listener
    }

    private func handleHttpConnection(_ connection: NWConnection) {
        connection.start(queue: serverQueue)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16384) { [weak self] data, _, _, _ in
            guard let self = self,
                  let data = data,
                  let request = String(data: data, encoding: .utf8) else {
                connection.cancel()
                return
            }

            let responseData = self.buildHttpResponse(for: request)
            connection.send(content: responseData, completion: .contentProcessed { _ in
                connection.cancel()
            })
        }
    }

    private func buildHttpResponse(for rawRequest: String) -> Data {
        let firstLine = rawRequest.components(separatedBy: "\r\n").first ?? ""
        let parts = firstLine.components(separatedBy: " ")
        let rawTarget = parts.count >= 2 ? parts[1] : "/"

        let targetComponents = rawTarget.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        var uri = String(targetComponents.first ?? "/")
        let query = targetComponents.count > 1 ? String(targetComponents[1]) : ""

        if uri.isEmpty || uri == "/" || uri == "/home" || uri == "/index" {
            uri = "/index.html"
        } else if uri.hasPrefix("/partecipaStanza/") {
            uri = "/partecipaStanzaProfile.html"
        } else if uri == "/partecipaStanza" && query.contains("stanza=") {
            uri = "/partecipaStanzaProfile.html"
        } else if !uri.contains(".") {
            uri += ".html"
        }

        let cleanRelativePath = uri.hasPrefix("/") ? String(uri.dropFirst()) : uri
        let publicDir = Bundle.main.resourceURL?.appendingPathComponent("public")

        if let fileUrl = publicDir?.appendingPathComponent(cleanRelativePath),
           let body = try? Data(contentsOf: fileUrl) {
            return makeHttpPacket(status: "200 OK", mimeType: mimeType(for: uri), body: body)
        }

        if let fallbackUrl = publicDir?.appendingPathComponent("index.html"),
           let fallbackBody = try? Data(contentsOf: fallbackUrl) {
            return makeHttpPacket(status: "200 OK", mimeType: "text/html; charset=utf-8", body: fallbackBody)
        }

        let notFound = Data("Not Found".utf8)
        return makeHttpPacket(status: "404 Not Found", mimeType: "text/plain; charset=utf-8", body: notFound)
    }

    private func makeHttpPacket(status: String, mimeType: String, body: Data) -> Data {
        var header = "HTTP/1.1 \(status)\r\n"
        header += "Content-Type: \(mimeType)\r\n"
        header += "Content-Length: \(body.count)\r\n"
        header += "Access-Control-Allow-Origin: *\r\n"
        header += "Connection: close\r\n\r\n"

        var packet = Data(header.utf8)
        packet.append(body)
        return packet
    }

    private func mimeType(for uri: String) -> String {
        let lower = uri.lowercased()
        if lower.hasSuffix(".html") { return "text/html; charset=utf-8" }
        if lower.hasSuffix(".js") { return "application/javascript; charset=utf-8" }
        if lower.hasSuffix(".css") { return "text/css; charset=utf-8" }
        if lower.hasSuffix(".json") { return "application/json; charset=utf-8" }
        if lower.hasSuffix(".svg") { return "image/svg+xml" }
        if lower.hasSuffix(".png") { return "image/png" }
        if lower.hasSuffix(".jpg") || lower.hasSuffix(".jpeg") { return "image/jpeg" }
        if lower.hasSuffix(".webp") { return "image/webp" }
        if lower.hasSuffix(".ico") { return "image/x-icon" }
        if lower.hasSuffix(".ttf") { return "font/ttf" }
        if lower.hasSuffix(".mp3") { return "audio/mpeg" }
        if lower.hasSuffix(".ogg") { return "audio/ogg" }
        return "application/octet-stream"
    }

    // MARK: - WebSocket Server

    private func startWsServer(port: UInt16) throws {
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw NSError(domain: "LanServer", code: 2, userInfo: [NSLocalizedDescriptionKey: "Porta WS non valida"])
        }

        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.autoReplyPing = true

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)

        let listener = try NWListener(using: params, on: nwPort)
        listener.newConnectionHandler = { [weak self] connection in
            self?.handleWsConnection(connection)
        }
        listener.start(queue: serverQueue)
        self.wsListener = listener
    }

    private func handleWsConnection(_ connection: NWConnection) {
        let clientId = UUID().uuidString.lowercased()
        let objId = ObjectIdentifier(connection)

        clientsLock.lock()
        clients[clientId] = connection
        connectionToId[objId] = clientId
        clientsLock.unlock()

        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                self?.notifyListeners("clientConnected", data: ["clientId": clientId])
            case .failed, .cancelled:
                self?.removeClient(objId: objId)
            default:
                break
            }
        }

        connection.start(queue: serverQueue)
        receiveWsMessage(on: connection, objId: objId)
    }

    private func receiveWsMessage(on connection: NWConnection, objId: ObjectIdentifier) {
        connection.receiveMessage { [weak self] content, context, _, error in
            guard let self = self else { return }

            if let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata {
                switch metadata.opcode {
                case .text:
                    if let data = content, let text = String(data: data, encoding: .utf8) {
                        self.clientsLock.lock()
                        let clientId = self.connectionToId[objId]
                        self.clientsLock.unlock()

                        if let clientId = clientId {
                            self.notifyListeners("clientMessage", data: [
                                "clientId": clientId,
                                "payload": text
                            ])
                        }
                    }
                case .close:
                    self.removeClient(objId: objId)
                    connection.cancel()
                    return
                default:
                    break
                }
            }

            if error != nil {
                self.removeClient(objId: objId)
                connection.cancel()
                return
            }

            self.receiveWsMessage(on: connection, objId: objId)
        }
    }

    private func sendWsText(_ text: String, to connection: NWConnection) {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        let data = Data(text.utf8)

        connection.send(content: data, contentContext: context, isComplete: true, completion: .contentProcessed { _ in })
    }

    private func removeClient(objId: ObjectIdentifier) {
        clientsLock.lock()
        let clientId = connectionToId.removeValue(forKey: objId)
        if let id = clientId {
            clients.removeValue(forKey: id)
        }
        clientsLock.unlock()

        if let id = clientId {
            notifyListeners("clientDisconnected", data: ["clientId": id])
        }
    }

    // MARK: - Network Interface Detection

    private func interfacePriority(_ name: String) -> Int {
        // Hotspot personale su iOS usa bridge100 / ap1
        if name.hasPrefix("bridge") || name.hasPrefix("ap") { return 0 }
        // Wi-Fi principale su iOS e macOS e' en0
        if name == "en0" { return 1 }
        // Altre interfacce Ethernet/USB LAN su macOS (en1, en2...)
        if name.hasPrefix("en") { return 2 }
        return Int.max
    }

    private func getNetworkInfoInternal(httpPort: Int, wsPort: Int) -> [String: Any] {
        var bestIp: String? = nil
        var fallbackSiteLocal: String? = nil
        var bestPriority = Int.max

        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        if getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr {
            defer { freeifaddrs(ifaddr) }

            var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
            while let current = ptr {
                let flags = Int32(current.pointee.ifa_flags)
                let isUp = (flags & IFF_UP) != 0
                let isLoopback = (flags & IFF_LOOPBACK) != 0
                let isP2P = (flags & IFF_POINTOPOINT) != 0

                if isUp && !isLoopback && !isP2P, let addr = current.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                    let name = String(cString: current.pointee.ifa_name).lowercased()

                    // Esclude rete cellulare (pdp_ip*), VPN (utun*, ipsec*, ppp*) e Apple Wireless Direct Link (awdl*)
                    if !name.hasPrefix("pdp_ip") && !name.hasPrefix("utun") && !name.hasPrefix("ipsec")
                        && !name.hasPrefix("ppp") && !name.hasPrefix("awdl") && !name.hasPrefix("llw") {

                        var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                        if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                            let ip = String(cString: hostname)
                            if !ip.hasPrefix("127.") {
                                let priority = interfacePriority(name)
                                if priority != Int.max {
                                    if priority < bestPriority {
                                        bestIp = ip
                                        bestPriority = priority
                                    }
                                } else if isPrivateIp(ip) && fallbackSiteLocal == nil {
                                    fallbackSiteLocal = ip
                                }
                            }
                        }
                    }
                }
                ptr = current.pointee.ifa_next
            }
        }

        if bestIp == nil {
            bestIp = fallbackSiteLocal
        }

        let hasLanIp = (bestIp != nil && !(bestIp!.isEmpty))
        let resolvedIp = hasLanIp ? bestIp! : ""
        let httpUrl = hasLanIp ? "http://\(resolvedIp):\(httpPort)" : ""
        let wsUrl = hasLanIp ? "ws://\(resolvedIp):\(wsPort)" : ""

        return [
            "ip": resolvedIp,
            "httpPort": httpPort,
            "wsPort": wsPort,
            "httpUrl": httpUrl,
            "wsUrl": wsUrl,
            "joinUrl": httpUrl,
            "hasLanIp": hasLanIp
        ]
    }

    private func isPrivateIp(_ ip: String) -> Bool {
        return ip.hasPrefix("192.168.") || ip.hasPrefix("10.") || ip.hasPrefix("172.")
    }
}