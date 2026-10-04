package eu.threedns.meshup.share

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TargetChatsTest {
    private val fx = ChatFixtures

    private fun target(id: String, title: String, start: NetPerson? = null) = ChatTarget(id, title, "", null, group = false, start = start)

    @Test
    fun existingChatsNetworkContactsAndMeshUpContactsInOrder() = runTest {
        val carl = fx.netPerson("3", "Carl", phone = "+491703334444")
        val targets = listOf(
            target("x:bbbbbbbb:anna", "Anna WA"),
            target(carl.id, "Carl", carl),
            target(fx.key('d'), "Dora"),
            target("g1", "Familie"),
        ).associateBy { it.id }
        val started = ArrayList<String>()
        val result = TargetChats.resolve(
            listOf("x:bbbbbbbb:anna", carl.id, fx.key('d'), "g1", "g1"),
            targets,
            existing = { id -> id.takeIf { it == "x:bbbbbbbb:anna" || it == "g1" } },
            startNet = { p ->
                started += p.identifier
                Result.success("x:bbbbbbbb:carl")
            },
            startMesh = { id -> id },
        )
        assertEquals(listOf("x:bbbbbbbb:anna", "x:bbbbbbbb:carl", fx.key('d'), "g1"), result.conversations)
        assertEquals(listOf("+491703334444"), started)
        assertEquals(emptyList<ResolvedTargets.Failure>(), result.failed)
    }

    @Test
    fun failedNetworkChatDoesNotStopTheOthers() = runTest {
        val carl = fx.netPerson("3", "Carl", phone = "+491703334444")
        val emil = fx.netPerson("5", "Emil")
        val targets = listOf(target(carl.id, "Carl", carl), target(emil.id, "Emil", emil), target("g1", "Familie")).associateBy { it.id }
        val result = TargetChats.resolve(
            listOf(carl.id, emil.id, "g1"),
            targets,
            existing = { id -> id.takeIf { it == "g1" } },
            startNet = { p ->
                if (p.id == carl.id) Result.failure(IllegalStateException("Diese Nummer ist nicht im Netz")) else Result.success("x:bbbbbbbb:emil")
            },
            startMesh = { error("kein MeshUp-Kontakt") },
        )
        assertEquals(listOf("x:bbbbbbbb:emil", "g1"), result.conversations)
        assertEquals(listOf(ResolvedTargets.Failure("Carl", "Diese Nummer ist nicht im Netz")), result.failed)
    }

    @Test
    fun chatThatAppearedMeanwhileNeedsNoBridge() = runTest {
        val carl = fx.netPerson("3", "Carl")
        val result = TargetChats.resolve(
            listOf(carl.id),
            mapOf(carl.id to target(carl.id, "Carl", carl)),
            existing = { "x:bbbbbbbb:carl" },
            startNet = { error("nicht nötig") },
            startMesh = { error("nicht nötig") },
        )
        assertEquals(listOf("x:bbbbbbbb:carl"), result.conversations)
    }
}
