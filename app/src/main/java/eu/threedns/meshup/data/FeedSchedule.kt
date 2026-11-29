package eu.threedns.meshup.data

import java.util.Base64

/** Geplante Feed-Beiträge (nur Text) als kleine Datei: je Zeile ID, Zeit und Text (Base64). */
object FeedSchedule {
    data class Item(val id: String, val at: Long, val text: String)

    fun encode(list: List<Item>): String =
        list.joinToString("\n") { "${it.id}\t${it.at}\t" + Base64.getEncoder().encodeToString(it.text.toByteArray(Charsets.UTF_8)) }

    fun decode(stored: String?): List<Item> = stored.orEmpty().lines().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3) return@mapNotNull null
        val at = parts[1].toLongOrNull() ?: return@mapNotNull null
        val text = runCatching { String(Base64.getDecoder().decode(parts[2]), Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Item(parts[0], at, text)
    }.sortedBy { it.at }
}
