import SwiftUI

@main
struct AIGlancesApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            SettingsView()
                .environment(model)
                .onOpenURL { model.open($0) }
                .onChange(of: phase, initial: true) { _, phase in
                    if phase == .active { Task { await model.activate() } }
                }
        }
    }
}
