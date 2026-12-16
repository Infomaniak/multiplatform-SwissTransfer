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
            url: "https://github.com/Infomaniak/multiplatform-SwissTransfer/releases/download/13.0.0/STCore.xcframework.zip",
            checksum: "beeab10f8323a8ffef187482a7cfb3e698b848b7b21e064f67eaa04bd168c94d"
        ),
    ]
)
