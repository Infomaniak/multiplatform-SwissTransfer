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
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/12.1.0/STCore.xcframework.zip",
            checksum: "a33aae6f3bbd121bbfc7f73b66cfe7de3369f7ad868e7b5488e194a764e4443b"
        ),
    ]
)
