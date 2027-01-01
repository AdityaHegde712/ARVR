// swift-tools-version: 5.9
import PackageDescription

// The room rules, fit checks, catalog and scan client, without any UI, so they can be tested on a
// Mac with `swift test --package-path ios`. The app in App/ uses this package.
let package = Package(
    name: "RoomCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "RoomCore", targets: ["RoomCore"])],
    targets: [
        .target(name: "RoomCore"),
        .testTarget(name: "RoomCoreTests", dependencies: ["RoomCore"]),
    ]
)
