import CryptoKit
import XCTest
@testable import MeshUpCore

/// Krypto Byte für Byte wie die App: Noise (cacophony und Noise.kt), XEdDSA (XEdDSA.kt), Sicherheitsnummer (SafetyNumber.kt),
/// Postfach-Schlüssel (MailboxKeysTest.kt).
final class CryptoVectorTests: XCTestCase {

    func testKeysMatchKotlin() throws {
        let keys = try Repo.kotlinVectors.dict("keys")
        XCTAssertEqual(keys.count, 6)
        for (_, value) in keys {
            let k = value as! [String: Any]
            XCTAssertEqual(try keyPair(k.str("private")).publicKey.hex, k.str("public"))
        }
    }

    /// Offizieller Vektor aus cacophony (wie relay/test/noise.test.js und NoiseVectorTest.kt).
    func testNoiseXXCacophonyVector() throws {
        let v = try Repo.json("relay/test/noise_xx_vector.json")
        XCTAssertEqual(v.str("protocol_name"), "Noise_XX_25519_ChaChaPoly_SHA256")
        let initiator = try HandshakeState(pattern: .xx, initiator: true, prologue: hex(v.str("init_prologue")),
                                           localStatic: keyPair(v.str("init_static")), ephemeral: keyPair(v.str("init_ephemeral")))
        let responder = try HandshakeState(pattern: .xx, initiator: false, prologue: hex(v.str("resp_prologue")),
                                           localStatic: keyPair(v.str("resp_static")), ephemeral: keyPair(v.str("resp_ephemeral")))
        let messages = v.list("messages")
        var initCiphers: (send: CipherState, receive: CipherState)?
        var respCiphers: (send: CipherState, receive: CipherState)?
        for (i, m) in messages.enumerated() {
            let payload = hex(m.str("payload"))
            let expected = m.str("ciphertext")
            if !initiator.isFinished {
                let (writer, reader) = i % 2 == 0 ? (initiator, responder) : (responder, initiator)
                let out = try writer.writeMessage(payload)
                XCTAssertEqual(out.hex, expected, "Handshake-Nachricht \(i)")
                XCTAssertEqual(try reader.readMessage(out), payload)
                if initiator.isFinished {
                    XCTAssertEqual(initiator.handshakeHash.hex, v.str("handshake_hash"))
                    XCTAssertEqual(responder.handshakeHash.hex, v.str("handshake_hash"))
                    initCiphers = try initiator.split()
                    respCiphers = try responder.split()
                }
            } else {
                // Transport: gerade = Initiator sendet, ungerade = Antwortender (wie relay/test/noise.test.js).
                let (send, recv) = i % 2 == 0 ? (initCiphers!.send, respCiphers!.receive) : (respCiphers!.send, initCiphers!.receive)
                let c = try send.encryptWithAd(Data(), payload)
                XCTAssertEqual(c.hex, expected, "Transport-Nachricht \(i)")
                XCTAssertEqual(try recv.decryptWithAd(Data(), c), payload)
            }
        }
        XCTAssertTrue(initiator.isFinished && responder.isFinished)
    }

    func testNoiseXMatchesNoiseKt() throws {
        let v = try Repo.kotlinVectors.dict("noiseX")
        let initiator = try HandshakeState(pattern: .x, initiator: true, prologue: hex(v.str("prologue")),
                                           localStatic: keyPair(v.str("initiatorStatic")), ephemeral: keyPair(v.str("initiatorEphemeral")),
                                           remoteStatic: keyPair(v.str("responderStatic")).publicKey)
        XCTAssertEqual(try initiator.writeMessage(hex(v.str("payload"))).hex, v.str("message"))
        XCTAssertEqual(initiator.handshakeHash.hex, v.str("handshakeHash"))
        let responder = try HandshakeState(pattern: .x, initiator: false, prologue: hex(v.str("prologue")), localStatic: keyPair(v.str("responderStatic")))
        XCTAssertEqual(try responder.readMessage(hex(v.str("message"))).hex, v.str("payload"))
        XCTAssertEqual(responder.remoteStaticKey, try keyPair(v.str("initiatorStatic")).publicKey)
        // Falscher Prolog scheitert.
        let wrong = try HandshakeState(pattern: .x, initiator: false, prologue: Data("x".utf8), localStatic: keyPair(v.str("responderStatic")))
        XCTAssertThrowsError(try wrong.readMessage(hex(v.str("message"))))
    }

    func testXEdDSAMatchesKotlin() throws {
        let cases = try Repo.kotlinVectors.list("xeddsa")
        XCTAssertGreaterThanOrEqual(cases.count, 9)
        for v in cases {
            let name = v.str("name")
            if let priv = v["private"] as? String {
                let sig = try XEdDSA.sign(privateKey: hex(priv), message: hex(v.str("message")), random: hex(v.str("random")))
                XCTAssertEqual(sig.hex, v.str("signature"), name)
                XCTAssertEqual(try keyPair(priv).publicKey.hex, v.str("public"), name)
            }
            XCTAssertEqual(XEdDSA.verify(publicKey: hex(v.str("public")), message: hex(v.str("message")), signature: hex(v.str("signature"))),
                           v["valid"] as! Bool, name)
        }
        // Zufällige Schlüssel: Swift signiert, CryptoKit prüft.
        for i in 0..<5 {
            let k = KeyPair.generate()
            let msg = Crypto.randomBytes(40 + i)
            XCTAssertTrue(XEdDSA.verify(publicKey: k.publicKey, message: msg, signature: try XEdDSA.sign(privateKey: k.privateKey, message: msg)))
            XCTAssertFalse(XEdDSA.verify(publicKey: k.publicKey, message: msg + Data([1]), signature: try XEdDSA.sign(privateKey: k.privateKey, message: msg)))
        }
    }

    func testSafetyNumberMatchesKotlin() throws {
        for v in try Repo.extraVectors.list("safetyNumbers") {
            XCTAssertEqual(try SafetyNumber.of(v.str("a"), v.str("b")), v["groups"] as! [String])
        }
        XCTAssertThrowsError(try SafetyNumber.of("x:abc", String(repeating: "a", count: 64)))
    }

    /// Gemeinsamer Vektor mit MailboxKeysTest.kt und relay/test/mailbox.test.js.
    func testMailboxKeysMatchTheNodeVector() {
        let master = Data(repeating: 1, count: 32)
        let nodeKey = Data(repeating: 2, count: 32)
        let contact = Data(repeating: 3, count: 32)
        XCTAssertEqual(MailboxKeys.boxKey(master: master, nodeKey: nodeKey).hex, "e1350b5f29265fc6fe63a4731361c2280127702936e62128691025809713ab80")
        XCTAssertEqual(MailboxKeys.boxId(master: master, nodeKey: nodeKey).hex, "57bb4dd960e0db2efc1767520c77d205")
        let label = MailboxKeys.label(master: master, nodeKey: nodeKey, contact: contact)
        XCTAssertEqual(label.hex, "16d26e9bd3dd745f8fbd31bba8d67ce3")
        XCTAssertEqual(MailboxKeys.token(boxKey: MailboxKeys.boxKey(master: master, nodeKey: nodeKey), label: label).hex, "3a04e2cd2928c53eac8c84473e62ceef")
        let hint = MailboxKeys.hint(master: master, node: "mesh-node1.3xd.eu:47480", nodeKey: nodeKey, contact: contact)
        XCTAssertEqual(hint.token.hex, "3a04e2cd2928c53eac8c84473e62ceef")
        XCTAssertEqual([hint.id.count, hint.label.count, hint.token.count], [16, 16, 16])
    }

    func testSmallOrderKeysAreRejected() {
        let me = KeyPair.generate()
        XCTAssertThrowsError(try Crypto.dh(me.privateKey, Data(count: 32)))
        XCTAssertThrowsError(try Crypto.dh(me.privateKey, Data([1]) + Data(count: 31)))
        XCTAssertNoThrow(try Crypto.dh(me.privateKey, KeyPair.generate().publicKey))
    }
}
