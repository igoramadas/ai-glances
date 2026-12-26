// swift-tools-version: 6.0
import PackageDescription

// Only AIGlances/Core and its tests, for `swift test` on any computer. The app itself is built from project.yml.
let package = Package(
    name: "AIGlancesCore",
    platforms: [.macOS(.v15)],
    // Apple's platforms have CryptoKit. Elsewhere the tests need the same API from swift-crypto.
    dependencies: [.package(url: "https://github.com/apple/swift-crypto.git", from: "3.0.0")],
    targets: [
        .target(
            name: "AIGlances",
            dependencies: [.product(name: "Crypto", package: "swift-crypto", condition: .when(platforms: [.linux, .windows]))],
            path: "AIGlances/Core"
        ),
        .testTarget(name: "AIGlancesTests", dependencies: ["AIGlances"], path: "Tests"),
    ]
)
