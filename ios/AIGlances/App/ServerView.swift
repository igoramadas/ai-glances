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
    @State private var isEditing = false
    @State private var isBusy = false
    @State private var isConfirming = false
    @State private var problem: String?

    private var url: String? { serverUrl(address) }

    var body: some View {
        let server = model.state.server
        NavigationStack {
            Form {
                Section {
                    SheetHeader(title: "Companion server", subtitle: server?.url ?? "All your providers with one connection") {
                        Glyph { Image(systemName: "server.rack") }
                    }
                    if let server {
                        if let error = server.error { ProblemText(error.serverProblem(server.url)) }
                        else if !model.state.accounts.values.contains(where: \.fromServer) { Text("Connected, but no provider is set up there yet.") }
                        else if let time = server.fetchedAt { Text(Formats().updated(time)) }
                    } else {
                        Text("A small program for the computer where you use your AI tools. It reads the usage of all your providers there, and this app asks only that computer.")
                    }
                }
                if isEditing { form(server) } else if server != nil { actions }
            }
            .navigationTitle("Companion server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { dismiss() } }
                if isEditing {
                    ToolbarItem(placement: .confirmationAction) {
                        if isBusy { ProgressView() } else { Button("Connect", action: connect).disabled(address.isEmpty || token.isEmpty) }
                    }
                }
            }
        }
        // A new code can be scanned while this is open.
        .onChange(of: link, initial: true) {
            address = link?.url ?? server?.url ?? ""
            token = link?.token ?? ""
            isEditing = server == nil || link != nil || server?.error == .signIn
            problem = nil
        }
    }

    @ViewBuilder private func form(_ server: Server?) -> some View {
        if link == nil {
            Section {
                Text("Start it on your computer and run “npm run link”. Then scan the code with the Camera app, or copy the address and token here.")
                Link("Setup guide", destination: Self.guide)
            }
        }
        Section {
            TextField("192.168.1.20:8377", text: $address)
                .accessibilityLabel("Address")
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.next)
                .onChange(of: address) {
                    // The link itself can be pasted here too.
                    guard let pasted = SetupLink(address) else { return }
                    address = pasted.url
                    token = pasted.token
                }
            // What was typed is completed, so say with what.
            if let url, url != address.trimmingCharacters(in: .whitespaces) {
                Text("Connects to \(url)").font(.footnote).foregroundStyle(.secondary)
            }
        } header: {
            Text("Address")
        }
        Section {
            SecretField(label: "Token", text: $token).onSubmit(connect)
            if let problem { ProblemText(problem) }
        } header: {
            Text("Token")
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                if let old = server?.url, let url, old != url { Text("This replaces \(old).") }
                if url?.hasPrefix("http:") == true {
                    Text("Plain HTTP isn't encrypted. That is usually fine on a home network or VPN you trust. On other Wi-Fi, a device at the same address could receive your token. HTTPS avoids that.")
                }
                Text("The token is kept in this device's Keychain, never copied to another device, and sent only to this address.")
            }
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
        guard !isBusy, !address.isEmpty, !token.isEmpty else { return }
        guard let url else {
            problem = "This isn't an address. It looks like 192.168.1.20:8377 or https://server.example."
            return
        }
        problem = nil
        isBusy = true
        Task {
            problem = await model.connectServer(url, token: token.trimmingCharacters(in: .whitespacesAndNewlines))
            isBusy = false
            if problem == nil { dismiss() }
        }
    }
}
