package eu.threedns.meshup.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Drosselung der geteilten Chatliste vor der Abfrage (ChatListSource): erster sofort, danach der neueste je Frist. */
@OptIn(ExperimentalCoroutinesApi::class)
class ThrottleLatestTest {
    @Test
    fun firstImmediatelyThenLatestPerPeriod() = runTest {
        val times = mutableListOf<Long>()
        val got = flow {
            emit(1)
            delay(10)
            emit(2)
            delay(10)
            emit(3)
            delay(1_000)
            emit(4)
        }.throttleLatest(300).onEach { times += currentTime }.toList()
        // 2 fällt in die Frist und wird von 3 abgelöst; 4 kommt nach einer ruhigen Zeit sofort.
        assertEquals(listOf(1, 3, 4), got)
        assertEquals(listOf(0L, 300L, 1_020L), times)
    }

    @Test
    fun theLastValueIsNeverLost() = runTest {
        val got = flow {
            repeat(50) {
                emit(it)
                delay(20)
            }
        }.throttleLatest(300).toList()
        assertEquals(49, got.last())
        // Höchstens eine Abfrage je Frist: 50 Änderungen in 1 s → wenige Werte.
        assertEquals(true, got.size <= 6)
    }
}
