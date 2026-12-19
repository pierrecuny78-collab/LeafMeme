package com.leafvibe.leafmeme

// ---------- Pinterest, proprement : aucun scraping, aucun téléchargement ----------
// LeafMeme reçoit ce que Pierre partage ou colle lui-même (image, lien d'épingle),
// et les fichiers JSON d'échange LeafPinterestRecovery / LeafGIF.
// Un lien Pinterest reste un lien classé, avec un bouton « Ouvrir dans Pinterest » :
// LeafMeme ne télécharge rien depuis Pinterest et n'invente aucune métadonnée.

/** Élément du fichier d'échange commun LeafPinterestRecovery / LeafMeme / LeafGIF. */
data class ExchangeItem(
    val type: String = "image", // image | video | gif
    val title: String = "",
    val description: String = "",
    val category: String = "",
    val board: String = "",
    val sourceUrl: String = "",
    val mediaUrl: String = ""
) {
    /** Catégorie effective : la catégorie, sinon le tableau. Jamais inventée. */
    val categoryOrBoard: String get() = category.ifBlank { board }
    val isImage: Boolean get() = type.lowercase() == "image"
    val isForLeafGif: Boolean get() = type.lowercase() in listOf("video", "gif")
}

enum class LinkKind {
    PINTEREST_PIN, PINTEREST_IMAGE, PINTEREST_OTHER,
    IMAGE_URL, VIDEO_URL, GIF_URL, OTHER_URL, NOT_URL
}

private val urlRegex = Regex("""https?://[^\s<>"']+""")

/** Toutes les adresses http(s) d'un texte partagé ou collé, ponctuation finale retirée. */
fun extractUrls(text: String?): List<String> {
    if (text.isNullOrBlank()) return emptyList()
    return urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ';', ')', ']', '!', '?') }
        .filter { it.length > 10 }.distinct().toList()
}

fun hostOf(url: String): String =
    url.substringAfter("://", "").substringBefore('/').substringBefore('?')
        .substringBefore(':').lowercase().removePrefix("www.")

fun pathOf(url: String): String =
    "/" + url.substringAfter("://", "").substringAfter('/', "").substringBefore('?')
        .substringBefore('#')

fun isPinterestUrl(url: String): Boolean {
    val host = hostOf(url)
    return host == "pin.it" || host.contains("pinterest.") || host.endsWith("pinimg.com")
}

private fun extensionOf(url: String): String =
    pathOf(url).substringAfterLast('.', "").lowercase().take(5)

fun classifyUrl(url: String): LinkKind {
    if (!url.startsWith("http://") && !url.startsWith("https://")) return LinkKind.NOT_URL
    val ext = extensionOf(url)
    val pinterest = isPinterestUrl(url)
    return when {
        ext == "gif" -> LinkKind.GIF_URL
        ext in listOf("mp4", "mov", "webm", "m4v") -> LinkKind.VIDEO_URL
        ext in listOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif") ->
            if (pinterest) LinkKind.PINTEREST_IMAGE else LinkKind.IMAGE_URL
        pinterest && (pathOf(url).contains("/pin/") || hostOf(url) == "pin.it") ->
            LinkKind.PINTEREST_PIN
        pinterest -> LinkKind.PINTEREST_OTHER
        else -> LinkKind.OTHER_URL
    }
}

/** Type média déterminable d'une adresse, ou "" si on ne peut pas savoir. */
fun mediaTypeOfUrl(url: String): String = when (classifyUrl(url)) {
    LinkKind.GIF_URL -> "gif"
    LinkKind.VIDEO_URL -> "video"
    LinkKind.PINTEREST_IMAGE, LinkKind.IMAGE_URL -> "image"
    else -> ""
}

/**
 * Titre seulement quand l'adresse le porte vraiment (slug d'épingle ou nom de
 * fichier image). Sinon "" : on n'invente pas de titre.
 */
fun titleFromUrl(url: String): String {
    val path = pathOf(url)
    if (path.contains("/pin/")) {
        val slug = path.substringAfter("/pin/").substringBefore('/')
        val words = slug.substringBefore("--")
        if (words.contains('-') && words.any { it.isLetter() }) {
            return words.replace('-', ' ').trim()
                .replaceFirstChar { it.uppercase() }
        }
        return ""
    }
    val file = path.substringAfterLast('/')
    if (file.contains('.') && extensionOf(url) in
        listOf("jpg", "jpeg", "png", "webp", "bmp")) {
        val base = file.substringBeforeLast('.').replace('-', ' ').replace('_', ' ').trim()
        // Un nom purement technique (hash, chiffres) n'est pas un titre.
        if (base.any { it.isLetter() } && base.length in 3..80 &&
            base.count { it.isDigit() } < base.length / 2) return base
    }
    return ""
}

// ---------- Petit lecteur JSON pur (testable, sans Android) ----------

class JsonParseException(message: String) : Exception(message)

fun parseJson(text: String): Any? {
    val p = JsonParser(text)
    val value = p.parseValue()
    p.skipWhitespace()
    if (!p.atEnd()) throw JsonParseException("contenu en trop après le JSON")
    return value
}

private class JsonParser(private val text: String) {
    private var i = 0
    fun atEnd(): Boolean = i >= text.length
    fun skipWhitespace() { while (i < text.length && text[i].isWhitespace()) i++ }
    private fun peek(): Char {
        skipWhitespace()
        if (i >= text.length) throw JsonParseException("fin inattendue")
        return text[i]
    }
    fun parseValue(): Any? = when (peek()) {
        '{' -> parseObject()
        '[' -> parseArray()
        '"' -> parseString()
        't' -> { expect("true"); true }
        'f' -> { expect("false"); false }
        'n' -> { expect("null"); null }
        else -> parseNumber()
    }
    private fun expect(word: String) {
        if (!text.startsWith(word, i)) throw JsonParseException("valeur illisible")
        i += word.length
    }
    private fun parseObject(): Map<String, Any?> {
        i++; val map = LinkedHashMap<String, Any?>()
        if (peek() == '}') { i++; return map }
        while (true) {
            val key = parseString()
            if (peek() != ':') throw JsonParseException("« : » attendu")
            i++; map[key] = parseValue()
            when (peek()) {
                ',' -> i++
                '}' -> { i++; return map }
                else -> throw JsonParseException("« , » ou « } » attendu")
            }
        }
    }
    private fun parseArray(): List<Any?> {
        i++; val list = mutableListOf<Any?>()
        if (peek() == ']') { i++; return list }
        while (true) {
            list.add(parseValue())
            when (peek()) {
                ',' -> i++
                ']' -> { i++; return list }
                else -> throw JsonParseException("« , » ou « ] » attendu")
            }
        }
    }
    private fun parseString(): String {
        if (peek() != '"') throw JsonParseException("chaîne attendue")
        i++; val sb = StringBuilder()
        while (i < text.length) {
            val c = text[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= text.length) break
                    when (val e = text[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 <= text.length) {
                                sb.append(text.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: '?')
                                i += 4
                            }
                        }
                        else -> sb.append(e)
                    }
                }
                else -> sb.append(c)
            }
        }
        throw JsonParseException("chaîne non fermée")
    }
    private fun parseNumber(): Double {
        val start = i
        while (i < text.length && text[i] in "-+0123456789.eE") i++
        return text.substring(start, i).toDoubleOrNull()
            ?: throw JsonParseException("nombre illisible")
    }
}

private fun Any?.asString(): String = when (this) {
    is String -> trim()
    is Double -> if (this == toLong().toDouble()) toLong().toString() else toString()
    else -> ""
}

private fun Map<String, Any?>.firstString(vararg keys: String): String {
    for (key in keys) {
        val v = this[key].asString()
        if (v.isNotBlank()) return v
    }
    return ""
}

/** Normalise un type déclaré ou déduit des adresses ; "" si indéterminable. */
fun normalizeMediaType(declared: String, mediaUrl: String, sourceUrl: String): String {
    val d = declared.lowercase().trim()
    return when {
        d in listOf("image", "photo", "picture", "img") || d.startsWith("image/") &&
            d != "image/gif" -> "image"
        d in listOf("video", "vidéo", "movie") || d.startsWith("video/") -> "video"
        d == "gif" || d == "image/gif" -> "gif"
        else -> mediaTypeOfUrl(mediaUrl).ifBlank { mediaTypeOfUrl(sourceUrl) }
    }
}

private fun exchangeFromMap(o: Map<String, Any?>, inheritedBoard: String = "",
                            inheritedCategory: String = ""): ExchangeItem? {
    val sourceUrl = o.firstString("sourceUrl", "pinUrl", "url", "link", "href", "permalink")
    val mediaUrl = o.firstString("mediaUrl", "imageUrl", "image", "img", "src",
        "videoUrl", "gifUrl", "originalUrl")
    if (sourceUrl.isBlank() && mediaUrl.isBlank()) return null
    val declared = o.firstString("type", "mediaType", "kind", "mime", "mimeType")
    val type = normalizeMediaType(declared, mediaUrl, sourceUrl)
    return ExchangeItem(
        // Type indéterminable mais lien Pinterest : rangé comme image-lien,
        // jamais téléchargé ; l'utilisateur voit le lien et peut l'ouvrir.
        type = type.ifBlank { "image" },
        title = o.firstString("title", "name", "caption", "alt", "altText"),
        description = o.firstString("description", "desc", "note", "text"),
        category = o.firstString("category", "categoryName", "section")
            .ifBlank { inheritedCategory },
        board = o.firstString("board", "boardName", "collection", "tableau")
            .ifBlank { inheritedBoard },
        sourceUrl = sourceUrl,
        mediaUrl = mediaUrl
    )
}

/**
 * Fichier d'échange commun :
 * {"format":"leaf-pinterest-exchange","version":1,"items":[{...}]}
 * Retourne null si ce n'est pas ce format.
 */
fun parseExchange(text: String): List<ExchangeItem>? {
    val root = try { parseJson(text) } catch (_: Exception) { return null }
    val map = root as? Map<*, *> ?: return null
    @Suppress("UNCHECKED_CAST")
    val obj = map as Map<String, Any?>
    if (obj["format"].asString() != "leaf-pinterest-exchange") return null
    val items = obj["items"] as? List<*> ?: return emptyList()
    return items.mapNotNull { entry ->
        @Suppress("UNCHECKED_CAST")
        (entry as? Map<String, Any?>)?.let { exchangeFromMap(it) }
    }
}

/**
 * JSON LeafPinterestRecovery (et variantes) : on retrouve les épingles où
 * qu'elles soient (tableaux imbriqués, tableaux avec leurs épingles),
 * en gardant titre/description/tableau quand la source les donne.
 */
fun extractRecoveryItems(text: String): List<ExchangeItem> {
    val root = try { parseJson(text) } catch (_: Exception) { return emptyList() }
    val found = mutableListOf<ExchangeItem>()
    fun walk(node: Any?, board: String, category: String) {
        when (node) {
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val obj = node as Map<String, Any?>
                val ownBoard = obj.firstString("board", "boardName", "collection", "tableau")
                    .ifBlank {
                        // Un objet « tableau » porte son nom et ses épingles.
                        if (obj.keys.any { it in listOf("pins", "items", "elements") })
                            obj.firstString("name", "title") else ""
                    }.ifBlank { board }
                val ownCategory = obj.firstString("category", "categoryName", "section")
                    .ifBlank { category }
                exchangeFromMap(obj, ownBoard, ownCategory)?.let { found.add(it) }
                obj.values.forEach { walk(it, ownBoard, ownCategory) }
            }
            is List<*> -> node.forEach { walk(it, board, category) }
        }
    }
    walk(root, "", "")
    return found.distinctBy { it.sourceUrl + "|" + it.mediaUrl + "|" + it.title }
}

/** Sépare ce que LeafMeme garde (images) de ce qui va dans LeafGIF (vidéo/GIF). */
fun splitExchange(items: List<ExchangeItem>): Pair<List<ExchangeItem>, List<ExchangeItem>> =
    items.partition { it.isImage }

private fun jsonEscape(s: String): String = buildString {
    for (c in s) when (c) {
        '"' -> append("\\\""); '\\' -> append("\\\\")
        '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
        else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
    }
}

/** Écrit le fichier d'échange commun, métadonnées conservées telles quelles. */
fun buildExchangeJson(items: List<ExchangeItem>): String {
    val sb = StringBuilder()
    sb.append("{\n  \"format\": \"leaf-pinterest-exchange\",\n  \"version\": 1,\n  \"items\": [")
    items.forEachIndexed { index, item ->
        if (index > 0) sb.append(",")
        sb.append("\n    {")
        sb.append("\"type\": \"${jsonEscape(item.type)}\", ")
        sb.append("\"title\": \"${jsonEscape(item.title)}\", ")
        sb.append("\"description\": \"${jsonEscape(item.description)}\", ")
        sb.append("\"category\": \"${jsonEscape(item.category)}\", ")
        sb.append("\"board\": \"${jsonEscape(item.board)}\", ")
        sb.append("\"sourceUrl\": \"${jsonEscape(item.sourceUrl)}\", ")
        sb.append("\"mediaUrl\": \"${jsonEscape(item.mediaUrl)}\"}")
    }
    if (items.isNotEmpty()) sb.append("\n  ")
    sb.append("]\n}\n")
    return sb.toString()
}
