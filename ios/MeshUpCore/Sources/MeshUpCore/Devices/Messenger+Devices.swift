import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onDevicePayload(_ sender: String, _ payload: DevicePayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .deviceList(let body, let sig):
            receiveDeviceList(from: sender, body: body, sig: sig)
        case .fromDevice(let listVersion, let inner, _, let listBody, let listSig, let push, let features):
            // Ein Zweitgerät schreibt im Namen seines Kontos (Devices/Messenger+OwnSync.swift).
            try await fromDeviceOpened(sender, listVersion: listVersion, inner: inner, listBody: listBody, listSig: listSig, push: push,
                                       features: features, arrival: arrival)
        case .deviceLeave:
            // Abmeldung eines eigenen Zweitgeräts kommt nur in dessen Hülle (ownDeviceOpened).
            return
        case .own, .bridged, .deleteMe, .ownReceipt, .ownReceipts, .ownContact, .ownChat, .ownSettings, .ownCall, .ownCallDelete, .ownGroup,
             .ownBroadcast, .ownChatList, .ownStickers, .ownNetStory:
            // Abgleich eigener Geräte nur in einer Hülle eines eigenen Geräts.
            return
        case .pseudonymSync:
            // Nur an den Zustellschlüssel eines eigenen Pseudonyms (Groups/Messenger+PseudonymFanout.swift), nie an das Konto.
            return
        }
    }

    /// Geräteliste eines Kontakts: gilt nur, wenn sie vom Konto selbst oder einem darin genannten Gerät kommt
    /// (DeviceLists.receive der App). true = übernommen.
    @discardableResult
    func receiveDeviceList(from sender: String, body: Data, sig: Data) -> Bool {
        guard let o = try? KotlinxObject(data: body, context: "devices"), let claimed = try? o.bytes("account"), claimed.count == 32 else { return false }
        let account = claimed.hex
        guard account != myKey, store.contact(account)?.blocked != true else { return false }
        let list: VerifiedDeviceList
        switch DeviceListRules.check(account: account, body: body, sig: sig) {
        case .success(let l): list = l
        case .failure(let e):
            log.warning("Geräteliste von \(String(account.prefix(8)), privacy: .public) abgelehnt: \(e.description, privacy: .public)")
            return false
        }
        guard sender == account || list.devices.contains(where: { $0.key == sender }) || store.deviceOwner(sender) == account else { return false }
        let decision = DeviceListRules.decide(list, current: store.deviceList(account), revoked: store.revokedDevices(account)) { [store] key in
            if let owner = store.deviceOwner(key) { return owner }
            // Ein bekannter Kontakt ist sein eigenes Konto.
            return store.contact(key) != nil ? key : nil
        }
        guard case .accept(let devices, let newlyRevoked, _) = decision else { return false }
        let previous = Set(store.listedDevices(account).map(\.key))
        store.applyDeviceList(list, devices: devices, newlyRevoked: newlyRevoked, wasDevice: newlyRevoked.intersection(previous))
        emit(.changed(chat: account))
        return true
    }

    /// Wirksame Geräte eines Kontakts (leer = keine Liste bekannt, ein Gerät).
    public func contactDevices(_ account: String) -> [ListedDevice] {
        store.listedDevices(account)
    }

    /// Kontakte mit geprüfter Geräteliste (Konto → Geräte).
    public func contactDeviceLists() -> [String: [ListedDevice]] {
        store.allListedDevices()
    }
}
