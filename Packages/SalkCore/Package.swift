// swift-tools-version: 6.0

import PackageDescription

let package = Package(
    name: "SalkCore",
    platforms: [
        .iOS(.v18),
        .macOS(.v14),
    ],
    products: [
        .library(
            name: "SalkCore",
            targets: ["SalkCore"]
        ),
    ],
    targets: [
        .target(
            name: "SalkCore",
            dependencies: []
        ),
        .testTarget(
            name: "SalkCoreTests",
            dependencies: ["SalkCore"]
        ),
    ]
)
