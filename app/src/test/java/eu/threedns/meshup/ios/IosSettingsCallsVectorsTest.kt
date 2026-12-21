package eu.threedns.meshup.ios

import eu.threedns.meshup.call.VideoProfile
import eu.threedns.meshup.call.VideoQuality
import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.lock.AppLock
import eu.threedns.meshup.mesh.TransportKind
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-settingscalls.json: Einstellungen und Anrufe des iOS-Ports – die Standard-Nachrichtendauer im Abgleich eigener
 * Geräte (AccountSync „defaultDisappearingMs“: was die App schreibt und was sie annimmt), die Auswahl der Dauern und der
 * App-Sperre, und die Profile beim Teilen des Bildschirms (VideoProfile.screen, screenSize) zu jedem Kameraprofil. Gelesen
 * von SettingsCallsVectorTests.swift.
 */
class IosSettingsCallsVectorsTest {
    @Test
    fun vectors() {
        val key = AccountSync.DEFAULT_TIMER
        val json = buildJsonObject {
            put("defaultTimerKey", key)
            putJsonArray("timerOptions") { ChatRepository.TIMER_OPTIONS.forEach { add(it) } }
            putJsonArray("lockAfterOptions") { AppLock.AFTER_OPTIONS.forEach { add(it) } }
            // Was die App für eine gesetzte Dauer schreibt.
            putJsonArray("timerEncode") {
                for (ms in ChatRepository.TIMER_OPTIONS + listOf(3_600_000L)) {
                    addJsonObject {
                        put("ms", ms)
                        put("value", AccountSync.encode(AppSettings(defaultDisappearingMs = ms), key))
                    }
                }
            }
            // Was sie annimmt (null = verworfen, die Einstellung bleibt).
            putJsonArray("timerDecode") {
                for (value in listOf("0", "86400000", "604800000", "7776000000", "7776000001", "-1", "+60000", "007", "", "abc", "1.5", " 5")) {
                    addJsonObject {
                        put("value", value)
                        val decoded = AccountSync.decode(AppSettings(defaultDisappearingMs = 42), key, value)
                        put("ms", decoded?.defaultDisappearingMs?.let { JsonPrimitive(it) } ?: JsonNull)
                    }
                }
            }
            putJsonArray("screenProfiles") {
                val cameras = buildList {
                    for (q in listOf(VideoQuality.LOW, VideoQuality.MEDIUM, VideoQuality.HIGH)) {
                        add("lan-$q" to VideoProfile.forTransport(TransportKind.LAN, q)!!)
                        add("relay-$q" to VideoProfile.forTransport(TransportKind.RELAY, q)!!)
                        add("net-$q" to VideoProfile.forNetCall(TransportKind.RELAY, q)!!)
                        add("group-lan-$q" to VideoProfile.forGroup(listOf(TransportKind.LAN), q)!!)
                        add("group-relay-$q" to VideoProfile.forGroup(listOf(TransportKind.RELAY), q)!!)
                    }
                }
                for ((name, camera) in cameras) {
                    addJsonObject {
                        put("name", name)
                        put("camera", profile(camera))
                        put("screen", profile(VideoProfile.screen(camera)))
                    }
                }
            }
            putJsonArray("screenSizes") {
                for ((w, h, long) in listOf(Triple(1179, 2556, 720), Triple(2556, 1179, 1280), Triple(1080, 1920, 960), Triple(1170, 2532, 1280),
                    Triple(2048, 2732, 960), Triple(640, 480, 1280), Triple(10, 10, 720), Triple(1, 3000, 720))) {
                    addJsonObject {
                        put("width", w)
                        put("height", h)
                        put("longSide", long)
                        val (sw, sh) = VideoProfile.screenSize(w, h, long)
                        putJsonObject("size") {
                            put("width", sw)
                            put("height", sh)
                        }
                    }
                }
            }
        }
        IosVectors.check("kotlin-settingscalls.json", json)
    }

    private fun profile(p: VideoProfile): JsonObject = buildJsonObject {
        put("width", p.width)
        put("height", p.height)
        put("fps", p.fps)
        put("bitrate", p.bitrate)
        put("maxPacket", p.maxPacket)
    }
}
