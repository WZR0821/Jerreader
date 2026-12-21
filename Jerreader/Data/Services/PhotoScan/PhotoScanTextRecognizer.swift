// Jerreader 2.10.0 拍照导入：判方向用的识字（核心只管怎么用分数，识字由这里注入）。
//
// 核心给一张重排或转好的灰度图，要的是每一行的“假名数、汉字数、这一行从左往右在图上的横向分量”
// （正 = 字是正的；Vision 会自动把倒置的横行转过来读，但观测的 TR 在 TL 左边）。照 scan-eval/tool/OCR.swift 的 visionLines。

import CoreGraphics
import Foundation
import Vision

protocol PhotoScanTextRecognizing: Sendable {
    func read(_ page: Plane) async -> [TextObservation]
}

struct PhotoScanVisionRecognizer: PhotoScanTextRecognizing {
    init() {}

    func read(_ page: Plane) async -> [TextObservation] {
        guard !Task.isCancelled else { return [] }
        return autoreleasepool { observations(page) }
    }

    private func observations(_ page: Plane) -> [TextObservation] {
        guard let cg = PhotoScanImageIO.cgImage(gray: page) else { return [] }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        request.recognitionLanguages = ["ja-JP"]
        try? VNImageRequestHandler(cgImage: cg, options: [:]).perform([request])
        return (request.results ?? []).compactMap { o in
            guard let t = o.topCandidates(1).first else { return nil }
            let c = Self.count(t.string)
            return TextObservation(kana: c.kana, kanji: c.kanji, dirX: Double(o.topRight.x - o.topLeft.x))
        }
    }

    /// 平假名、片假名（含长音、小片假名扩展）算假名；CJK 统一汉字算汉字。
    static func count(_ s: String) -> (kana: Int, kanji: Int) {
        var kana = 0, kanji = 0
        for u in s.unicodeScalars {
            let v = u.value
            if (0x3041...0x309F).contains(v) || (0x30A0...0x30FF).contains(v) || (0x31F0...0x31FF).contains(v) { kana += 1 }
            else if (0x4E00...0x9FFF).contains(v) || (0x3400...0x4DBF).contains(v) { kanji += 1 }
        }
        return (kana, kanji)
    }
}
