import SwiftUI

/// Shows one provider and how it is read. Its key can be set up here, unless only the server can read it.
struct ProviderView: View {
    /// GitHub's published AI credits per month, December 2026. Only a shortcut: the user can type any number.
    private static let copilotPlans = [("Pro", 1500), ("Pro+", 7000), ("Max", 20_000)]

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    let info: ProviderInfo

    @State private var key = ""
    @State private var allowance = ""
    @State private var entersKey = false
    @State private var isBusy = false
    @State private var isConfirming = false
    @State private var problem: String?
    @State private var colorProblem: String?
    @State private var isSavingColor = false

    private var account: Account? { model.state.accounts[info.id] }
    private var ownAccount: Account? { account?.fromServer == false ? account : nil }
    private var newAllowance: Int? { Int(allowance).flatMap { $0 > 0 ? $0 : nil } }

    var body: some View {
        let record = model.state.usage[info.id]
        let server = model.state.server
        let fromServer = account?.fromServer == true
        NavigationStack {
            Form {
                Section {
                    SheetHeader(title: info.name, subtitle: model.state.isDemo(info.id) ? "Demo, made-up figures" : fromServer ? "From your server" : info.route.text) {
                        Monogram(info: info, isActive: account != nil || info.adapter != nil)
                    }
                    if let problem = record?.problem(server: fromServer ? server : nil) { ProblemText(problem) }
                    ForEach(Array((record?.report?.meters ?? []).enumerated()), id: \.offset) { MeterRow(meter: $0.element) }
                }
                Section {
                    // The notes of a provider with an adapter are about using a key on this device.
                    if info.adapter == nil || !fromServer || entersKey { Text(info.notes) }
                    if account == nil, let reason = server?.missing[info.id] { Text(server?.isDemo == true ? reason : "Your server says: \(reason)") }
                    if server?.isDemo == false && entersKey { Text("With a key here, this app asks \(info.name) directly instead of your server.") }
                    if info.adapter == nil, let link = URL(string: info.link) { Link("Open the provider's page", destination: link) }
                }
                if entersKey { keyForm }
                if info.asksAllowance && (entersKey || ownAccount != nil) { allowanceForm }
                widgetColor
                actions(server)
            }
            .navigationTitle(info.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if isBusy {
                        ProgressView()
                    } else if entersKey {
                        Button("Connect", action: connect).disabled(key.isEmpty)
                    } else if let ownAccount, info.asksAllowance, newAllowance != ownAccount.monthlyAllowance {
                        Button("Save") { run { await model.setAllowance(info.id, newAllowance) } }
                    }
                }
            }
        }
        .onAppear {
            allowance = ownAccount?.monthlyAllowance.map(String.init) ?? ""
            entersKey = info.adapter != nil && account?.fromServer != true && (account == nil || record?.error == .signIn)
        }
    }

    private var keyForm: some View {
        Section {
            Text(info.steps)
            if let link = URL(string: info.link) { Link("Get a key", destination: link) }
            SecretField(label: info.keyLabel, text: $key).onSubmit(connect)
            if let problem { ProblemText(problem) }
        } header: {
            Text(info.keyLabel)
        } footer: {
            Text("Kept in this device's Keychain, never copied to another device, and sent only to \(info.host).")
        }
    }

    private var allowanceForm: some View {
        Section {
            TextField("Optional", text: $allowance)
                .keyboardType(.asciiCapableNumberPad)
                .accessibilityLabel("Monthly allowance")
                .onChange(of: allowance) { allowance = String(allowance.filter { $0.isASCII && $0.isNumber }.prefix(9)) }
            ViewThatFits(in: .horizontal) {
                HStack { plans }
                VStack(alignment: .leading) { plans }
            }
        } header: {
            Text("Monthly allowance")
        } footer: {
            Text("Shows your use as a percentage. Without it you see the credits used.")
        }
    }

    private var plans: some View {
        ForEach(Self.copilotPlans, id: \.0) { plan, credits in
            Button("\(plan): \(credits.formatted())") { allowance = String(credits) }.buttonStyle(.bordered).controlSize(.small)
        }
    }

    private var widgetColor: some View {
        Section {
            Picker("Bar color", selection: Binding(
                get: { model.state.providerColors[info.id] },
                set: { rgb in
                    isSavingColor = true
                    Task {
                        colorProblem = await model.setProviderColor(info.id, rgb)
                        isSavingColor = false
                    }
                }
            )) {
                colorOption("Default", rgb: info.defaultColor).tag(nil as Int?)
                ForEach(WidgetBackground.allCases, id: \.self) { choice in
                    if let rgb = choice.rgb {
                        colorOption(choice.rawValue.capitalized, rgb: rgb).tag(rgb as Int?)
                    }
                }
            }
            // A menu would leave out the swatches: it only shows text and images.
            .pickerStyle(.navigationLink)
            .disabled(isSavingColor)
            if let colorProblem { ProblemText(colorProblem) }
        } footer: {
            Text("Used by widgets with Bar Color set to Provider.")
        }
    }

    private func colorOption(_ name: String, rgb: Int) -> some View {
        Label {
            Text(name)
        } icon: {
            Circle().fill(RGB(rgb).color)
                .overlay { Circle().strokeBorder(.secondary, lineWidth: 1) }
                .frame(width: 14, height: 14)
        }
    }

    @ViewBuilder private func actions(_ server: Server?) -> some View {
        if ownAccount != nil {
            Section {
                if !entersKey { Button("Replace key") { entersKey = true } }
                Button("Disconnect", role: .destructive) { isConfirming = true }
                    .confirmationDialog("Disconnect \(info.name)?", isPresented: $isConfirming, titleVisibility: .visible) {
                        Button("Disconnect", role: .destructive) { run { await model.disconnect(info.id) } }
                    } message: {
                        Text("The key is deleted from this device. Widgets that show \(info.name) stay, but stop updating unless your server has it.")
                    }
                if !entersKey, let problem { ProblemText(problem) }
            }
        } else if !entersKey {
            Section {
                Button(server == nil ? "Set up the server" : "Server settings") { model.sheet = .server(nil) }
                if info.adapter != nil { Button("Use an API key instead") { entersKey = true } }
            }
        } else if server == nil {
            Section {
                Button("Set up the server instead") { model.sheet = .server(nil) }
            } footer: {
                Text("The companion server reads all your providers, so you need no key here.")
            }
        }
    }

    private func connect() {
        guard !key.isEmpty else { return }
        let key = key.trimmingCharacters(in: .whitespacesAndNewlines)
        run { await model.connect(info, key: key, allowance: newAllowance) }
    }

    /// Closes the sheet when `action` returns no problem.
    private func run(_ action: @escaping @MainActor () async -> String?) {
        guard !isBusy else { return }
        isBusy = true
        problem = nil
        Task {
            problem = await action()
            isBusy = false
            if problem == nil { dismiss() }
        }
    }
}
