package com.leafvibe.leafmeme

import java.text.Normalizer
import java.util.Locale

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
    val hash: String = "",
    val note: String = "",
    val lastViewedAt: Long = 0L,
    val viewCount: Int = 0,
    val shareCount: Int = 0,
    // 0.3.0 — Pinterest / échange. Champs additifs : anciennes données relues telles quelles.
    val description: String = "",
    val board: String = "",
    val sourceUrl: String = "",
    val mediaUrl: String = "",
    val sourceKind: String = "", // local | pinterest-share | pinterest-link | exchange | recovery | link
    val width: Int = 0,
    val height: Int = 0
) {
    /** Lien classé sans image locale (épingle Pinterest non téléchargée). */
    val linkOnly: Boolean get() = uri.isBlank() && !ideaOnly
    val fromPinterest: Boolean
        get() = sourceKind.startsWith("pinterest") || isPinterestUrl(sourceUrl)
}

data class MemeCategory(val id: String, val name: String, val colorArgb: Int,
    val parentId: String? = null)

enum class SortMode(val label: String) {
    MANUAL("Mon ordre"), DATE_DESC("Plus récents"), DATE_ASC("Plus anciens"),
    NAME("Nom (A → Z)"), FAVORITES("Favoris d'abord")
}

fun normalizeSearch(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

/** Recherche avancée : mots libres + filtres fav: cat: board:/tableau: tag: source: type:. */
data class ParsedSearch(
    val words: List<String> = emptyList(),
    val favorite: Boolean? = null,
    val category: String = "",
    val board: String = "",
    val tag: String = "",
    val source: String = "",
    val type: String = ""
)

fun parseSearch(query: String): ParsedSearch {
    var parsed = ParsedSearch()
    for (token in query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }) {
        val idx = token.indexOf(':')
        val key = if (idx > 0) normalizeSearch(token.substring(0, idx)) else ""
        val value = if (idx > 0) token.substring(idx + 1) else ""
        parsed = when (key) {
            "fav", "favori", "favoris" ->
                parsed.copy(favorite = normalizeSearch(value) !in listOf("non", "no", "0"))
            "cat", "categorie" -> parsed.copy(category = normalizeSearch(value))
            "board", "tableau", "collection" -> parsed.copy(board = normalizeSearch(value))
            "tag", "etiquette" -> parsed.copy(tag = normalizeSearch(value))
            "source" -> parsed.copy(source = normalizeSearch(value))
            "type" -> parsed.copy(type = normalizeSearch(value))
            else -> parsed.copy(words = parsed.words + normalizeSearch(token))
        }
    }
    return parsed
}

fun filterAndSort(
    items: List<MemeItem>,
    query: String,
    categoryId: String?, // null = toutes, "fav", "trash", "ideas", "recent",
                         // "pinterest", "links", "board:<nom>", sinon id de catégorie
    sort: SortMode,
    categoryIds: Set<String>? = null, // catégorie + sous-catégories
    categoryNameById: Map<String, String> = emptyMap()
): List<MemeItem> {
    val search = parseSearch(query)
    val filtered = items.filter { item ->
        val inScope = when {
            categoryId == "trash" -> item.trashed
            categoryId == "fav" -> !item.trashed && item.favorite
            categoryId == "ideas" -> !item.trashed && item.ideaOnly
            categoryId == "recent" -> !item.trashed && !item.ideaOnly && item.lastViewedAt > 0L
            categoryId == "pinterest" -> !item.trashed && !item.ideaOnly && item.fromPinterest
            categoryId == "links" -> !item.trashed && item.linkOnly
            categoryId != null && categoryId.startsWith("board:") -> !item.trashed &&
                normalizeSearch(item.board) == normalizeSearch(categoryId.removePrefix("board:"))
            categoryId == null -> !item.trashed && !item.ideaOnly
            else -> !item.trashed &&
                (if (categoryIds != null) item.categoryId in categoryIds
                 else item.categoryId == categoryId)
        }
        if (!inScope) return@filter false
        if (search.favorite != null && item.favorite != search.favorite) return@filter false
        if (search.category.isNotEmpty()) {
            val name = normalizeSearch(categoryNameById[item.categoryId] ?: "")
            if (!name.contains(search.category) &&
                normalizeSearch(item.categoryId ?: "") != search.category) return@filter false
        }
        if (search.board.isNotEmpty() &&
            !normalizeSearch(item.board).contains(search.board)) return@filter false
        if (search.tag.isNotEmpty() &&
            !normalizeSearch(item.tags).contains(search.tag)) return@filter false
        if (search.source.isNotEmpty()) {
            val ok = when (search.source) {
                "pinterest" -> item.fromPinterest
                "local", "locale" -> !item.fromPinterest && !item.linkOnly
                "lien", "link" -> item.linkOnly
                else -> normalizeSearch(item.sourceKind).contains(search.source)
            }
            if (!ok) return@filter false
        }
        if (search.type.isNotEmpty()) {
            val ok = when (search.type) {
                "image", "images" -> !item.ideaOnly && !item.linkOnly
                "lien", "liens", "link" -> item.linkOnly
                "idee", "idees", "idea" -> item.ideaOnly
                else -> true
            }
            if (!ok) return@filter false
        }
        val haystack = searchHaystack(item, categoryNameById[item.categoryId] ?: "")
        search.words.all { haystack.contains(it) }
    }
    if (categoryId == "recent") return filtered.sortedByDescending { it.lastViewedAt }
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

/** Groupes de doublons probables : même empreinte, ou même adresse de fichier. */
fun duplicateGroups(items: List<MemeItem>): List<List<MemeItem>> {
    val alive = items.filter { !it.trashed && !it.ideaOnly }
    val byHash = alive.filter { it.hash.isNotBlank() }.groupBy { it.hash }
        .values.filter { it.size > 1 }
    val seen = byHash.flatten().map { it.id }.toSet()
    val byUri = alive.filter { it.id !in seen && it.uri.isNotBlank() }
        .groupBy { it.uri }.values.filter { it.size > 1 }
    return byHash + byUri
}

/** Catégorie + ses sous-catégories directes. */
fun categoryWithChildren(categories: List<MemeCategory>, id: String): Set<String> =
    setOf(id) + categories.filter { it.parentId == id }.map { it.id }

// ---------- Création avancée : recadrage, filtres, autocollants ----------

/** Réglages d'édition d'un mème. L'original n'est jamais modifié. */
data class MemeEdit(
    val topText: String = "",
    val bottomText: String = "",
    val textSizeRatio: Float = 0.09f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val strokeRatio: Float = 0.125f,
    val sticker: String = "", // etoile | coeur | cercle | fleche | bulle | coche
    val stickerPosition: String = "haut-droite",
    val stickerSizeRatio: Float = 0.18f,
    val cropRatio: String = "original", // original | carre | portrait | paysage
    val brightness: Float = 0f, // -0.5 .. 0.5
    val contrast: Float = 1f, // 0.5 .. 1.5
    val grayscale: Boolean = false
) {
    val hasChange: Boolean get() = topText.isNotBlank() || bottomText.isNotBlank() ||
        sticker.isNotBlank() || cropRatio != "original" || brightness != 0f ||
        contrast != 1f || grayscale
}

val stickerKinds = listOf(
    "etoile" to "Étoile", "coeur" to "Cœur", "cercle" to "Cercle",
    "fleche" to "Flèche", "bulle" to "Bulle", "coche" to "Coche")

data class CropRect(val left: Int, val top: Int, val width: Int, val height: Int)

/** Recadrage centré au format demandé, toujours dans l'image. */
fun centerCrop(imageWidth: Int, imageHeight: Int, cropRatio: String): CropRect {
    if (imageWidth <= 0 || imageHeight <= 0) return CropRect(0, 0, maxOf(imageWidth, 1), maxOf(imageHeight, 1))
    val ratio = when (cropRatio) {
        "carre" -> 1f
        "portrait" -> 4f / 5f
        "paysage" -> 16f / 9f
        else -> return CropRect(0, 0, imageWidth, imageHeight)
    }
    val current = imageWidth.toFloat() / imageHeight
    return if (current > ratio) {
        val w = (imageHeight * ratio).toInt().coerceIn(1, imageWidth)
        CropRect((imageWidth - w) / 2, 0, w, imageHeight)
    } else {
        val h = (imageWidth / ratio).toInt().coerceIn(1, imageHeight)
        CropRect(0, (imageHeight - h) / 2, imageWidth, h)
    }
}

/** Matrice couleur 4x5 : luminosité, contraste, noir et blanc. */
fun colorMatrixValues(brightness: Float, contrast: Float, grayscale: Boolean): FloatArray {
    val b = brightness.coerceIn(-0.5f, 0.5f) * 255f
    val c = contrast.coerceIn(0.5f, 1.5f)
    val translate = (1f - c) * 127.5f + b
    return if (grayscale) {
        val r = 0.299f * c; val g = 0.587f * c; val bl = 0.114f * c
        floatArrayOf(
            r, g, bl, 0f, translate,
            r, g, bl, 0f, translate,
            r, g, bl, 0f, translate,
            0f, 0f, 0f, 1f, 0f)
    } else floatArrayOf(
        c, 0f, 0f, 0f, translate,
        0f, c, 0f, 0f, translate,
        0f, 0f, c, 0f, translate,
        0f, 0f, 0f, 1f, 0f)
}

// ---------- Statistiques ----------

data class LibraryStats(
    val images: Int, val links: Int, val ideas: Int, val favorites: Int,
    val pinterest: Int, val boards: Int, val categories: Int, val trashed: Int,
    val views: Int, val shares: Int, val pendingLeafGif: Int
)

fun computeStats(items: List<MemeItem>, categoryCount: Int,
                 pendingLeafGif: Int = 0): LibraryStats {
    val alive = items.filter { !it.trashed }
    return LibraryStats(
        images = alive.count { !it.ideaOnly && !it.linkOnly },
        links = alive.count { it.linkOnly },
        ideas = alive.count { it.ideaOnly },
        favorites = alive.count { it.favorite },
        pinterest = alive.count { it.fromPinterest },
        boards = alive.map { it.board }.filter { it.isNotBlank() }.distinct().size,
        categories = categoryCount,
        trashed = items.count { it.trashed },
        views = alive.sumOf { it.viewCount },
        shares = alive.sumOf { it.shareCount },
        pendingLeafGif = pendingLeafGif
    )
}

/** Tableaux présents, avec leur nombre d'éléments, du plus rempli au moins rempli. */
fun boardCounts(items: List<MemeItem>): List<Pair<String, Int>> =
    items.filter { !it.trashed && it.board.isNotBlank() }
        .groupBy { it.board }.map { it.key to it.value.size }
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }
            .thenBy { normalizeSearch(it.first) })

/**
 * Index de recherche : texte normalisé mis en cache par élément, pour que la
 * recherche reste rapide même avec des milliers de mèmes. Cache borné.
 */
private object HaystackCache {
    private val map = LinkedHashMap<String, String>(256, 0.75f, true)
    @Synchronized fun get(key: String): String? = map[key]
    @Synchronized fun put(key: String, value: String) {
        if (map.size > 8000) map.clear()
        map[key] = value
    }
}

fun searchHaystack(item: MemeItem, categoryName: String): String {
    val key = item.id + "|" + item.name.hashCode() + "|" + item.tags.hashCode() + "|" +
        item.description.hashCode() + "|" + item.board.hashCode() + "|" +
        item.note.hashCode() + "|" + categoryName.hashCode()
    HaystackCache.get(key)?.let { return it }
    val haystack = normalizeSearch(listOf(item.name, item.tags, item.topText,
        item.bottomText, item.note, item.description, item.board,
        categoryName).joinToString(" "))
    HaystackCache.put(key, haystack)
    return haystack
}

/** Taille lisible honnête (octets réels mesurés, jamais estimés). */
fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes o"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f Ko", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f Mo", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f Go", bytes / (1024.0 * 1024 * 1024))
}
