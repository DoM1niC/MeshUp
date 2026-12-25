import BackgroundTasks
import MeshUpCore
import UIKit
import UserNotifications

/// Push (APNs-Token → Push-Adresse über den Mesh-Node), Benachrichtigungen mit Direktantwort und der Hintergrundabruf des
/// Postfachs (BGAppRefreshTask). iOS weckt die App nicht dauerhaft: Neues holt sie beim Öffnen, wenn das System den
/// Hintergrundabruf erlaubt, und – mit APNs am eigenen Node – nach einem Weckruf, sobald man die Benachrichtigung antippt.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    nonisolated static let refreshTask = "eu.threedns.meshup.ios.refresh"
    nonisolated static let replyAction = "reply"
    /// „Als gelesen markieren“ (notif_action_mark_read): ohne die App zu öffnen.
    nonisolated static let markReadAction = "markRead"
    /// „Teilen · 1 Stunde“ an einer Bitte um den Live-Standort. Öffnet die App: Nur dann gibt iOS den Standort frei.
    nonisolated static let shareLocationAction = "shareLocation"
    /// „Gelesen“ an einer Reaktion: nur diese Benachrichtigung weg (das macht iOS beim Antippen schon).
    nonisolated static let reactionSeenAction = "reactionSeen"

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        let reply = UNTextInputNotificationAction(identifier: AppDelegate.replyAction, title: String(localized: "Antworten"), options: [],
                                                  textInputButtonTitle: String(localized: "Senden"), textInputPlaceholder: String(localized: "Nachricht"))
        let markRead = UNNotificationAction(identifier: AppDelegate.markReadAction, title: String(localized: "Als gelesen markieren"), options: [])
        let share = UNNotificationAction(identifier: AppDelegate.shareLocationAction, title: String(localized: "Teilen · 1 Stunde"),
                                         options: [.foreground, .authenticationRequired], icon: UNNotificationActionIcon(systemImageName: "location"))
        let seen = UNNotificationAction(identifier: AppDelegate.reactionSeenAction, title: String(localized: "Gelesen"), options: [])
        center.setNotificationCategories(Set([
            UNNotificationCategory(identifier: NotificationKeys.messageCategory, actions: [reply, markRead], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: NotificationKeys.locationRequestCategory, actions: [share, reply, markRead], intentIdentifiers: [], options: []),
            UNNotificationCategory(identifier: NotificationKeys.reactionCategory, actions: [seen], intentIdentifiers: [], options: []),
        ]
                                             + CallController.missedCallCategories() + [SosController.alarmNotificationCategory()]
                                             + SocialNotifications.categories))
        // Anrufe: VoIP-Push kann die App schon beim Start wecken – PushKit gleich anmelden (Calls/CallController.swift).
        CallController.shared.registerPushKit()
        AppDelegate.registerRefresh()
        // Automatisches Backup (Account/AutoBackup.swift).
        AutoBackup.register()
        return true
    }

    /// Szene mit Delegat für die Kurzbefehle am App-Symbol – „Notruf“ und die letzten Chats (Intents/QuickActions.swift).
    func application(_ application: UIApplication, configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        let configuration = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        configuration.delegateClass = QuickActionSceneDelegate.self
        return configuration
    }

    /// Hintergrundabruf anmelden – vor dem Ende von didFinishLaunching. Nicht am Main Actor: iOS ruft den Starter auf einer eigenen
    /// Warteschlange auf. Eine Closure direkt in didFinishLaunching gehört zum Main Actor, und Swift beendet die App, sobald sie
    /// woanders läuft (dispatch_assert_queue, SIGTRAP).
    private nonisolated static func registerRefresh() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: refreshTask, using: nil) { task in
            let box = RefreshTaskBox(task: task)
            let work = Task { @MainActor in
                AppDelegate.schedule()
                await AppModel.shared.backgroundRefresh()
                box.task.setTaskCompleted(success: true)
            }
            box.task.expirationHandler = { work.cancel() }
        }
    }

    /// Nächsten Hintergrundabruf anmelden (frühestens in 15 Minuten – wann genau, entscheidet iOS).
    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: refreshTask)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Task { @MainActor in await AppModel.shared.setPushToken(deviceToken) }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        // Ohne Apple-Team bzw. im Simulator ohne Push: kein Token – die App holt dann beim Öffnen ab.
        Task { @MainActor in await AppModel.shared.setPushToken(nil) }
    }

    /// Im Vordergrund: Weckrufe des Nodes nicht zeigen (die App ist ja verbunden), Nachrichten aus anderen Chats als Banner.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                            withCompletionHandler completionHandler: @escaping @Sendable (UNNotificationPresentationOptions) -> Void) {
        if notification.request.content.userInfo["t"] as? String == "wake" {
            Task { @MainActor in await AppModel.shared.fetchNow() }
            completionHandler([])
        } else if notification.request.content.interruptionLevel == .passive {
            // Still ersetzt (Notifications/NotificationContent.swift): kein Banner, nur in die Mitteilungszentrale.
            completionHandler([.list])
        } else {
            completionHandler([.banner, .sound, .list])
        }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping @Sendable () -> Void) {
        // Feed und Community-Einladungen: Antippen, „Gefällt mir“, „Antworten“, „Annehmen“, „Ablehnen“.
        if SocialNotifications.handle(response, done: completionHandler) { return }
        if response.actionIdentifier == AppDelegate.reactionSeenAction { return completionHandler() }
        let shareLocation = response.actionIdentifier == AppDelegate.shareLocationAction
        let chat = response.notification.request.content.userInfo["chat"] as? String
        let story = response.notification.request.content.userInfo["story"] as? String
        let reply = response.actionIdentifier == AppDelegate.replyAction ? (response as? UNTextInputNotificationResponse)?.userText : nil
        // Verpasster Anruf: „Zurückrufen“ (Calls/CallController).
        let callBack = response.actionIdentifier == CallController.callBackAction
        let video = response.notification.request.content.userInfo["video"] as? Bool ?? false
        // Empfangener Notruf: „Gesehen“ bzw. „Ich komme“ (Calls/SosController).
        let sos = response.notification.request.content.userInfo["sos"] as? String
        let sosReply = SosController.reply(forAction: response.actionIdentifier)
        let markRead = response.actionIdentifier == AppDelegate.markReadAction
        let message = response.notification.request.content.userInfo[NotificationKeys.messageIdKey] as? String
        Task { @MainActor in
            if let chat, let reply {
                await AppModel.shared.reply(reply, to: chat, about: message)
            } else if let chat, let message, shareLocation {
                await AppModel.shared.shareLocationFromNotification(chat, request: message)
            } else if let chat, markRead {
                await AppModel.shared.markReadFromNotification(chat, about: message)
            } else if let sos, let sosReply {
                await AppModel.shared.fetchNow()
                await SosController.shared.respond(sos, kind: sosReply)
            } else if let chat, callBack {
                await AppModel.shared.fetchNow()
                await CallController.shared.callBack(chat, video: video)
            } else {
                await AppModel.shared.fetchNow()
                if let chat, let story {
                    await StatusModel.shared.refresh()
                    StatusModel.shared.tab = .status
                    StatusModel.shared.open(author: chat, start: story)
                } else if let chat {
                    await AppModel.shared.openFromNotification(chat, about: message)
                }
            }
            completionHandler()
        }
    }
}

/// BGTask an den Hauptakteur reichen (wie ProcessingTaskBox in Account/AutoBackup.swift).
private struct RefreshTaskBox: @unchecked Sendable {
    let task: BGTask
}
