package eu.threedns.meshup.desktop

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EventPacingTest {
    /** Zeitpunkt (virtuelle ms) und Wert jedes Ereignisses. */
    private fun kotlinx.coroutines.test.TestScope.record(source: MutableSharedFlow<Int>, out: MutableList<Pair<Long, Int>>) =
        backgroundScope.launch { source.paced().collect { out += currentTime to it } }

    @Test
    fun `eine Änderung kommt nach 30 ms statt nach 250`() = runTest {
        val source = MutableSharedFlow<Int>()
        val out = mutableListOf<Pair<Long, Int>>()
        record(source, out)
        runCurrent()
        source.emit(1)
        advanceTimeBy(1_000)
        assertEquals(listOf(30L to 1), out)
    }

    @Test
    fun `eine Schreibfolge ergibt ein Ereignis mit dem neuesten Stand`() = runTest {
        val source = MutableSharedFlow<Int>()
        val out = mutableListOf<Pair<Long, Int>>()
        record(source, out)
        runCurrent()
        source.emit(1)
        advanceTimeBy(10)
        source.emit(2)
        advanceTimeBy(10)
        source.emit(3)
        advanceTimeBy(1_000)
        assertEquals(listOf(30L to 3), out)
    }

    @Test
    fun `Änderung in der Pause kommt gleich danach`() = runTest {
        val source = MutableSharedFlow<Int>()
        val out = mutableListOf<Pair<Long, Int>>()
        record(source, out)
        runCurrent()
        source.emit(1)
        advanceTimeBy(130)
        source.emit(2) // „gesendet“ 130 ms später
        advanceTimeBy(1_000)
        assertEquals(listOf(30L to 1, 260L to 2), out)
    }

    @Test
    fun `Dauerfeuer verhungert nicht und endet mit dem letzten Wert`() = runTest {
        val out = flow {
            for (i in 1..40) {
                emit(i)
                delay(25)
            }
        }.paced().let { f -> mutableListOf<Int>().also { list -> f.toList(list) } }
        // 1 s Dauerfeuer: etwa alle 230 ms ein Ereignis statt keinem bis zum Ende.
        assertEquals(true, out.size in 4..6)
        assertEquals(40, out.last())
    }
}
