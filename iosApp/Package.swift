// swift-tools-version: 5.9
import PackageDescription
let package = Package(name: "RupeeFlowCore", platforms: [.iOS(.v16)], products: [.library(name: "RupeeFlowCore", targets: ["RupeeFlowCore"])], targets: [.target(name: "RupeeFlowCore"), .testTarget(name: "RupeeFlowCoreTests", dependencies: ["RupeeFlowCore"])])
