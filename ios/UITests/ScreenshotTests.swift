import XCTest

/// Drives the demo (`-AIGlancesDemo`, debug builds only), places every widget on the Home Screen and saves screenshots.
/// They are attached to the test result, and also written to the folder in `SCREENSHOTS` when that is set. Dark mode and
/// the text size are settings of the simulator, which a test can't change: set them first, and name them in `LOOK`.
@MainActor
final class ScreenshotTests: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private var isPad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    override func setUp() async throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
    }

    override func tearDown() async throws {
        // Says what was on the screen when an element wasn't found.
        guard let run = testRun, run.failureCount > 0 else { return }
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
        tap("Add List widget")
        find(app.buttons["Glass"]).tap()
        save("app-add-list")
        app.buttons["Close"].firstMatch.tap()
        let copilot = button("GitHub Copilot")
        for _ in 0..<6 where !(copilot.exists && copilot.isHittable) { app.swipeUp() }
        save("app-providers")
        copilot.tap()
        let barColor = find(button("Bar color"))
        save("app-copilot")
        // On a page of its own, because a menu leaves out the swatches.
        barColor.tap()
        find(app.navigationBars["Bar color"])
        save("app-bar-color")
        tap("Teal")
        find(app.navigationBars["GitHub Copilot"])
        XCTAssertEqual(barColor.value as? String, "Teal")
        save("app-bar-color-chosen")
        app.buttons["Close"].firstMatch.tap()
        // The last row: a list doesn't create the rows below the screen.
        let source = app.buttons["Source code"]
        for _ in 0..<8 where !(source.exists && source.isHittable) { app.swipeUp() }
        find(source)
        find(app.buttons["Privacy policy"])
        save("app-about")
    }

    func testWidgets() {
        launch("-AIGlancesDemo", "-AIGlancesDemoTheme", "material")
        find(button("Claude"))
        if app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Nothing on your Home Screen'")).firstMatch.exists {
            openLastPage()
            // The gallery shows Square, Bar, List medium and List large, in this order.
            for page in [0, 1, 3] { addWidget(page) }
            let done = springboard.buttons["Done"]
            if done.waitForExistence(timeout: 5) { done.tap() }
        }
        captureWidgets("material")

        launch("-AIGlancesDemo", "-AIGlancesDemoTheme", "glass")
        find(button("Claude"))
        save("app-placed-widgets")
        captureWidgets("glass")

        find(springboard.buttons["Refresh"].firstMatch).tap()
        sleep(3)
        XCTAssertNotEqual(app.state, .runningForeground, "The refresh button opened the app")
    }

    /// iOS takes the colors and the background away in these. Runs after `testWidgets`, which places the widgets.
    func testWidgetsWithoutColors() throws {
        try XCTSkipIf(isPad, "The Customize panel of iPadOS keeps animating, so a test can't get past it")
        for look in ["Clear", "Tinted", "Default"] {
            openLastPage()
            springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.72)).press(forDuration: 2)
            find(springboard.buttons["Edit"]).tap()
            find(springboard.buttons["Customize"]).tap()
            find(springboard.descendants(matching: .any)[look].firstMatch).tap()
            sleep(1)
            XCUIDevice.shared.press(.home)
            sleep(1)
            if look != "Default" { captureWidgets(look.lowercased()) }
        }
    }

    /// The demo that anyone can start, also in a release: from the address "demo" to widgets, and out again. Runs after
    /// `testWidgets`, which places the widgets, and changes dark mode itself.
    func testWidgetsWithoutServer() {
        launch()
        tap("Set up the server")
        let address = find(app.textFields["Address"])
        save("demo-setup")
        address.tap()
        address.typeText("Demo")
        save("demo-typed")
        tap("Start demo")
        find(app.staticTexts["You're in the demo"])
        for look in [XCUIDevice.Appearance.light, .dark] {
            XCUIDevice.shared.appearance = look
            let suffix = look == .dark ? "-dark" : ""
            save("demo-app\(suffix)")
            for _ in 0..<2 { app.swipeUp() }
            save("demo-providers\(suffix)")
            app.activate()
            for _ in 0..<4 { app.swipeDown() }
        }
        XCUIDevice.shared.appearance = .light
        tap("Demo")
        save("demo-server")
        app.buttons["Close"].firstMatch.tap()

        captureWidgets("demo")
        let claude = springboard.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Claude, Demo,'")).firstMatch
        let before = find(claude).label
        for _ in 0..<6 where claude.label == before {
            find(springboard.buttons["Refresh"].firstMatch).tap()
            sleep(3)
        }
        XCTAssertNotEqual(claude.label, before, "The refresh button changed nothing")
        XCUIDevice.shared.appearance = .dark
        captureWidgets("demo-dark")
        XCUIDevice.shared.appearance = .light

        launch()
        find(app.staticTexts["You're in the demo"])
        tap("Leave demo")
        find(button("Set up the server"))
        XCTAssertFalse(app.staticTexts["You're in the demo"].exists)
        XCTAssertFalse(app.staticTexts["Connected"].exists)
        captureWidgets("after-demo")
        XCTAssertFalse(claude.exists, "A widget still shows the demo")
    }

    /// The last page of the Home Screen has the most room. After it comes the App Library.
    private func openLastPage() {
        XCUIDevice.shared.press(.home)
        sleep(1)
        let library = springboard.searchFields["App Library"]
        for _ in 0..<5 where !library.isHittable {
            springboard.swipeLeft()
            sleep(1)
        }
        springboard.swipeRight()
        sleep(1)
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

    /// The widgets don't all fit on one page of an iPhone, so this takes two.
    private func captureWidgets(_ name: String) {
        openLastPage()
        // iOS takes a while to redraw all widgets.
        sleep(10)
        save("widgets-\(name)-1")
        springboard.swipeRight()
        save("widgets-\(name)-2")
        springboard.swipeLeft()
        sleep(1)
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
        let look = ProcessInfo.processInfo.environment["LOOK"].map { "-\($0)" } ?? ""
        let file = "\(isPad ? "ipad" : "iphone")-\(name)\(look)"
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
