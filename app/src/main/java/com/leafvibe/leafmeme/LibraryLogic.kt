package com.leafvibe.leafmeme

import java.text.Normalizer

/** Un mème : image importée, ou idée texte héritée de la 0.1.0 (ideaOnly). */
data class MemeItem(
    val id: String,
    val name: String,
    val uri: String = "",
    val mime: String = "image/jpeg",
    val categoryId: String? = null,
    val favorite: Boolean = false,
    val addedAt: Long = 0L,
    val manualOrder: Int = 0,
    val trashed: Boolean = false,
    val tags: String = "",
    val localPath: String? = null,
    val topText: String = "",
    val bottomText: String = "",
    val ideaOnly: Boolean = false,
    val hash: String = ""
)

data class MemeCategory(val id: String, val name: String, val colorArgb: Int)

enum class SortMode(val label: String) {
    MANUAL("Mon ordre"), DATE_DESC("Plus récents"), DATE_ASC("Plus anciens"),
    NAME("Nom (A → Z)"), FAVORITES("Favoris d'abord")
}

fun normalizeSearch(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

fun filterAndSort(
    items: List<MemeItem>,
    query: String,
    categoryId: String?, // null = toutes, "fav" = favoris, "trash" = corbeille, "ideas" = idées texte
    sort: SortMode
): List<MemeItem> {
    val q = normalizeSearch(query.trim())
    val filtered = items.filter { item ->
        val inScope = when (categoryId) {
            "trash" -> item.trashed
            "fav" -> !item.trashed && item.favorite
            "ideas" -> !item.trashed && item.ideaOnly
            null -> !item.trashed && !item.ideaOnly
            else -> !item.trashed && item.categoryId == categoryId
        }
        inScope && (q.isEmpty() ||
            normalizeSearch(item.name).contains(q) ||
            normalizeSearch(item.tags).contains(q) ||
            normalizeSearch(item.topText).contains(q) ||
            normalizeSearch(item.bottomText).contains(q))
    }
    return when (sort) {
        SortMode.MANUAL -> filtered.sortedWith(compareBy({ it.manualOrder }, { -it.addedAt }))
        SortMode.DATE_DESC -> filtered.sortedByDescending { it.addedAt }
        SortMode.DATE_ASC -> filtered.sortedBy { it.addedAt }
        SortMode.NAME -> filtered.sortedBy { normalizeSearch(it.name) }
        SortMode.FAVORITES -> filtered.sortedWith(
            compareByDescending<MemeItem> { it.favorite }.thenByDescending { it.addedAt })
    }
}

/** Déplace un élément dans l'ordre manuel (direction -1 = monter, +1 = descendre). */
fun moveInManualOrder(items: List<MemeItem>, id: String, direction: Int): List<MemeItem> {
    val ordered = items.sortedWith(compareBy({ it.manualOrder }, { -it.addedAt })).toMutableList()
    val index = ordered.indexOfFirst { it.id == id }
    if (index < 0) return items
    val target = index + direction
    if (target !in ordered.indices) return items
    val tmp = ordered[index]; ordered[index] = ordered[target]; ordered[target] = tmp
    val reindexed = ordered.mapIndexed { i, item -> item.copy(manualOrder = i) }
    val byId = reindexed.associateBy { it.id }
    return items.map { byId[it.id] ?: it }
}

fun cleanDisplayName(raw: String?): String {
    val base = (raw ?: "").substringAfterLast('/').substringBeforeLast('.').trim()
    return base.ifBlank { "Image sans titre" }
}

/**
 * Ancien format 0.1.0 : le sujet était stocké « Catégorie • sujet ».
 * Retourne (catégorie ou null, sujet). Sans séparateur, tout est sujet.
 * Un sujet contenant lui-même « • » garde ses séparateurs suivants.
 */
fun parseLegacyTopic(topic: String): Pair<String?, String> {
    val sep = " • "
    val idx = topic.indexOf(sep)
    if (idx <= 0) return null to topic.trim()
    val category = topic.substring(0, idx).trim()
    val subject = topic.substring(idx + sep.length).trim()
    if (category.isBlank() || subject.isBlank()) return null to topic.trim()
    return category to subject
}

/** LeafMeme = images fixes uniquement. GIF animé et vidéo vont dans LeafGIF. */
fun isAcceptedImageMime(mime: String?): Boolean {
    val m = (mime ?: "").lowercase()
    return m.startsWith("image/") && m != "image/gif"
}
