#if DEBUG
import MeshUpCore
import UIKit

/// Nur für UI-Tests (Debug): `-MeshUpSampleChats YES` legt nach der Einrichtung erfundene Kontakte, Chats und Medien an – für Bilder
/// der Oberfläche (TourUITests), ohne Netz und Gegenstelle.
enum SampleChats {
    @MainActor
    static func start(_ m: Messenger) {
        guard UserDefaults.standard.bool(forKey: "MeshUpSampleChats"), m.store.setting("debug.samples") == nil else { return }
        m.store.setSetting("debug.samples", "1")
        Task {
            do { try await seed(m) } catch { NSLog("SampleChats: %@", "\(error)") }
            await AppModel.shared.refresh()
        }
    }

    private static func key(_ byte: UInt8) -> String { Data((0..<32).map { byte &+ UInt8($0) }).hex }

    @MainActor
    private static func seed(_ m: Messenger) async throws {
        let store = m.store
        let now = Store.now(), minute: Int64 = 60_000, hour = 60 * minute
        let names = [("Anna Lindner", 0x21), ("Ben Okafor", 0x41), ("Clara Weiß", 0x61), ("David Roth", 0x81), ("Emre Yılmaz", 0xA1)] as [(String, UInt8)]
        var keys = [String]()
        for (name, byte) in names { keys.append(try await m.addContact(ContactCard(key: key(byte), name: name))) }
        let (anna, ben, clara, david) = (keys[0], keys[1], keys[2], keys[3])

        func add(_ id: String, _ chat: String, _ text: String, from sender: String? = nil, at time: Int64, read: Bool = true, status: MessageStatus = .read,
                 replyTo: String? = nil, kind: MessageKind = .text) {
            var msg = ChatMessage(id: id, chat: chat, outgoing: sender == nil, kind: kind, text: text, sentAt: time, receivedAt: time, status: status, read: read,
                                  replyTo: replyTo, expiresAt: 0, edited: false, deleted: false)
            msg.sender = sender
            store.insert(msg)
        }
        func photo(_ id: String, _ chat: String, _ n: Int, from sender: String? = nil, at time: Int64, album: MessageMedia.Album? = nil, size: CGSize = CGSize(width: 1200, height: 900),
                   text: String = "") {
            add(id, chat, text, from: sender, at: time)
            store.setImage(chat: chat, id: id, data: picture(n, size), width: Int(size.width), height: Int(size.height))
            if let album {
                var media = MessageMedia()
                media.album = album
                store.setMedia(chat: chat, id: id, media)
            }
        }

        // Anna: Text, Antwort, Fotos, Alben (2, 3 und 6 Teile), Sprachnachricht, Standort, Reaktionen.
        var t = now - 26 * hour
        add("a1", anna, "Hey! Wie war das Wochenende am See? 🏞️", from: anna, at: t)
        add("a2", anna, "Traumhaft. Wir sind bis zur *Hütte* gelaufen und haben dort übernachtet.", at: t + 2 * minute)
        photo("a3", anna, 0, at: t + 3 * minute, text: "Blick vom Steg")
        t = now - 3 * hour
        add("a4", anna, "Oh wow, schick mehr davon!", from: anna, at: t, replyTo: "a3")
        for i in 0..<2 { photo("b\(i)", anna, 1 + i, at: t + minute + Int64(i), album: .init(id: "al2", index: i, count: 2)) }
        for i in 0..<3 { photo("c\(i)", anna, 3 + i, from: anna, at: t + 8 * minute + Int64(i), album: .init(id: "al3", index: i, count: 3)) }
        for i in 0..<6 { photo("d\(i)", anna, i, at: t + 20 * minute + Int64(i), album: .init(id: "al6", index: i, count: 6)) }
        store.setReaction(chat: anna, messageId: "a2", from: anna, emoji: "😍", at: t)
        store.setReaction(chat: anna, messageId: "d0", from: anna, emoji: "❤️", at: t)
        add("e1", anna, "", from: anna, at: t + 30 * minute)
        var voice = MessageMedia()
        voice.voice = .init(durationMs: 14_000, waveform: Data((0..<64).map { UInt8(60 + 120 * abs(sin(Double($0) / 4))) }))
        store.setMedia(chat: anna, id: "e1", voice)
        add("e2", anna, "", from: anna, at: t + 40 * minute)
        var place = MessageMedia()
        place.location = .init(lat: 47.5622, lon: 10.7498, name: "Bootsverleih", address: "Seestraße 1")
        store.setMedia(chat: anna, id: "e2", place)
        add("e3", anna, "Samstag 10 Uhr dort? https://example.com", at: t + 41 * minute, status: .delivered)
        add("e4", anna, "👍🎉", from: anna, at: now - 6 * minute, read: false)
        add("e5", anna, "Bin dabei! Bringst du die Paddel mit?", from: anna, at: now - 5 * minute, read: false)

        // Gruppe mit mehreren Absendern, Umfrage und angepinnter Nachricht.
        let group = try await m.createGroup(name: "Wanderfreunde", members: [anna, ben, clara])
        t = now - 90 * minute
        add("g1", group, "Wer kommt am Sonntag mit auf den Wank?", from: ben, at: t)
        add("g2", group, "Ich! Und ich bringe Kuchen mit 🍰", from: clara, at: t + minute)
        add("g3", group, "Treffpunkt ist um 8:30 Uhr am Bahnhof, Gleis 2.", at: t + 2 * minute)
        photo("g4", group, 4, from: anna, at: t + 5 * minute, size: CGSize(width: 900, height: 1200))
        store.setPinned(chat: group, id: "g3", until: now + 7 * 24 * hour)
        store.setPinned(chat: group, id: "g1", until: now + 7 * 24 * hour)
        store.setReaction(chat: group, messageId: "g2", from: ben, emoji: "🎂", at: t)
        store.setReaction(chat: group, messageId: "g2", from: anna, emoji: "🎂", at: t)
        store.setReaction(chat: group, messageId: "g2", from: m.myKey, emoji: "👍", at: t)

        add("h1", ben, "Kannst du mir die Rechnung noch mal schicken?", from: ben, at: now - 50 * minute, read: false)
        // Clara: Visitenkarten, Termin, Live-Standort und die Bitte darum, Datei.
        func card(_ id: String, vcard: String? = nil, ics: String? = nil, from sender: String?, at time: Int64) {
            guard let (summary, card) = Cards.receive(vcard: vcard, ics: ics) else { return }
            add(id, clara, summary, from: sender, at: time)
            var media = MessageMedia()
            media.card = card
            store.setMedia(chat: clara, id: id, media)
        }
        let person = ContactShare.Card(formattedName: "Jonas Keller", organization: "Bergbahn AG", title: "Betriebsleiter", phones: [.init("+49 171 5550101", types: ["cell"])],
                                       emails: [.init("jonas@example.com", types: ["work"])])
        t = now - 28 * hour
        card("k1", vcard: ContactShare.write([person]), from: clara, at: t)
        card("k2", vcard: ContactShare.write([person, .init(formattedName: "Mia Brandt", phones: [.init("+49 171 5550102")]), .init(formattedName: "Ole Simon", phones: [.init("+49 171 5550103")])]),
             from: nil, at: t + minute)
        card("k3", ics: Cards.writeEvent(.init(title: "Hüttenabend", start: Date(timeIntervalSince1970: 1_798_819_200), end: Date(timeIntervalSince1970: 1_798_830_000),
                                                timeZone: TimeZone(identifier: "Europe/London"), location: "Wankhaus", description: "Bitte Stirnlampe mitbringen.", rrule: "FREQ=WEEKLY;BYDAY=FR;COUNT=4")),
             from: clara, at: t + 2 * minute)
        func media(_ id: String, _ text: String = "", from sender: String?, at time: Int64, _ change: (inout MessageMedia) -> Void) {
            add(id, clara, text, from: sender, at: time)
            var media = MessageMedia()
            change(&media)
            store.setMedia(chat: clara, id: id, media)
        }
        media("k4", from: nil, at: now - 20 * minute) { $0.location = .init(lat: 47.5128, lon: 11.1423, accuracy: 12, liveUntil: now + 40 * minute, updatedAt: now - 2 * minute) }
        media("k5", from: clara, at: now - 15 * minute) { $0.locationRequest = .init(until: now + 23 * hour) }
        media("k6", from: nil, at: now - 14 * minute) { $0.locationRequest = .init(until: now + 23 * hour) }
        add("i1", clara, "Danke dir!", from: clara, at: now - 30 * hour)
        add("i2", clara, "Gern 😊", at: now - 29 * hour)
        add("j1", david, "Bis später!", at: now - 52 * hour, status: .sent)
        // Emre: Dateien, Musik, Umfrage, Linkvorschau, Thread, Anrufe, Weitergeleitetes, Gelöschtes – Eigenes wartet auf Zustellung.
        let emre = keys[4]
        t = now - 5 * hour
        func file(_ id: String, _ name: String, _ mime: String, _ size: Int64, durationMs: Int = 0, from sender: String?, at time: Int64) {
            add(id, emre, "", from: sender, at: time)
            var media = MessageMedia()
            media.file = .init(fileId: id, name: name, mime: mime, size: size, durationMs: durationMs)
            store.setMedia(chat: emre, id: id, media)
        }
        file("n1", "Packliste Hütte.pdf", "application/pdf", 482_000, from: emre, at: t)
        file("n2", "Bergluft.mp3", "audio/mpeg", 4_200_000, durationMs: 187_000, from: emre, at: t + minute)
        add("n3", emre, "call:\(CallStatus.missed.rawValue):1:0", from: emre, at: t + 2 * minute, kind: .system)
        add("n4", emre, "call:\(CallStatus.completed.rawValue):0:754", at: t + 3 * minute, kind: .system)
        add("n5", emre, "Wollen wir die Strecke vorher noch mal durchgehen? Ich bin am *Donnerstag* da, sonst per `Telefon`.", from: emre, at: t + 4 * minute)
        store.setStarred(chat: emre, id: "n5", true)
        _ = try await m.send(OutgoingMessage(text: "Donnerstag passt mir gut", thread: "n5"), to: emre)
        _ = try await m.send(OutgoingMessage(text: "Welche Route nehmen wir?", poll: PollInfo(options: ["Über den Grat", "Durch den Wald", "Mit der Bahn"], multiple: false)), to: emre)
        _ = try await m.send(OutgoingMessage(text: "Schau mal: https://example.com/wank", link: LinkPreview(url: "https://example.com/wank", title: "Wanderung auf den Wank",
                                                description: "Rundtour mit Aussicht auf das Zugspitzmassiv, 14 km.", image: picture(3, CGSize(width: 600, height: 315)))), to: emre)
        _ = try await m.postToFeed(text: "Erster Schnee am Wank ❄️ #berge", images: [(picture(0, CGSize(width: 1200, height: 900)), 1200, 900), (picture(2, CGSize(width: 1200, height: 900)), 1200, 900)])
        _ = try await m.postToFeed(text: "Wohin am Wochenende?", poll: FeedPoll(options: ["Berge", "See", "Sofa"], endsAt: now + 24 * hour))
        var sos = SosSettings()
        sos.enabled = true
        await SosController.shared.setSettings(sos)
        await m.saveChatList(ChatList(id: "sample-family", name: "Familie", emoji: "👪", color: 4, position: 10, chats: [anna]))
        _ = try await m.postStory(.photo(picture(2, CGSize(width: 900, height: 1600)), width: 900, height: 1600, caption: "Morgens am See"))
    }

    /// Gezeichnete Landschaft Nummer [n].
    private static func picture(_ n: Int, _ size: CGSize) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let hue = CGFloat([0.56, 0.08, 0.62, 0.36, 0.93, 0.13][n % 6])
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { ctx in
            let g = ctx.cgContext
            let sky = CGGradient(colorsSpace: nil, colors: [UIColor(hue: hue, saturation: 0.55, brightness: 0.95, alpha: 1).cgColor,
                                                            UIColor(hue: hue, saturation: 0.15, brightness: 1, alpha: 1).cgColor] as CFArray, locations: nil)!
            g.drawLinearGradient(sky, start: .zero, end: CGPoint(x: 0, y: size.height), options: [])
            UIColor(white: 1, alpha: 0.9).setFill()
            g.fillEllipse(in: CGRect(x: size.width * 0.68, y: size.height * 0.12, width: size.width * 0.13, height: size.width * 0.13))
            for (i, base) in [0.55, 0.68, 0.82].enumerated() {
                UIColor(hue: hue, saturation: 0.45 + CGFloat(i) * 0.12, brightness: 0.62 - CGFloat(i) * 0.16, alpha: 1).setFill()
                let path = UIBezierPath()
                path.move(to: CGPoint(x: 0, y: size.height))
                for x in stride(from: 0, through: size.width, by: size.width / 24) {
                    let wave = sin(x / size.width * .pi * CGFloat(3 + i) + CGFloat(n + i)) * size.height * 0.09
                    path.addLine(to: CGPoint(x: x, y: size.height * base + wave))
                }
                path.addLine(to: CGPoint(x: size.width, y: size.height))
                path.close()
                path.fill()
            }
        }
    }
}
#endif
