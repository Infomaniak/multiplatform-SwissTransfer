// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "SwissTransfer-Multiplatform",
    platforms: [
        .iOS(.v14),
        .macOS(.v11)
    ],
    products: [
        .library(name: "STCore", targets: ["Core"]),
        .library(name: "STDatabase", targets: ["Database"]),
        .library(name: "STNetwork", targets: ["Network"])
    ],
    targets: [
        .binaryTarget(
            name: "Core",
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/ios-snapshot-12.0.3-202612021324-46889838142-1/STCore.xcframework.zip",
            checksum: "9a49e116acca08c02f39514bb7a7e1f00c23c769145000a14d0be892020aaabd"
        ),
        .binaryTarget(
            name: "Database",
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/ios-snapshot-12.0.3-202612021324-46889838142-1/STDatabase.xcframework.zip",
            checksum: "d9336926342fe134ac42ecb46c4390ca494e9abc60d0aa1742f0f23ecf36d8c9"
        ),
        .binaryTarget(
            name: "Network",
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/ios-snapshot-12.0.3-202612021324-46889838142-1/STNetwork.xcframework.zip",
            checksum: "fcc6e2a2545625ffbc27379d3fb0fcc49527bffdaec691a178fe3843495fd370"
        ),
    ]
)
