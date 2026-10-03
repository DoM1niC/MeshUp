package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bisheriges Hauptgerät: überträgt die Rolle an das verbundene Zweitgerät [peer] (Mehrgeräte Phase 8, Ablauf in
 * [PairProtocol.Type.HANDOVER_OFFER]). Nur über WLAN oder Bluetooth ([PairLink.direct]).
 *
 * Zustände und Abbrüche:
 * - **vorbereitet** (OFFER gesendet, noch keine Zusage): Abbruch ändert nichts.
 * - **übertragen** (KEY gesendet, [Hooks.prepare] hat PENDING festgehalten): Lehnt das Zielgerät ab (CANCEL/ABORT), hat es
 *   nichts abgelegt – vergessen, dieses Gerät bleibt Hauptgerät. Bricht der Nutzer ab, wird ABORTED festgehalten und das
 *   Zielgerät soll verwerfen. Reißt die Verbindung ab, bleibt PENDING ([State.Unresolved]): Das nächste Verbinden klärt es.
 * - **bestätigt** (STAGED, [Hooks.commit] hält COMMITTED fest): Ab hier ist das Zielgerät Hauptgerät; DONE darf verloren
 *   gehen – das Zielgerät fragt nach oder erkennt es an der neuen Liste.
 * Nie gibt es so zwei Hauptgeräte (das Zielgerät wird es erst nach COMMITTED) oder keins (dieses bleibt es bis COMMITTED,
 * und COMMITTED gibt es nur, wenn das Zielgerät die Kopie sicher abgelegt hat).
 */
class HandoverPrimary(
    /** Kennung dieses Versuchs ([Handover.ID_SIZE] Byte). */
    val id: ByteArray,
    val peer: String,
    private val link: PairLink,
    private val currentList: SignedDeviceList,
    private val accountName: String,
    private val hooks: Hooks,
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** Frischen Geräteschlüssel erzeugen, neue Liste signieren und PENDING festhalten. */
        suspend fun prepare(): Prepared

        /** STAGED: COMMITTED festhalten; [push] = Push-Adresse des neuen Hauptgeräts. */
        suspend fun commit(push: String?)

        /** Nach KEY abgebrochen: [forget] = das Zielgerät hat nichts abgelegt (Stand vergessen), sonst ABORTED festhalten. */
        suspend fun abort(forget: Boolean)
    }

    /** Neue Liste, eine Kopie des privaten Kontoschlüssels und was sonst mitgeht. */
    class Prepared(val list: SignedDeviceList, val accountPrivateKey: ByteArray, val extra: String? = null, val push: String? = null)

    sealed interface State {
        /** Angebot gesendet – die Rückfrage am anderen Gerät läuft. */
        data object Offering : State

        /** Kontoschlüssel gesendet, warte auf die Bestätigung. */
        data object Transferring : State

        /** Übertragen; [confirmed] = DONE ging hinaus. */
        data class Done(val confirmed: Boolean) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State

        /** Kontoschlüssel gesendet, Antwort fehlt: PENDING – klärt sich beim nächsten Verbinden, bis dahin Hauptgerät. */
        data class Unresolved(val reason: Int) : State
    }

    private val _state = MutableStateFlow<State>(State.Offering)
    val state: StateFlow<State> = _state.asStateFlow()

    suspend fun run(): State {
        var prepared = false
        var offered = false
        val result = try {
            if (!link.direct) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            send(link, PairMessage(PairProtocol.Type.HANDOVER_OFFER, sid = id, name = accountName, listBody = currentList.body, listSig = currentList.sig))
            offered = true
            awaitSid(peer, id, setOf(PairProtocol.Type.HANDOVER_ACCEPT), timeouts.confirm)
            // Der Kontoschlüssel geht nie über einen Tunnel des Mesh-Nodes – auch wenn die Verbindung dorthin gewechselt ist.
            if (!link.direct) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            val p = hooks.prepare()
            prepared = true
            _state.value = State.Transferring
            val sent = link.send(
                PairMessage(PairProtocol.Type.HANDOVER_KEY, sid = id, key = p.accountPrivateKey, listBody = p.list.body, listSig = p.list.sig, extra = p.extra, push = p.push),
            )
            p.accountPrivateKey.fill(0)
            if (!sent) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
            val answer = awaitSid(peer, id, setOf(PairProtocol.Type.HANDOVER_STAGED, PairProtocol.Type.HANDOVER_ABORT), timeouts.finish)
            if (answer.t == PairProtocol.Type.HANDOVER_ABORT) throw PairFailure(answer.reason.takeIf { it != 0 } ?: PairProtocol.Reason.FAILED, fromPeer = true)
            hooks.commit(answer.push)
            State.Done(link.send(PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = id)))
        } catch (f: PairFailure) {
            when {
                !prepared -> {
                    if (offered && !f.fromPeer) link.send(PairMessage.cancel(f.reason))
                    State.Failed(f.reason, f.fromPeer)
                }
                // Abgelehnt, nachdem der Schlüssel unterwegs war: Das Zielgerät hat nichts abgelegt.
                f.fromPeer -> {
                    hooks.abort(forget = true)
                    State.Failed(f.reason, true)
                }
                // Abbrechen gedrückt: festhalten, damit eine verspätete Bestätigung nichts mehr bewirkt; Bescheid geben.
                isCancelled -> {
                    hooks.abort(forget = false)
                    link.send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = id, reason = PairProtocol.Reason.CANCELLED))
                    State.Failed(PairProtocol.Reason.CANCELLED, false)
                }
                else -> State.Unresolved(f.reason)
            }
        }
        _state.value = result
        return result
    }
}

/**
 * Zielgerät: wird Hauptgerät (Mehrgeräte Phase 8). Gestartet von einem gültigen HANDOVER_OFFER des eigenen Hauptgeräts
 * [peer]: fragt nach, nimmt Kontoschlüssel und neue Liste an, prüft beide, legt sie sicher ab (STAGED) und schließt nach
 * DONE ab. Nach STAGED verwirft es die Kopie nur auf ABORT des bisherigen Hauptgeräts – sonst könnte es kein Hauptgerät
 * mehr geben (das bisherige hat mit STAGED abgeschlossen). Fehlt die Antwort, bleibt die Kopie ([State.Unresolved]).
 */
class HandoverTarget(
    val id: ByteArray,
    val peer: String,
    /** Konto A und dieser Geräteschlüssel (beide Hex). */
    private val account: String,
    private val device: String,
    /** Die Liste aus dem Angebot (geprüft, nennt [peer] als Hauptgerät und dieses Gerät). */
    private val offered: VerifiedDeviceList,
    private val link: PairLink,
    private val hooks: Hooks,
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** „Hauptgerät werden?“ */
        suspend fun confirm(): Boolean

        /** Version der eigenen Liste hier – die neue muss höher sein. */
        fun ownVersion(): Long

        /** Geprüft: Kontoschlüssel [accountKey], neue Liste [list], frischer Schlüssel des bisherigen Hauptgeräts [newKey] sicher ablegen. null = gut. */
        suspend fun stage(accountKey: KeyPair, list: VerifiedDeviceList, newKey: String, extra: String?, push: String?): Int?

        /** Push-Adresse dieses Geräts (für STAGED). */
        fun push(): String? = null

        /** DONE: abschließen (beim nächsten Start Hauptgerät). */
        suspend fun commit()

        /** ABORT: die Kopie verwerfen. */
        suspend fun discard()
    }

    sealed interface State {
        data object Confirm : State
        data object Receiving : State
        data object Staged : State
        data object Done : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State

        /** Kopie abgelegt, Abschluss fehlt – klärt sich beim nächsten Verbinden. */
        data object Unresolved : State
    }

    private val _state = MutableStateFlow<State>(State.Confirm)
    val state: StateFlow<State> = _state.asStateFlow()

    suspend fun run(): State {
        var staged = false
        val result = try {
            if (!hooks.confirm()) throw PairFailure(PairProtocol.Reason.DECLINED)
            send(link, PairMessage(PairProtocol.Type.HANDOVER_ACCEPT, sid = id))
            _state.value = State.Receiving
            val m = awaitSid(peer, id, setOf(PairProtocol.Type.HANDOVER_KEY, PairProtocol.Type.HANDOVER_ABORT), timeouts.info)
            if (m.t == PairProtocol.Type.HANDOVER_ABORT) throw PairFailure(PairProtocol.Reason.CANCELLED, fromPeer = true)
            if (!link.direct) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            val checked = check(m) ?: throw PairFailure(PairProtocol.Reason.BAD_LIST)
            m.key?.fill(0)
            hooks.stage(checked.first, checked.second, checked.third, m.extra, m.push)?.let { throw PairFailure(it) }
            staged = true
            _state.value = State.Staged
            send(link, PairMessage(PairProtocol.Type.HANDOVER_STAGED, sid = id, push = hooks.push()))
            val end = awaitSid(peer, id, setOf(PairProtocol.Type.HANDOVER_DONE, PairProtocol.Type.HANDOVER_ABORT), timeouts.finish)
            if (end.t == PairProtocol.Type.HANDOVER_DONE) {
                hooks.commit()
                State.Done
            } else {
                hooks.discard()
                link.send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = id))
                State.Failed(PairProtocol.Reason.CANCELLED, true)
            }
        } catch (f: PairFailure) {
            if (staged) {
                State.Unresolved
            } else {
                if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
                State.Failed(f.reason, f.fromPeer)
            }
        }
        _state.value = result
        return result
    }

    /**
     * Kontoschlüssel und neue Liste prüfen: Der Schlüssel gehört zu A, die Liste ist von A signiert und neuer als die hier,
     * A ist darin Hauptgerät, dieses Gerät steht nicht mehr darin, und genau ein Schlüssel ist neu – der frische des
     * bisherigen Hauptgeräts. null = passt nicht.
     */
    private fun check(m: PairMessage): Triple<KeyPair, VerifiedDeviceList, String>? {
        val key = m.key?.takeIf { it.size == 32 } ?: return null
        val pair = runCatching { KeyPair.fromPrivate(key.copyOf()) }.getOrNull() ?: return null
        if (pair.publicKey.toHex() != account) return null
        val signed = m.list() ?: return null
        val list = (DeviceListRules.check(account, signed) as? DeviceListRules.Check.Valid)?.list ?: return null
        if (list.version <= maxOf(hooks.ownVersion(), offered.version)) return null
        if (list.devices.none { it.key == account && it.primary } || list.devices.any { it.key == device }) return null
        val before = offered.devices.map { it.key }.toSet()
        val fresh = list.devices.map { it.key }.filter { it !in before && it != account }
        return fresh.singleOrNull()?.let { Triple(pair, list, it) }
    }
}
