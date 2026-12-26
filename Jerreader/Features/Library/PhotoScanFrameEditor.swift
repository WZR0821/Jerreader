import SwiftUI
import UIKit

// 拍照扫描（2.10.0 R5）的调框页（页 id library-photo-frame）：照片按判出的方向
// 摆正、全屏黑底，框外压暗，四角圆柄和四边胶囊柄可拖，拖动时出放大镜。
// 框全程用“摆正后照片”的归一化坐标（0–1，左上为原点），顺序左上、右上、右下、左下；
// 和照片像素坐标的换算在校对页做（PhotoScanReviewModel），这里只管手势和显示。

// MARK: - The page

struct PhotoScanFrameEditor: View {
    /// The photo, upright (turned the way the page reads).
    let image: UIImage
    /// 左上、右上、右下、左下 in the upright photo, 0–1.
    let initialQuad: [CGPoint]
    let autoQuad: [CGPoint]
    let aiQuad: [CGPoint]?
    let alternateQuad: [CGPoint]?
    @State private var undoStack: [[CGPoint]] = []
    @State private var selected: Handle = .corner(0)
    @State private var fittedPoints: [CGPoint]
    /// Why the automatic frame is doubtful, when it is.
    let hint: String?
    let onCancel: () -> Void
    let onDone: ([CGPoint]) -> Void

    @State private var quad: [CGPoint]
    @State private var drag: PhotoScanFrameGeometry.Drag?
    @GestureState private var touchingHandle = false
    @State private var activeHandle: Handle?
    /// The touch, in the photo area's own coordinates.
    @State private var finger: CGPoint = .zero
    /// Where the photo area starts in the page (the touch is read page-wide).
    @State private var areaOrigin: CGPoint = .zero
    /// The photo's size on screen (the fitted rectangle of the canvas).
    @State private var shownSize: CGSize = CGSize(width: 1, height: 1)

    private enum Handle: Equatable {
        case corner(Int)
        case edge(Int)
    }

    private static let cornerNames = ["左上角", "右上角", "右下角", "左下角"]
    private static let edgeNames = ["上边", "右边", "下边", "左边"]

    init(
        image: UIImage,
        initialQuad: [CGPoint],
        autoQuad: [CGPoint],
        aiQuad: [CGPoint]?,
        alternateQuad: [CGPoint]? = nil,
        hint: String?,
        onCancel: @escaping () -> Void,
        onDone: @escaping ([CGPoint]) -> Void
    ) {
        self.image = image
        let start = initialQuad.count == 4 ? initialQuad : PhotoScanFrameGeometry.fullFrame()
        self.initialQuad = start
        self.autoQuad = autoQuad.count == 4 ? autoQuad : start
        self.aiQuad = aiQuad
        self.alternateQuad = alternateQuad
        _fittedPoints = State(initialValue: start)
        self.hint = hint
        self.onCancel = onCancel
        self.onDone = onDone
        _quad = State(initialValue: start)
    }

    private var canFinish: Bool { PhotoScanFrameGeometry.isAcceptable(quad) }

    private var overflow: Bool { quad.contains { PhotoScanFrameGeometry.clamp($0) != $0 } }
    private var hintText: String {
        if overflow { return "页面超出画面，可拖动虚线边框或收回画内" }
        if alternateQuad != nil { return "检测到两个边框，请比较后确认" }
        if let hint, !hint.isEmpty { return hint }
        return "拖动四角或四边调整页面范围"
    }

    var body: some View {
        GeometryReader { window in
            ZStack {
                Color.black.ignoresSafeArea()
                VStack(spacing: 0) {
                    ScrollView {
                        Text(hintText)
                            .font(.footnote)
                            .foregroundStyle(.white.opacity(0.88))
                            .multilineTextAlignment(.center)
                            .frame(maxWidth: .infinity, minHeight: 40)
                            .padding(.horizontal, 16)
                            .accessibilityIdentifier("photoFrame.hint")
                    }
                    .scrollBounceBehavior(.basedOnSize)
                    .frame(maxHeight: max(40, min(100, window.size.height * 0.16)))
                    .fixedSize(horizontal: false, vertical: true)
                    canvas
                    controls
                    bottomBar
                }
            }
            .coordinateSpace(name: "photoFrameRoot")
            // Handles own their drag before the background may dismiss the editor.
            .gesture(DragGesture(minimumDistance: 20).onEnded { value in
                guard value.startLocation.x < 16, value.translation.width >= 90,
                      abs(value.translation.height) < 40, activeHandle == nil else { return }
                onCancel()
            })
            .onChange(of: touchingHandle) { _, touching in
                // Rotation can cancel the recognizer without calling onEnded.
                if !touching { finishDrag() }
            }
            .accessibilityAction(.escape, onCancel)
        }
        .background(Color.black.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("library-photo-frame")
    }

    // MARK: Canvas

    private var canvas: some View {
        GeometryReader { area in
            let rect = fitted(in: area.size)
            ZStack(alignment: .topLeading) {
                Image(uiImage: image)
                    .resizable()
                    .frame(width: rect.width, height: rect.height)
                    .position(x: rect.midX, y: rect.midY)
                shade(rect: rect)
                outline(rect: rect)
                ForEach(0 ..< 4, id: \.self) { index in
                    edgeHandle(index, rect: rect)
                }
                ForEach(0 ..< 4, id: \.self) { index in
                    cornerHandle(index, rect: rect)
                }
                if let handle = activeHandle {
                    magnifier(for: handle, bounds: area.size)
                }
            }
            .frame(width: area.size.width, height: area.size.height, alignment: .topLeading)
            .clipped()
            .onChange(of: area.frame(in: .named("photoFrameRoot")).origin, initial: true) { _, origin in areaOrigin = origin }
            .onChange(of: rect.size, initial: true) { _, size in shownSize = size }
#if DEBUG
            .onAppear {
                // UI tests cannot photograph a held finger: this argument keeps
                // the magnifier up on the first corner, as a finger there would.
                guard ProcessInfo.processInfo.arguments.contains("--jerreader-photo-frame-magnifier") else { return }
                finger = screen(quad[0], rect: rect)
                activeHandle = .corner(0)
            }
#endif
        }
    }

    private func fitted(in size: CGSize) -> CGRect {
        PhotoScanFrameGeometry.fitted(photo: image.size, in: size, points: fittedPoints)
    }

    private func screen(_ point: CGPoint, rect: CGRect) -> CGPoint {
        CGPoint(x: rect.minX + point.x * rect.width, y: rect.minY + point.y * rect.height)
    }

    /// 框外压暗 55% 黑.
    private func shade(rect: CGRect) -> some View {
        Canvas { context, _ in
            var path = Path(rect)
            var inner = Path()
            let points = quad.map { screen($0, rect: rect) }
            if points.count == 4 {
                inner.move(to: points[0])
                for point in points.dropFirst() { inner.addLine(to: point) }
                inner.closeSubpath()
            }
            path.addPath(inner)
            context.fill(path, with: .color(.black.opacity(0.55)), style: FillStyle(eoFill: true))
        }
        .allowsHitTesting(false)
    }

    private func outline(rect: CGRect) -> some View {
        Path { path in
            let points = quad.map { screen($0, rect: rect) }
            guard points.count == 4 else { return }
            path.move(to: points[0])
            for point in points.dropFirst() { path.addLine(to: point) }
            path.closeSubpath()
        }
        .stroke(JerreaderTheme.accent, style: StrokeStyle(lineWidth: 2, lineJoin: .round, dash: overflow ? [6, 4] : []))
        .allowsHitTesting(false)
    }

    // MARK: Handles

    private func cornerHandle(_ index: Int, rect: CGRect) -> some View {
        let point = screen(quad[index], rect: rect)
        return Circle()
            .fill(Color.white)
            .overlay(Circle().stroke(selected == .corner(index) ? Color.yellow : JerreaderTheme.accent, lineWidth: 2.5))
            .frame(width: 22, height: 22)
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .position(point)
            .gesture(dragGesture(.corner(index), rect: rect))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Self.cornerNames[index])
            .accessibilityValue("横 \(Int((quad[index].x * 100).rounded()))%，竖 \(Int((quad[index].y * 100).rounded()))%")
            .accessibilityHint("可用上下移动的自定义操作微调")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction(named: "上移") { nudge(.corner(index), dx: 0, dy: -0.01) }
            .accessibilityAction(named: "下移") { nudge(.corner(index), dx: 0, dy: 0.01) }
            .accessibilityAction(named: "左移") { nudge(.corner(index), dx: -0.01, dy: 0) }
            .accessibilityAction(named: "右移") { nudge(.corner(index), dx: 0.01, dy: 0) }
            .accessibilityIdentifier("photoFrame.corner.\(index)")
    }

    private func edgeHandle(_ index: Int, rect: CGRect) -> some View {
        let a = screen(quad[index], rect: rect)
        let b = screen(quad[(index + 1) % 4], rect: rect)
        let middle = CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
        let angle = Angle(radians: atan2(b.y - a.y, b.x - a.x))
        return Capsule()
            .fill(Color.white)
            .overlay(Capsule().stroke(selected == .edge(index) ? Color.yellow : JerreaderTheme.accent, lineWidth: 2))
            .frame(width: 28, height: 10)
            .rotationEffect(angle)
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .position(middle)
            .gesture(dragGesture(.edge(index), rect: rect))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Self.edgeNames[index])
            .accessibilityAddTraits(.isButton)
            .accessibilityAction(named: "向外移") { nudge(.edge(index), dx: 0, dy: 0, outward: 0.01) }
            .accessibilityAction(named: "向内移") { nudge(.edge(index), dx: 0, dy: 0, outward: -0.01) }
            .accessibilityIdentifier("photoFrame.edge.\(index)")
    }

    private func dragGesture(_ handle: Handle, rect: CGRect) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .named("photoFrameRoot"))
            .updating($touchingHandle) { _, state, _ in state = true }
            .onChanged { value in
                let frame = rect.offsetBy(dx: areaOrigin.x, dy: areaOrigin.y)
                if drag == nil {
                    drag = PhotoScanFrameGeometry.Drag(quad: quad, frame: frame)
                    activeHandle = handle
                    selected = handle
                }
                guard activeHandle == handle,
                      let segment = drag?.update(quad: quad, frame: frame, translation: value.translation)
                else { return }
                let candidate: [CGPoint]
                finger = CGPoint(x: value.location.x - areaOrigin.x, y: value.location.y - areaOrigin.y)
                switch handle {
                case let .corner(index):
                    candidate = PhotoScanFrameGeometry.movedCorner(
                        start: segment.start, corner: index, translation: segment.delta, size: rect.size
                    )
                case let .edge(index):
                    candidate = PhotoScanFrameGeometry.movedEdge(
                        start: segment.start, edge: index, translation: segment.delta, size: rect.size
                    )
                }
                if PhotoScanFrameGeometry.isAcceptable(candidate) { quad = candidate }
            }
            .onEnded { _ in
                guard activeHandle == handle else { return }
                finishDrag()
            }
    }

    private func finishDrag() {
        guard let original = drag?.original else { return }
        if original != quad { remember(original) }
        fittedPoints = quad
        drag = nil
        activeHandle = nil
    }

    /// VoiceOver: move a handle a little (1 % of the photo).
    private func nudge(_ handle: Handle, dx: CGFloat, dy: CGFloat, outward: CGFloat = 0) {
        selected = handle
        switch handle {
        case let .corner(index):
            set(PhotoScanFrameGeometry.movedCorner(start: quad, corner: index,
                translation: CGSize(width: dx, height: dy), size: CGSize(width: 1, height: 1)))
        case let .edge(index):
            // Outward is away from the frame's middle.
            let first = index
            let second = (index + 1) % 4
            let a = quad[first]
            let b = quad[second]
            let center = CGPoint(x: quad.map(\.x).reduce(0, +) / 4, y: quad.map(\.y).reduce(0, +) / 4)
            let dx = b.x - a.x
            let dy = b.y - a.y
            let length = max((dx * dx + dy * dy).squareRoot(), 1e-6)
            var normal = CGPoint(x: -dy / length, y: dx / length)
            let middle = CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
            if normal.x * (middle.x - center.x) + normal.y * (middle.y - center.y) < 0 {
                normal = CGPoint(x: -normal.x, y: -normal.y)
            }
            set(PhotoScanFrameGeometry.movedEdge(start: quad, edge: index,
                translation: CGSize(width: normal.x * outward * 100, height: normal.y * outward * 100),
                size: CGSize(width: 100, height: 100)))
        }
    }

    // MARK: Magnifier

    private func magnifier(for handle: Handle, bounds: CGSize) -> some View {
        let point: CGPoint
        switch handle {
        case let .corner(index):
            point = quad[index]
        case let .edge(index):
            let a = quad[index]
            let b = quad[(index + 1) % 4]
            point = CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2)
        }
        let center = PhotoScanFrameGeometry.magnifierCenter(finger: finger, bounds: bounds)
        let zoom: CGFloat = 2.5
        // The size the canvas draws the photo at, so the zoomed picture is the same one.
        let shown = shownSize
        return ZStack {
            Image(uiImage: image)
                .resizable()
                .frame(width: shown.width * zoom, height: shown.height * zoom)
                .offset(x: (0.5 - point.x) * shown.width * zoom, y: (0.5 - point.y) * shown.height * zoom)
            // The current frame, where it lies in the zoomed picture (corners drawn as dots, the sides as lines).
            Path { path in
                let zoomed = quad.map {
                    CGPoint(x: 60 + ($0.x - point.x) * shown.width * zoom, y: 60 + ($0.y - point.y) * shown.height * zoom)
                }
                guard let first = zoomed.first else { return }
                path.move(to: first)
                for corner in zoomed.dropFirst() { path.addLine(to: corner) }
                path.closeSubpath()
                for corner in zoomed { path.addEllipse(in: CGRect(x: corner.x - 2.5, y: corner.y - 2.5, width: 5, height: 5)) }
            }
            .stroke(JerreaderTheme.accent, style: StrokeStyle(lineWidth: 2, lineJoin: .round, dash: overflow ? [6, 4] : []))
            .frame(width: 120, height: 120)
            Rectangle().fill(Color.white).frame(width: 1, height: 120)
            Rectangle().fill(Color.white).frame(width: 120, height: 1)
        }
        .frame(width: 120, height: 120)
        .clipShape(Circle())
        .overlay(Circle().stroke(Color.white, lineWidth: 2))
        .shadow(color: .black.opacity(0.4), radius: 6)
        .position(center)
        .allowsHitTesting(false)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("放大镜")
        .accessibilityIdentifier("photoFrame.magnifier")
    }

    private func adjust(_ x: CGFloat, _ y: CGFloat) {
        let move = CGSize(width: x, height: y)
        switch selected {
        case let .corner(i): set(PhotoScanFrameGeometry.movedCorner(start: quad, corner: i, translation: move, size: shownSize))
        case let .edge(i): set(PhotoScanFrameGeometry.movedEdge(start: quad, edge: i, translation: move, size: shownSize))
        }
    }

    private func micro(_ icon: String, _ label: String, _ x: CGFloat, _ y: CGFloat) -> some View {
        Button { adjust(x, y) } label: { Image(systemName: icon).frame(width: 42, height: 44) }
            .buttonRepeatBehavior(.enabled)
            .accessibilityLabel(label)
    }

    private var controls: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 4) {
                Button {
                    if let previous = undoStack.popLast() { quad = previous; fittedPoints = previous }
                } label: { Image(systemName: "arrow.uturn.backward").frame(width: 44, height: 44) }
                    .accessibilityLabel("撤销调框").disabled(undoStack.isEmpty)
                Button("收回画内") { set(quad.map(PhotoScanFrameGeometry.clamp)) }
                    .disabled(!overflow || !PhotoScanFrameGeometry.isAcceptable(quad.map(PhotoScanFrameGeometry.clamp)))
                if let alternateQuad { Button("备选框") { set(alternateQuad) } }
                Divider().frame(height: 20)
                micro("arrow.left", "左移", -1, 0)
                micro("arrow.up", "上移", 0, -1)
                micro("arrow.down", "下移", 0, 1)
                micro("arrow.right", "右移", 1, 0)
            }
            .font(.subheadline).padding(.horizontal, 12)
        }
        .fixedSize(horizontal: false, vertical: true)
        .tint(.white)
    }

    private func remember(_ points: [CGPoint]) {
        if undoStack.count >= 60 { undoStack.removeFirst() }
        undoStack.append(points)
    }

    // MARK: Bottom bar

    private var bottomBar: some View {
        HStack(spacing: 8) {
            Button("取消", action: onCancel)
                .foregroundStyle(.white)
                .accessibilityIdentifier("photoFrame.cancel")
            Spacer(minLength: 0)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { framePresets }
                    .fixedSize(horizontal: true, vertical: false)
                Menu("调框") { framePresets }
                    // A menu above its trigger otherwise reverses the bottom bar's order.
                    .menuOrder(.fixed)
                    .tint(.white)
                    .accessibilityIdentifier("photoFrame.presets")
            }
            Spacer(minLength: 0)
            Button("完成") { onDone(quad) }
                .fontWeight(.semibold)
                .buttonStyle(.borderedProminent)
                .tint(JerreaderTheme.accent)
                .disabled(!canFinish)
                .accessibilityIdentifier("photoFrame.done")
        }
        .font(.body)
        .padding(.horizontal, 16)
        .frame(minHeight: 60)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    @ViewBuilder
    private var framePresets: some View {
        Button("自动") { set(autoQuad) }
            .buttonStyle(.bordered)
            .tint(.white)
            .accessibilityIdentifier("photoFrame.auto")
        Button("整张") { set(PhotoScanFrameGeometry.fullFrame()) }
            .buttonStyle(.bordered)
            .tint(.white)
            .accessibilityIdentifier("photoFrame.full")
        if let aiQuad {
            Button("AI 建议") { set(aiQuad) }
                .buttonStyle(.bordered)
                .tint(JerreaderTheme.accent)
                .accessibilityIdentifier("photoFrame.ai")
        }
    }

    private func set(_ newQuad: [CGPoint]) {
        guard newQuad != quad, PhotoScanFrameGeometry.isAcceptable(newQuad) else { return }
        remember(quad)
        quad = newQuad
        fittedPoints = newQuad
    }
}
