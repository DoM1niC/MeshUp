package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Mit anderem Konto verknüpfen“: was dieses Handy vorher klären muss (devices.Relink). */
class RelinkTest {
    private val self = "aa".repeat(32)
    private val phone = ListedDevice("bb".repeat(32), DeviceKind.PHONE, 0, 2_000)
    private val tablet = ListedDevice("cc".repeat(32), DeviceKind.TABLET, 0, 3_000)
    private val desktop = ListedDevice("dd".repeat(32), DeviceKind.DESKTOP, 0, 4_000)
    private val me = ListedDevice(self, DeviceKind.PHONE, DeviceEntry.PRIMARY, 1_000)

    private fun decide(
        primary: Boolean = true,
        devices: List<ListedDevice> = emptyList(),
        replaced: Boolean = false,
        busy: Boolean = false,
        backupRunning: Boolean = false,
    ) = Relink.decide(primary, self, devices, replaced, busy, backupRunning)

    @Test
    fun aloneWithoutListOrOnlyItself() {
        // Ein Konto, das nie ein weiteres Gerät hatte, hat gar keine eigene Liste.
        for (devices in listOf(emptyList(), listOf(me))) {
            val d = decide(devices = devices)
            assertEquals(Relink.Kind.ALONE, d.kind)
            assertTrue(d.allowed)
            assertTrue(d.lastDevice)
            assertFalse(d.leaveFirst)
            assertEquals(0, d.desktops)
        }
    }

    @Test
    fun computersDoNotBlockButAreCounted() {
        val d = decide(devices = listOf(me, desktop))
        assertEquals(Relink.Kind.ALONE, d.kind)
        assertEquals(1, d.desktops)
        assertTrue(d.allowed)
    }

    @Test
    fun primaryWithFurtherPhonesIsBlocked() {
        for (others in listOf(listOf(phone), listOf(tablet), listOf(phone, tablet, desktop))) {
            val d = decide(devices = listOf(me) + others)
            assertEquals(Relink.Kind.HAS_DEVICES, d.kind)
            assertFalse(d.allowed)
            assertEquals(others.count { !it.desktop }, d.phones)
        }
    }

    @Test
    fun secondaryLeavesFirst() {
        val primary = ListedDevice("ee".repeat(32), DeviceKind.PHONE, DeviceEntry.PRIMARY, 1_000)
        val mine = ListedDevice(self, DeviceKind.PHONE, 0, 2_000)
        // Weitere Geräte des Kontos sind für ein Zweitgerät kein Hindernis – das Konto bleibt beim Hauptgerät.
        for (devices in listOf(listOf(primary, mine), listOf(primary, mine, phone), emptyList())) {
            val d = decide(primary = false, devices = devices)
            assertEquals(Relink.Kind.SECONDARY, d.kind)
            assertTrue(d.allowed)
            assertTrue(d.leaveFirst)
            assertFalse(d.lastDevice)
        }
    }

    @Test
    fun replacedPrimaryOnlyDeletes() {
        // Ein ersetztes Hauptgerät sieht in seiner Liste womöglich noch andere Handys – das Konto läuft aber anderswo weiter.
        val d = decide(devices = listOf(me, phone), replaced = true)
        assertEquals(Relink.Kind.REPLACED, d.kind)
        assertTrue(d.allowed)
        assertFalse(d.leaveFirst)
        assertFalse(d.lastDevice)
        // Auch eine liegengebliebene Übertragung hält es nicht auf.
        assertEquals(Relink.Kind.REPLACED, decide(devices = listOf(me, phone), replaced = true, busy = true).kind)
    }

    @Test
    fun busyBlocksEveryRole() {
        assertEquals(Relink.Kind.BUSY, decide(busy = true).kind)
        assertEquals(Relink.Kind.BUSY, decide(primary = false, busy = true).kind)
        assertEquals(Relink.Kind.BUSY, decide(devices = listOf(me, phone), busy = true).kind)
        assertFalse(decide(busy = true).allowed)
    }

    @Test
    fun runningBackupWaitsButDevicesComeFirst() {
        assertEquals(Relink.Kind.BACKUP_RUNNING, decide(backupRunning = true).kind)
        assertEquals(Relink.Kind.BACKUP_RUNNING, decide(primary = false, backupRunning = true).kind)
        assertEquals(Relink.Kind.BACKUP_RUNNING, decide(replaced = true, backupRunning = true).kind)
        assertFalse(decide(backupRunning = true).allowed)
        // Erst das grundsätzliche Hindernis: weitere Handys bzw. eine laufende Übertragung.
        assertEquals(Relink.Kind.HAS_DEVICES, decide(devices = listOf(me, phone), backupRunning = true).kind)
        assertEquals(Relink.Kind.BUSY, decide(busy = true, backupRunning = true).kind)
    }

    @Test
    fun busyMeansAnyOpenTransferOrPairing() {
        assertFalse(Relink.busy(false, false, false, false, false, false, false))
        for (i in 0 until 7) {
            val flags = BooleanArray(7) { it == i }
            assertTrue("Schalter $i", Relink.busy(flags[0], flags[1], flags[2], flags[3], flags[4], flags[5], flags[6]))
        }
    }
}
