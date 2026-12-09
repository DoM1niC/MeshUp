package eu.threedns.meshup.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 58: Admins einer Community am Computer ernennen bzw. absetzen – `roles` an den Mitgliedern („community“ members) und
 * „community“ memberRole. Welche Rollen angeboten werden, entscheidet networks.CommunityMembers.roleActions (CommunityMembersTest);
 * das Menü des Computers prüft desktop/tools/mesh-community-e2e.js.
 */
class DesktopLevel58Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    @Test
    fun level58() {
        assertTrue(DesktopProtocol.API_LEVEL >= 58)
        assertTrue(compat.contains("communityRoles: 58"))
        assertTrue(DesktopCommunities.wantedRoles(58))
        assertFalse(DesktopCommunities.wantedRoles(57))
        assertFalse(DesktopCommunities.wantedRoles(null))
        assertTrue(DesktopCommunities.membersAction(DesktopCommunities.MEMBER_ROLE))
    }

    @Test
    fun memberRoleChecksRightsAndNeverMyself() {
        // Nur mit Rechten (canRoles), nie am eigenen Konto; MeshUp nur an Mitgliedern der Ankündigungsgruppe mit Hauptidentität.
        assertTrue(api.contains("if (!canRoles() || member == repo.myKey || repo.identities.isMine(member)) fail(R.string.desktop_error_not_allowed)"))
        assertTrue(api.contains("firstOrNull { it.memberKey == member && !it.anonymous }"))
        assertTrue(api.contains("networks!!.communities.can(target, nc.PROMOTE)"))
    }
}
