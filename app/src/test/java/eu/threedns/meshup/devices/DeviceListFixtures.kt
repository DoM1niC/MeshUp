package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.SignedDeviceList

/** Konten und Geräte für Tests: ein Konto A mit beliebigen weiteren Geräten, korrekt signiert. */
class TestAccount(val keys: KeyPair = KeyPair.generate()) {
    val id: String = keys.publicKey.toHex()

    /** Eintrag für ein weiteres Gerät – mit seiner Zustimmung, zu diesem Konto zu gehören. */
    fun device(device: KeyPair, kind: Int = DeviceKind.PHONE, flags: Int = 0, addedAt: Long = 2_000) =
        DeviceEntry(device.publicKey, kind, flags, addedAt, DeviceListCodec.proof(device.privateKey, keys.publicKey))

    /** Eintrag für D0 = A. */
    fun self(kind: Int = DeviceKind.PHONE, flags: Int = DeviceEntry.PRIMARY, addedAt: Long = 1_000) =
        DeviceEntry(keys.publicKey, kind, flags, addedAt)

    fun body(
        version: Long = 1,
        devices: List<DeviceEntry> = listOf(self()),
        revoked: List<ByteArray> = emptyList(),
        issuedAt: Long = 1_700_000_000_000,
    ) = DeviceListBody(DeviceListCodec.FORMAT, keys.publicKey, version, issuedAt, devices, revoked)

    fun signed(
        version: Long = 1,
        devices: List<DeviceEntry> = listOf(self()),
        revoked: List<ByteArray> = emptyList(),
    ): SignedDeviceList = DeviceListCodec.sign(keys.privateKey, body(version, devices, revoked))

    /** Signiert und geprüft – für Tests der Übernahme-Regeln. */
    fun verified(
        version: Long = 1,
        devices: List<DeviceEntry> = listOf(self()),
        revoked: List<ByteArray> = emptyList(),
    ): VerifiedDeviceList {
        val check = DeviceListRules.check(id, signed(version, devices, revoked))
        return (check as? DeviceListRules.Check.Valid)?.list ?: error("ungültig: $check")
    }
}
