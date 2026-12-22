import CoreGraphics
import Foundation

// Host test for the geometry of 拍照扫描's 调整边框 page (PhotoScanFrameGeometry.swift):
// convex or not, the 5 % rule, dragging a corner and an edge, the magnifier's place.
// Run from the repository root (safe_ios_validation.py host-test does).

@main
struct PhotoScanFrameTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ label: String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL \(label)")
        }
    }

    static func near(_ a: CGPoint, _ b: CGPoint, _ eps: CGFloat = 1e-6) -> Bool {
        abs(a.x - b.x) < eps && abs(a.y - b.y) < eps
    }

    static func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

    static func main() {
        let G = PhotoScanFrameGeometry.self
        let full = G.fullFrame()
        let square = [pt(0.25, 0.25), pt(0.75, 0.25), pt(0.75, 0.75), pt(0.25, 0.75)]

        let wide = CGRect(x: 80, y: 32, width: 640, height: 800)
        let narrow = CGRect(x: 24, y: 72, width: 240, height: 300)
        for index in 0..<4 {
            for edge in [false, true] {
                var drag = G.Drag(quad: square, frame: wide)
                func move(_ quad: [CGPoint], _ frame: CGRect, _ delta: CGSize) -> [CGPoint] {
                    let step = drag.update(quad: quad, frame: frame, translation: delta)
                    return edge
                        ? G.movedEdge(start: step.start, edge: index, translation: step.delta, size: frame.size)
                        : G.movedCorner(start: step.start, corner: index, translation: step.delta, size: frame.size)
                }
                let moved = move(square, wide, CGSize(width: 32, height: 40))
                let resized = move(moved, narrow, CGSize(width: 10, height: 18))
                expect(resized == moved && moved != square, "resize preserves the accepted normalized position")
                let continued = move(resized, narrow, CGSize(width: 22, height: 33))
                expect(continued != resized, "drag continues in new coordinates")
                expect(move(continued, wide, .zero) == continued && drag.original == square, "resize back and undo")
            }
        }

        // Area and convexity.
        expect(abs(G.area(full) - 1) < 1e-9, "the full frame is the whole photo")
        expect(abs(G.area(square) - 0.25) < 1e-9, "a centred half-size square is a quarter")
        expect(G.isConvex(full) && G.isConvex(square), "rectangles are convex")
        let kite = [pt(0.1, 0.1), pt(0.9, 0.1), pt(0.5, 0.4), pt(0.1, 0.9)]
        expect(!G.isConvex(kite), "a dent is not convex")
        let bowtie = [pt(0.1, 0.1), pt(0.9, 0.9), pt(0.9, 0.1), pt(0.1, 0.9)]
        expect(!G.isConvex(bowtie), "a crossed frame is not convex")
        expect(!G.isConvex([pt(0, 0), pt(1, 0), pt(1, 1)]), "three points are not a frame")
        let reversed = Array(square.reversed())
        expect(G.isConvex(reversed), "turning the other way is still convex")

        // 完成 needs a convex frame of at least 5 %.
        expect(G.isAcceptable(full) && G.isAcceptable(square), "full and half frames can be accepted")
        let small = [pt(0.4, 0.4), pt(0.6, 0.4), pt(0.6, 0.6), pt(0.4, 0.6)]   // 4 %
        expect(!G.isAcceptable(small), "4 % is too small")
        let edgeCase = [pt(0.4, 0.4), pt(0.6, 0.4), pt(0.6, 0.625), pt(0.4, 0.625)]   // 4.5 %
        expect(!G.isAcceptable(edgeCase), "4.5 % is still too small")
        let enough = [pt(0.4, 0.4), pt(0.6, 0.4), pt(0.6, 0.66), pt(0.4, 0.66)]   // 5.2 %
        expect(G.isAcceptable(enough), "5.2 % is enough")
        expect(!G.isAcceptable(kite), "a dented frame cannot be accepted")

        // Dragging a corner: it follows the finger and stays in the photo.
        let size = CGSize(width: 400, height: 600)
        var moved = G.movedCorner(start: square, corner: 0, translation: CGSize(width: 40, height: 60), size: size)
        expect(near(moved[0], pt(0.35, 0.35)), "the corner follows the finger")
        expect(near(moved[1], square[1]) && near(moved[2], square[2]) && near(moved[3], square[3]), "the others stay")
        moved = G.movedCorner(start: square, corner: 2, translation: CGSize(width: 900, height: 900), size: size)
        expect(near(moved[2], pt(1, 1)), "the corner stops at the photo's edge")
        moved = G.movedCorner(start: square, corner: 0, translation: CGSize(width: -900, height: -900), size: size)
        expect(near(moved[0], pt(0, 0)), "and at the other edge")
        expect(near(G.movedCorner(start: square, corner: 9, translation: .zero, size: size)[0], square[0]), "a bad index changes nothing")

        // Dragging an edge: along its normal only.
        // Top edge (0): the finger goes right 50 and down 30; only the 30 counts.
        moved = G.movedEdge(start: square, edge: 0, translation: CGSize(width: 50, height: 30), size: size)
        expect(near(moved[0], pt(0.25, 0.25 + 30.0 / 600)) && near(moved[1], pt(0.75, 0.25 + 30.0 / 600)), "the top edge moves down by the vertical part")
        expect(near(moved[2], square[2]) && near(moved[3], square[3]), "the bottom edge stays")
        // Right edge (1): normal is horizontal.
        moved = G.movedEdge(start: square, edge: 1, translation: CGSize(width: -40, height: 200), size: size)
        expect(near(moved[1], pt(0.75 - 40.0 / 400, 0.25)) && near(moved[2], pt(0.75 - 40.0 / 400, 0.75)), "the right edge moves by the horizontal part")
        // Bottom edge (2) and left edge (3).
        moved = G.movedEdge(start: square, edge: 2, translation: CGSize(width: 0, height: -60), size: size)
        expect(near(moved[2], pt(0.75, 0.65)) && near(moved[3], pt(0.25, 0.65)), "the bottom edge moves up")
        moved = G.movedEdge(start: square, edge: 3, translation: CGSize(width: 20, height: 0), size: size)
        expect(near(moved[3], pt(0.3, 0.75)) && near(moved[0], pt(0.3, 0.25)), "the left edge moves right")
        // Stops at the photo's edge (both ends together, the edge stays straight).
        moved = G.movedEdge(start: square, edge: 0, translation: CGSize(width: 0, height: -900), size: size)
        expect(near(moved[0], pt(0.25, 0)) && near(moved[1], pt(0.75, 0)), "the top edge stops at the photo's top")
        // A tilted frame: the edge moves along its own normal, not straight down.
        let tilted = [pt(0.2, 0.3), pt(0.8, 0.2), pt(0.8, 0.8), pt(0.2, 0.7)]
        moved = G.movedEdge(start: tilted, edge: 0, translation: CGSize(width: 0, height: 60), size: size)
        let dx0 = (moved[0].x - tilted[0].x) * size.width, dy0 = (moved[0].y - tilted[0].y) * size.height
        let dx1 = (moved[1].x - tilted[1].x) * size.width, dy1 = (moved[1].y - tilted[1].y) * size.height
        expect(abs(dx0 - dx1) < 1e-6 && abs(dy0 - dy1) < 1e-6, "both ends of the edge move the same way")
        let ex = (tilted[1].x - tilted[0].x) * size.width, ey = (tilted[1].y - tilted[0].y) * size.height
        expect(abs(dx0 * ex + dy0 * ey) < 1e-6, "the move is across the edge, not along it")
        expect(G.isConvex(moved), "a small edge move keeps a tilted frame convex")

        let spanning = [pt(0, 0), pt(1, 0.02), pt(1, 0.9), pt(0, 0.9)]
        moved = G.movedEdge(start: spanning, edge: 0, translation: CGSize(width: 0, height: 12), size: size)
        expect(moved[0].x == 0 && moved[1].x == 1 && moved[0].y * size.height > 11,
               "a sloped edge can slide inward when both ends touch the sides")
        expect(abs(moved[1].y - moved[0].y - 0.02) < 1e-6 && moved[2] == spanning[2] && moved[3] == spanning[3],
               "both ends slide together and the opposite edge stays")
        let side = [pt(0.04, 0), pt(1, 0), pt(1, 1), pt(0, 1)]
        moved = G.movedEdge(start: side, edge: 3, translation: CGSize(width: 12, height: 0), size: size)
        expect(moved[0].y == 0 && moved[3].y == 1 && moved[3].x * size.width > 11,
               "a full-height edge can slide horizontally")

        // Four points in screen order.
        let shuffled = [pt(0.8, 0.8), pt(0.2, 0.2), pt(0.2, 0.8), pt(0.8, 0.2)]
        let ordered = G.orderedCorners(shuffled)
        expect(near(ordered[0], pt(0.2, 0.2)) && near(ordered[1], pt(0.8, 0.2)) && near(ordered[2], pt(0.8, 0.8)) && near(ordered[3], pt(0.2, 0.8)),
               "corners come out top-left, top-right, bottom-right, bottom-left")

        // The magnifier: its centre 80 above the touch; below it when the circle's top would leave
        // the area; inside the area sideways. (The area is the frame page's photo area.)
        let area = CGSize(width: 430, height: 700)
        expect(near(G.magnifierCenter(finger: pt(200, 400), bounds: area), pt(200, 320)), "centre 80 pt above the touch")
        expect(near(G.magnifierCenter(finger: pt(200, 100), bounds: area), pt(200, 180)), "centre 80 pt below the touch near the top")
        expect(near(G.magnifierCenter(finger: pt(200, 140), bounds: area), pt(200, 60)), "exactly fitting above stays above")
        expect(near(G.magnifierCenter(finger: pt(200, 139), bounds: area), pt(200, 219)), "a point too high goes below")
        expect(near(G.magnifierCenter(finger: pt(5, 400), bounds: area), pt(60, 320)), "kept inside on the left")
        expect(near(G.magnifierCenter(finger: pt(425, 400), bounds: area), pt(370, 320)), "kept inside on the right")
        let low = G.magnifierCenter(finger: pt(200, 695), bounds: area)
        expect(low.y <= 640 + 1e-6 && low.y >= 60 - 1e-6, "kept inside at the bottom")

        print("photo-scan-frame: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }
}
