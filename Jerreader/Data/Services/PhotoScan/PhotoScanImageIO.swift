// Jerreader 2.10.0 拍照导入：读图、写图、转向（ImageIO + CoreGraphics，不依赖 UIKit，host-test 也能跑）。
//
// 约定（两端一致）：照片先按 EXIF 转正、长边缩到 ≤ 3200，再交给核心；不做色彩管理（画进 sRGB 的 8 位缓冲，
// 插值关闭）。核心的输出页在校对阶段一律存无损 PNG，写漫画档时才压一次。参考：scan-eval/tool/IO.swift。

import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

enum PhotoScanImageIO {
    struct Metadata: Sendable {
        var captureTime: Date?
        var focal35: Double?
        var pixelWidth: Int
        var pixelHeight: Int
    }

    // MARK: - 读

    /// 拍摄时间（EXIF DateTimeOriginal，没有再用 DateTimeDigitized、TIFF DateTime）、35mm 等效焦距、像素尺寸。
    static func metadata(of url: URL) -> Metadata? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any] else { return nil }
        let pw = (props[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue ?? 0
        let ph = (props[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue ?? 0
        let exif = props[kCGImagePropertyExifDictionary] as? [CFString: Any]
        let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any]
        var focal = (exif?[kCGImagePropertyExifFocalLenIn35mmFilm] as? NSNumber)?.doubleValue
        if let f = focal, f <= 0 { focal = nil }
        let text = (exif?[kCGImagePropertyExifDateTimeOriginal] as? String)
            ?? (exif?[kCGImagePropertyExifDateTimeDigitized] as? String)
            ?? (tiff?[kCGImagePropertyTIFFDateTime] as? String)
        let sub = exif?[kCGImagePropertyExifSubsecTimeOriginal] as? String
        return Metadata(captureTime: text.flatMap { parseExifDate($0, subsec: sub) }, focal35: focal, pixelWidth: pw, pixelHeight: ph)
    }

    /// “2026:12:10 14:03:07” + 亚秒（“123” → 0.123）。只用来比先后，按 GMT 解析。
    static func parseExifDate(_ text: String, subsec: String?) -> Date? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(secondsFromGMT: 0)
        f.dateFormat = "yyyy:MM:dd HH:mm:ss"
        guard let base = f.date(from: text.trimmingCharacters(in: .whitespaces)) else { return nil }
        if let s = subsec?.trimmingCharacters(in: .whitespaces), !s.isEmpty, s.allSatisfy(\.isNumber), let v = Double("0." + s) {
            return base.addingTimeInterval(v)
        }
        return base
    }

    /// 读成 CGImage：按 EXIF 方向转正，长边不超过 `maxLong`（不放大）。
    static func loadCGImage(_ url: URL, maxLong: Int) -> CGImage? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any]
        let pw = (props?[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue ?? 0
        let ph = (props?[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue ?? 0
        let target = max(16, min(maxLong, max(pw, ph)))
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: target,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        return CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary)
    }

    /// 原样读（不缩、不转方向）：校对阶段自己写的 PNG 用。
    static func loadFullCGImage(_ url: URL) -> CGImage? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateImageAtIndex(src, 0, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary)
    }

    /// 读成核心要的 RGBImage（长边 ≤ maxLong，已转正）。
    static func loadRGB(_ url: URL, maxLong: Int = PhotoScanBatch.workLongSide) -> RGBImage? {
        autoreleasepool {
            guard let cg = loadCGImage(url, maxLong: maxLong) else { return nil }
            return rgbImage(from: cg)
        }
    }

    /// 画进 sRGB 的 8 位缓冲再拆成三个 Float 平面（不做色彩管理、不插值）。
    static func rgbImage(from cg: CGImage) -> RGBImage {
        let w = cg.width, h = cg.height
        var buf = [UInt8](repeating: 0, count: w * h * 4)
        buf.withUnsafeMutableBytes { raw in
            if let ctx = CGContext(data: raw.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                   space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) {
                ctx.interpolationQuality = .none
                ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
            }
        }
        return RGBImage(rgba: buf, width: w, height: h)
    }

    // MARK: - 转成 CGImage

    /// 单通道灰度（给识字用）。
    static func cgImage(gray p: Plane) -> CGImage? {
        var buf = [UInt8](repeating: 0, count: p.width * p.height)
        for i in 0..<buf.count { buf[i] = clampByte(p.data[i]) }
        guard let provider = CGDataProvider(data: Data(buf) as CFData) else { return nil }
        return CGImage(width: p.width, height: p.height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: p.width,
                       space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGBitmapInfo(rawValue: 0), provider: provider,
                       decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    }

    /// 输出页 → CGImage。灰度页存单通道（体积小），彩色页存 sRGB。
    static func cgImage(page img: RGBImage, gray: Bool) -> CGImage? {
        if gray { return cgImage(grayPage: img.luma()) }
        let rgba = img.toRGBA()
        guard let provider = CGDataProvider(data: Data(rgba) as CFData) else { return nil }
        return CGImage(width: img.width, height: img.height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: img.width * 4,
                       space: CGColorSpace(name: CGColorSpace.sRGB)!,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue), provider: provider,
                       decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    }

    private static func cgImage(grayPage p: Plane) -> CGImage? {
        var buf = [UInt8](repeating: 0, count: p.width * p.height)
        for i in 0..<buf.count { buf[i] = clampByte(p.data[i]) }
        guard let provider = CGDataProvider(data: Data(buf) as CFData),
              let space = CGColorSpace(name: CGColorSpace.genericGrayGamma2_2) else { return nil }
        return CGImage(width: p.width, height: p.height, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: p.width,
                       space: space, bitmapInfo: CGBitmapInfo(rawValue: 0), provider: provider,
                       decode: nil, shouldInterpolate: false, intent: .defaultIntent)
    }

    // MARK: - 写

    @discardableResult
    static func writePNG(_ cg: CGImage, to url: URL) -> Bool {
        write(cg, to: url, type: UTType.png, quality: nil)
    }

    @discardableResult
    static func writeJPEG(_ cg: CGImage, to url: URL, quality: Double = 0.8) -> Bool {
        write(cg, to: url, type: UTType.jpeg, quality: quality)
    }

    private static func write(_ cg: CGImage, to url: URL, type: UTType, quality: Double?) -> Bool {
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        guard let dst = CGImageDestinationCreateWithURL(url as CFURL, type.identifier as CFString, 1, nil) else { return false }
        var props: [CFString: Any] = [:]
        if let q = quality { props[kCGImageDestinationLossyCompressionQuality] = q }
        CGImageDestinationAddImage(dst, cg, props as CFDictionary)
        return CGImageDestinationFinalize(dst)
    }

    /// JPEG 字节（发给云端看图的缩小照片用）。
    static func jpegData(_ cg: CGImage, quality: Double = 0.8) -> Data? {
        let data = NSMutableData()
        guard let dst = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dst, cg, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(dst) ? data as Data : nil
    }

    // MARK: - 变换

    /// 缩到长边 ≤ maxLong 的 sRGB 缩略图（高质量插值，不放大）。
    static func thumbnail(_ cg: CGImage, maxLong: Int) -> CGImage? {
        let long = max(cg.width, cg.height)
        let s = min(1.0, Double(maxLong) / Double(long))
        let w = max(1, Int((Double(cg.width) * s).rounded())), h = max(1, Int((Double(cg.height) * s).rounded()))
        guard let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        ctx.interpolationQuality = .high
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        return ctx.makeImage()
    }

    /// 顺时针转 quarters×90°（无插值）。灰度图保持灰度。
    static func rotate(_ cg: CGImage, quarters: Int) -> CGImage? {
        let q = ((quarters % 4) + 4) % 4
        if q == 0 { return cg }
        let w = cg.width, h = cg.height
        let (nw, nh) = q == 2 ? (w, h) : (h, w)
        let space = cg.colorSpace
        let gray = space?.model == .monochrome
        // Keep every sample of a scanned gray PNG, including the end of an
        // unaligned row. Drawing through a rotated context can alter edge pixels.
        if gray, let space, cg.bitsPerPixel == 8, cg.bitsPerComponent == 8,
           cg.alphaInfo == .none, cg.decode == nil, !cg.isMask,
           let source = cg.dataProvider?.data, cg.bytesPerRow >= w,
           CFDataGetLength(source) / cg.bytesPerRow >= h {
            let stride = cg.bytesPerRow
            var bytes = Data(count: nw * nh)
            (source as Data).withUnsafeBytes { (input: UnsafeRawBufferPointer) in
                bytes.withUnsafeMutableBytes { (output: UnsafeMutableRawBufferPointer) in
                    for y in 0..<h {
                        let row = y * stride
                        for x in 0..<w {
                            let index: Int
                            switch q {
                            case 1: index = x * h + (h - 1 - y)
                            case 2: index = (h - 1 - y) * w + (w - 1 - x)
                            default: index = (w - 1 - x) * h + y
                            }
                            output[index] = input[row + x]
                        }
                    }
                }
            }
            guard let provider = CGDataProvider(data: bytes as CFData) else { return nil }
            return CGImage(width: nw, height: nh, bitsPerComponent: 8, bitsPerPixel: 8,
                           bytesPerRow: nw, space: space, bitmapInfo: cg.bitmapInfo, provider: provider,
                           decode: nil, shouldInterpolate: false, intent: cg.renderingIntent)
        }
        let ctx: CGContext?
        if gray, let space {
            ctx = CGContext(data: nil, width: nw, height: nh, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.none.rawValue)
        } else {
            ctx = CGContext(data: nil, width: nw, height: nh, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
        }
        guard let ctx else { return nil }
        ctx.interpolationQuality = .none
        switch q {
        case 1:
            ctx.translateBy(x: 0, y: CGFloat(w)); ctx.rotate(by: -.pi / 2)
        case 2:
            ctx.translateBy(x: CGFloat(w), y: CGFloat(h)); ctx.rotate(by: .pi)
        default:
            ctx.translateBy(x: CGFloat(h), y: 0); ctx.rotate(by: .pi / 2)
        }
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        return ctx.makeImage()
    }
}
