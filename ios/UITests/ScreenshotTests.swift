import XCTest

/// Drives the demo (`-AIGlancesDemo`, debug builds only), places every widget on the Home Screen and saves screenshots.
/// They are attached to the test result, and also written to the folder in `SCREENSHOTS` when that is set.
@MainActor
final class ScreenshotTests: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private var isPad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    override func setUp() async throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        XCUIDevice.shared.appearance = .light
    }

    override func tearDown() async throws {
        // Says what was on the screen when an element wasn't found.
        guard let run = testRun, !run.hasSucceeded else { return }
        for (name, element) in [("app", app), ("springboard", springboard)] where element.state != .notRunning {
            let tree = element.debugDescription
            let attachment = XCTAttachment(string: tree)
            attachment.name = "\(name)-elements"
            attachment.lifetime = .keepAlways
            add(attachment)
            if let folder = ProcessInfo.processInfo.environment["SCREENSHOTS"], !folder.isEmpty {
                try tree.write(toFile: "\(folder)/\(isPad ? "ipad" : "iphone")-\(name)-elements.txt", atomically: true, encoding: .utf8)
            }
        }
        save("failure")
    }

    func testEmptyApp() {
        launch("-AIGlancesDemo", "empty")
        find(app.staticTexts["AI Glances"])
        save("app-empty")
        tap("Set up the server")
        find(app.buttons["Connect"])
        save("app-server")
    }

    func testApp() {
        launch("-AIGlancesDemo")
        find(button("Claude"))
        save("app")
        XCUIDevice.shared.appearance = .dark
        sleep(4)
        save("app-dark")
        XCUIDevice.shared.appearance = .light
        sleep(2)
        tap("Add List widget")
        find(app.buttons["Glass"]).tap()
        save("app-add-list")
        app.buttons["Close"].firstMatch.tap()
        let copilot = button("GitHub Copilot")
        for _ in 0..<6 where !(copilot.exists && copilot.isHittable) { app.swipeUp() }
        save("app-providers")
        copilot.tap()
        find(app.buttons["Replace key"])
        save("app-copilot")
    }

    func testWidgets() {
        launch("-AIGlancesDemo", "-AIGlancesDemoTheme", "material")
        find(button("Claude"))
        XCUIDevice.shared.press(.home)
        // The last page has the most room. After it comes the App Library.
        let library = springboard.searchFields["App Library"]
        for _ in 0..<5 where !library.isHittable {
            springboard.swipeLeft()
            sleep(1)
        }
        springboard.swipeRight()
        sleep(1)
        // The gallery shows Square, Bar, List medium and List large, in this order.
        for page in [0, 1, 3] { addWidget(page) }
        let done = springboard.buttons["Done"]
        if done.waitForExistence(timeout: 5) { done.tap() }
        captureWidgets("material")

        launch("-AIGlancesDemo", "-AIGlancesDemoTheme", "glass")
        find(button("Claude"))
        save("app-placed-widgets")
        XCUIDevice.shared.press(.home)
        captureWidgets("glass")
    }

    private func addWidget(_ page: Int) {
        let edit = springboard.buttons["Edit"]
        if !edit.exists { springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.72)).press(forDuration: 2) }
        find(edit).tap()
        find(springboard.buttons["Add Widget"]).tap()
        let search = find(springboard.searchFields["Search Widgets"])
        search.tap()
        search.typeText("AI Glances")
        // Not the app's own icon, which is on the page behind.
        let result = NSPredicate(format: "label BEGINSWITH 'AI Glances' AND elementType != %d", XCUIElement.ElementType.icon.rawValue)
        find(springboard.collectionViews.descendants(matching: .any).matching(result).firstMatch).tap()
        let add = find(springboard.buttons.matching(NSPredicate(format: "label ENDSWITH 'Add Widget'")).firstMatch)
        for _ in 0..<page {
            springboard.swipeLeft()
            sleep(1)
        }
        add.tap()
        sleep(2)
    }

    /// The widgets can be on two pages, so this takes both.
    private func captureWidgets(_ name: String) {
        sleep(6)
        for dark in [false, true] {
            XCUIDevice.shared.appearance = dark ? .dark : .light
            sleep(3)
            save("widgets-\(name)\(dark ? "-dark" : "")-1")
            springboard.swipeRight()
            sleep(2)
            save("widgets-\(name)\(dark ? "-dark" : "")-2")
            springboard.swipeLeft()
        }
        XCUIDevice.shared.appearance = .light
    }

    private func launch(_ arguments: String...) {
        app.launchArguments = arguments
        app.launch()
    }

    /// A row is one button, and its label starts with its title.
    private func button(_ title: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
    }

    private func tap(_ title: String) { find(button(title)).tap() }

    @discardableResult
    private func find(_ element: XCUIElement) -> XCUIElement {
        XCTAssertTrue(element.waitForExistence(timeout: 20), "\(element) isn't there")
        return element
    }

    private func save(_ name: String) {
        // Lets animations end.
        sleep(1)
        let screenshot = XCUIScreen.main.screenshot()
        let file = "\(isPad ? "ipad" : "iphone")-\(name)"
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = file
        attachment.lifetime = .keepAlways
        add(attachment)
        guard let folder = ProcessInfo.processInfo.environment["SCREENSHOTS"], !folder.isEmpty else { return }
        do {
            try FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
            try screenshot.pngRepresentation.write(to: URL(filePath: folder).appending(path: "\(file).png"))
        } catch {
            XCTFail("Could not save \(file): \(error)")
        }
    }
}
