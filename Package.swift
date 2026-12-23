// swift-tools-version:5.10
import PackageDescription

let package = Package(
    name: "SwissTransfer-Multiplatform",
    platforms: [
        .iOS(.v14),
        .macOS(.v11)
    ],
    products: [
        .library(name: "STCore", targets: ["Core"])
    ],
    targets: [
        .binaryTarget(
            name: "Core",
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/13.0.1/STCore.xcframework.zip",
            checksum: "35482fd28ca1edc79880976de11b8c500d896789fa464eaf1e391c2c5f9a4476"
        ),
    ]
)
