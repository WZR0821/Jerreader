import CoreGraphics
import Foundation

// 拍照扫描（2.10.0 R5）调框页的几何：凸不凸、面积、拖角、拖边、放大镜位置。
// 不碰界面，所以能放进 host-test 套件 photo-scan-frame（scripts/test_photo_scan_frame.swift）。
// 点一律是摆正照片里的归一化坐标（0–1，左上为原点），顺序左上、右上、右下、左下。

enum PhotoScanFrameGeometry {
    /// A gesture reports translation from touch-down. After a resize,
    /// start a new segment at the last accepted quad, with one undo record.
    struct Drag {
        let original: [CGPoint]
        private var start: [CGPoint]
        private var frame: CGRect
        private var baseline = CGSize.zero

        init(quad: [CGPoint], frame: CGRect) {
            original = quad
            start = quad
            self.frame = frame
        }

        mutating func update(quad: [CGPoint], frame: CGRect, translation: CGSize) -> (start: [CGPoint], delta: CGSize) {
            if self.frame != frame {
                self.frame = frame
                start = quad
                baseline = translation
            }
            return (start, CGSize(width: translation.width - baseline.width, height: translation.height - baseline.height))
        }
    }

    /// A frame under this share of the photo cannot be accepted (设计第 6 节).
    static let minimumArea: CGFloat = 0.05

    /// Freeze this union for a gesture. Only the image rectangle changes, never
    /// the source points. Allow 22 pt on each side for the entire hit target.
    static func fitted(photo: CGSize, in size: CGSize, points: [CGPoint]) -> CGRect {
        guard photo.width > 0, photo.height > 0 else { return .zero }
        var bounds = CGRect(x: 0, y: 0, width: 1, height: 1)
        for p in points where p.x.isFinite && p.y.isFinite {
            bounds = bounds.union(CGRect(origin: p, size: .zero))
        }
        let scale = min(max(1, size.width - 52) / (bounds.width * photo.width),
                        max(1, size.height - 52) / (bounds.height * photo.height))
        let w = photo.width * scale, h = photo.height * scale
        return CGRect(x: size.width / 2 - bounds.midX * w, y: size.height / 2 - bounds.midY * h, width: w, height: h)
    }

    static func fullFrame() -> [CGPoint] {
        [CGPoint(x: 0, y: 0), CGPoint(x: 1, y: 0), CGPoint(x: 1, y: 1), CGPoint(x: 0, y: 1)]
    }

    /// Share of the photo the quad covers (shoelace; the points are normalised).
    static func area(_ quad: [CGPoint]) -> CGFloat {
        guard quad.count == 4 else { return 0 }
        var sum: CGFloat = 0
        for index in 0 ..< 4 {
            let a = quad[index]
            let b = quad[(index + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2
    }

    /// Every turn goes the same way (no dent, no crossing).
    static func isConvex(_ quad: [CGPoint]) -> Bool {
        guard quad.count == 4 else { return false }
        var positive = 0
        var negative = 0
        for index in 0 ..< 4 {
            let a = quad[index]
            let b = quad[(index + 1) % 4]
            let c = quad[(index + 2) % 4]
            let cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if cross > 1e-9 { positive += 1 } else if cross < -1e-9 { negative += 1 } else { return false }
        }
        return positive == 4 || negative == 4
    }

    /// 完成 is offered only for a convex frame of at least 5 % of the photo.
    static func isAcceptable(_ quad: [CGPoint]) -> Bool {
        isConvex(quad) && area(quad) >= minimumArea
    }

    static func clamp(_ point: CGPoint) -> CGPoint {
        CGPoint(x: min(max(point.x, 0), 1), y: min(max(point.y, 0), 1))
    }

    /// 拖角: the corner follows the finger, kept inside the photo, no snapping.
    static func movedCorner(start: [CGPoint], corner: Int, translation: CGSize, size: CGSize) -> [CGPoint] {
        guard start.count == 4, corner >= 0, corner < 4, size.width > 0, size.height > 0 else { return start }
        var quad = start
        let p = start[corner]
        quad[corner] = CGPoint(
            x: min(max(p.x, 1), max(min(p.x, 0), p.x + translation.width / size.width)),
            y: min(max(p.y, 1), max(min(p.y, 0), p.y + translation.height / size.height))
        )
        return quad
    }

    /// 拖边: the whole edge (corners `edge` and `edge + 1`) moves along its own
    /// normal by the part of the finger's move in that direction. Clamp the two axes
    /// independently so a tilted edge spanning the image can still slide.
    static func movedEdge(start: [CGPoint], edge: Int, translation: CGSize, size: CGSize) -> [CGPoint] {
        guard start.count == 4, edge >= 0, edge < 4, size.width > 0, size.height > 0 else { return start }
        let first = edge
        let second = (edge + 1) % 4
        let a = CGPoint(x: start[first].x * size.width, y: start[first].y * size.height)
        let b = CGPoint(x: start[second].x * size.width, y: start[second].y * size.height)
        let dx = b.x - a.x
        let dy = b.y - a.y
        let length = (dx * dx + dy * dy).squareRoot()
        guard length > 0.5 else { return start }
        let normal = CGPoint(x: -dy / length, y: dx / length)
        let amount = translation.width * normal.x + translation.height * normal.y
        func limit(_ delta: CGFloat, _ a: CGFloat, _ b: CGFloat, _ extent: CGFloat) -> CGFloat {
            min(max(0, extent - max(a, b)), max(-max(0, min(a, b)), delta))
        }
        let shiftX = limit(normal.x * amount, a.x, b.x, size.width) / size.width
        let shiftY = limit(normal.y * amount, a.y, b.y, size.height) / size.height
        var quad = start
        for i in [first, second] {
            quad[i].x += shiftX
            quad[i].y += shiftY
        }
        return quad
    }

    /// Four points in the order 左上、右上、右下、左下 (screen order).
    static func orderedCorners(_ points: [CGPoint]) -> [CGPoint] {
        guard points.count == 4 else { return points }
        let topLeft = points.min { $0.x + $0.y < $1.x + $1.y } ?? points[0]
        let bottomRight = points.max { $0.x + $0.y < $1.x + $1.y } ?? points[2]
        let topRight = points.max { $0.x - $0.y < $1.x - $1.y } ?? points[1]
        let bottomLeft = points.min { $0.x - $0.y < $1.x - $1.y } ?? points[3]
        return [topLeft, topRight, bottomRight, bottomLeft]
    }

    /// Where the 120 pt magnifier's centre goes (设计第 6 节，和安卓同口径): 80 pt above the touch;
    /// below it (80 pt) when the circle's top would leave `bounds`; sideways kept inside `bounds`.
    /// `bounds` is the frame page's photo area, and the circle is drawn only there.
    static func magnifierCenter(finger: CGPoint, bounds: CGSize, diameter: CGFloat = 120, gap: CGFloat = 80) -> CGPoint {
        let radius = diameter / 2
        var y = finger.y - gap
        if y - radius < 0 { y = finger.y + gap }
        y = min(max(y, radius), max(bounds.height - radius, radius))
        let x = min(max(finger.x, radius), max(bounds.width - radius, radius))
        return CGPoint(x: x, y: y)
    }
}
