import SwiftUI
import CoreText

struct VerticalText: UIViewRepresentable {
    let text: String
    let size: CGFloat
    let ink: UIColor
    func makeUIView(context: Context) -> Column { Column() }
    func updateUIView(_ view: Column, context: Context) {
        view.backgroundColor = .clear
        view.isOpaque = false
        view.contentMode = .redraw
        view.accessibilityLabel = text
        view.isAccessibilityElement = true
        view.text = text
        view.size = size
        view.ink = ink
        view.setNeedsDisplay()
    }
    final class Column: UIView {
        var text = ""
        var size: CGFloat = 16
        var ink = UIColor.label
        override func draw(_ rect: CGRect) {
            guard let ctx = UIGraphicsGetCurrentContext(), bounds.height > 0 else { return }
            let style = NSMutableParagraphStyle()
            style.minimumLineHeight = size * 1.75
            style.maximumLineHeight = size * 1.75
            let attributes: [NSAttributedString.Key: Any] = [
                .font: UIFont(name: "HiraMinProN-W3", size: size) ?? UIFont.systemFont(ofSize: size),
                .foregroundColor: ink, .verticalGlyphForm: 1, .paragraphStyle: style,
                NSAttributedString.Key(kCTLanguageAttributeName as String): "ja"
            ]
            let source = NSAttributedString(string: text, attributes: attributes)
            let framesetter = CTFramesetterCreateWithAttributedString(source)
            let settings = [kCTFrameProgressionAttributeName: CTFrameProgression.rightToLeft.rawValue] as CFDictionary
            let box = CGRect(x: bounds.midX - size * 0.875, y: 0, width: size * 1.75, height: bounds.height)
            let frame = CTFramesetterCreateFrame(framesetter, CFRangeMake(0, 0), CGPath(rect: box, transform: nil), settings)
            ctx.saveGState()
            ctx.textMatrix = .identity
            ctx.translateBy(x: 0, y: bounds.height)
            ctx.scaleBy(x: 1, y: -1)
            CTFrameDraw(frame, ctx)
            ctx.restoreGState()
        }
    }
}
