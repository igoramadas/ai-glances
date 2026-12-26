import SwiftUI

/// Connects the companion server, or shows the one that is connected.
struct ServerView: View {
    private static let guide = URL(string: "https://github.com/igoramadas/ai-glances/tree/master/companion#readme")!

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    /// From the server's QR code. Nothing is sent to its address before the user taps Connect.
    let link: SetupLink?

    @State private var address = ""
    @State private var token = ""
    @State private var isRelay = false
    @State private var isEditing = false
    @State private var isBusy = false
    @State private var isConfirming = false
    @State private var problem: String?

    private var url: String? { serverUrl(address) }
    private var isDemo: Bool { url == DemoServer.address }
    private var isComplete: Bool { isDemo || (!address.isEmpty && !token.isEmpty) }

    var body: some View {
        let server = model.state.server
        NavigationStack {
            Form {
                Section {
                    SheetHeader(title: "Companion server", subtitle: server.map(\.summary) ?? "All your providers with one connection") {
                        Glyph { Image(systemName: "server.rack") }
                    }
                    if server?.isDemo == true {
                        Text(Texts.demo)
                        if let real = model.state.paused?.server { Text(Texts.keeps(real)) }
                    } else if let server {
                        if let error = server.error { ProblemText(error.serverProblem(server.url)) }
                        else if !model.state.accounts.values.contains(where: \.fromServer) { Text("Connected, but no provider is set up there yet.") }
                        else if let time = server.fetchedAt { Text(Formats().updated(time)) }
                    } else {
                        Text("A small program for the computer where you use your AI tools. It reads the usage of all your providers there.")
                    }
                }
                // The demo has no address or token to change, and the server from before it is the one a new address replaces.
                if isEditing { form(model.state.paused?.server ?? (server?.isDemo == true ? nil : server)) }
                else if server?.isDemo == true { leaveDemo }
                else if server != nil { actions }
            }
            .navigationTitle("Companion server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { dismiss() } }
                if isEditing {
                    ToolbarItem(placement: .confirmationAction) {
                        if isBusy { ProgressView() } else { Button(isDemo ? "Start demo" : "Connect", action: connect).disabled(!isComplete) }
                    }
                }
            }
        }
        // A new code can be scanned while this is open.
        .onChange(of: link, initial: true) {
            address = link?.url ?? server?.url ?? ""
            token = link?.token ?? ""
            isRelay = link?.isRelay ?? server?.isRelay ?? false
            isEditing = server == nil || link != nil || server?.error == .signIn
            problem = nil
        }
    }

    @ViewBuilder private func form(_ server: Server?) -> some View {
        if link == nil {
            Section {
                // A binding of its own: what a scanned or pasted code sets must not be cleared again.
                Picker("Connection", selection: Binding(get: { isRelay }, set: { choose($0) })) {
                    Text("Your address").tag(false)
                    Text("AI Glances relay").tag(true)
                }
                .pickerStyle(.segmented)
                Text(isRelay
                    ? "No domain or VPN needed. Start the program on your computer and run “npm run relay”. Then scan the code with the Camera app, or copy the relay code here."
                    : "Start it on your computer and run “npm run link”. Then scan the code with the Camera app, or copy the address and token here.")
                Link("Setup guide", destination: Self.guide)
            }
        }
        // The relay's own address needs no field.
        if !isRelay || address != Relay.url {
            Section {
                TextField("192.168.1.20:8377", text: $address)
                    .accessibilityLabel("Address")
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(isDemo ? .go : .next)
                    .onSubmit { if isDemo { connect() } }
                    .onChange(of: address) {
                        // The link itself can be pasted here too.
                        if let pasted = SetupLink(address) { paste(pasted) }
                    }
                // What was typed is completed, so say with what.
                if let url, !isDemo, url != address.trimmingCharacters(in: .whitespaces) {
                    Text("Connects to \(url)").font(.footnote).foregroundStyle(.secondary)
                }
                if isDemo, let problem { ProblemText(problem) }
            } header: {
                Text("Address")
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    if isDemo {
                        Text("Starts the demo: made-up figures, without a server or a token.")
                        if let server { Text(Texts.keeps(server)) }
                        Text(verbatim: "For a server with this name, type its full address, like http://demo:8377.")
                    } else if address.isEmpty {
                        Text("No server yet? Type “demo” to try the app with sample data.")
                    }
                }
            }
        }
        if !isDemo {
            Section {
                SecretField(label: isRelay ? "Relay code" : "Token", text: $token).onSubmit(connect)
                    .onChange(of: token) {
                        if let pasted = SetupLink(token) { paste(pasted) }
                    }
                if let problem { ProblemText(problem) }
            } header: {
                Text(isRelay ? "Relay code" : "Token")
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    if let old = server?.url, let url, old != url { Text("This replaces \(old).") }
                    if url?.hasPrefix("http:") == true {
                        Text("Plain HTTP isn't encrypted. That is usually fine on a home network or VPN you trust. On other Wi-Fi, a device at the same address could receive your token. HTTPS avoids that.")
                    }
                    Text(isRelay
                        ? "Your computer encrypts the figures with this code, so the relay can't read them. It keeps only the latest upload, for up to a day. The code stays in this device's Keychain and is never sent."
                        : "The token is kept in this device's Keychain, never copied to another device, and sent only to this address.")
                }
            }
        }
    }

    private func choose(_ relay: Bool) {
        isRelay = relay
        address = relay ? Relay.url : ""
        token = ""
        problem = nil
    }

    private func paste(_ pasted: SetupLink) {
        address = pasted.url
        token = pasted.token
        isRelay = pasted.isRelay
    }

    private var leaveDemo: some View {
        Section {
            Button("Leave demo") {
                Task {
                    problem = await model.leaveDemo()
                    if problem == nil { dismiss() }
                }
            }
            if let problem { ProblemText(problem) }
        }
    }

    private var actions: some View {
        Section {
            Button("Change address or token") { isEditing = true }
            Button("Disconnect", role: .destructive) { isConfirming = true }
                .confirmationDialog("Disconnect the server?", isPresented: $isConfirming, titleVisibility: .visible) {
                    Button("Disconnect", role: .destructive) {
                        Task {
                            problem = await model.disconnectServer()
                            if problem == nil { dismiss() }
                        }
                    }
                } message: {
                    Text("The token is deleted from this device. Widgets that show its providers stay, but stop updating.")
                }
            if let problem { ProblemText(problem) }
        }
    }

    private func connect() {
        guard !isBusy, isComplete else { return }
        guard let url else {
            problem = "This isn't an address. It looks like 192.168.1.20:8377 or https://server.example."
            return
        }
        // Before anything is sent: what was typed may be a code without its beginning.
        if isRelay, !isDemo, !Relay.isValid(token.trimmingCharacters(in: .whitespacesAndNewlines)) {
            problem = "That isn't a relay code. It starts with “relay_”, and “npm run relay” shows it in full."
            return
        }
        problem = nil
        isBusy = true
        Task {
            problem = await model.connectServer(url, token: token.trimmingCharacters(in: .whitespacesAndNewlines), isRelay: isRelay)
            isBusy = false
            if problem == nil { dismiss() }
        }
    }
}

/// What the app says about the demo in more than one place.
enum Texts {
    static let demo = "The figures here and in your widgets are made up. They change with every refresh, and the demo sends nothing anywhere."

    static func keeps(_ server: Server) -> String { "\(server.url) stays saved and comes back when you leave the demo." }
}

extension Server {
    /// Its address, or what the demo is.
    var summary: String { isDemo ? "Made-up figures, no server" : url }
}
