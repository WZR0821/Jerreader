// Jerreader 2.10.0 拍照导入：本机模型展平（UVDoc，Core ML fp16，15.5 MB，计算单元 .all）。
//
// 输入名 image，1×3×712×488 的 Float32（核心的 `uvModelInput` 给 CHW、已除以 255）；
// 输出名 grid2d，1×2×45×31 的 Float32，核心的 GridMap 用。导出方法见 scan-eval/modeltier/uvdoc_export.py。
// 设置里“本机模型展平”关掉时不加载模型、核心的 deepFlatten 也关。

import CoreML
import Foundation

protocol PhotoScanFlattenModeling: Sendable {
    /// 成功给出 2×45×31 的网格（按 CHW 摊平），失败给 nil（核心退回本地展平）。
    func run(_ input: [Float]) async -> [Float]?
}

final class PhotoScanFlattenModel: PhotoScanFlattenModeling, @unchecked Sendable {
    /// 应用包里的编译后模型（Xcode 把 UVDocFlatten.mlpackage 编成 UVDocFlatten.mlmodelc）。
    static let bundledName = "UVDocFlatten"

    private let model: MLModel
    private let inputName: String
    private let outputName: String

    init?(modelURL: URL, inputName: String = "image", outputName: String = "grid2d") {
        let config = MLModelConfiguration()
        config.computeUnits = .all
        guard let m = try? MLModel(contentsOf: modelURL, configuration: config) else { return nil }
        model = m
        self.inputName = inputName
        self.outputName = outputName
    }

    /// 应用包里的模型；没有（或加载失败）得 nil。
    static func loadBundled(bundle: Bundle = .main) -> PhotoScanFlattenModel? {
        guard let url = bundle.url(forResource: bundledName, withExtension: "mlmodelc") else { return nil }
        return PhotoScanFlattenModel(modelURL: url)
    }

    /// 应用里用的：包里有模型文件才返回，模型本身第一次用到时才在后台线程加载（15 MB、.all 计算单元的首次加载
    /// 可能要几秒，不能放在打开校对页的主线程上）；加载失败时 `run` 得 nil，核心退回本地展平。
    static func lazyBundled(bundle: Bundle = .main) -> PhotoScanFlattenModeling? {
        guard let url = bundle.url(forResource: bundledName, withExtension: "mlmodelc") else { return nil }
        return PhotoScanLazyFlattenModel(modelURL: url)
    }

    /// 测试用：把 .mlpackage 现场编译再加载。
    static func compileAndLoad(packageURL: URL) -> PhotoScanFlattenModel? {
        guard let compiled = try? MLModel.compileModel(at: packageURL) else { return nil }
        return PhotoScanFlattenModel(modelURL: compiled)
    }

    // In an async context the iOS SDK also offers an async overload with
    // default options. Keep the older macOS fallback unambiguously synchronous.
    private func synchronousPrediction(from provider: MLFeatureProvider) throws -> any MLFeatureProvider {
        try model.prediction(from: provider)
    }

    func run(_ input: [Float]) async -> [Float]? {
        let w = UVDoc.inputW, h = UVDoc.inputH
        guard input.count == 3 * w * h,
              let array = try? MLMultiArray(shape: [1, 3, NSNumber(value: h), NSNumber(value: w)], dataType: .float32) else { return nil }
        let copied = input.withUnsafeBufferPointer { src in
            guard let base = src.baseAddress else { return false }
            array.dataPointer.copyMemory(from: base, byteCount: src.count * MemoryLayout<Float>.size)
            return true
        }
        guard copied, !Task.isCancelled,
              let provider = try? MLDictionaryFeatureProvider(dictionary: [inputName: MLFeatureValue(multiArray: array)])
        else { return nil }
        // The host suite also targets macOS 13, where prediction is synchronous.
        let out: (any MLFeatureProvider)?
        if #available(macOS 14.0, iOS 17.0, *) {
            out = try? await model.prediction(from: provider, options: MLPredictionOptions())
        } else {
            out = try? synchronousPrediction(from: provider)
        }
        guard !Task.isCancelled, let grid = out?.featureValue(for: outputName)?.multiArrayValue else { return nil }
        return Self.flatten(grid)
    }

    /// 1×2×45×31 → [Float]（c, j, i 顺序）。按步长取，不假设连续。
    static func flatten(_ grid: MLMultiArray) -> [Float]? {
        let shape = grid.shape.map(\.intValue)
        guard shape == [1, 2, UVDoc.gridH, UVDoc.gridW] else { return nil }
        let st = grid.strides.map(\.intValue)
        var out = [Float](repeating: 0, count: 2 * UVDoc.gridH * UVDoc.gridW)
        switch grid.dataType {
        case .float32:
            let p = grid.dataPointer.bindMemory(to: Float.self, capacity: grid.count)
            for c in 0..<2 { for j in 0..<UVDoc.gridH { for i in 0..<UVDoc.gridW {
                out[(c * UVDoc.gridH + j) * UVDoc.gridW + i] = p[c * st[1] + j * st[2] + i * st[3]]
            } } }
        default:
            for c in 0..<2 { for j in 0..<UVDoc.gridH { for i in 0..<UVDoc.gridW {
                out[(c * UVDoc.gridH + j) * UVDoc.gridW + i] = grid[[0, c, j, i] as [NSNumber]].floatValue
            } } }
        }
        return out.allSatisfy({ $0.isFinite }) ? out : nil
    }
}

/// 第一次 `run` 时才加载模型（在后台线程，只加载一次，之后复用）。加载失败就一直得 nil。
final class PhotoScanLazyFlattenModel: PhotoScanFlattenModeling, @unchecked Sendable {
    private let load: @Sendable () -> PhotoScanFlattenModel?
    private let lock = NSLock()
    private var loading: Task<PhotoScanFlattenModel?, Never>?
    /// 测试用：加载过几次（应当 ≤ 1）。
    private(set) var loadCount = 0

    init(modelURL: URL) {
        load = { PhotoScanFlattenModel(modelURL: modelURL) }
    }

    /// 测试用：给一个自定义的加载函数。
    init(load: @escaping @Sendable () -> PhotoScanFlattenModel?) { self.load = load }

    /// 模型是否已经开始加载（界面创建时应为 false）。
    var hasStartedLoading: Bool { lock.withLock { loading != nil } }

    private func task() -> Task<PhotoScanFlattenModel?, Never> {
        lock.withLock {
            if let loading { return loading }
            loadCount += 1
            let load = self.load
            let made = Task.detached(priority: .userInitiated) { load() }
            loading = made
            return made
        }
    }

    func run(_ input: [Float]) async -> [Float]? {
        guard let model = await task().value else { return nil }
        return await model.run(input)
    }
}
