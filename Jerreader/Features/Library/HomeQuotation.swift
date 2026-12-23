import SwiftUI

struct HomeQuotation: View {
    let text: String
    let vertical, pad: Bool
    let highlight, ink: Color
    private var sizes: [CGFloat] { [1.25, 1.12, 1, 0.88, 0.8].map { $0 * (pad ? 22 : 16) } }

    var body: some View {
        GeometryReader { proxy in
            let rect = proxy.size
            if vertical {
                let result = columns(in: CGSize(width: rect.width, height: max(0, rect.height - 8)))
                HStack(spacing: 0) {
                    ForEach(result.lines.indices.reversed(), id: \.self) { i in
                        VerticalText(text: result.lines[i], size: result.size, ink: UIColor(ink))
                            .frame(width: result.size * 1.38, height: max(0, rect.height - 8))
                            .padding(.vertical, 4)
                            .background(alignment: .top) {
                                RoundedRectangle(cornerRadius: JerreaderRadius.highlight, style: .continuous).fill(highlight)
                                    .frame(height: min(rect.height, CGFloat(result.lines[i].count) * result.size + 8))
                            }
                            .frame(width: result.size * 1.75)
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
            } else {
                ViewThatFits(in: .vertical) {
                    ForEach(sizes, id: \.self) { size in
                        prose(size).fixedSize(horizontal: false, vertical: true)
                    }
                    prose(sizes.last ?? 13).lineLimit(max(1, Int(rect.height / (pad ? 27.28 : 19.84))))
                }
            }
        }.clipped().accessibilityElement(children: .ignore).accessibilityLabel(text)
    }

    private func prose(_ size: CGFloat) -> some View {
        var words = AttributedString(text)
        words.backgroundColor = highlight
        return Text(words).font(.system(size: size, design: .serif)).foregroundStyle(ink)
            .lineSpacing(size * 0.32).truncationMode(.tail)
            .frame(maxWidth: .infinity, alignment: .topLeading)
    }

    private func columns(in rect: CGSize) -> (size: CGFloat, lines: [String]) {
        let value = text.replacingOccurrences(of: "\n", with: " ")
        let size = sizes.first {
            Int(rect.height / $0) * Int(rect.width / ($0 * 1.75)) >= value.count
        } ?? (pad ? 17.6 : 12.8)
        let n = max(1, Int(rect.height / size)), count = max(1, Int(rect.width / (size * 1.75)))
        let length = n * count
        let trimmed = value.count > length ? String(value.prefix(length - 1)) + "…" : value
        var rest = trimmed[...]
        var output: [String] = []
        while !rest.isEmpty {
            output.append(String(rest.prefix(n)))
            rest = rest.dropFirst(n)
        }
        return (size, output)
    }
}
