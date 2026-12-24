import UIKit
@preconcurrency import WebKit

extension Notification.Name {
    /// 翻页效果 changed. Posted on the main thread by the settings picker.
    static let readerTurnEffectDidChange = Notification.Name("reader.turnEffect.changed")
}

/// 仿真翻页 for a paged book (3.0.0 SPEC 9.5, A.5). The numbers are the same
/// as Android's `ReaderPaperTurnPolicy`.
enum ReaderPaperTurnPolicy {
    enum Mode { case off, instant, curl }

    static let effectKey = "reader.turnEffect"
    /// 无动画: a tap or a button changes the page at once. A finger still drags it.
    static var tapsSlide: Bool {
        let defaults = UserDefaults.standard
        return defaults.object(forKey: effectKey) == nil || defaults.integer(forKey: effectKey) != 0
    }
    /// Touches that start this close to a side belong to the system's back.
    static let systemEdge: CGFloat = 20
    static let stiffness: CGFloat = 62
    static let damping: CGFloat = 15.5
    static let gain: CGFloat = 1.5
    static let forwardShare: CGFloat = 0.16
    static let backwardShare: CGFloat = 0.18
    static let flingVelocity: CGFloat = 650
    static let flingTravel: CGFloat = 18

    static func share(travel: CGFloat, width: CGFloat) -> CGFloat {
        guard width > 1 else { return 0 }
        return min(max(travel * gain / width, 0), 1)
    }

    /// `travel` and `velocity` count towards the turn, in points.
    static func commits(travel: CGFloat, velocity: CGFloat, width: CGFloat, forward: Bool) -> Bool {
        if velocity <= -flingVelocity { return false }
        if velocity >= flingVelocity, travel >= flingTravel { return true }
        return share(travel: travel, width: width) >= (forward ? forwardShare : backwardShare)
    }
}

/// What the turn needs from the book under it.
@MainActor
protocol ReaderPaperTurnHost: AnyObject {
    var paperSurface: UIView { get }
    var paperColor: UIColor { get }
    var paperRightToLeft: Bool { get }
    var paperIsPaged: Bool { get }
    /// A selection, its handles, a held finger or a window: the paper stays put.
    var paperIsBlocked: Bool { get }
    var paperWebView: WKWebView? { get }
    func paperReach(forward: Bool) -> ReaderPaperTurn.Reach
    /// One page on, without animation.
    func paperJump(forward: Bool) async
    /// Back to the page left by a jump inside the same chapter.
    func paperReturn(toOffset x: CGFloat) async
    /// Keeps the position back while a finger has not decided yet.
    func paperHoldsLocation(_ holds: Bool, delivers: Bool)
}

/// Turns the pages of a paged book as sheets of paper. The picture of the
/// resting page is taken beforehand; when a finger moves the page below jumps
/// at once and the picture curls off it. The way back uses the picture kept
/// from the way there. Whatever has no picture ready is left to the ordinary
/// slide.
@MainActor
final class ReaderPaperTurn: NSObject, UIGestureRecognizerDelegate {
    enum Reach { case none, page, chapter }

    struct Place {
        let url: URL?
        let x: CGFloat
        let content: CGSize
        let viewport: CGSize

        func matches(_ other: Place) -> Bool {
            url == other.url && abs(x - other.x) < 1
                && abs(content.width - other.content.width) < 1
                && abs(content.height - other.content.height) < 1
                && viewport == other.viewport
        }
    }

    struct Shot {
        let image: UIImage
        let frame: CGRect
        let place: Place
        /// The page this one was turned over to.
        var following: Place?
    }

    private struct Turn {
        let id = UUID()
        let forward: Bool
        let chapter: Bool
        let shot: Shot
        let origin: Place
        var committed: Bool?
    }

    private enum Plan {
        case ignore
        case instant(forward: Bool)
        case curl(forward: Bool, chapter: Bool, shot: Shot)
    }

    private weak var host: (any ReaderPaperTurnHost)?
    private let pan = UIPanGestureRecognizer()
    // UIKit may start reporting pan translation after part of the initial travel.
    // Decide which edge owns the gesture from the original touch, in surface coordinates.
    private var touchStartX: CGFloat?
    private var plan = Plan.ignore
    private var turn: Turn?
    private var sheet: ReaderPaperSheet?
    /// The page on screen, and the last two pages before it. Three pictures at most.
    private var current: Shot?
    private var trail: [Shot] = []
    private var capture: Task<Void, Never>?
    private var jobs: Task<Void, Never>?
    private var jobCount = 0
    /// After a memory warning this book goes on without paper, as a comic does.
    private var discarded = false

    init(host: any ReaderPaperTurnHost) {
        self.host = host
        super.init()
        pan.addTarget(self, action: #selector(panned(_:)))
        pan.delegate = self
        pan.maximumNumberOfTouches = 1
        pan.isEnabled = Self.isChosen
        host.paperSurface.addGestureRecognizer(pan)
        NotificationCenter.default.addObserver(
            self, selector: #selector(effectChanged), name: .readerTurnEffectDidChange, object: nil
        )
    }

    private static var isChosen: Bool {
        UserDefaults.standard.integer(forKey: ReaderPaperTurnPolicy.effectKey) == 2
    }

    private var mode: ReaderPaperTurnPolicy.Mode {
        guard Self.isChosen, host?.paperIsPaged == true else { return .off }
        if UIAccessibility.isReduceMotionEnabled { return .instant }
        let device = ProcessInfo.processInfo
        return discarded || device.isLowPowerModeEnabled || device.physicalMemory < 3_000_000_000
            ? .off : .curl
    }

    var isOn: Bool { mode != .off }

    @objc private func effectChanged() {
        pan.isEnabled = Self.isChosen
        forget()
    }

    // MARK: Pictures

    /// The page may have come to rest: take its picture once it has.
    func pageSettled(after first: Int = 260) {
        capture?.cancel()
        capture = nil
        guard mode == .curl else { return }
        capture = Task { @MainActor [weak self] in
            for delay in [first, 400, 800, 1600] {
                try? await Task.sleep(for: .milliseconds(delay))
                guard !Task.isCancelled, let self else { return }
                if await self.takePicture() { break }
            }
            if !Task.isCancelled { self?.capture = nil }
        }
    }

    /// The pages look different now (type, paper, highlights, size).
    func forget() {
        abandon()
        current = nil
        trail.removeAll()
        pageSettled(after: 700)
    }

    func discard() {
        discarded = true
        capture?.cancel()
        capture = nil
        current = nil
        trail.removeAll()
    }

    /// True when there is nothing more to try.
    private func takePicture() async -> Bool {
        guard mode == .curl else { return true }
        guard isStill, let host, !host.paperIsBlocked, let web = host.paperWebView, !web.isLoading,
              !web.scrollView.isTracking, !web.scrollView.isDecelerating, let place = currentPlace()
        else { return false }
        if let current, current.place.matches(place) { return true }
        guard let image = try? await web.takeSnapshot(configuration: nil), !Task.isCancelled,
              image.cgImage != nil, mode == .curl, isStill, !host.paperIsBlocked,
              let after = self.currentPlace(), after.matches(place)
        else { return false }
        current = Shot(
            image: image, frame: web.convert(web.bounds, to: host.paperSurface), place: place, following: nil
        )
        return true
    }

    /// The page below the paper, if any, is the one that will stay.
    private var isStill: Bool { turn == nil || (turn?.committed == true && jobCount == 0) }

    private func currentPlace() -> Place? {
        guard let web = host?.paperWebView, web.scrollView.bounds.width > 1 else { return nil }
        let scroll = web.scrollView
        return Place(url: web.url, x: scroll.contentOffset.x, content: scroll.contentSize, viewport: scroll.bounds.size)
    }

    private func curl(forward: Bool) -> Plan? {
        guard let host, let here = currentPlace(), let current, current.place.matches(here) else { return nil }
        let reach = host.paperReach(forward: forward)
        guard reach != .none else { return nil }
        if forward { return .curl(forward: true, chapter: reach == .chapter, shot: current) }
        guard let last = trail.last, last.following?.matches(here) == true else { return nil }
        return .curl(forward: false, chapter: reach == .chapter, shot: last)
    }

    // MARK: Turning

    /// A tap or a button. False leaves the turn to the ordinary slide.
    func turnPage(forward: Bool) -> Bool {
        switch mode {
        case .off:
            return false
        case .instant:
            enqueue { [weak self] in await self?.host?.paperJump(forward: forward) }
            return true
        case .curl:
            guard finishEarly() else { return true }
            guard case let .curl(_, chapter, shot)? = curl(forward: forward) else { return false }
            begin(forward: forward, chapter: chapter, shot: shot)
            settle(commit: true, velocity: 0)
            return true
        }
    }

    /// Clears a sheet that is still falling. False while the page below moves.
    private func finishEarly() -> Bool {
        guard let turn else { return true }
        guard turn.committed == true, jobCount == 0 else { return false }
        close(turn.id)
        return true
    }

    private func begin(forward: Bool, chapter: Bool, shot: Shot) {
        guard let host, self.turn == nil, let origin = currentPlace() else { return }
        capture?.cancel()
        let sheet = ReaderPaperSheet(
            frame: host.paperSurface.bounds, page: shot, paper: host.paperColor,
            rightToLeft: host.paperRightToLeft, progress: forward ? 0 : 1
        )
        host.paperSurface.addSubview(sheet)
        self.sheet = sheet
        let turn = Turn(forward: forward, chapter: chapter, shot: shot, origin: origin)
        self.turn = turn
        guard forward else { return }
        // Plain paper until the next page has been drawn. A new chapter is
        // only opened once the turn is decided: there is no exact way back.
        sheet.cover(with: nil)
        guard !chapter else { return }
        host.paperHoldsLocation(true, delivers: false)
        enqueue { [weak self] in
            await self?.host?.paperJump(forward: true)
            try? await Task.sleep(for: .milliseconds(50))
            if self?.turn?.id == turn.id { self?.sheet?.uncover() }
        }
    }

    private func settle(commit: Bool, velocity: CGFloat) {
        guard let turn, turn.committed == nil, let sheet, let host else { return }
        self.turn?.committed = commit
        if commit, turn.forward {
            trail.append(turn.shot)
            if trail.count > 2 { trail.removeFirst() }
            current = nil
            if turn.chapter {
                enqueue { [weak self] in
                    await self?.host?.paperJump(forward: true)
                    try? await Task.sleep(for: .milliseconds(80))
                    if self?.turn?.id == turn.id { self?.sheet?.uncover() }
                }
            } else {
                host.paperHoldsLocation(false, delivers: true)
            }
            enqueue { [weak self] in
                guard let self, let here = self.currentPlace(), !here.matches(turn.origin),
                      let last = self.trail.indices.last,
                      self.trail[last].place.matches(turn.origin) else { return }
                self.trail[last].following = here
                self.pageSettled()
            }
        } else if commit {
            // The page left keeps showing from its picture while the book
            // goes back underneath.
            sheet.cover(with: current)
            current = nil
            enqueue { [weak self] in
                await self?.host?.paperJump(forward: false)
                try? await Task.sleep(for: .milliseconds(60))
                guard let self, let here = self.currentPlace(), here.matches(turn.shot.place),
                      !self.trail.isEmpty else { return }
                self.trail.removeLast()
                self.current = turn.shot
            }
        }
        sheet.settle(to: turn.forward == commit ? 1 : 0, velocity: velocity) { [weak self] in
            self?.landed(turn.id)
        }
    }

    private func landed(_ id: UUID) {
        guard let turn, turn.id == id else { return }
        enqueue { [weak self] in
            if turn.forward, turn.committed == false, !turn.chapter {
                if let here = self?.currentPlace(), !here.matches(turn.origin) {
                    await self?.host?.paperReturn(toOffset: turn.origin.x)
                }
                try? await Task.sleep(for: .milliseconds(60))
                self?.host?.paperHoldsLocation(false, delivers: false)
            }
            self?.close(id)
        }
    }

    private func close(_ id: UUID) {
        guard turn?.id == id else { return }
        sheet?.removeFromSuperview()
        sheet = nil
        turn = nil
        pageSettled()
    }

    /// Rotation or new type under a sheet: the page as it is now stays.
    private func abandon() {
        guard turn != nil else { return }
        host?.paperHoldsLocation(false, delivers: true)
        sheet?.removeFromSuperview()
        sheet = nil
        turn = nil
    }

    /// The book's moves run one after another, whatever the finger does.
    private func enqueue(_ work: @escaping @MainActor () async -> Void) {
        let before = jobs
        jobCount += 1
        jobs = Task { @MainActor [weak self] in
            await before?.value
            await work()
            self?.jobCount -= 1
        }
    }

    // MARK: Finger

    @objc private func panned(_ gesture: UIPanGestureRecognizer) {
        guard let surface = host?.paperSurface, let rightToLeft = host?.paperRightToLeft else { return }
        let forward: Bool
        switch plan {
        case .ignore: return
        case let .instant(way): forward = way
        case let .curl(way, _, _): forward = way
        }
        let sign: CGFloat = forward == rightToLeft ? 1 : -1
        let width = surface.bounds.width
        switch gesture.state {
        case .began:
            gesture.setTranslation(.zero, in: surface)
            if case let .curl(_, chapter, shot) = plan { begin(forward: forward, chapter: chapter, shot: shot) }
        case .changed:
            guard let turn, turn.committed == nil else { return }
            let share = ReaderPaperTurnPolicy.share(travel: gesture.translation(in: surface).x * sign, width: width)
            sheet?.progress = forward ? share : 1 - share
        case .ended, .cancelled, .failed:
            let velocity = gesture.velocity(in: surface).x * sign
            let commit = gesture.state == .ended && ReaderPaperTurnPolicy.commits(
                travel: gesture.translation(in: surface).x * sign, velocity: velocity, width: width, forward: forward
            )
            if case .instant = plan {
                if commit { enqueue { [weak self] in await self?.host?.paperJump(forward: forward) } }
            } else {
                settle(
                    commit: commit,
                    velocity: velocity * ReaderPaperTurnPolicy.gain / max(width, 1) * (forward ? 1 : -1)
                )
            }
            plan = .ignore
        default:
            break
        }
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard let host else { return false }
        touchStartX = touch.location(in: host.paperSurface).x
        // A page that changed without a word gets its picture for next time.
        if capture == nil, turn == nil { pageSettled() }
        return mode != .off
    }

    /// Refusing here leaves the touch to the book's own scrolling.
    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard let host, !host.paperIsBlocked else { return false }
        let surface = host.paperSurface
        let moved = pan.translation(in: surface)
        guard abs(moved.x) > abs(moved.y) else { return false }
        guard let start = touchStartX else { return false }
        plan = .ignore
        if start < ReaderPaperTurnPolicy.systemEdge
            || start > surface.bounds.width - ReaderPaperTurnPolicy.systemEdge { return true }
        let forward = (moved.x > 0) == host.paperRightToLeft
        switch mode {
        case .off:
            return false
        case .instant:
            plan = .instant(forward: forward)
        case .curl:
            guard finishEarly() else { return true }
            guard let next = curl(forward: forward) else { return false }
            plan = next
        }
        return true
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        otherGestureRecognizer is UIPanGestureRecognizer && otherGestureRecognizer.view is UIScrollView
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRequireFailureOf otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        otherGestureRecognizer is UIScreenEdgePanGestureRecognizer
    }
}

/// One sheet curling about an upright fold. `progress` is 0 lying flat and 1
/// turned away. Shadows are gradients, never live ones.
@MainActor
final class ReaderPaperSheet: UIView {
    private static let roll: CGFloat = 0.28

    private let rightToLeft: Bool
    private let paper: CGColor
    private let under = CALayer()
    private let front = CALayer()
    private let frontPage: CALayer
    private let back = CALayer()
    private let backPage: CALayer
    private let shading = CAGradientLayer()
    private let castShadow = CAGradientLayer()
    private let edgeShadow = CAGradientLayer()

    private var velocity: CGFloat = 0
    private var target: CGFloat = 0
    private var time: CFTimeInterval = 0
    private var link: CADisplayLink?
    private var completion: (() -> Void)?

    var progress: CGFloat {
        didSet { layoutPaper() }
    }

    init(frame: CGRect, page: ReaderPaperTurn.Shot, paper: UIColor, rightToLeft: Bool, progress: CGFloat) {
        self.rightToLeft = rightToLeft
        self.paper = paper.cgColor
        self.progress = progress
        frontPage = ReaderPaperSheet.pageLayer(page, size: frame.size, paper: paper.cgColor)
        backPage = ReaderPaperSheet.pageLayer(page, size: frame.size, paper: paper.cgColor)
        super.init(frame: frame)
        isUserInteractionEnabled = false
        accessibilityElementsHidden = true
        clipsToBounds = true

        under.frame = bounds
        under.isHidden = true
        front.masksToBounds = true
        front.addSublayer(frontPage)
        back.masksToBounds = true
        back.backgroundColor = self.paper
        backPage.setAffineTransform(CGAffineTransform(scaleX: -1, y: 1))
        backPage.opacity = 0.14
        back.addSublayer(backPage)

        var white: CGFloat = 1
        paper.getWhite(&white, alpha: nil)
        let light: CGFloat = white < 0.4 ? 0.10 : 0.45
        shading.colors = [
            UIColor.black.withAlphaComponent(0.12).cgColor,
            UIColor.white.withAlphaComponent(light).cgColor,
            UIColor.white.withAlphaComponent(0).cgColor,
            UIColor.black.withAlphaComponent(0.24).cgColor
        ]
        shading.locations = [0, 0.3, 0.62, 1]
        back.addSublayer(shading)
        for shadow in [castShadow, edgeShadow] {
            shadow.colors = [
                UIColor.black.withAlphaComponent(0.26).cgColor, UIColor.black.withAlphaComponent(0).cgColor
            ]
        }
        // The cast shadow fades away from the fold, the edge shadow away
        // from the free edge, the other way.
        for gradient in [shading, castShadow] {
            gradient.startPoint = CGPoint(x: rightToLeft ? 1 : 0, y: 0.5)
            gradient.endPoint = CGPoint(x: rightToLeft ? 0 : 1, y: 0.5)
        }
        edgeShadow.startPoint = CGPoint(x: rightToLeft ? 0 : 1, y: 0.5)
        edgeShadow.endPoint = CGPoint(x: rightToLeft ? 1 : 0, y: 0.5)
        for part in [under, front, castShadow, edgeShadow, back] { layer.addSublayer(part) }
        layoutPaper()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private static func pageLayer(_ page: ReaderPaperTurn.Shot, size: CGSize, paper: CGColor) -> CALayer {
        let layer = CALayer()
        layer.bounds = CGRect(origin: .zero, size: size)
        layer.backgroundColor = paper
        let picture = CALayer()
        picture.frame = page.frame
        picture.contentsGravity = .resize
        picture.contents = page.image.cgImage
        layer.addSublayer(picture)
        return layer
    }

    /// Hides the book below: a kept page, or plain paper.
    func cover(with page: ReaderPaperTurn.Shot?) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        under.sublayers = nil
        under.backgroundColor = paper
        if let page {
            let layer = Self.pageLayer(page, size: bounds.size, paper: paper)
            layer.frame = bounds
            under.addSublayer(layer)
        }
        under.isHidden = false
        CATransaction.commit()
    }

    func uncover() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        under.isHidden = true
        CATransaction.commit()
    }

    private func layoutPaper() {
        let width = bounds.width
        let height = bounds.height
        let turned = min(max(progress, 0), 1)
        let fold = width * (1 - turned)
        let roll = width * min(turned, Self.roll)
        // Measured from the spine; a right-to-left page is its mirror image.
        func strip(_ x: CGFloat, _ across: CGFloat) -> CGRect {
            CGRect(x: rightToLeft ? width - x - across : x, y: 0, width: across, height: height)
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        front.frame = strip(0, fold)
        frontPage.position = CGPoint(x: width / 2 - front.frame.minX, y: height / 2)
        back.frame = strip(fold - roll, roll)
        let axis = rightToLeft ? width - fold : fold
        backPage.position = CGPoint(x: 2 * axis - width / 2 - back.frame.minX, y: height / 2)
        shading.frame = back.bounds
        castShadow.frame = strip(fold, width * 0.09)
        edgeShadow.frame = strip(fold - roll - width * 0.05, width * 0.05)
        let depth = Float(min(1, turned * 10, (1 - turned) * 6))
        castShadow.opacity = depth
        edgeShadow.opacity = depth * 0.7
        CATransaction.commit()
    }

    func settle(to target: CGFloat, velocity: CGFloat, completion: @escaping () -> Void) {
        self.target = target
        self.velocity = velocity
        self.completion = completion
        time = CACurrentMediaTime()
        let link = CADisplayLink(target: self, selector: #selector(step(_:)))
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        link.add(to: .main, forMode: .common)
        self.link = link
    }

    @objc private func step(_ link: CADisplayLink) {
        var left = CGFloat(max(0, min(0.05, link.targetTimestamp - time)))
        time = link.targetTimestamp
        var value = progress
        while left > 0 {
            let slice = min(left, CGFloat(1) / 240)
            left -= slice
            let force = -ReaderPaperTurnPolicy.stiffness * (value - target) - ReaderPaperTurnPolicy.damping * velocity
            velocity += force * slice
            value += velocity * slice
        }
        let arrived = abs(value - target) * bounds.width < 1
            || (target > 0.5 ? value >= 1 : value <= 0)
        progress = arrived ? target : value
        guard arrived else { return }
        link.invalidate()
        self.link = nil
        let done = completion
        completion = nil
        done?()
    }

    override func willMove(toWindow newWindow: UIWindow?) {
        super.willMove(toWindow: newWindow)
        guard newWindow == nil else { return }
        link?.invalidate()
        link = nil
        completion = nil
    }
}
