package eu.threedns.meshup.ui.components

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Emoticons
import eu.threedns.meshup.util.Mentions

/**
 * Eingabefeld mit Emoticons → Emojis ([Emoticons]) auf Basis von [TextFieldState]: Eingabefeld des Chats (auch beim
 * Bearbeiten), Antwort auf einen Status, Text-Status und Bildunterschriften. Das Feld bekommt [state] und
 * [inputTransformation] (`BasicTextField(state = typing.state, inputTransformation = typing.inputTransformation)`).
 *
 * Ersetzt wird im selben Bearbeitungsschritt wie die Eingabe selbst – die Tastatur wird dafür nicht neu gestartet. Mit
 * dem alten Textfeld (TextFieldValue) war das anders: Jeder von der App geänderte Text startete die Eingabe neu, und kamen
 * Zeichen schnell hintereinander (schnelles Tippen, Wisch-Tastatur, `adb shell input text`), fehlte gleich nach einem
 * Ersetzen manchmal eins („Sonne 🙂 un“ statt „Sonne 🙂 und“).
 *
 * Merkt sich, was stehen bleibt (zurückgeholt per Rücktaste, eingefügt, von außen gesetzt) und was die Rücktaste gleich
 * nach dem Ersetzen zurückholt – auch über einen Neuaufbau der Activity hinweg ([saver], [rememberEmoticonTyping]):
 * Sonst gälte danach aller Text als „gesetzt“, und ein getipptes „:D“ am Ende würde beim Senden nicht mehr ersetzt.
 *
 * [maxLength]: höchstens so viele Zeichen (Text-Status, Bildunterschrift eines Status); zu viel wird hinten abgeschnitten.
 *
 * Erwähnungen ([mentions], util.Mentions): Was in Gruppen per „@“ ausgewählt wurde ([insertMention]), wandert im selben
 * Bearbeitungsschritt mit – getippt, eingefügt, aus dem Emoji-Fach. Wer in eine Erwähnung hinein löscht, löscht sie ganz;
 * wer darin tippt, macht sie zu Text. [set] setzt sie mit dem Text (Entwurf, Bearbeiten), nach dem Senden leer.
 */
@Stable
class EmoticonTyping private constructor(
    val state: TextFieldState,
    memo: Emoticons.Memo,
    /** Text, auf den sich [memo] bezieht – weicht der Feldinhalt ab (von außen geändert), wird nachgetragen. */
    private var seen: String,
    private val maxLength: Int,
    mentions: List<Mention> = emptyList(),
    /** Text, auf den sich [mentions] bezieht (wie [seen] für die Emoticons). */
    private var mentionBasis: String = seen,
) {
    constructor(initial: String = "", maxLength: Int = Int.MAX_VALUE) : this(cut(initial, maxLength), maxLength, Unit)

    private constructor(text: String, maxLength: Int, @Suppress("UNUSED_PARAMETER") marker: Unit) :
        this(TextFieldState(text, TextRange(text.length)), Emoticons.fresh(text), text, maxLength)

    /** Erwähnungen im Feld (Bereiche im Text samt „@“); beobachtbar für Hervorhebung und Vorschläge. */
    var mentions: List<Mention> by mutableStateOf(mentions)
        private set

    /** Gedächtnis des Felds (für Tests sichtbar). */
    var memo: Emoticons.Memo = memo
        private set

    /** Einstellung „Emoticons in Emojis umwandeln“ – aus: Getipptes bleibt, wie es ist, auch beim Senden. */
    var enabled: Boolean = true

    /** Inhalt des Felds. */
    val text: String get() = state.text.toString()

    /** Seit dem letzten [takeUserChange] hat der Nutzer den Text geändert (nicht [set]). */
    private var userChanged = false

    /** Alles, was der Nutzer am Feld ändert (Tastatur, Einfügen, Ausschneiden, Hardware-Tasten). */
    val inputTransformation: InputTransformation = object : InputTransformation {
        override fun TextFieldBuffer.transformInput() {
            if (length > maxLength) {
                var end = maxLength
                if (end > 0 && Character.isHighSurrogate(charAt(end - 1))) end--
                replace(end, length, "")
            }
            convert(other = false)
            trackMentions(expand = true)
        }
    }

    /**
     * Von der App für den Nutzer geändert, wie getippt: Emoji aus dem Fach, Rücktaste im Fach, Format aus dem Menü der
     * Auswahl. Ein Emoticon davor wird so ersetzt bzw. zurückgeholt wie beim Tippen.
     */
    fun edit(block: TextFieldBuffer.() -> Unit) {
        state.edit {
            block()
            convert(other = false)
            trackMentions(expand = true)
        }
    }

    /**
     * Text von außen gesetzt (Entwurf, Bearbeiten, Geteiltes, nach dem Senden geleert): Emoticons darin bleiben, Erwähnungen
     * sind [mentions] (geprüft gegen den Text).
     */
    fun set(text: String, mentions: List<Mention> = emptyList()) {
        val t = cut(text, maxLength)
        state.setTextAndPlaceCursorAtEnd(t)
        state.undoState.clearHistory()
        memo = Emoticons.fresh(t)
        seen = t
        this.mentions = Mentions.clean(mentions, t)
        mentionBasis = t
    }

    /**
     * Statt der angefangenen Suche [query] („@an“) die Erwähnung „@[name] “ einsetzen und merken – zählt wie Getipptes
     * (Linkvorschau, „schreibt …“); die Schreibmarke steht danach hinter dem Leerzeichen.
     */
    fun insertMention(query: Mentions.Query, id: String, name: String) {
        state.edit {
            val before = toString()
            catchUpMentions(before)
            if (query.end > before.length || before.getOrNull(query.start) != '@') return@edit
            val result = Mentions.insert(before, mentions, query, id, name)
            replaceChanged(result.text)
            selection = TextRange(result.caret.coerceAtMost(length))
            // Für die Emoticons wie Eingefügtes (wird nicht umgewandelt); merkt auch die Änderung durch den Nutzer.
            convert(other = true)
            mentions = Mentions.clean(result.mentions, toString())
            mentionBasis = toString()
        }
    }

    /** Vor dem Senden: getippte Emoticons, die noch dastehen (etwa am Textende), im Feld ersetzen. Gibt den Text zurück. */
    fun finish(): String {
        if (!enabled) return text
        state.edit {
            catchUp(originalText.toString())
            val now = toString()
            val step = Emoticons.finish(Emoticons.Value(now, selection.start, selection.end), memo)
            memo = step.memo
            if (step.value.text != now) {
                replaceChanged(step.value.text)
                selection = TextRange(step.value.selectionStart, step.value.selectionEnd)
            }
            seen = step.value.text
            trackMentions(expand = false)
        }
        return text
    }

    /** Hat der Nutzer seit dem letzten Aufruf etwas geändert? Setzt die Meldung zurück. */
    fun takeUserChange(): Boolean = userChanged.also { userChanged = false }

    /** Gedächtnis nachtragen, wenn sich der Text ohne dieses Objekt geändert hat (etwa Rückgängig): Emoticons darin bleiben. */
    private fun catchUp(current: String) {
        if (current != seen) memo = Emoticons.edit(Emoticons.Value(seen), Emoticons.Value(current), memo, other = true).memo
        seen = current
    }

    /** Erwähnungen nachziehen, wenn sich der Text ohne dieses Objekt geändert hat (etwa Rückgängig): sie werden höchstens Text. */
    private fun catchUpMentions(current: String) {
        if (current != mentionBasis && mentions.isNotEmpty()) mentions = Mentions.edit(mentionBasis, current, mentions, expand = false).mentions
        mentionBasis = current
    }

    /**
     * Nach einer Änderung im Puffer: Erwähnungen wandern mit; [expand] = eine Erwähnung, in die hinein gelöscht wurde, fällt
     * ganz weg (der Puffer wird entsprechend gekürzt, die Schreibmarke steht dann an ihrer Stelle).
     */
    private fun TextFieldBuffer.trackMentions(expand: Boolean) {
        catchUpMentions(originalText.toString())
        val now = toString()
        if (mentions.isEmpty()) {
            mentionBasis = now
            return
        }
        val caret = if (selection.collapsed) selection.start else null
        val change = Mentions.edit(mentionBasis, now, mentions, caret, expand)
        if (change.text != now) {
            replaceChanged(change.text)
            change.caret?.let { selection = TextRange(it.coerceIn(0, length)) }
        }
        mentions = change.mentions
        mentionBasis = change.text
    }

    private fun TextFieldBuffer.convert(other: Boolean) {
        val before = originalText.toString()
        catchUp(before)
        val now = toString()
        val old = Emoticons.Value(before, originalSelection.start, originalSelection.end)
        val new = Emoticons.Value(now, selection.start, selection.end)
        val step = Emoticons.edit(old, new, memo, other = other || !enabled)
        memo = step.memo
        val v = step.value
        if (v.text != now) {
            replaceChanged(v.text)
            selection = TextRange(v.selectionStart, v.selectionEnd)
        }
        seen = v.text
        if (v.text != before) userChanged = true
    }

    companion object {
        /** Nur [maxLength] Zeichen, ohne ein Emoji zu zerschneiden. */
        private fun cut(text: String, maxLength: Int): String {
            if (text.length <= maxLength) return text
            var end = maxLength
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
            return text.substring(0, end)
        }

        /** Für rememberSaveable: Text samt Cursor ([TextFieldState.Saver]) und das Gedächtnis. */
        fun saver(maxLength: Int = Int.MAX_VALUE): Saver<EmoticonTyping, Any> = Saver(
            save = { typing ->
                val undo = typing.memo.undo
                arrayListOf(
                    with(TextFieldState.Saver) { save(typing.state) },
                    typing.seen,
                    ArrayList(typing.memo.keep.flatMap { listOf(it.start, it.end) }),
                    undo?.let { arrayListOf(it.text, it.caret, it.start, it.emoticon, it.emoji) },
                    Mentions.encode(typing.mentions),
                    typing.mentionBasis,
                )
            },
            restore = { saved ->
                val list = saved as List<*>
                val state = list[0]?.let { TextFieldState.Saver.restore(it) } ?: TextFieldState()
                val keep = (list[2] as List<*>).map { it as Int }.chunked(2) { Emoticons.Range(it[0], it[1]) }
                val undo = (list[3] as List<*>?)?.let { Emoticons.Undo(it[0] as String, it[1] as Int, it[2] as Int, it[3] as String, it[4] as String) }
                val seen = list[1] as String
                EmoticonTyping(state, Emoticons.Memo(keep, undo), seen, maxLength, Mentions.decode(list.getOrNull(4) as String?), list.getOrNull(5) as String? ?: seen)
            },
        )
    }
}

/**
 * Feld mit Emoticons → Emojis, das einen Neuaufbau der Activity übersteht (samt Gedächtnis, was getippt war).
 * [enabled]: Einstellung „Emoticons in Emojis umwandeln“.
 */
@Composable
fun rememberEmoticonTyping(enabled: Boolean, initial: String = "", maxLength: Int = Int.MAX_VALUE): EmoticonTyping {
    val typing = rememberSaveable(saver = EmoticonTyping.saver(maxLength)) { EmoticonTyping(initial, maxLength) }
    typing.enabled = enabled
    return typing
}

/**
 * Meldet [onChange], wenn der Nutzer den Text geändert hat (Tippen, Einfügen, Emoji-Fach) – nicht bei von außen gesetztem
 * Text (Entwurf geladen, Bearbeiten, nach dem Senden geleert).
 */
@Composable
fun ObserveUserText(typing: EmoticonTyping, onChange: (String) -> Unit) {
    val current by rememberUpdatedState(onChange)
    LaunchedEffect(typing) {
        snapshotFlow { typing.state.text.toString() }.collect { if (typing.takeUserChange()) current(it) }
    }
}

/** Inhalt des Puffers zu [to] machen, aber nur den Teil ersetzen, der sich unterscheidet (Auswahl danach selbst setzen). */
fun TextFieldBuffer.replaceChanged(to: String) {
    val from = toString()
    var p = 0
    val shorter = minOf(from.length, to.length)
    while (p < shorter && from[p] == to[p]) p++
    var s = 0
    while (s < shorter - p && from[from.length - 1 - s] == to[to.length - 1 - s]) s++
    if (p == from.length - s && p == to.length - s) return
    replace(p, from.length - s, to.substring(p, to.length - s))
}
