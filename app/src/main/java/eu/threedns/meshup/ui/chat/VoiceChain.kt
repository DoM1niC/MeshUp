package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow

/**
 * Sprachnachrichten weiterspielen wie bei WhatsApp: Nach dem Ende kommt die direkt folgende, wenn sie ebenfalls eine
 * Sprachnachricht desselben Absenders ist – eigene wie fremde, schon gehört oder nicht. Alles dazwischen beendet die Kette:
 * ein Text, ein Foto, eine Antwort (auch als Sprachnachricht) bzw. in Gruppen eine Sprachnachricht von jemand anderem.
 * „Einmal anhören“ startet nie von selbst; gelöschte und noch nicht geladene beenden die Kette ebenso.
 */
internal object VoiceChain {
    /** Was nach [finishedId] spielt – aus [rows] (neueste zuerst, wie ChatViewModel.messages); null = Schluss. */
    fun next(rows: List<MessageRow>, finishedId: String): MessageEntity? {
        val index = rows.indexOfFirst { it.message.id == finishedId }
        if (index <= 0) return null
        val done = rows[index].message
        val next = rows[index - 1].message
        // Eigene gelten als ein Absender (auch vom Handy im Netz bzw. von einem anderen eigenen Gerät gesendet).
        val sameSender = next.outgoing == done.outgoing && (done.outgoing || next.senderKey == done.senderKey)
        return next.takeIf { sameSender && it.kind == MessageKind.VOICE && !it.viewOnce && !it.deleted && it.mediaPath != null }
    }
}
