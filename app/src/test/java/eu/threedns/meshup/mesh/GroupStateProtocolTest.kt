@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Ältere Versionen (Auszug): kennen [Payload.GroupUpdate.auth] nicht. */
@Serializable
private sealed class PayloadBeforeGroupSignatures {
    @Serializable
    @SerialName("group")
    data class GroupUpdate(
        val groupId: String,
        val name: String,
        val members: List<GroupMember>,
        val admins: List<ByteArray>,
        val version: Long,
        val pinAdminsOnly: Boolean? = null,
    ) : PayloadBeforeGroupSignatures()
}

/**
 * Signierte Gruppenstände auf dem Draht: Gruppen-ID mit Gründer, kanonischer Body, Etiketten und Signaturen mit festen Vektoren.
 * Die Vektoren sind unabhängig von dieser Implementierung berechnet (eigener CBOR-Kodierer nach RFC 8949 und XEdDSA nach der
 * Signal-Spezifikation in Python, die auch die festen Vektoren aus XEdDSATest reproduziert) – jede Änderung an Etikett, Feld,
 * Reihenfolge oder Kodierung fällt hier auf.
 */
class GroupStateProtocolTest {
    private val anna = ByteArray(32) { 0x11 }
    private val bea = ByteArray(32) { 0x33 }
    private val max = ByteArray(32) { 0x44 }
    private val nonce = ByteArray(16) { 0x22 }

    /** Stand zum festen Body: Mitglieder absichtlich nicht sortiert, mit Geheimnis, Bild und Signatur, die nicht zählen. */
    private fun golden() = Payload.GroupUpdate(
        groupId = GOLDEN_ID,
        name = "Wandern",
        members = listOf(GroupMember(bea, "Bea"), GroupMember(anna, "Anna", listOf("node.example:47480"))),
        admins = listOf(anna),
        version = 1_700_000_000_000,
        banned = listOf(GroupMember(max, "Max")),
        invite = ByteArray(16) { 9 },
        avatarHash = ByteArray(32) { 0x55 },
        avatar = byteArrayOf(1, 2, 3),
        pinAdminsOnly = true,
    )

    @Test
    fun groupIdBindsFounderAndNonce() {
        val id = GroupStateCodec.groupId(anna, nonce)
        assertEquals(GOLDEN_ID, id)
        // Ältere Versionen sehen eine gewöhnliche UUID; Version 8 und RFC-Variante kündigen die Signaturen an.
        assertTrue(GroupInvite.isValidGroupId(id))
        assertTrue(GroupStateCodec.isSignedId(id))
        assertEquals(8, UUID.fromString(id).version())
        assertEquals(2, UUID.fromString(id).variant())
        assertTrue(GroupStateCodec.binds(id, anna, nonce))
        assertFalse(GroupStateCodec.binds(id, bea, nonce))
        assertFalse(GroupStateCodec.binds(id, anna, ByteArray(16)))
        assertFalse(GroupStateCodec.binds(id, anna, null))
        assertFalse(GroupStateCodec.binds(id, anna.copyOf(31), nonce))
        assertEquals("4bc359b77a3d8b54a98a42da87148a3e", GroupStateCodec.idBytes(id).toHex())
    }

    @Test
    fun olderGroupIdsAreNotSigned() {
        // Zufällige IDs (alle bisherigen Gruppen) tragen Version 4 – nie eine signierte Gruppe.
        repeat(200) { assertFalse(GroupStateCodec.isSignedId(UUID.randomUUID().toString())) }
        assertFalse(GroupStateCodec.isSignedId(GOLDEN_ID.uppercase()))
        assertFalse(GroupStateCodec.isSignedId(GOLDEN_ID.replaceRange(19, 20, "c")))
        assertFalse(GroupStateCodec.isSignedId(GOLDEN_ID.replaceRange(14, 15, "4")))
        assertFalse(GroupStateCodec.isSignedId("a".repeat(64)))
        // Jede neue ID ist signiert und passt nur zu ihrem Gründer.
        repeat(50) {
            val founder = KeyPair.generate().publicKey
            val n = ByteArray(16) { i -> (i * it).toByte() }
            val id = GroupStateCodec.groupId(founder, n)
            assertTrue(id, GroupStateCodec.isSignedId(id) && GroupInvite.isValidGroupId(id))
        }
    }

    @Test
    fun canonicalBodyIsFixed() {
        assertEquals(GOLDEN_BODY, GroupStateCodec.body(golden(), anna).toHex())
        assertEquals("MeshUp-group-state/1".toByteArray().toHex() + GOLDEN_BODY, GroupStateCodec.stateMessage(golden(), anna).toHex())
    }

    @Test
    fun bodyCoversTheStateButNotSecretsImagesOrSignature() {
        val base = GroupStateCodec.body(golden(), anna)
        // Reihenfolge der Listen zählt nicht, Geheimnis, Bild-Bytes und Signatur gehören nicht dazu.
        val shuffled = golden().copy(
            members = golden().members.reversed(),
            invite = null,
            avatar = null,
            auth = GroupAuthInfo(anna, nonce, by = anna, sig = ByteArray(64)),
        )
        assertArrayEquals(base, GroupStateCodec.body(shuffled, anna))
        // Alles andere ändert den Body.
        val changes = listOf(
            golden().copy(name = "Wandern!"),
            golden().copy(version = 1_700_000_000_001),
            golden().copy(members = golden().members + GroupMember(max, "Max")),
            golden().copy(members = listOf(GroupMember(bea, "Bea2"), golden().members[1])),
            golden().copy(members = listOf(GroupMember(bea, "Bea"), GroupMember(anna, "Anna"))),
            golden().copy(admins = listOf(anna, bea)),
            golden().copy(anonymous = listOf(bea)),
            golden().copy(banned = emptyList()),
            golden().copy(avatarHash = ByteArray(32) { 0x56 }),
            golden().copy(bannerHash = ByteArray(32)),
            golden().copy(pinAdminsOnly = false),
            golden().copy(pinAdminsOnly = null),
        )
        changes.forEachIndexed { i, u -> assertFalse("Änderung $i", base.contentEquals(GroupStateCodec.body(u, anna))) }
        // Auch der Admin, der ihn gesetzt hat.
        assertFalse(base.contentEquals(GroupStateCodec.body(golden(), bea)))
    }

    @Test
    fun certMessageIsFixed() {
        assertEquals(GOLDEN_CERT_MESSAGE, GroupStateCodec.certMessage(GOLDEN_ID, bea, anna).toHex())
        // Feste Länge: Etikett, ID, ernannter und ernennender Admin.
        assertEquals("MeshUp-group-admin/1".length + 16 + 32 + 32, GroupStateCodec.certMessage(GOLDEN_ID, bea, anna).size)
    }

    @Test
    fun signaturesAreFixed() {
        val keys = KeyPair.fromPrivate(ByteArray(32) { (it + 1).toByte() })
        val random = ByteArray(64) { 0x07 }
        val sig = GroupStateCodec.signState(golden(), anna, keys, random)
        assertEquals(GOLDEN_STATE_SIG, sig.toHex())
        assertTrue(XEdDSA.verify(keys.publicKey, GroupStateCodec.stateMessage(golden(), anna), sig))
        // Dieselbe Signatur passt nicht zum Body eines anderen Admins oder zu einer Ernennung.
        assertFalse(XEdDSA.verify(keys.publicKey, GroupStateCodec.stateMessage(golden(), bea), sig))

        val cert = GroupStateCodec.cert(GOLDEN_ID, bea, anna, keys, random)
        assertEquals(GOLDEN_CERT_SIG, cert.sig.toHex())
        // Signiert nicht anna selbst, steht der Schlüssel als Gerät darin.
        assertArrayEquals(keys.publicKey, cert.signer)
        assertNull(GroupStateCodec.cert(GOLDEN_ID, bea, keys.publicKey, keys).signer)
    }

    @Test
    fun olderVersionsReadSignedStates() {
        val auth = GroupAuthInfo(
            founder = anna,
            nonce = nonce,
            by = anna,
            signer = bea,
            sig = ByteArray(64) { 1 },
            certs = listOf(AdminCert(bea, anna, null, ByteArray(64) { 2 })),
        )
        val bytes = Codec.encodePayload(golden().copy(auth = auth))
        // Ältere Versionen überlesen die Signatur und nehmen den Stand wie bisher.
        val old = Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(PayloadBeforeGroupSignatures.serializer(), bytes)
            as PayloadBeforeGroupSignatures.GroupUpdate
        assertEquals(GOLDEN_ID, old.groupId)
        assertEquals(2, old.members.size)
        // Neue lesen sie vollständig zurück.
        val back = (Codec.decodePayload(bytes) as Payload.GroupUpdate).auth!!
        assertArrayEquals(anna, back.founder)
        assertArrayEquals(bea, back.signer)
        assertArrayEquals(ByteArray(64) { 2 }, back.certs.single().sig)
        // Ohne Signatur bleibt die Kodierung wie bisher (das Feld fehlt ganz).
        val plain = golden().copy(auth = null)
        assertNull((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.GroupUpdate).auth)
        assertFalse(Codec.encodePayload(plain).toHex().contains("auth".toByteArray().toHex()))
    }

    @Test
    fun helloAnnouncesGroupSignatures() {
        assertEquals(256, Hello.FEATURE_GROUP_SIGNATURES)
        assertTrue(Hello(name = "x", features = Hello.FEATURES).supports(Hello.FEATURE_GROUP_SIGNATURES))
        assertFalse(Hello(name = "x", features = 255).supports(Hello.FEATURE_GROUP_SIGNATURES))
    }

    private companion object {
        /** groupId(F = 0x11…, n = 0x22…). */
        const val GOLDEN_ID = "4bc359b7-7a3d-8b54-a98a-42da87148a3e"

        /**
         * Von Hand nach RFC 8949: Map mit 12 Einträgen in fester Reihenfolge, Längen vorab, Schlüssel als Byte-Strings, Mitglieder
         * nach Schlüssel sortiert (Anna 0x11… vor Bea 0x33…), bannerHash = null (0xf6), pinAdminsOnly = true (0xf5).
         */
        const val GOLDEN_BODY =
            "ac66666f726d6174016767726f75704964782434626333353962372d376133642d386235342d613938612d3432646138373134386133656776657273" +
                "696f6e1b0000018bcfe5680062627958201111111111111111111111111111111111111111111111111111111111111111646e616d656757616e64" +
                "65726e676d656d6265727382a3636b657958201111111111111111111111111111111111111111111111111111111111111111646e616d6564416e" +
                "6e61656e6f64657381726e6f64652e6578616d706c653a3437343830a3636b6579582033333333333333333333333333333333333333333333333333" +
                "33333333333333646e616d6563426561656e6f646573806661646d696e7381582011111111111111111111111111111111111111111111111111111111" +
                "1111111169616e6f6e796d6f7573806662616e6e656481a3636b657958204444444444444444444444444444444444444444444444444444444444444444" +
                "646e616d65634d6178656e6f646573806a61766174617248617368582055555555555555555555555555555555555555555555555555555555555555" +
                "556a62616e6e657248617368f66d70696e41646d696e734f6e6c79f5"

        /** "MeshUp-group-admin/1" ‖ ID ‖ Bea ‖ Anna. */
        const val GOLDEN_CERT_MESSAGE =
            "4d65736855702d67726f75702d61646d696e2f314bc359b77a3d8b54a98a42da87148a3e" +
                "3333333333333333333333333333333333333333333333333333333333333333" +
                "1111111111111111111111111111111111111111111111111111111111111111"

        /** XEdDSA mit privatem Schlüssel 01 02 … 20 und Zufall 0x07 × 64. */
        const val GOLDEN_STATE_SIG =
            "657c3499ae26c4936a77cc8b8fba5c1cc71fbb1dc884b095849e58cf7d8b083054b5c5a5606cbefac60237a8159913b86cac781d6961949403fc6bb72cec2a04"
        const val GOLDEN_CERT_SIG =
            "49a8a3ff152818e3c9b49b522d13e2e74f5307ad82bd2f3cbc06b29f0b02b790510a16ed9680bffd7432c2795e29c6411fea1e2946aae5e169b587910e0cad0f"
    }
}
