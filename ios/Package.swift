// swift-tools-version: 5.9
import PackageDescription
let package = Package(name: "SilvrCore", platforms: [.iOS(.v16), .macOS(.v13)], products: [.library(name: "SilvrCore", targets: ["SilvrCore"])], targets: [.target(name: "SilvrCore"), .testTarget(name: "SilvrCoreTests", dependencies: ["SilvrCore"])])
