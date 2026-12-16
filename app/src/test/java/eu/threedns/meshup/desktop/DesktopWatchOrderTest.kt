package eu.threedns.meshup.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopWatchOrderTest {
    @Test
    fun inArrivalOrderEveryRequestApplies() {
        val order = DesktopWatchOrder()
        val a = order.ticket()
        val b = order.ticket()
        assertTrue(order.take(a))
        assertTrue(order.take(b))
    }

    @Test
    fun olderOpenThatOvertookNothingChangesAfterNewer() {
        // Chat A, gleich danach Chat B: B erreicht den Mutex zuerst – A darf die Beobachtung danach nicht mehr umstellen.
        val order = DesktopWatchOrder()
        val openA = order.ticket()
        val openB = order.ticket()
        assertTrue(order.take(openB))
        assertFalse(order.take(openA))
    }

    @Test
    fun closeOvertakenByReopenLeavesTheWatcher() {
        // „close“ und gleich wieder „open“: Kommt „close“ zuletzt an die Reihe, bleibt der Chat trotzdem beobachtet.
        val order = DesktopWatchOrder()
        val close = order.ticket()
        val open = order.ticket()
        assertTrue(order.take(open))
        assertFalse(order.take(close))
    }

    @Test
    fun withoutTicketAlwaysApplies() {
        val order = DesktopWatchOrder()
        assertTrue(order.take(order.ticket()))
        assertTrue(order.take(null))
    }

    @Test
    fun onlyOpenAndCloseAreOrdered() {
        assertTrue(DesktopWatchOrder.ordered("open"))
        assertTrue(DesktopWatchOrder.ordered("close"))
        assertFalse(DesktopWatchOrder.ordered("send"))
        assertFalse(DesktopWatchOrder.ordered(null))
        assertEquals(3L, DesktopWatchOrder().run { ticket(); ticket(); ticket() })
    }
}
