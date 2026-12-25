// swift-tools-version: 6.0
import PackageDescription

// Only AIGlances/Core and its tests, for `swift test` on any computer. The app itself is built from project.yml.
let package = Package(
    name: "AIGlancesCore",
    platforms: [.macOS(.v15)],
    targets: [
        .target(name: "AIGlances", path: "AIGlances/Core"),
        .testTarget(name: "AIGlancesTests", dependencies: ["AIGlances"], path: "Tests"),
    ]
)
