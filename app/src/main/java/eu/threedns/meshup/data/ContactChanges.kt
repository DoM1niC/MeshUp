package eu.threedns.meshup.data

import androidx.room3.withWriteTransaction
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ContactEntity

/**
 * Kontakt [key] ändern: frisch lesen und in derselben Transaktion schreiben. Wer stattdessen eine früher gelesene Zeile
 * zurückschreibt, überholt, was inzwischen geschah – ein eben ankommendes Profil hob so ein „Blockieren“ wieder auf.
 * Schreibt nur bei einer Änderung; liefert den neuen Stand, null = kein solcher Kontakt.
 */
suspend fun AppDatabase.changeContact(key: String, change: (ContactEntity) -> ContactEntity): ContactEntity? = withWriteTransaction {
    val before = contacts().get(key) ?: return@withWriteTransaction null
    val after = change(before)
    if (after != before) contacts().upsert(after)
    after
}
