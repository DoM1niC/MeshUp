@preconcurrency import CoreBluetooth
import Foundation
import os

/// Kennungen und Regeln des Bluetooth-Transports (mesh/transport/BleTransport.kt und ConnectSchedule.kt der App) – ohne
/// CoreBluetooth, damit sie sich testen lassen.
public enum BleLink {
    /// Dienst in der Werbung; die Android-App legt Kurz-ID (8 Byte) und L2CAP-PSM (u16, Big Endian) als Service-Daten in die
    /// Scan-Antwort.
    public static let serviceUUID = "6d657368-7570-4c32-8000-6d6573687570"
    /// Nur iOS: Kurz-ID und PSM im selben Format als lesbares Merkmal – iOS kann keine Service-Daten werben, ein anderes
    /// iPhone liest sie deshalb über GATT.
    public static let infoUUID = "6d657368-7570-4c32-8001-6d6573687570"

    static let yieldMs: Int64 = 6_000
    static let staleMs: Int64 = 60_000
    static let connectTimeout: TimeInterval = 12
    static let baseBackoffMs: Int64 = 5_000
    static let maxBackoffMs: Int64 = 120_000

    /// Service-Daten bzw. Merkmal: Kurz-ID und PSM; nil = unbrauchbar.
    public static func parse(_ data: Data) -> (shortId: String, psm: UInt16)? {
        guard data.count >= 10 else { return nil }
        let bytes = [UInt8](data.prefix(10))
        let psm = UInt16(bytes[8]) << 8 | UInt16(bytes[9])
        guard psm > 0 else { return nil }
        return (Data(bytes[0..<8]).hex, psm)
    }

    public static func encode(shortId: String, psm: UInt16) -> Data? {
        guard let id = Data(hex: shortId), id.count == 8 else { return nil }
        return id + Data([UInt8(psm >> 8), UInt8(psm & 0xff)])
    }

    /// Wartezeit nach [failures] Fehlschlägen (ConnectSchedule.backoff).
    static func backoff(_ failures: Int) -> Int64 { min(maxBackoffMs, baseBackoffMs << Int64(min(failures, 5))) }

    /// Frühester nächster Versuch: nach der Wartezeit; wer bei gleichzeitiger Entdeckung nicht zuerst wählt, ab dem Finden
    /// [yieldMs] später (ConnectSchedule.dueAt).
    static func dueAt(lastAttempt: Int64, failures: Int, firstSeen: Int64, initiateFirst: Bool) -> Int64 {
        max(lastAttempt + backoff(failures), initiateFirst ? 0 : firstSeen + yieldMs)
    }

    /// Wer zuerst wählt: das Gerät mit der kleineren Kurz-ID (LinkHost.shouldInitiateFirst).
    static func initiatesFirst(my: String, other: String) -> Bool { my < other }
}

/// Zustand des Bluetooth-Transports für die Oberfläche.
public enum BleState: Sendable, Equatable {
    case off
    case starting
    /// Keine Erlaubnis für Bluetooth (Einstellungen → MeshUp).
    case unauthorized
    case poweredOff
    case unsupported
    /// Sucht; [peers] = per Bluetooth verbundene Geräte.
    case active(peers: Int)
}

/// Bluetooth LE ohne Kopplung (mesh/transport/BleTransport.kt): iPhone als Zentrale sucht den MeshUp-Dienst, liest Kurz-ID
/// und PSM aus den Service-Daten (Android) bzw. aus dem Merkmal (iPhone) und öffnet einen L2CAP-Kanal ohne Verschlüsselung
/// auf Bluetooth-Ebene – die kommt von Noise (SecureLink, Wählender ist Initiator). Zusätzlich wirbt das iPhone mit dem Dienst
/// und nimmt Kanäle an; Android-Geräte wählen es nicht an (sie brauchen Service-Daten, die iOS nicht werben kann), andere
/// iPhones schon.
///
/// Nur im Vordergrund: Ohne Hintergrundmodus „bluetooth-central/-peripheral“ hält iOS Suche, Werbung und Kanäle an, sobald
/// die App ruht. Alles läuft auf einer eigenen Warteschlange (auch die Rückrufe von CoreBluetooth).
final class BleTransport: NSObject, @unchecked Sendable {
    private let myShortId: String
    private let engine: MeshEngine
    private let queue = DispatchQueue(label: "meshup.ble")
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "BLE")
    private let service = CBUUID(string: BleLink.serviceUUID)
    private let info = CBUUID(string: BleLink.infoUUID)

    // Nur auf [queue]:
    private var central: CBCentralManager?
    private var peripheralManager: CBPeripheralManager?
    private var publishedPSM: CBL2CAPPSM?
    private var endpoints = [UUID: Endpoint]()
    private var connecting: UUID?
    private var timeout: DispatchWorkItem?
    private var streams = [UUID: L2CAPStream]()
    private var inbound = [ObjectIdentifier: L2CAPStream]()
    private var linked = Set<String>()
    private var ticker: Task<Void, Never>?
    private var running = false
    private var state = BleState.off

    private final class Endpoint {
        let peripheral: CBPeripheral
        var shortId: String?
        var psm: UInt16?
        /// Kurz-ID und PSM aus den Service-Daten (Android): Das Gerät kann ein iPhone nicht anwählen (iOS wirbt ohne
        /// Service-Daten) – also gleich selbst wählen, ohne die Frist für den anderen.
        var fromServiceData = false
        let firstSeen: Int64
        var lastSeen: Int64
        var lastAttempt: Int64 = 0
        var failures = 0

        init(_ peripheral: CBPeripheral, now: Int64) {
            self.peripheral = peripheral
            firstSeen = now
            lastSeen = now
        }
    }

    init(myShortId: String, engine: MeshEngine) {
        self.myShortId = myShortId
        self.engine = engine
    }

    private static func now() -> Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    // ---------------------------------------------------------------- Start und Stopp

    /// Startet Zentrale und Peripherie; beim ersten Mal fragt iOS nach der Erlaubnis.
    func start() {
        queue.async {
            guard !self.running else { return }
            self.running = true
            self.state = .starting
            self.central = CBCentralManager(delegate: self, queue: self.queue, options: [CBCentralManagerOptionShowPowerAlertKey: false])
            self.peripheralManager = CBPeripheralManager(delegate: self, queue: self.queue, options: nil)
        }
        let ticker = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self else { return }
                await self.refreshLinked()
            }
        }
        queue.async { self.ticker = ticker }
    }

    func stop() {
        queue.async {
            guard self.running else { return }
            self.running = false
            self.ticker?.cancel()
            self.ticker = nil
            self.timeout?.cancel()
            self.central?.stopScan()
            for ep in self.endpoints.values where ep.peripheral.state != .disconnected { self.central?.cancelPeripheralConnection(ep.peripheral) }
            self.peripheralManager?.stopAdvertising()
            self.peripheralManager?.removeAllServices()
            if let psm = self.publishedPSM { self.peripheralManager?.unpublishL2CAPChannel(psm) }
            let all = Array(self.streams.values) + Array(self.inbound.values)
            self.streams = [:]
            self.inbound = [:]
            all.forEach { $0.close() }
            self.endpoints = [:]
            self.connecting = nil
            self.publishedPSM = nil
            self.central = nil
            self.peripheralManager = nil
            self.state = .off
        }
    }

    var currentState: BleState {
        queue.sync {
            if case .active = state { return .active(peers: linked.count) }
            return state
        }
    }

    // ---------------------------------------------------------------- Anwählen

    /// Welche gefundenen Geräte schon (mindestens per Bluetooth) verbunden sind – dann weiter nach Fristen anwählen.
    private func refreshLinked() async {
        let ids = queue.sync { Set(endpoints.values.compactMap(\.shortId)) }
        var found = Set<String>()
        for id in ids where await engine.hasLink(shortId: id, kind: .bluetooth) { found.insert(id) }
        let linkedNow = found
        queue.async {
            self.linked = linkedNow
            self.tick()
        }
    }

    /// Nach Fristen anwählen – immer nur ein Verbindungsaufbau gleichzeitig (viele Bluetooth-Stacks vertragen nicht mehr).
    private func tick() {
        guard running, let central, central.state == .poweredOn else { return }
        let now = Self.now()
        endpoints = endpoints.filter { _, ep in
            now - ep.lastSeen <= BleLink.staleMs || ep.shortId.map(linked.contains) == true || ep.peripheral.state != .disconnected
        }
        guard connecting == nil else { return }
        for (id, ep) in endpoints.sorted(by: { $0.value.firstSeen < $1.value.firstSeen }) {
            if let short = ep.shortId, short == myShortId || linked.contains(short) { continue }
            // Ohne Kurz-ID (anderes iPhone): erst das Merkmal lesen, dann entscheidet die Kurz-ID.
            let first = ep.fromServiceData || (ep.shortId.map { BleLink.initiatesFirst(my: myShortId, other: $0) } ?? true)
            guard now >= BleLink.dueAt(lastAttempt: ep.lastAttempt, failures: ep.failures, firstSeen: ep.firstSeen, initiateFirst: first) else { continue }
            connect(id, ep)
            return
        }
    }

    private func connect(_ id: UUID, _ ep: Endpoint) {
        connecting = id
        ep.lastAttempt = Self.now()
        log.debug("Verbinde mit \(ep.shortId ?? "iPhone", privacy: .public)")
        let work = DispatchWorkItem { [weak self] in self?.finish(id, ok: false, reason: "Zeitüberschreitung") }
        timeout = work
        queue.asyncAfter(deadline: .now() + BleLink.connectTimeout, execute: work)
        central?.connect(ep.peripheral, options: nil)
    }

    /// Versuch beendet: Fehlschläge zählen (Wartezeit wächst), Verbindung zum Gerät lösen, wenn kein Kanal daraus wurde.
    private func finish(_ id: UUID, ok: Bool, reason: String? = nil, keepFailures: Bool = false) {
        guard connecting == id else { return }
        connecting = nil
        timeout?.cancel()
        timeout = nil
        if let ep = endpoints[id] {
            if !keepFailures { ep.failures = ok ? 0 : ep.failures + 1 }
            if !ok || streams[id] == nil, ep.peripheral.state != .disconnected { central?.cancelPeripheralConnection(ep.peripheral) }
            if let reason { log.debug("Bluetooth zu \(ep.shortId ?? "iPhone", privacy: .public): \(reason, privacy: .public)") }
        }
        queue.async { self.tick() }
    }

    /// Kanal offen: Geräteverbindung darüber (der Wählende ist Initiator).
    private func opened(_ channel: CBL2CAPChannel, endpoint id: UUID) {
        let stream = L2CAPStream(channel: channel, description: "BLE \(endpoints[id]?.shortId ?? "?")") { [weak self] in
            guard let self else { return }
            self.queue.async { self.streamClosed(id) }
        }
        streams[id] = stream
        timeout?.cancel()
        let engine = self.engine
        Task { [weak self] in
            let key = await engine.accept(stream: stream, kind: .bluetooth, initiator: true)
            if key == nil { stream.close() }
            guard let self else { return }
            self.queue.async { self.finish(id, ok: key != nil, reason: key == nil ? "Handshake gescheitert" : nil) }
        }
    }

    private func streamClosed(_ id: UUID) {
        streams[id] = nil
        if connecting != id, let ep = endpoints[id], ep.peripheral.state != .disconnected { central?.cancelPeripheralConnection(ep.peripheral) }
        queue.async { self.tick() }
    }
}

// ---------------------------------------------------------------- Zentrale (suchen, anwählen)

extension BleTransport: CBCentralManagerDelegate, CBPeripheralDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            state = .active(peers: 0)
            // Vordergrund: Duplikate zulassen, damit „zuletzt gesehen“ stimmt (wie SCAN_MODE_BALANCED der App).
            central.scanForPeripherals(withServices: [service], options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        case .unauthorized: state = .unauthorized
        case .poweredOff: state = .poweredOff
        case .unsupported: state = .unsupported
        default: break
        }
        if central.state != .poweredOn {
            endpoints = [:]
            connecting = nil
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let now = Self.now()
        let id = peripheral.identifier
        let ep = endpoints[id] ?? Endpoint(peripheral, now: now)
        let isNew = endpoints[id] == nil
        ep.lastSeen = now
        if let data = (advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data])?[service], let parsed = BleLink.parse(data) {
            if ep.psm != parsed.psm || ep.shortId != parsed.shortId { ep.failures = 0 }
            ep.shortId = parsed.shortId
            ep.psm = parsed.psm
            ep.fromServiceData = true
        }
        endpoints[id] = ep
        if isNew {
            log.debug("Gefunden: \(ep.shortId ?? "iPhone", privacy: .public) (RSSI \(RSSI.intValue))")
            tick()
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        let id = peripheral.identifier
        guard connecting == id, let ep = endpoints[id] else {
            central.cancelPeripheralConnection(peripheral)
            return
        }
        peripheral.delegate = self
        if let psm = ep.psm, ep.shortId != nil {
            peripheral.openL2CAPChannel(CBL2CAPPSM(psm))
        } else {
            peripheral.discoverServices([service])
        }
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        finish(peripheral.identifier, ok: false, reason: error?.localizedDescription ?? "nicht verbunden")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        streams.removeValue(forKey: id)?.close()
        finish(id, ok: false, reason: "getrennt")
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = peripheral.services?.first(where: { $0.uuid == service }) else {
            return finish(peripheral.identifier, ok: false, reason: "kein MeshUp-Dienst")
        }
        peripheral.discoverCharacteristics([info], for: s)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let c = service.characteristics?.first(where: { $0.uuid == info }) else {
            return finish(peripheral.identifier, ok: false, reason: "kein Merkmal")
        }
        peripheral.readValue(for: c)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        let id = peripheral.identifier
        guard characteristic.uuid == info, connecting == id, let ep = endpoints[id] else { return }
        guard let value = characteristic.value, let parsed = BleLink.parse(value) else { return finish(id, ok: false, reason: "Merkmal unlesbar") }
        ep.shortId = parsed.shortId
        ep.psm = parsed.psm
        // Zwei iPhones finden sich gegenseitig: Es wählt das mit der kleineren Kurz-ID; das andere erst, wenn nach der Frist
        // nichts kam.
        let mayDial = BleLink.initiatesFirst(my: myShortId, other: parsed.shortId) || Self.now() >= ep.firstSeen + BleLink.yieldMs
        guard parsed.shortId != myShortId, !linked.contains(parsed.shortId), mayDial else {
            return finish(id, ok: true, keepFailures: true)
        }
        peripheral.openL2CAPChannel(CBL2CAPPSM(parsed.psm))
    }

    func peripheral(_ peripheral: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        let id = peripheral.identifier
        guard connecting == id else {
            channel.map { L2CAPStream.discard($0) }
            return
        }
        guard let channel else { return finish(id, ok: false, reason: error?.localizedDescription ?? "kein L2CAP-Kanal") }
        opened(channel, endpoint: id)
    }
}

// ---------------------------------------------------------------- Peripherie (werben, annehmen)

extension BleTransport: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        guard peripheral.state == .poweredOn, running else { return }
        if publishedPSM == nil { peripheral.publishL2CAPChannel(withEncryption: false) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didPublishL2CAPChannel PSM: CBL2CAPPSM, error: Error?) {
        guard error == nil, let value = BleLink.encode(shortId: myShortId, psm: PSM) else {
            log.error("L2CAP-Kanal nicht veröffentlicht: \(error?.localizedDescription ?? "?", privacy: .public)")
            return
        }
        publishedPSM = PSM
        let characteristic = CBMutableCharacteristic(type: info, properties: [.read], value: value, permissions: [.readable])
        let s = CBMutableService(type: service, primary: true)
        s.characteristics = [characteristic]
        peripheral.removeAllServices()
        peripheral.add(s)
        log.info("L2CAP-Server auf PSM \(PSM)")
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        guard error == nil else { return }
        // Ohne Namen: nur der Dienst (iOS wirbt im Hintergrund ohnehin nicht – dafür fehlt bewusst der Hintergrundmodus).
        peripheral.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [self.service]])
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let channel, running else { return }
        let key = ObjectIdentifier(channel)
        let stream = L2CAPStream(channel: channel, description: "BLE eingehend") { [weak self] in
            guard let self else { return }
            self.queue.async { self.inbound[key] = nil }
        }
        inbound[key] = stream
        let engine = self.engine
        Task {
            if await engine.accept(stream: stream, kind: .bluetooth, initiator: false) == nil { stream.close() }
        }
    }
}

/// Datenstrom über einen L2CAP-Kanal (CBL2CAPChannel: Input- und OutputStream). Die Ströme laufen auf einem eigenen Thread
/// mit Run Loop; Lesen und Schreiben geht über Puffer unter einer Sperre.
final class L2CAPStream: NSObject, ByteStream, StreamDelegate, @unchecked Sendable {
    private let label: String
    override var description: String { label }
    /// Halten – sonst schließt CoreBluetooth den Kanal.
    private let channel: CBL2CAPChannel
    private let input: InputStream
    private let output: OutputStream
    private let onClose: @Sendable () -> Void
    private let lock = NSLock()
    private var buffer = Data()
    private var outbox = [(data: Data, sent: (@Sendable () -> Void)?)]()
    private var offset = 0
    private var closed = false
    private var waiter: (count: Int, cont: CheckedContinuation<Data, Error>)?
    private var runLoop: CFRunLoop?

    init(channel: CBL2CAPChannel, description: String, onClose: @escaping @Sendable () -> Void) {
        self.channel = channel
        label = description
        self.onClose = onClose
        input = channel.inputStream
        output = channel.outputStream
        super.init()
        let ready = DispatchSemaphore(value: 0)
        let thread = Thread { [self] in
            lock.withLock { runLoop = CFRunLoopGetCurrent() }
            input.delegate = self
            output.delegate = self
            input.schedule(in: .current, forMode: .default)
            output.schedule(in: .current, forMode: .default)
            input.open()
            output.open()
            ready.signal()
            while !isClosed, RunLoop.current.run(mode: .default, before: .distantFuture) {}
        }
        thread.name = "meshup.l2cap"
        thread.start()
        ready.wait()
    }

    /// Kanal, den niemand mehr braucht: gleich schließen.
    static func discard(_ channel: CBL2CAPChannel) {
        channel.inputStream?.close()
        channel.outputStream?.close()
    }

    private var isClosed: Bool { lock.withLock { closed } }

    /// Auf dem Thread der Ströme ausführen.
    private func perform(_ block: @escaping @Sendable () -> Void) {
        guard let rl = lock.withLock({ runLoop }) else { return }
        CFRunLoopPerformBlock(rl, CFRunLoopMode.defaultMode.rawValue, block)
        CFRunLoopWakeUp(rl)
    }

    func stream(_ stream: Stream, handle event: Stream.Event) {
        switch event {
        case .hasBytesAvailable: readAvailable()
        case .hasSpaceAvailable: pump()
        case .errorOccurred, .endEncountered: close()
        default: break
        }
    }

    private func readAvailable() {
        var chunk = [UInt8](repeating: 0, count: 64 * 1024)
        while input.hasBytesAvailable {
            let n = input.read(&chunk, maxLength: chunk.count)
            if n < 0 { return close() }
            if n == 0 { break }
            lock.withLock { buffer.append(chunk, count: n) }
        }
        deliver()
    }

    /// Wartenden Leser bedienen, sobald genug da ist.
    private func deliver() {
        let ready: (CheckedContinuation<Data, Error>, Data)? = lock.withLock {
            guard let w = waiter, buffer.count >= w.count else { return nil }
            let out = Data(buffer.prefix(w.count))
            buffer.removeFirst(w.count)
            waiter = nil
            return (w.cont, out)
        }
        if let (cont, data) = ready { cont.resume(returning: data) }
    }

    func read(exactly count: Int) async throws -> Data {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Data, Error>) in
            let result: Result<Data, Error>? = lock.withLock {
                if buffer.count >= count {
                    let out = Data(buffer.prefix(count))
                    buffer.removeFirst(count)
                    return .success(out)
                }
                if closed { return .failure(StreamClosed()) }
                waiter = (count, cont)
                return nil
            }
            if let result { cont.resume(with: result) }
        }
    }

    func send(_ data: Data) { enqueue(data, sent: nil) }

    func send(_ data: Data, onSent: @escaping @Sendable () -> Void) { enqueue(data, sent: onSent) }

    private func enqueue(_ data: Data, sent: (@Sendable () -> Void)?) {
        guard !data.isEmpty else {
            sent?()
            return
        }
        let ok = lock.withLock {
            guard !closed else { return false }
            outbox.append((data, sent))
            return true
        }
        if ok { perform { [weak self] in self?.pump() } }
    }

    /// Schreiben, solange der Kanal Platz hat (nur auf dem Thread der Ströme).
    private func pump() {
        while output.hasSpaceAvailable {
            guard let (chunk, start) = lock.withLock({ outbox.first.map { ($0.data, offset) } }) else { return }
            let n = chunk.withUnsafeBytes { raw -> Int in
                guard let base = raw.bindMemory(to: UInt8.self).baseAddress else { return 0 }
                return output.write(base + start, maxLength: chunk.count - start)
            }
            if n < 0 { return close() }
            if n == 0 { return }
            let done: (@Sendable () -> Void)?? = lock.withLock {
                offset += n
                guard offset >= chunk.count, !outbox.isEmpty else { return nil }
                offset = 0
                return .some(outbox.removeFirst().sent)
            }
            if let callback = done { callback?() }
        }
    }

    func close() {
        let (first, pending): (Bool, CheckedContinuation<Data, Error>?) = lock.withLock {
            guard !closed else { return (false, nil) }
            closed = true
            outbox = []
            let w = waiter?.cont
            waiter = nil
            return (true, w)
        }
        guard first else { return }
        pending?.resume(throwing: StreamClosed())
        perform { [self] in
            input.delegate = nil
            output.delegate = nil
            input.close()
            output.close()
            input.remove(from: .current, forMode: .default)
            output.remove(from: .current, forMode: .default)
            CFRunLoopStop(CFRunLoopGetCurrent())
        }
        onClose()
    }
}
