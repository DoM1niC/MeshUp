package eu.threedns.meshup.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 60: Moderatoren in Netz-Gruppen und -Communitys am Computer (Bridge-Link 1.30, Matrix) – `memberActions`/`roles` mit
 * moderator/unmoderator, `moderator: true` an Mitgliedern von „chatInfo“, „community“ memberRole mit `moderator`. Die Menüs prüfen
 * desktop/tools/netmember-e2e.js und community-e2e.js.
 */
class DesktopLevel60Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    @Test
    fun level60() {
        assertTrue(DesktopProtocol.API_LEVEL >= 60)
        assertTrue(compat.contains("netModerators: 60"))
        assertTrue(DesktopCommunities.wantedNetModerators(60))
        assertFalse(DesktopCommunities.wantedNetModerators(59))
        assertFalse(DesktopCommunities.wantedNetModerators(null))
    }

    @Test
    fun memberRoleWithModeratorChecksRights() {
        // Nur Netz-Communitys mit „moderator“ in communityCmds und ab Stufe 60, nie am eigenen Konto.
        assertTrue(api.contains("networks!!.communities.can(target, nc.MODERATOR)"))
        assertTrue(api.contains("if (!canNetModerators() || member == repo.myKey || repo.identities.isMine(member)) fail(R.string.desktop_error_not_allowed)"))
        assertTrue(api.contains("*(if (mm.moderator) arrayOf(\"moderator\" to true) else emptyArray())"))
    }
}
