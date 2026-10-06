package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wen man in einer Gruppe erwähnen kann – mit welchem Namen im Text, wie in den Vorschlägen, ohne Pseudonyme aufzudecken. */
class MentionPeopleTest {
    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val pseudonym = "c".repeat(64)
    private val bea = "d".repeat(64)

    private fun member(key: String, name: String, anonymous: Boolean = false) = GroupMemberEntity("g", key, name, admin = false, anonymous = anonymous)

    @Test
    fun meshGroupUsesTheGroupNameInTheTextAndMyNameForDisplay() {
        val members = listOf(member(me, "Dominic"), member(anna, "Anna Müller"), member(bea, ""))
        val contacts = mapOf(
            anna to ContactEntity(anna, name = "Anna Müller", alias = "Mama", avatarPath = "/a.jpg", createdAt = 1),
            bea to ContactEntity(bea, name = "Bea", createdAt = 1),
        )
        val people = MentionPeople.of(members, contacts, emptyMap(), isMine = { it == me })
        val a = people.getValue(anna)
        assertEquals("Anna Müller", a.label)
        assertEquals("Mama", a.known)
        assertEquals("Mama", a.shown)
        assertEquals("Anna Müller", a.detail)
        assertEquals("/a.jpg", a.avatar)
        assertTrue(a.openable)
        // Ohne Namen im Gruppenstand: der Name aus dem Profil.
        assertEquals("Bea", people.getValue(bea).label)
        assertNull(people.getValue(bea).known)
        assertTrue(people.getValue(me).me)
        assertFalse(people.getValue(me).openable)
    }

    @Test
    fun pseudonymKeepsItsGroupNameAndNothingElse() {
        // Ein anonymes Mitglied: Schlüssel = Pseudonym, Name = Name in der Gruppe. Selbst wenn zufällig ein Kontakt mit dem
        // Schlüssel existiert, kommt von ihm nichts in Text, Anzeige oder Bild – und keine Kontakt-Info.
        val members = listOf(member(pseudonym, "Fuchs", anonymous = true))
        val contacts = mapOf(pseudonym to ContactEntity(pseudonym, name = "Echter Name", alias = "Geheim", avatarPath = "/x.jpg", createdAt = 1))
        val p = MentionPeople.of(members, contacts, emptyMap(), isMine = { false }).getValue(pseudonym)
        assertEquals(pseudonym, p.id)
        assertEquals("Fuchs", p.label)
        assertNull(p.known)
        assertNull(p.avatar)
        assertNull(p.detail)
        assertFalse(p.openable)
        // Als mein eigenes Pseudonym: „ich“ – es taucht in den Vorschlägen nicht auf.
        val mine = MentionPeople.of(members, emptyMap(), emptyMap(), isMine = { it == pseudonym })
        assertTrue(mine.getValue(pseudonym).me)
        assertEquals(emptyList<MentionPeople.Suggestion>(), MentionPeople.suggestions(mine.values, "", "alle"))
    }

    @Test
    fun netGroupShowsTheNumberAndUsesTheNetId() {
        val x = "x:12345678:whatsapp:lid-111"
        val members = listOf(member(me, ""), member(x, "Anna"))
        val ext = mapOf(x to ExtContactEntity(x, "12345678ab", "whatsapp", "@whatsapp_lid-111:bridge.meshup.invalid", name = "Anna B.", identifiers = "[\"tel:+4915123\"]", updatedAt = 1))
        val people = MentionPeople.of(members, emptyMap(), ext, isMine = { it == me }) { listOf("tel:+4915123") }
        val a = people.getValue(x)
        assertEquals("Anna", a.label)
        assertEquals("Anna B.", a.shown)
        assertEquals("+4915123", a.detail)
        assertTrue(a.openable)
        // Die Nummer findet sie auch.
        assertEquals(listOf(x), MentionPeople.suggestions(people.values, "15123", "alle").mapNotNull { it.person?.id })
    }

    @Test
    fun suggestionsStartWithEveryoneThenRankedMembersWithoutMe() {
        val members = listOf(member(me, "Dominic"), member(anna, "Anna"), member(bea, "Bernd Albers"), member(pseudonym, "Alex"))
        val people = MentionPeople.of(members, emptyMap(), emptyMap(), isMine = { it == me })
        val all = MentionPeople.suggestions(people.values, "", "alle")
        assertNull("„alle“ zuerst", all.first().person)
        assertEquals(listOf("Alex", "Anna", "Bernd Albers"), all.drop(1).map { it.person!!.label })
        // „al“: „alle“ passt, dann Alex (Anfang), dann Bernd Albers (Wort).
        val al = MentionPeople.suggestions(people.values, "al", "alle")
        assertNull(al.first().person)
        assertEquals(listOf("Alex", "Bernd Albers"), al.drop(1).map { it.person!!.label })
        // „an“: „alle“ passt nicht mehr.
        assertEquals(listOf("Anna"), MentionPeople.suggestions(people.values, "an", "alle").map { it.person?.label })
        assertTrue(MentionPeople.suggestions(people.values, "zz", "alle").isEmpty())
    }
}
