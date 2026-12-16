import Combine
import Foundation
import SwiftData
import UserNotifications

// 2.10.0 (R3 batch 2): 每日复习提醒, the Swift side of Android's
// ReviewReminderScheduler: a local notification at the reader's time, which
// only gives due counts. A tap opens mixed review from any tab.
// Permission is requested only
// when the reader turns the reminder on: the settings screen calls
// `requestPermission()` then, and nothing here asks by itself.
//
// A difference from Android: an alarm there runs code when it goes off and
// counts the words due at that moment; a local notification on iOS is fixed when
// it is scheduled. So the next 7 days are scheduled one by one, each with the
// number of words due by its time (a day with none is left out), and the set is
// made again whenever the app starts, comes forward, the setting changes or a
// review ends (`apply`). `sendTestNotification()` is for the 发一条测试通知 button.

/// A cold launch may receive the tap before the tab view exists. Retain
/// just the navigation intent, never the notification or its content.
@MainActor
final class ReviewReminderRoute: ObservableObject {
    static let shared = ReviewReminderRoute()
    @Published private(set) var pending = false

    func open(identifier: String) {
        guard identifier.hasPrefix(ReviewReminderScheduler.identifierPrefix + ".") else { return }
        pending = true
    }

    func consume() -> Bool {
        guard pending else { return false }
        pending = false
        return true
    }
}

/// The notification centre's delegate: shows a banner while the app is open (the test notification) and reports a tap.
final class ReviewReminderDelegate: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    static let shared = ReviewReminderDelegate()

    func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier else { return }
        await ReviewReminderRoute.shared.open(identifier: response.notification.request.identifier)
    }
}

@MainActor
final class ReviewReminderScheduler {
    nonisolated static let identifierPrefix = "jerreader.review-reminder"
    nonisolated static let testIdentifier = identifierPrefix + ".test"
    static let scheduledDays = 7

    private let center: UNUserNotificationCenter
    private let calendar: Calendar
    private let now: () -> Date

    init(center: UNUserNotificationCenter = .current(), calendar: Calendar = .current, now: @escaping () -> Date = { Date() }) {
        self.center = center
        self.calendar = calendar
        self.now = now
    }

    /// Makes the centre show banners in the foreground and report taps.
    func installDelegate() {
        center.delegate = ReviewReminderDelegate.shared
    }

    // MARK: Permission

    /// True when the system lets the app post notifications now.
    func notificationsAllowed() async -> Bool {
        switch await center.notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: return true
        default: return false
        }
    }

    /// True when the screen should ask (the reader has not been asked yet).
    func needsPermissionRequest() async -> Bool {
        await center.notificationSettings().authorizationStatus == .notDetermined
    }

    /// Asks for the permission; call it when the reader turns the reminder on. True when granted.
    func requestPermission() async -> Bool {
        (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false
    }

    // MARK: Schedule

    /// Arms or cancels the reminders to match `settings`. `dueCount(date)` is how many words are due by `date`.
    func apply(_ settings: LearningSettings, sentences: (Date) -> Int = { _ in 0 }, dueCount: (Date) -> Int) async {
        await cancel()
        guard settings.reminderEnabled, await notificationsAllowed() else { return }
        let triggers = ReviewReminderRules.upcomingTriggers(
            after: now(), hour: settings.reminderHour, minute: settings.reminderMinute,
            days: Self.scheduledDays, calendar: calendar
        )
        for (index, date) in triggers.enumerated() {
            let count = dueCount(date)
            let direct = sentences(date)
            if count + direct <= 0 { continue }
            let content = UNMutableNotificationContent()
            content.title = ReviewReminderRules.title
            content.body = direct > 0 ? "今天有 \(count) 个词、\(direct) 条译句要复习" : ReviewReminderRules.message(count: count)
            content.sound = .default
            let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: date)
            let request = UNNotificationRequest(
                identifier: "\(Self.identifierPrefix).\(index)", content: content,
                trigger: UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
            )
            try? await center.add(request)
        }
    }

    func cancel() async {
        let pending = await center.pendingNotificationRequests()
        let ids = pending.map(\.identifier).filter { $0.hasPrefix(Self.identifierPrefix) && $0 != Self.testIdentifier }
        center.removePendingNotificationRequests(withIdentifiers: ids)
    }

    /// 发一条测试通知: shows in a second, without a count; false when notifications are not allowed (the screen says so).
    func sendTestNotification() async -> Bool {
        guard await notificationsAllowed() else { return false }
        let content = UNMutableNotificationContent()
        content.title = ReviewReminderRules.title
        content.body = ReviewReminderRules.testMessage
        content.sound = .default
        let request = UNNotificationRequest(
            identifier: Self.testIdentifier, content: content,
            trigger: UNTimeIntervalNotificationTrigger(timeInterval: 1, repeats: false)
        )
        do {
            try await center.add(request)
            return true
        } catch {
            return false
        }
    }
}
