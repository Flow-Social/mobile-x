import BackgroundTasks
import SwiftUI
import UserNotifications
import Shared

class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    private static let postTaskID = "me.floow.iosApp.posts"

    private static func schedulePosts() {
        let request = BGProcessingTaskRequest(identifier: postTaskID)
        request.requiresNetworkConnectivity = true
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            NSLog("Flow deferred post scheduling unavailable: %@", error.localizedDescription)
        }
    }

    private static func registerPostQueue() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: postTaskID, using: .main) { task in
            var completed = false
            func finish(_ success: Bool) {
                guard !completed else { return }
                completed = true
                task.expirationHandler = nil
                if !success { schedulePosts() }
                task.setTaskCompleted(success: success)
            }
            task.expirationHandler = { DispatchQueue.main.async { finish(false) } }
            PostBackgroundKt.awaitPostDelivery { done, error in
                DispatchQueue.main.async { finish(error == nil && done?.boolValue == true) }
            }
        }
        PostBackgroundKt.configurePostDelivery { schedulePosts() }
    }

    private let appIconPreferenceKey = "flow_app_icon"

    override init() {
        super.init()
        UserDefaults.standard.addObserver(self, forKeyPath: appIconPreferenceKey, options: [.new], context: nil)
    }

    deinit {
        UserDefaults.standard.removeObserver(self, forKeyPath: appIconPreferenceKey)
    }

    override func observeValue(forKeyPath keyPath: String?, of object: Any?, change: [NSKeyValueChangeKey: Any]?, context: UnsafeMutableRawPointer?) {
        guard keyPath == appIconPreferenceKey else {
            super.observeValue(forKeyPath: keyPath, of: object, change: change, context: context)
            return
        }
        appIconPreferenceChanged()
    }

    private func appIconPreferenceChanged() {
        let mode = UserDefaults.standard.string(forKey: appIconPreferenceKey) ?? "DEFAULT"
        let iconName: String? = mode == "DARK" ? "AppIconDark" : mode == "HALLOWEEN" ? "AppIconHalloween" : mode == "CHRISTMAS" ? "AppIconChristmas" : nil
        DispatchQueue.main.async {
            let application = UIApplication.shared
            guard application.supportsAlternateIcons, application.alternateIconName != iconName else { return }
            application.setAlternateIconName(iconName)
        }
    }
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        _ = KoinInitKt.doInitKoin { _ in }
        Self.registerPostQueue()
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.requestAuthorization(options: [.alert, .badge, .sound]) { granted, _ in
            if granted {
                DispatchQueue.main.async {
                    application.registerForRemoteNotifications()
                }
            }
        }
        return true
    }

    func application(
        _ application: UIApplication,
        didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data
    ) {
        IosPushNotificationHandlerKt.onIosPushTokenReceived(deviceToken: deviceToken)
    }

    // Foreground notifications: banner, sound, badge
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        if #available(iOS 14.0, *) {
            completionHandler([.banner, .sound, .badge])
        } else {
            completionHandler([.alert, .sound, .badge])
        }
    }

    // Notification tap handler with deep linking
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        defer { completionHandler() }
        let userInfo = response.notification.request.content.userInfo
        handlePushDeepLink(userInfo: userInfo)
    }

    private func handlePushDeepLink(userInfo: [AnyHashable: Any]) {
        var fields: [String: String] = [:]
        for (rawKey, value) in userInfo {
            guard let key = rawKey as? String else { continue }
            if let string = value as? String {
                fields[key] = string
            } else if let number = value as? NSNumber {
                fields[key] = number.stringValue
            }
        }
        FlowDeepLinkHandlerKt.handlePushLink(fields: fields)
    }
}

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup {
            ContentView()
                .onOpenURL { url in
                    let urlString = url.absoluteString
                    if IosGoogleOAuth.companion.handleCallbackUrl(url: urlString) {
                        return
                    }
                    FlowDeepLinkHandlerKt.handleOpenUrl(urlString: urlString)
                }
        }
    }
}
