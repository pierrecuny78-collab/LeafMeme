package com.leafvibe.leafmeme

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

// Journal de crash + écran d'erreur : voir CrashGuard.kt (installé dès l'Application).

// ---------- Stockage + migration sans perte depuis la 0.1.0 ----------
// Ancien format : SharedPreferences "leafmeme", clé "memes" =
// [{"topic":"Catégorie • sujet","top":"...","bottom":"..."}].
// La clé "memes" n'est jamais effacée ni modifiée : elle reste récupérable.
private class LibraryStore(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("leafmeme", Context.MODE_PRIVATE)

    private fun defaultCategories(): List<MemeCategory> = listOf(
        MemeCategory("humour", "Humour", MemePalettes.swatches[0].toArgb()),
        MemeCategory("animaux", "Animaux", MemePalettes.swatches[2].toArgb()),
        MemeCategory("jeux-video", "Jeux vidéo", MemePalettes.swatches[8].toArgb()),
        MemeCategory("actualite", "Actualité", MemePalettes.swatches[3].toArgb()),
        MemeCategory("reaction", "Réaction", MemePalettes.swatches[1].toArgb())
    )

    fun loadAll(): Pair<List<MemeItem>, List<MemeCategory>> {
        val v2 = prefs.getString("library_v2", null)
        if (v2 != null) {
            val items = try {
                val a = JSONArray(v2)
                (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    MemeItem(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        name = o.optString("name").ifBlank { "Sans titre" },
                        uri = o.optString("uri"),
                        mime = o.optString("mime").ifBlank { "image/jpeg" },
                        categoryId = o.optString("categoryId").ifBlank { null },
                        favorite = o.optBoolean("favorite"),
                        addedAt = o.optLong("addedAt"),
                        manualOrder = o.optInt("manualOrder", i),
                        trashed = o.optBoolean("trashed"),
                        tags = o.optString("tags"),
                        localPath = o.optString("localPath").ifBlank { null },
                        topText = o.optString("topText"),
                        bottomText = o.optString("bottomText"),
                        ideaOnly = o.optBoolean("ideaOnly"),
                        hash = o.optString("hash"),
                        note = o.optString("note"),
                        lastViewedAt = o.optLong("lastViewedAt"),
                        viewCount = o.optInt("viewCount"),
                        shareCount = o.optInt("shareCount"),
                        description = o.optString("description"),
                        board = o.optString("board"),
                        sourceUrl = o.optString("sourceUrl"),
                        mediaUrl = o.optString("mediaUrl"),
                        sourceKind = o.optString("sourceKind"),
                        width = o.optInt("width"), height = o.optInt("height")
                    )
                }
            } catch (_: Exception) { emptyList() }
            return items to loadCategories()
        }
        // Migration 0.1.0 : idées texte seulement.
        val categories = defaultCategories().toMutableList()
        val idByName = categories.associate { it.name.lowercase() to it.id }.toMutableMap()
        val old = prefs.getString("memes", null)
        val migrated = mutableListOf<MemeItem>()
        if (old != null) try {
            val a = JSONArray(old)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val (catName, subject) = parseLegacyTopic(o.optString("topic"))
                var categoryId: String? = null
                if (catName != null) {
                    categoryId = idByName[catName.lowercase()] ?: run {
                        val cat = MemeCategory(
                            UUID.randomUUID().toString(), catName,
                            MemePalettes.swatches[categories.size % MemePalettes.swatches.size].toArgb())
                        categories.add(cat); idByName[catName.lowercase()] = cat.id; cat.id
                    }
                }
                migrated.add(MemeItem(
                    id = UUID.randomUUID().toString(),
                    name = subject.ifBlank { "Idée sans titre" },
                    categoryId = categoryId,
                    addedAt = System.currentTimeMillis() - i,
                    manualOrder = i,
                    topText = o.optString("top"),
                    bottomText = o.optString("bottom"),
                    ideaOnly = true
                ))
            }
        } catch (_: Exception) { /* ancienne clé conservée intacte quoi qu'il arrive */ }
        saveCategories(categories)
        if (migrated.isNotEmpty()) saveItems(migrated)
        return migrated to categories
    }

    private fun loadCategories(): List<MemeCategory> {
        val raw = prefs.getString("categories_v2", null) ?: return defaultCategories()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                MemeCategory(o.optString("id"), o.optString("name"), o.optInt("colorArgb"),
                    o.optString("parentId").ifBlank { null })
            }.filter { it.id.isNotBlank() && it.name.isNotBlank() }
                .ifEmpty { defaultCategories() }
        } catch (_: Exception) { defaultCategories() }
    }

    fun saveItems(items: List<MemeItem>) {
        val a = JSONArray()
        items.forEach { item ->
            a.put(JSONObject()
                .put("id", item.id).put("name", item.name).put("uri", item.uri)
                .put("mime", item.mime).put("categoryId", item.categoryId ?: "")
                .put("favorite", item.favorite).put("addedAt", item.addedAt)
                .put("manualOrder", item.manualOrder).put("trashed", item.trashed)
                .put("tags", item.tags).put("localPath", item.localPath ?: "")
                .put("topText", item.topText).put("bottomText", item.bottomText)
                .put("ideaOnly", item.ideaOnly).put("hash", item.hash)
                .put("note", item.note).put("lastViewedAt", item.lastViewedAt)
                .put("viewCount", item.viewCount).put("shareCount", item.shareCount)
                .put("description", item.description).put("board", item.board)
                .put("sourceUrl", item.sourceUrl).put("mediaUrl", item.mediaUrl)
                .put("sourceKind", item.sourceKind)
                .put("width", item.width).put("height", item.height))
        }
        prefs.edit().putString("library_v2", a.toString()).apply()
    }

    fun saveCategories(categories: List<MemeCategory>) {
        val a = JSONArray()
        categories.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name)
                .put("colorArgb", it.colorArgb).put("parentId", it.parentId ?: ""))
        }
        prefs.edit().putString("categories_v2", a.toString()).apply()
    }

    // Vidéos/GIF reçus : mis de côté pour LeafGIF, jamais perdus en silence.
    fun loadPending(): List<ExchangeItem> =
        prefs.getString("pending_leafgif_v1", null)?.let { parseExchange(it) } ?: emptyList()

    fun savePending(list: List<ExchangeItem>) {
        prefs.edit().putString("pending_leafgif_v1", buildExchangeJson(list)).apply()
    }
}

private fun displayNameOf(ctx: Context, uri: Uri): String {
    var name: String? = null
    try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) name = c.getString(0) }
    } catch (_: Exception) {}
    return cleanDisplayName(name ?: uri.lastPathSegment)
}

private fun shareUriOf(ctx: Context, item: MemeItem): Uri {
    val local = item.localPath?.let { File(it) }
    return if (local != null && local.exists()) {
        try { FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", local) }
        catch (_: Exception) { Uri.parse(item.uri) }
    } else Uri.parse(item.uri)
}

private fun shareItem(ctx: Context, item: MemeItem) {
    try {
        if (item.linkOnly) {
            ctx.startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT,
                        item.sourceUrl.ifBlank { item.mediaUrl }), "Partager le lien"))
        } else if (item.ideaOnly) {
            val text = listOf(item.topText, item.bottomText)
                .filter { it.isNotBlank() }.joinToString("\n")
                .ifBlank { item.name }
            ctx.startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), "Partager l'idée"))
        } else {
            ctx.startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(item.mime)
                    .putExtra(Intent.EXTRA_STREAM, shareUriOf(ctx, item))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Partager le mème"))
        }
    } catch (_: Exception) {}
}

private fun openExternal(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Exception) {}
}

/** Métadonnées d'un import (partage Pinterest, échange…) : conservées, jamais inventées. */
private data class ImportMeta(
    val title: String = "", val description: String = "",
    val categoryId: String? = null, val board: String = "",
    val sourceUrl: String = "", val mediaUrl: String = "", val sourceKind: String = ""
)

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf<Intent?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incoming.value = intent
        setContent { LeafMemeApp(incoming.value) { incoming.value = null } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); incoming.value = intent
    }
}

// ---------- Miniatures réelles : décodage échantillonné, hors UI, cache ----------
private object ThumbCache {
    private val map = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>) = size > 48
    }
    @Synchronized fun get(key: String): Bitmap? = map[key]
    @Synchronized fun put(key: String, value: Bitmap) { map[key] = value }
}
private val decodeSemaphore = Semaphore(3)

private fun thumbCacheFile(ctx: Context, item: MemeItem, maxPx: Int): File {
    val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    val key = (item.uri + "|" + (item.localPath ?: "") + "|" + maxPx)
        .hashCode().toUInt().toString(16)
    return File(dir, "$key.jpg")
}

/** Cache disque borné : au plus ~300 miniatures, les plus anciennes partent. */
private fun pruneThumbCache(ctx: Context) {
    try {
        val files = File(ctx.cacheDir, "thumbs").listFiles()?.sortedBy { it.lastModified() }
            ?: return
        var total = files.sumOf { it.length() }
        var index = 0
        while ((files.size - index > 300 || total > 64L * 1024 * 1024) && index < files.size) {
            total -= files[index].length(); files[index].delete(); index++
        }
    } catch (_: Exception) {}
}

private fun decodeSampled(ctx: Context, item: MemeItem, maxPx: Int): Bitmap? = try {
    if (item.linkOnly) null else {
    val cacheFile = if (maxPx <= 720) thumbCacheFile(ctx, item, maxPx) else null
    val cached = cacheFile?.takeIf { it.exists() && it.length() > 0 }?.let {
        try { BitmapFactory.decodeFile(it.absolutePath) } catch (_: Exception) { null }
    }
    if (cached != null) cached else {
    val uri = shareUriOf(ctx, item)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts) }
    if (decoded != null && cacheFile != null) try {
        FileOutputStream(cacheFile).use {
            decoded.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        pruneThumbCache(ctx)
    } catch (_: Exception) {}
    decoded
    }
    }
} catch (_: Exception) { null } // élément fautif isolé : jamais de crash de la grille

@Composable
private fun MemeImage(item: MemeItem, modifier: Modifier, maxPx: Int = 360,
                      contentScale: ContentScale = ContentScale.Crop,
                      colorFilter: ColorFilter? = null,
                      onBitmapSize: (Int, Int) -> Unit = { _, _ -> }) {
    val ctx = LocalContext.current
    val cacheKey = item.id + "-" + maxPx
    var bitmap by remember(cacheKey) { mutableStateOf(ThumbCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            val decoded = decodeSemaphore.withPermit {
                withContext(Dispatchers.IO) { decodeSampled(ctx, item, maxPx) }
            }
            if (decoded != null) {
                ThumbCache.put(cacheKey, decoded); bitmap = decoded
                onBitmapSize(decoded.width, decoded.height)
            }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        val b = bitmap
        when {
            item.linkOnly -> Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(10.dp)) {
                Text(if (item.fromPinterest) "📌 Pinterest" else "Lien",
                    style = MaterialTheme.typography.titleMedium)
                if (item.board.isNotBlank())
                    Text(item.board, style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Lien classé, image non téléchargée",
                    style = MaterialTheme.typography.labelSmall)
            }
            b == null -> Text("Image", style = MaterialTheme.typography.labelLarge)
            else -> Image(b.asImageBitmap(), contentDescription = item.name,
                modifier = Modifier.fillMaxSize(), contentScale = contentScale,
                colorFilter = colorFilter)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun LeafMemeApp(incomingIntent: Intent?, onIncomingConsumed: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { LibraryStore(ctx) }
    val themeStore = remember { ThemeStore(ctx) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val initial = remember {
        try { store.loadAll() } catch (e: Exception) {
            loadError = e.message ?: e.javaClass.simpleName
            emptyList<MemeItem>() to emptyList<MemeCategory>()
        }
    }
    val itemsState = remember { mutableStateOf(initial.first) }
    val categoriesState = remember { mutableStateOf(initial.second) }
    val themeState = remember { mutableStateOf(themeStore.load()) }
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf<String?>(null) }
    var sort by remember { mutableStateOf(SortMode.MANUAL) }
    var status by remember { mutableStateOf("Ta bibliothèque d'images de mèmes, triée comme tu veux.") }
    var viewer by remember { mutableStateOf<MemeItem?>(null) }
    var optionsFor by remember { mutableStateOf<MemeItem?>(null) }
    var editingCategory by remember { mutableStateOf<MemeCategory?>(null) }
    var newCategory by remember { mutableStateOf(false) }
    var creatingOn by remember { mutableStateOf<MemeItem?>(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastTrashedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var viewerList by remember { mutableStateOf<List<MemeItem>>(emptyList()) }
    val pendingState = remember { mutableStateOf(store.loadPending()) }
    var slideshowList by remember { mutableStateOf<List<MemeItem>>(emptyList()) }
    var visibleCount by remember { mutableIntStateOf(120) }
    LaunchedEffect(query, scope, sort, tab) { visibleCount = 120 }
    val scopeIo = rememberCoroutineScope()

    fun persistItems(list: List<MemeItem>) {
        itemsState.value = list; store.saveItems(list)
        // Sauvegarde automatique locale de l'organisation (jamais les originaux).
        scopeIo.launch(Dispatchers.IO) {
            try {
                val catName = categoriesState.value.associate { it.id to it.name }
                val arr = JSONArray()
                list.filter { !it.trashed }.forEach { item ->
                    arr.put(JSONObject().put("name", item.name).put("uri", item.uri)
                        .put("categoryName", catName[item.categoryId] ?: "")
                        .put("favorite", item.favorite).put("tags", item.tags)
                        .put("note", item.note).put("topText", item.topText)
                        .put("bottomText", item.bottomText).put("ideaOnly", item.ideaOnly))
                }
                File(ctx.filesDir, "sauvegarde-auto.json").writeText(
                    JSONObject().put("app", "LeafMeme").put("items", arr).toString())
            } catch (_: Exception) {}
        }
    }
    fun updateItem(updated: MemeItem) =
        persistItems(itemsState.value.map { if (it.id == updated.id) updated else it })
    fun shareAndCount(item: MemeItem) {
        shareItem(ctx, item)
        updateItem(item.copy(shareCount = item.shareCount + 1))
    }
    fun openViewer(item: MemeItem, list: List<MemeItem>) {
        val viewed = item.copy(lastViewedAt = System.currentTimeMillis(),
            viewCount = item.viewCount + 1)
        updateItem(viewed); viewerList = list; viewer = viewed
    }
    fun trashWithUndo(ids: List<String>) {
        persistItems(itemsState.value.map {
            if (it.id in ids) it.copy(trashed = true) else it })
        lastTrashedIds = ids
        status = "${ids.size} élément(s) à la corbeille."
    }
    fun persistCategories(list: List<MemeCategory>) {
        categoriesState.value = list; store.saveCategories(list)
    }
    fun persistPending(list: List<ExchangeItem>) {
        pendingState.value = list; store.savePending(list)
    }
    /** Catégorie existante par nom, ou créée. Retourne son id. */
    fun ensureCategory(name: String): String? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        categoriesState.value.firstOrNull {
            normalizeSearch(it.name) == normalizeSearch(clean) }?.let { return it.id }
        val cat = MemeCategory(UUID.randomUUID().toString(), clean,
            MemePalettes.swatches[categoriesState.value.size % MemePalettes.swatches.size]
                .toArgb())
        persistCategories(categoriesState.value + cat)
        return cat.id
    }

    fun addImported(uri: Uri, copyInside: Boolean, meta: ImportMeta = ImportMeta()) {
        try {
            val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
            if (!isAcceptedImageMime(mime)) {
                status = if (mime == "image/gif" || mime.startsWith("video/"))
                    "C'est un GIF ou une vidéo : sa place est dans LeafGIF, pas LeafMeme."
                else "Ce fichier n'est pas une image fixe."
                return
            }
            if (!copyInside) try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            var finalUri = uri.toString(); var localPath: String? = null; var hash = ""
            if (copyInside) {
                val ext = when {
                    mime.contains("png") -> "png"; mime.contains("webp") -> "webp"
                    mime.contains("bmp") -> "bmp"; else -> "jpg"
                }
                val dir = File(ctx.filesDir, "imports").apply { mkdirs() }
                val file = File(dir, "${System.currentTimeMillis()}-${UUID.randomUUID()}.$ext")
                val digest = MessageDigest.getInstance("SHA-256")
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer); if (read < 0) break
                            digest.update(buffer, 0, read); out.write(buffer, 0, read)
                        }
                    }
                } ?: throw IllegalStateException("fichier illisible")
                hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (itemsState.value.any { it.hash == hash && hash.isNotEmpty() && !it.trashed }) {
                    file.delete(); status = "Déjà dans ta bibliothèque."; return
                }
                localPath = file.absolutePath; finalUri = Uri.fromFile(file).toString()
            }
            if (itemsState.value.any { it.uri == finalUri && !it.trashed }) {
                status = "Déjà dans ta bibliothèque."; return
            }
            var imgW = 0; var imgH = 0
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds) }
                imgW = bounds.outWidth.coerceAtLeast(0); imgH = bounds.outHeight.coerceAtLeast(0)
            } catch (_: Exception) {}
            val item = MemeItem(
                id = UUID.randomUUID().toString(),
                name = meta.title.ifBlank { displayNameOf(ctx, uri) },
                uri = finalUri, mime = mime,
                categoryId = meta.categoryId,
                addedAt = System.currentTimeMillis(),
                manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                localPath = localPath, hash = hash,
                description = meta.description, board = meta.board,
                sourceUrl = meta.sourceUrl, mediaUrl = meta.mediaUrl,
                sourceKind = meta.sourceKind.ifBlank { "local" },
                width = imgW, height = imgH
            )
            persistItems(listOf(item) + itemsState.value)
            status = "« ${item.name} » ajouté à ta bibliothèque."
        } catch (_: Exception) { status = "Impossible d'importer cette image." }
    }

    /**
     * Liens collés ou partagés (Pinterest surtout) : classés sans téléchargement.
     * Image déterminable ou épingle -> lien dans la bibliothèque (« Liens Pinterest »
     * si aucun tableau) ; vidéo/GIF -> mis de côté pour LeafGIF, signalés.
     */
    fun addLinkItems(urls: List<String>, title: String = "", description: String = "") {
        var added = 0; var duplicates = 0; var forLeafGif = 0
        val merged = itemsState.value.toMutableList()
        val pending = pendingState.value.toMutableList()
        for (url in urls) {
            val kind = classifyUrl(url)
            val mediaType = mediaTypeOfUrl(url)
            if (mediaType == "video" || mediaType == "gif") {
                if (pending.any { it.mediaUrl == url || it.sourceUrl == url }) duplicates++
                else {
                    pending.add(ExchangeItem(type = mediaType, title = title,
                        description = description,
                        sourceUrl = if (isPinterestUrl(url)) url else "",
                        mediaUrl = url))
                    forLeafGif++
                }
                continue
            }
            if (merged.any { !it.trashed && (it.sourceUrl == url || it.mediaUrl == url) }) {
                duplicates++; continue
            }
            val pinterest = isPinterestUrl(url)
            val isMedia = kind == LinkKind.PINTEREST_IMAGE || kind == LinkKind.IMAGE_URL
            merged.add(0, MemeItem(
                id = UUID.randomUUID().toString(),
                name = title.ifBlank { titleFromUrl(url) }
                    .ifBlank { if (pinterest) "Lien Pinterest" else "Lien image" },
                uri = "",
                categoryId = ensureCategory(if (pinterest) "Liens Pinterest" else "Liens"),
                addedAt = System.currentTimeMillis(),
                manualOrder = (merged.minOfOrNull { it.manualOrder } ?: 0) - 1,
                description = description,
                sourceUrl = if (isMedia) "" else url,
                mediaUrl = if (isMedia) url else "",
                sourceKind = if (pinterest) "pinterest-link" else "link"
            ))
            added++
        }
        if (added > 0) persistItems(merged)
        if (forLeafGif > 0) persistPending(pending)
        status = buildString {
            if (added > 0) append("$added lien(s) classé(s) dans ta bibliothèque. ")
            if (forLeafGif > 0) append("$forLeafGif vidéo/GIF mis de côté pour LeafGIF " +
                "(onglet Pinterest) : rien n'est perdu. ")
            if (duplicates > 0) append("$duplicates déjà présent(s). ")
            if (isEmpty()) append("Aucun lien reconnu.")
        }.trim()
        if (added > 0) tab = 1
    }

    /**
     * Import échange / LeafPinterestRecovery : LeafMeme prend les images
     * (lien classé, aucun téléchargement), signale vidéos/GIF pour LeafGIF.
     */
    fun importExchangeItems(exchange: List<ExchangeItem>, origin: String) {
        val (images, others) = splitExchange(exchange)
        var added = 0; var duplicates = 0
        val merged = itemsState.value.toMutableList()
        for (entry in images) {
            val key = entry.sourceUrl.ifBlank { entry.mediaUrl }
            if (key.isNotBlank() && merged.any { !it.trashed &&
                    (it.sourceUrl == key || it.mediaUrl == key) }) { duplicates++; continue }
            val localUri = entry.mediaUrl.takeIf {
                it.startsWith("content://") || it.startsWith("file://") } ?: ""
            merged.add(MemeItem(
                id = UUID.randomUUID().toString(),
                name = entry.title.ifBlank { titleFromUrl(entry.mediaUrl) }
                    .ifBlank { titleFromUrl(entry.sourceUrl) }
                    .ifBlank { if (isPinterestUrl(entry.sourceUrl) ||
                        isPinterestUrl(entry.mediaUrl)) "Lien Pinterest" else "Image importée" },
                uri = localUri,
                categoryId = ensureCategory(entry.categoryOrBoard.ifBlank {
                    if (isPinterestUrl(entry.sourceUrl)) "Liens Pinterest" else "" }),
                addedAt = System.currentTimeMillis(),
                manualOrder = (merged.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                description = entry.description, board = entry.board,
                sourceUrl = entry.sourceUrl, mediaUrl = entry.mediaUrl,
                sourceKind = origin
            ))
            added++
        }
        if (added > 0) persistItems(merged)
        var pendingAdded = 0
        if (others.isNotEmpty()) {
            val pending = pendingState.value.toMutableList()
            for (entry in others) {
                if (pending.none { it.sourceUrl == entry.sourceUrl &&
                        it.mediaUrl == entry.mediaUrl }) {
                    pending.add(entry); pendingAdded++
                }
            }
            if (pendingAdded > 0) persistPending(pending)
        }
        status = buildString {
            append("$added image(s) classée(s) depuis $origin")
            if (duplicates > 0) append(", $duplicates déjà présente(s)")
            append(". ")
            if (others.isNotEmpty()) append("${others.size} vidéo(s)/GIF signalée(s) " +
                "pour LeafGIF dans l'onglet Pinterest ($pendingAdded nouvelle(s)) : " +
                "rien n'est perdu en silence.")
        }
        tab = 1
    }

    // Partage entrant : image (Pinterest ou autre), lien seul, ou texte seul.
    LaunchedEffect(incomingIntent) {
        val intent = incomingIntent ?: return@LaunchedEffect
        if (intent.action == Intent.ACTION_SEND ||
            intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val uris: List<Uri> = when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                else -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                    ?: emptyList()
            }
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            val sharedTitle = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ?: intent.getStringExtra(Intent.EXTRA_TITLE) ?: ""
            val urls = extractUrls(sharedText)
            val pinterestUrl = urls.firstOrNull { isPinterestUrl(it) }
            if (uris.isNotEmpty()) {
                uris.forEach { uri ->
                    addImported(uri, copyInside = true, meta = ImportMeta(
                        title = if (uris.size == 1) sharedTitle else "",
                        description = sharedText.takeIf { urls.isEmpty() } ?: "",
                        board = "",
                        sourceUrl = pinterestUrl ?: urls.firstOrNull() ?: "",
                        sourceKind = if (pinterestUrl != null) "pinterest-share" else "share"))
                }
                tab = 0
            } else if (urls.isNotEmpty()) {
                val description = urls.fold(sharedText) { acc, u -> acc.replace(u, "") }
                    .trim()
                addLinkItems(urls, title = sharedTitle, description = description)
            } else if (sharedText.isNotBlank()) {
                val idea = MemeItem(
                    id = UUID.randomUUID().toString(),
                    name = sharedTitle.ifBlank { sharedText.lineSequence().first().take(80) },
                    addedAt = System.currentTimeMillis(),
                    manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                    topText = sharedText, ideaOnly = true)
                persistItems(listOf(idea) + itemsState.value)
                status = "Texte partagé rangé dans tes idées."
                tab = 2
            }
        }
        onIncomingConsumed()
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { addImported(it, copyInside = false) }
    }
    var pendingExport by remember { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val content = pendingExport; pendingExport = null
        if (uri != null && content != null) try {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
            status = "Export enregistré."
        } catch (_: Exception) { status = "Export impossible." }
    }
    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) try {
            val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
            val exchange = parseExchange(text)
            if (exchange != null) {
                importExchangeItems(exchange, "le fichier d'échange Leaf")
                return@rememberLauncherForActivityResult
            }
            val isOrganisation = try {
                JSONObject(text).optString("app") == "LeafMeme"
            } catch (_: Exception) { false }
            if (!isOrganisation) {
                val recovery = extractRecoveryItems(text)
                if (recovery.isNotEmpty()) {
                    importExchangeItems(recovery, "LeafPinterestRecovery")
                    return@rememberLauncherForActivityResult
                }
            }
            val root = JSONObject(text)
            val cats = root.optJSONArray("categories") ?: JSONArray()
            val mergedCats = categoriesState.value.toMutableList()
            val idByName = mergedCats.associate { it.name.lowercase() to it.id }.toMutableMap()
            for (i in 0 until cats.length()) {
                val o = cats.optJSONObject(i) ?: continue
                val name = o.optString("name"); if (name.isBlank()) continue
                if (name.lowercase() !in idByName) {
                    val cat = MemeCategory(UUID.randomUUID().toString(), name, o.optInt("colorArgb"))
                    mergedCats.add(cat); idByName[name.lowercase()] = cat.id
                }
            }
            // Sous-catégories : deuxième passage, quand tous les noms existent.
            for (i in 0 until cats.length()) {
                val o = cats.optJSONObject(i) ?: continue
                val parentName = o.optString("parentName")
                if (parentName.isBlank()) continue
                val childId = idByName[o.optString("name").lowercase()] ?: continue
                val parentId = idByName[parentName.lowercase()] ?: continue
                val idx = mergedCats.indexOfFirst { it.id == childId }
                if (idx >= 0 && childId != parentId)
                    mergedCats[idx] = mergedCats[idx].copy(parentId = parentId)
            }
            persistCategories(mergedCats)
            val arr = root.optJSONArray("items") ?: JSONArray()
            var added = 0
            val merged = itemsState.value.toMutableList()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val idea = o.optBoolean("ideaOnly")
                val itemUri = o.optString("uri")
                if (!idea && itemUri.isBlank()) continue
                if (itemUri.isNotBlank() && merged.any { it.uri == itemUri }) continue
                if (idea && merged.any {
                        it.ideaOnly && it.name == o.optString("name") &&
                            it.topText == o.optString("topText") }) continue
                merged.add(MemeItem(
                    id = UUID.randomUUID().toString(),
                    name = o.optString("name").ifBlank { "Sans titre" },
                    uri = itemUri, mime = o.optString("mime").ifBlank { "image/jpeg" },
                    categoryId = idByName[o.optString("categoryName").lowercase()],
                    favorite = o.optBoolean("favorite"),
                    addedAt = o.optLong("addedAt", System.currentTimeMillis()),
                    manualOrder = merged.size, tags = o.optString("tags"),
                    topText = o.optString("topText"), bottomText = o.optString("bottomText"),
                    ideaOnly = idea, note = o.optString("note"),
                    description = o.optString("description"), board = o.optString("board"),
                    sourceUrl = o.optString("sourceUrl"), mediaUrl = o.optString("mediaUrl"),
                    sourceKind = o.optString("sourceKind"),
                    width = o.optInt("width"), height = o.optInt("height")))
                added++
            }
            persistItems(merged)
            root.optJSONObject("theme")?.let { th ->
                val restored = themeState.value.copy(
                    paletteId = MemePalettes.byId(th.optString("paletteId")).id,
                    mode = ThemeMode.entries.firstOrNull { it.name == th.optString("mode") }
                        ?: ThemeMode.AUTO,
                    accentArgb = if (th.isNull("accentArgb")) null else th.optInt("accentArgb"),
                    gridCellDp = th.optInt("gridCellDp", 120),
                    layoutMode = th.optString("layoutMode").ifBlank { "mosaic" },
                    showTitles = th.optBoolean("showTitles", true),
                    textScale = th.optDouble("textScale", 1.0).toFloat(),
                    calmMode = th.optBoolean("calmMode"),
                    loadingText = th.optString("loadingText")
                        .ifBlank { themeState.value.loadingText })
                themeState.value = restored; themeStore.save(restored)
            }
            status = "Organisation importée : $added élément(s) ajouté(s), aucun doublon."
        } catch (_: Exception) { status = "Import impossible : fichier illisible." }
    }

    fun exportOrganisation() {
        val catName = categoriesState.value.associate { it.id to it.name }
        val root = JSONObject().put("app", "LeafMeme").put("version", 2)
        val cats = JSONArray()
        categoriesState.value.forEach {
            cats.put(JSONObject().put("name", it.name).put("colorArgb", it.colorArgb)
                .put("parentName",
                    categoriesState.value.firstOrNull { p -> p.id == it.parentId }?.name ?: ""))
        }
        val arr = JSONArray()
        itemsState.value.filter { !it.trashed }.forEach { item ->
            arr.put(JSONObject().put("name", item.name).put("uri", item.uri)
                .put("mime", item.mime).put("categoryName", catName[item.categoryId] ?: "")
                .put("favorite", item.favorite).put("addedAt", item.addedAt)
                .put("tags", item.tags).put("topText", item.topText)
                .put("bottomText", item.bottomText).put("ideaOnly", item.ideaOnly)
                .put("note", item.note).put("favorite", item.favorite)
                .put("description", item.description).put("board", item.board)
                .put("sourceUrl", item.sourceUrl).put("mediaUrl", item.mediaUrl)
                .put("sourceKind", item.sourceKind)
                .put("width", item.width).put("height", item.height))
        }
        val th = themeState.value
        root.put("theme", JSONObject().put("paletteId", th.paletteId)
            .put("mode", th.mode.name).put("accentArgb", th.accentArgb ?: JSONObject.NULL)
            .put("gridCellDp", th.gridCellDp).put("layoutMode", th.layoutMode)
            .put("showTitles", th.showTitles).put("textScale", th.textScale.toDouble())
            .put("calmMode", th.calmMode).put("loadingText", th.loadingText))
        pendingExport = root.put("categories", cats).put("items", arr).toString(2)
        exporter.launch("leafmeme-organisation.json")
    }

    fun exportExchange() {
        val catName = categoriesState.value.associate { it.id to it.name }
        val images = itemsState.value.filter { !it.trashed && !it.ideaOnly }.map { item ->
            ExchangeItem(type = "image", title = item.name,
                description = item.description,
                category = catName[item.categoryId] ?: "", board = item.board,
                sourceUrl = item.sourceUrl,
                mediaUrl = item.mediaUrl.ifBlank {
                    item.uri.takeIf { it.startsWith("http") } ?: "" })
        }
        pendingExport = buildExchangeJson(images + pendingState.value)
        exporter.launch("leaf-pinterest-exchange.json")
        status = "Échange Leaf exporté : ${images.size} image(s)" +
            if (pendingState.value.isNotEmpty())
                " + ${pendingState.value.size} vidéo(s)/GIF pour LeafGIF." else "."
    }

    fun setWallpaper(item: MemeItem) {
        scopeIo.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val bitmap = decodeSampled(ctx, item, 1600) ?: return@withContext false
                    WallpaperManager.getInstance(ctx).setBitmap(bitmap)
                    true
                } catch (_: Exception) { false }
            }
            status = if (ok) "« ${item.name} » est ton nouveau fond d'écran."
                     else "Fond d'écran impossible avec cette image."
        }
    }

    fun createCaptioned(source: MemeItem, edit: MemeEdit) {
        scopeIo.launch {
            val created = withContext(Dispatchers.IO) {
                try {
                    val base = decodeSampled(ctx, source, 1600) ?: return@withContext null
                    val crop = centerCrop(base.width, base.height, edit.cropRatio)
                    val out = Bitmap.createBitmap(crop.width, crop.height,
                        Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(out)
                    val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix(
                            colorMatrixValues(edit.brightness, edit.contrast, edit.grayscale)))
                    }
                    canvas.drawBitmap(base,
                        Rect(crop.left, crop.top, crop.left + crop.width,
                            crop.top + crop.height),
                        Rect(0, 0, crop.width, crop.height), filterPaint)
                    val size = out.width * edit.textSizeRatio
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = edit.textColorArgb; textSize = size
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                    }
                    val stroke = Paint(fill).apply {
                        style = Paint.Style.STROKE; strokeWidth = size * edit.strokeRatio
                        color = if (edit.textColorArgb == Color.Black.toArgb())
                            Color.White.toArgb() else Color.Black.toArgb()
                    }
                    fun drawCaption(text: String, y: Float) {
                        if (text.isBlank()) return
                        val lines = wrapCaption(text.uppercase(), fill, out.width * 0.92f)
                        lines.forEachIndexed { i, line ->
                            val ly = y + i * size * 1.1f
                            canvas.drawText(line, out.width / 2f, ly, stroke)
                            canvas.drawText(line, out.width / 2f, ly, fill)
                        }
                    }
                    drawCaption(edit.topText, size * 1.1f)
                    val bottomLines = if (edit.bottomText.isBlank()) 0
                        else wrapCaption(edit.bottomText.uppercase(), fill,
                            out.width * 0.92f).size
                    drawCaption(edit.bottomText,
                        out.height - size * 0.4f - (bottomLines - 1) * size * 1.1f)
                    if (edit.sticker.isNotBlank()) {
                        drawSticker(canvas, edit.sticker, edit.stickerPosition,
                            out.width * edit.stickerSizeRatio, edit.textColorArgb)
                    }
                    val dir = File(ctx.filesDir, "imports").apply { mkdirs() }
                    val file = File(dir, "meme-${System.currentTimeMillis()}.png")
                    FileOutputStream(file).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    MemeItem(
                        id = UUID.randomUUID().toString(),
                        name = source.name + " (créé)",
                        uri = Uri.fromFile(file).toString(), mime = "image/png",
                        categoryId = source.categoryId,
                        addedAt = System.currentTimeMillis(),
                        manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                        localPath = file.absolutePath,
                        topText = edit.topText, bottomText = edit.bottomText,
                        board = source.board, sourceKind = "local",
                        width = out.width, height = out.height)
                } catch (_: Exception) { null }
            }
            if (created != null) {
                persistItems(listOf(created) + itemsState.value)
                status = "Mème créé : « ${created.name} », en haut de ta bibliothèque."
                tab = 0
            } else status = "Création impossible sur cette image."
        }
    }

    MaterialTheme(colorScheme = memeColorScheme(themeState.value)) {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(
          density.density, density.fontScale * themeState.value.textScale)) {
        if (loadError != null) {
            Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("LeafMeme n'a pas pu relire ta bibliothèque",
                        style = MaterialTheme.typography.titleLarge)
                    Text("Tes anciennes idées et tes fichiers d'origine n'ont pas été " +
                        "touchés. Détail : $loadError")
                    Button(onClick = { loadError = null }, Modifier.fillMaxWidth()) {
                        Text("Continuer quand même")
                    }
                }
            }
        } else Scaffold(
            topBar = { CenterAlignedTopAppBar(
                title = { Text("LeafMeme", fontWeight = FontWeight.Bold) }) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(tab == 0, { tab = 0 }, { Text("▦") },
                        label = { Text("Images") })
                    NavigationBarItem(tab == 1, { tab = 1 }, { Text("📌") },
                        label = { Text("Pinterest") })
                    NavigationBarItem(tab == 2, { tab = 2 }, { Text("✎") },
                        label = { Text("Idées") })
                    NavigationBarItem(tab == 3, { tab = 3 }, { Text("◈") },
                        label = { Text("Tableaux") })
                    NavigationBarItem(tab == 4, { tab = 4 }, { Text("⚙") },
                        label = { Text("Réglages") })
                }
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                when (tab) {
                    0 -> {
                        val visible = filterAndSort(itemsState.value, query, scope, sort,
                            categoryIds = scope?.takeIf {
                                it !in listOf("fav", "trash", "ideas", "recent",
                                    "pinterest", "links") && !it.startsWith("board:") }
                                ?.let { categoryWithChildren(categoriesState.value, it) },
                            categoryNameById = categoriesState.value
                                .associate { it.id to it.name })
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                                label = { Text("Rechercher : mot, fav:, cat:, tableau:, " +
                                    "tag:, source:pinterest, type:lien") },
                                singleLine = true)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item { FilterChip(scope == null, { scope = null }, { Text("Tous") }) }
                                item { FilterChip(scope == "fav", { scope = "fav" },
                                    { Text("★ Favoris") }) }
                                item { FilterChip(scope == "recent", { scope = "recent" },
                                    { Text("Récents") }) }
                                items(categoriesState.value, key = { it.id }) { cat ->
                                    FilterChip(scope == cat.id, { scope = cat.id }, {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(Modifier.size(10.dp).clip(CircleShape)
                                                .background(Color(cat.colorArgb)))
                                            Spacer(Modifier.width(6.dp)); Text(cat.name)
                                        }
                                    })
                                }
                                item { FilterChip(scope == "ideas", { scope = "ideas" },
                                    { Text("✎ Idées") }) }
                                item { FilterChip(scope == "pinterest",
                                    { scope = "pinterest" }, { Text("📌 Pinterest") }) }
                                item { FilterChip(scope == "links", { scope = "links" },
                                    { Text("Liens classés") }) }
                                item { FilterChip(scope == "trash", { scope = "trash" },
                                    { Text("Corbeille") }) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = {
                                    picker.launch(arrayOf("image/jpeg", "image/png",
                                        "image/webp", "image/bmp", "image/heic", "image/heif"))
                                }, Modifier.weight(1f)) { Text("Importer des images") }
                                var sortMenu by remember { mutableStateOf(false) }
                                Box {
                                    OutlinedButton(onClick = { sortMenu = true }) {
                                        Text("Trier : ${sort.label}")
                                    }
                                    DropdownMenu(sortMenu, { sortMenu = false }) {
                                        SortMode.entries.forEach { mode ->
                                            DropdownMenuItem({ Text(mode.label) },
                                                { sort = mode; sortMenu = false })
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(status, style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f))
                                if (lastTrashedIds.isNotEmpty()) {
                                    TextButton(onClick = {
                                        persistItems(itemsState.value.map {
                                            if (it.id in lastTrashedIds)
                                                it.copy(trashed = false) else it })
                                        lastTrashedIds = emptyList()
                                        status = "Restauré."
                                    }) { Text("Annuler") }
                                }
                                TextButton(onClick = {
                                    val pool = visible.filter { !it.linkOnly }
                                    if (pool.isEmpty()) status = "Aucune image à tirer au hasard."
                                    else openViewer(pool.random(), pool)
                                }) { Text("🎲 Aléatoire") }
                                TextButton(onClick = {
                                    val pool = visible.filter { !it.linkOnly }
                                    if (pool.isEmpty()) status = "Aucune image pour le diaporama."
                                    else slideshowList = pool
                                }) { Text("▶ Diaporama") }
                            }
                            val stats = computeStats(itemsState.value,
                                categoriesState.value.size, pendingState.value.size)
                            Text("${stats.images} image(s) • ${stats.links} lien(s) classé(s) • " +
                                "${stats.pinterest} Pinterest • ${stats.boards} tableau(x) • " +
                                "${stats.categories} catégorie(s) • ${stats.ideas} idée(s)" +
                                if (stats.pendingLeafGif > 0)
                                    " • ${stats.pendingLeafGif} pour LeafGIF" else "",
                                style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("Disposition", style = MaterialTheme.typography.labelLarge)
                                listOf("mosaic" to "Mosaïque", "grid" to "Grille",
                                    "list" to "Liste").forEach { (mode, label) ->
                                    FilterChip(themeState.value.layoutMode == mode, {
                                        val updated = themeState.value.copy(layoutMode = mode)
                                        themeState.value = updated; themeStore.save(updated)
                                    }, { Text(label) })
                                }
                            }
                            if (selectedIds.isNotEmpty()) {
                                val selected = itemsState.value.filter { it.id in selectedIds }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${selected.size} sélectionné(s) — appui long pour cocher/décocher",
                                        style = MaterialTheme.typography.titleSmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(onClick = {
                                            persistItems(itemsState.value.map {
                                                if (it.id in selectedIds)
                                                    it.copy(favorite = true) else it })
                                            selectedIds = emptySet()
                                        }) { Text("★ Favoris") }
                                        OutlinedButton(onClick = {
                                            if (selected.isNotEmpty()) {
                                                val uris = ArrayList(selected.filter { !it.ideaOnly }
                                                    .map { shareUriOf(ctx, it) })
                                                try {
                                                    ctx.startActivity(Intent.createChooser(
                                                        Intent(Intent.ACTION_SEND_MULTIPLE)
                                                            .setType("image/*")
                                                            .putParcelableArrayListExtra(
                                                                Intent.EXTRA_STREAM, uris)
                                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                                        "Partager la sélection"))
                                                } catch (_: Exception) {}
                                            }
                                        }) { Text("Partager") }
                                        OutlinedButton(onClick = {
                                            trashWithUndo(selectedIds.toList())
                                            selectedIds = emptySet()
                                        }) { Text("Corbeille") }
                                        TextButton(onClick = { selectedIds = emptySet() }) {
                                            Text("Tout décocher")
                                        }
                                    }
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        item {
                                            FilterChip(false, {
                                                persistItems(itemsState.value.map {
                                                    if (it.id in selectedIds)
                                                        it.copy(categoryId = null) else it })
                                                selectedIds = emptySet()
                                            }, { Text("→ Sans catégorie") })
                                        }
                                        items(categoriesState.value, key = { it.id }) { cat ->
                                            FilterChip(false, {
                                                persistItems(itemsState.value.map {
                                                    if (it.id in selectedIds)
                                                        it.copy(categoryId = cat.id) else it })
                                                selectedIds = emptySet()
                                                status = "Rangés dans « ${cat.name} »."
                                            }, { Text("→ ${cat.name}") })
                                        }
                                    }
                                }
                            }
                        }
                        if (visible.isEmpty()) {
                            Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                                Text("Rien ici pour l'instant.\nImporte une image de mème, " +
                                    "partage-en une vers LeafMeme depuis Pinterest ou une " +
                                    "autre application, ou colle un lien dans l'onglet Pinterest.",
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                        } else {
                            // Pagination : on n'affiche qu'un paquet à la fois,
                            // la grille reste fluide même avec des milliers d'éléments.
                            val page = visible.take(visibleCount)
                            val card: @Composable (MemeItem, Boolean) -> Unit = { item, mosaic ->
                                MemeCard(
                                    item = item,
                                    category = categoriesState.value
                                        .firstOrNull { it.id == item.categoryId },
                                    selected = item.id in selectedIds,
                                    mosaic = mosaic,
                                    showTitle = themeState.value.showTitles,
                                    onClick = {
                                        if (selectedIds.isNotEmpty()) {
                                            selectedIds = if (item.id in selectedIds)
                                                selectedIds - item.id else selectedIds + item.id
                                        } else if (item.ideaOnly || item.linkOnly)
                                            optionsFor = item
                                        else openViewer(item, visible.filter {
                                            !it.ideaOnly && !it.linkOnly })
                                    },
                                    onLongClick = {
                                        selectedIds = if (item.id in selectedIds)
                                            selectedIds - item.id else selectedIds + item.id
                                    },
                                    onFavorite = {
                                        updateItem(item.copy(favorite = !item.favorite)) },
                                    onShare = { shareAndCount(item) },
                                    onOptions = { optionsFor = item },
                                    onOpenSource = {
                                        openExternal(ctx, item.sourceUrl
                                            .ifBlank { item.mediaUrl }) }
                                )
                            }
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f)) {
                                    when (themeState.value.layoutMode) {
                                        "list" -> LazyColumn(
                                            contentPadding = PaddingValues(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.fillMaxSize()) {
                                            items(page, key = { it.id }) { item ->
                                                card(item, false)
                                            }
                                        }
                                        "grid" -> LazyVerticalGrid(
                                            columns = GridCells.Adaptive(
                                                themeState.value.gridCellDp.dp),
                                            contentPadding = PaddingValues(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.fillMaxSize()) {
                                            items(page, key = { it.id }) { item ->
                                                card(item, false)
                                            }
                                        }
                                        else -> LazyVerticalStaggeredGrid(
                                            columns = StaggeredGridCells.Adaptive(
                                                themeState.value.gridCellDp.dp),
                                            contentPadding = PaddingValues(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalItemSpacing = 10.dp,
                                            modifier = Modifier.fillMaxSize()) {
                                            staggeredItems(page, key = { it.id }) { item ->
                                                card(item, true)
                                            }
                                        }
                                    }
                                }
                                if (visible.size > visibleCount) {
                                    Button(onClick = { visibleCount += 120 },
                                        Modifier.fillMaxWidth().padding(12.dp)) {
                                        Text("Afficher plus (${visibleCount} / " +
                                            "${visible.size} affichés)")
                                    }
                                } else if (visible.size > 120) {
                                    Text("${visible.size} élément(s) affichés",
                                        Modifier.padding(12.dp),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    1 -> PinterestTab(
                        items = itemsState.value,
                        categories = categoriesState.value,
                        pending = pendingState.value,
                        status = status,
                        onAddLinks = { text ->
                            val urls = extractUrls(text)
                            if (urls.isEmpty()) status =
                                "Aucun lien reconnu dans ce texte."
                            else addLinkItems(urls)
                        },
                        onImportJson = {
                            importer.launch(arrayOf("application/json", "text/plain"))
                        },
                        onExportExchange = { exportExchange() },
                        onClearPending = {
                            persistPending(emptyList())
                            status = "Liste LeafGIF vidée (après envoi)."
                        },
                        onOpenLink = { item ->
                            openExternal(ctx, item.sourceUrl.ifBlank { item.mediaUrl })
                        },
                        onOptions = { optionsFor = it },
                        onSeeLinks = { scope = "pinterest"; tab = 0 }
                    )
                    2 -> IdeasTab(
                        items = filterAndSort(itemsState.value, query, "ideas", sort),
                        categories = categoriesState.value,
                        query = query, onQuery = { query = it },
                        onAdd = { name, top, bottom, categoryId ->
                            val item = MemeItem(
                                id = UUID.randomUUID().toString(), name = name,
                                categoryId = categoryId,
                                addedAt = System.currentTimeMillis(),
                                manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                                topText = top, bottomText = bottom, ideaOnly = true)
                            persistItems(listOf(item) + itemsState.value)
                            status = "Idée « $name » enregistrée."
                        },
                        onOptions = { optionsFor = it },
                        onShare = { shareAndCount(it) },
                        onFavorite = { updateItem(it.copy(favorite = !it.favorite)) }
                    )
                    3 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Mes tableaux et catégories",
                            style = MaterialTheme.typography.headlineSmall)
                        Text("Tableaux Pinterest et collections, puis catégories colorées. " +
                            "Ranger un mème ne déplace jamais le fichier d'origine.")
                        val boards = boardCounts(itemsState.value)
                        if (boards.isNotEmpty()) {
                            Text("Tableaux / collections",
                                style = MaterialTheme.typography.titleMedium)
                            boards.forEach { (board, count) ->
                                ElevatedCard(Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text("📌", Modifier.padding(end = 10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(board,
                                                style = MaterialTheme.typography.titleMedium)
                                            Text("$count élément(s)",
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                        TextButton(onClick = {
                                            scope = "board:$board"; tab = 0
                                        }) { Text("Voir") }
                                    }
                                }
                            }
                            Text("Catégories", style = MaterialTheme.typography.titleMedium)
                        }
                        Button(onClick = { newCategory = true }, Modifier.fillMaxWidth()) {
                            Text("Créer une catégorie")
                        }
                        categoriesState.value.forEach { cat ->
                            val count = itemsState.value.count {
                                it.categoryId in categoryWithChildren(categoriesState.value, cat.id) &&
                                    !it.trashed }
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(22.dp).clip(CircleShape)
                                        .background(Color(cat.colorArgb)))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text((if (cat.parentId != null) "↳ " else "") + cat.name,
                                            style = MaterialTheme.typography.titleMedium)
                                        val parent = categoriesState.value
                                            .firstOrNull { it.id == cat.parentId }
                                        Text("$count élément(s)" +
                                            (parent?.let { " • sous-catégorie de ${it.name}" } ?: ""),
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = { scope = cat.id; tab = 0 }) {
                                        Text("Voir")
                                    }
                                    TextButton(onClick = { editingCategory = cat }) {
                                        Text("Modifier")
                                    }
                                }
                            }
                        }
                    }
                    else -> SettingsTab(
                        theme = themeState.value,
                        onTheme = { themeState.value = it; themeStore.save(it) },
                        items = itemsState.value,
                        categories = categoriesState.value,
                        onTrashDuplicates = { ids ->
                            trashWithUndo(ids); tab = 0
                        },
                        onOpenRecent = { item ->
                            openViewer(item, itemsState.value.filter {
                                !it.trashed && !it.ideaOnly }); tab = 0
                        },
                        onExportOrg = { exportOrganisation() },
                        onImportOrg = {
                            importer.launch(arrayOf("application/json", "text/plain"))
                        },
                        pendingCount = pendingState.value.size,
                        onExportExchange = { exportExchange() }
                    )
                }
            }
        }

        viewer?.let { item ->
            ViewerDialog(item, categoriesState.value.firstOrNull { it.id == item.categoryId },
                onClose = { viewer = null },
                onShare = { shareAndCount(item) },
                onNavigate = { dir ->
                    val list = viewerList.ifEmpty { listOf(item) }
                    val idx = list.indexOfFirst { it.id == item.id }
                    val next = list.getOrNull(idx + dir)
                    if (next != null) openViewer(
                        itemsState.value.firstOrNull { it.id == next.id } ?: next, list)
                },
                onFavorite = {
                    val u = item.copy(favorite = !item.favorite); updateItem(u); viewer = u
                },
                onCreate = { creatingOn = item },
                onOptions = { optionsFor = item },
                onWallpaper = if (item.linkOnly) null else ({ setWallpaper(item) }),
                onOpenSource = {
                    openExternal(ctx, item.sourceUrl.ifBlank { item.mediaUrl }) })
        }
        if (slideshowList.isNotEmpty()) {
            SlideshowDialog(slideshowList, calmMode = themeState.value.calmMode,
                onClose = { slideshowList = emptyList() })
        }
        creatingOn?.let { item ->
            CaptionDialog(item, onClose = { creatingOn = null }) { edit ->
                creatingOn = null
                createCaptioned(item, edit)
            }
        }
        optionsFor?.let { item ->
            ItemOptionsDialog(
                item = item, categories = categoriesState.value,
                onClose = { optionsFor = null },
                onUpdate = {
                    if (it.trashed && !item.trashed) {
                        trashWithUndo(listOf(it.id))
                    } else updateItem(it)
                    optionsFor = null
                    if (viewer?.id == it.id) viewer = it
                },
                onMove = { dir ->
                    persistItems(moveInManualOrder(itemsState.value, item.id, dir))
                    optionsFor = null
                },
                onCreate = if (item.ideaOnly || item.linkOnly) null else ({ creatingOn = item; optionsFor = null }),
                onPermanentDelete = {
                    // Supprime seulement l'entrée LeafMeme et, le cas échéant, la copie
                    // interne créée par partage/création. L'original hors app est intact.
                    item.localPath?.let { path ->
                        val f = File(path)
                        if (f.parentFile?.name == "imports") try { f.delete() } catch (_: Exception) {}
                    }
                    persistItems(itemsState.value.filterNot { it.id == item.id })
                    optionsFor = null; if (viewer?.id == item.id) viewer = null
                    status = "Retiré de LeafMeme. Le fichier d'origine n'a pas été touché."
                }
            )
        }
        if (newCategory) CategoryDialog(null, categoriesState.value,
            onClose = { newCategory = false }) { name, color, parentId ->
            persistCategories(categoriesState.value +
                MemeCategory(UUID.randomUUID().toString(), name, color.toArgb(), parentId))
            newCategory = false
        }
        editingCategory?.let { cat ->
            CategoryDialog(cat, categoriesState.value, onClose = { editingCategory = null },
                onDelete = {
                    persistItems(itemsState.value.map {
                        if (it.categoryId == cat.id) it.copy(categoryId = null) else it })
                    persistCategories(categoriesState.value.filterNot { it.id == cat.id })
                    if (scope == cat.id) scope = null
                    editingCategory = null
                }) { name, color, parentId ->
                persistCategories(categoriesState.value.map {
                    if (it.id == cat.id) it.copy(name = name, colorArgb = color.toArgb(),
                        parentId = parentId) else it })
                editingCategory = null
            }
        }
      }
    }
}

/** Autocollant forme simple, dessiné sur la copie créée (jamais l'original). */
private fun drawSticker(canvas: Canvas, kind: String, position: String,
                        size: Float, colorArgb: Int) {
    val w = canvas.width.toFloat(); val h = canvas.height.toFloat()
    val margin = size * 0.7f
    val cx = when (position) {
        "haut-gauche", "bas-gauche" -> margin
        "centre" -> w / 2f
        else -> w - margin
    }
    val cy = when (position) {
        "haut-gauche", "haut-droite" -> margin
        "centre" -> h / 2f
        else -> h - margin
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorArgb; style = Paint.Style.FILL
    }
    val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.Black.toArgb(); style = Paint.Style.STROKE
        strokeWidth = size * 0.06f
    }
    val r = size / 2f
    val path = Path()
    when (kind) {
        "cercle" -> {
            canvas.drawCircle(cx, cy, r, paint); canvas.drawCircle(cx, cy, r, outline)
        }
        "etoile" -> {
            for (i in 0 until 10) {
                val angle = -Math.PI / 2 + i * Math.PI / 5
                val radius = if (i % 2 == 0) r else r * 0.45f
                val x = cx + (radius * kotlin.math.cos(angle)).toFloat()
                val y = cy + (radius * kotlin.math.sin(angle)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close(); canvas.drawPath(path, paint); canvas.drawPath(path, outline)
        }
        "coeur" -> {
            path.moveTo(cx, cy + r * 0.85f)
            path.cubicTo(cx - r * 1.3f, cy - r * 0.1f, cx - r * 0.6f, cy - r * 1.1f,
                cx, cy - r * 0.35f)
            path.cubicTo(cx + r * 0.6f, cy - r * 1.1f, cx + r * 1.3f, cy - r * 0.1f,
                cx, cy + r * 0.85f)
            path.close(); canvas.drawPath(path, paint); canvas.drawPath(path, outline)
        }
        "fleche" -> {
            path.moveTo(cx - r, cy - r * 0.35f); path.lineTo(cx + r * 0.25f, cy - r * 0.35f)
            path.lineTo(cx + r * 0.25f, cy - r * 0.85f); path.lineTo(cx + r, cy)
            path.lineTo(cx + r * 0.25f, cy + r * 0.85f); path.lineTo(cx + r * 0.25f, cy + r * 0.35f)
            path.lineTo(cx - r, cy + r * 0.35f); path.close()
            canvas.drawPath(path, paint); canvas.drawPath(path, outline)
        }
        "bulle" -> {
            val rect = RectF(cx - r, cy - r * 0.75f, cx + r, cy + r * 0.55f)
            canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, paint)
            canvas.drawRoundRect(rect, r * 0.35f, r * 0.35f, outline)
            path.moveTo(cx - r * 0.2f, cy + r * 0.5f)
            path.lineTo(cx - r * 0.55f, cy + r)
            path.lineTo(cx + r * 0.3f, cy + r * 0.5f); path.close()
            canvas.drawPath(path, paint); canvas.drawPath(path, outline)
        }
        "coche" -> {
            val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colorArgb; style = Paint.Style.STROKE
                strokeWidth = size * 0.16f; strokeCap = Paint.Cap.ROUND
            }
            path.moveTo(cx - r * 0.8f, cy); path.lineTo(cx - r * 0.2f, cy + r * 0.65f)
            path.lineTo(cx + r * 0.85f, cy - r * 0.7f)
            canvas.drawPath(path, check)
        }
    }
}

private fun wrapCaption(text: String, paint: Paint, maxWidth: Float): List<String> {
    val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    val lines = mutableListOf<String>(); var current = ""
    for (word in words) {
        val candidate = if (current.isEmpty()) word else "$current $word"
        if (paint.measureText(candidate) <= maxWidth || current.isEmpty()) current = candidate
        else { lines.add(current); current = word }
    }
    if (current.isNotEmpty()) lines.add(current)
    return lines
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MemeCard(item: MemeItem, category: MemeCategory?, selected: Boolean,
                     mosaic: Boolean, showTitle: Boolean,
                     onClick: () -> Unit, onLongClick: () -> Unit,
                     onFavorite: () -> Unit, onShare: () -> Unit,
                     onOptions: () -> Unit, onOpenSource: () -> Unit) {
    // Mosaïque type Pinterest : hauteur réelle de l'image quand elle est connue.
    var aspect by remember(item.id) {
        mutableFloatStateOf(
            if (item.width > 0 && item.height > 0)
                (item.width.toFloat() / item.height).coerceIn(0.45f, 2.2f)
            else if (item.linkOnly) 0.85f else 1f)
    }
    Card(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        if (item.ideaOnly) {
            Box(Modifier.fillMaxWidth().aspectRatio(if (mosaic) aspect else 1f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(10.dp), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(item.topText.ifBlank { "Idée" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (item.bottomText.isNotBlank())
                        Text(item.bottomText, style = MaterialTheme.typography.bodySmall,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        } else {
            MemeImage(item,
                Modifier.fillMaxWidth().aspectRatio(if (mosaic) aspect else 1f),
                onBitmapSize = { w, h ->
                    if (w > 0 && h > 0) aspect = (w.toFloat() / h).coerceIn(0.45f, 2.2f)
                })
        }
        if (showTitle) Column(Modifier.padding(8.dp)) {
            Text((if (selected) "☑ " else "") + item.name, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            if (item.description.isNotBlank())
                Text(item.description, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (category != null) {
                    Box(Modifier.size(8.dp).clip(CircleShape)
                        .background(Color(category.colorArgb)))
                    Spacer(Modifier.width(4.dp))
                    Text(item.board.ifBlank { category.name },
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                } else Spacer(Modifier.weight(1f))
                TextButton(onClick = onFavorite) { Text(if (item.favorite) "★" else "☆") }
                TextButton(onClick = onOptions) { Text("Options") }
            }
            if (item.linkOnly) {
                TextButton(onClick = onOpenSource) {
                    Text(if (item.fromPinterest) "Ouvrir dans Pinterest"
                         else "Ouvrir le lien")
                }
            } else {
                TextButton(onClick = onShare) { Text("Partager") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinterestTab(items: List<MemeItem>, categories: List<MemeCategory>,
                         pending: List<ExchangeItem>, status: String,
                         onAddLinks: (String) -> Unit, onImportJson: () -> Unit,
                         onExportExchange: () -> Unit, onClearPending: () -> Unit,
                         onOpenLink: (MemeItem) -> Unit,
                         onOptions: (MemeItem) -> Unit, onSeeLinks: () -> Unit) {
    val ctx = LocalContext.current
    var pasted by remember { mutableStateOf("") }
    var libraryBytes by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(items.size) {
        libraryBytes = withContext(Dispatchers.IO) {
            var total = 0L
            items.forEach { item ->
                item.localPath?.let { path ->
                    val f = File(path); if (f.exists()) total += f.length()
                }
            }
            total
        }
    }
    val stats = computeStats(items, categories.size, pending.size)
    val links = items.filter { !it.trashed && it.linkOnly }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pinterest, proprement", style = MaterialTheme.typography.headlineSmall)
        Text(status, style = MaterialTheme.typography.bodySmall)
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Comment ça marche", style = MaterialTheme.typography.titleMedium)
                Text("1. Dans Pinterest, touche Partager sur une épingle, puis LeafMeme : " +
                    "l'image partagée entre dans ta bibliothèque, avec son lien d'origine.\n" +
                    "2. Ou copie le lien d'une épingle et colle-le ci-dessous : il est " +
                    "classé dans « Liens Pinterest », sans téléchargement.\n" +
                    "3. Ou importe un fichier JSON LeafPinterestRecovery / échange Leaf.")
                Text("Limites honnêtes : LeafMeme ne se connecte pas à Pinterest, " +
                    "ne récupère pas tes tableaux tout seul et ne télécharge aucune " +
                    "image depuis Pinterest (pas de scraping). Un lien reste un lien, " +
                    "avec un bouton discret « Ouvrir dans Pinterest ». Titre, " +
                    "description et tableau ne sont gardés que si la source les donne.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        OutlinedTextField(pasted, { pasted = it }, Modifier.fillMaxWidth(),
            label = { Text("Coller un ou plusieurs liens Pinterest") }, minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val clipboard = ctx.getSystemService(
                    Context.CLIPBOARD_SERVICE) as ClipboardManager
                pasted = clipboard.primaryClip?.getItemAt(0)
                    ?.coerceToText(ctx)?.toString() ?: ""
            }, Modifier.weight(1f)) { Text("Coller depuis le presse-papiers") }
            Button(onClick = { onAddLinks(pasted); pasted = "" },
                Modifier.weight(1f), enabled = pasted.isNotBlank()) {
                Text("Classer ce lien")
            }
        }
        Button(onClick = onImportJson, Modifier.fillMaxWidth()) {
            Text("Importer un JSON (LeafPinterestRecovery / échange Leaf)")
        }
        OutlinedButton(onClick = onExportExchange, Modifier.fillMaxWidth()) {
            Text("Exporter l'échange Leaf (JSON, pour LeafGIF / LeafPinterestRecovery)")
        }
        Text("Ta bibliothèque, en chiffres réels",
            style = MaterialTheme.typography.titleMedium)
        Text("${stats.images} image(s) • ${stats.links} lien(s) classé(s) • " +
            "${stats.pinterest} venu(s) de Pinterest • ${stats.boards} tableau(x) • " +
            "${stats.categories} catégorie(s) • ${stats.favorites} favori(s) • " +
            "${stats.ideas} idée(s)\n" +
            "Copies internes des images : " +
            if (libraryBytes < 0) "mesure…" else formatBytes(libraryBytes) +
            " (les originaux hors LeafMeme ne sont pas comptés ni touchés). " +
            "Aucun contenu massif n'est embarqué dans l'application.")
        if (pending.isNotEmpty()) {
            HorizontalDivider()
            Text("Pour LeafGIF : ${pending.size} vidéo(s)/GIF mis de côté",
                style = MaterialTheme.typography.titleMedium)
            Text("LeafMeme garde les images fixes. Ces éléments ne sont pas perdus : " +
                "exporte l'échange Leaf ci-dessus et importe-le dans LeafGIF, " +
                "puis vide cette liste.")
            pending.take(30).forEach { entry ->
                Text("• ${entry.type} — ${entry.title.ifBlank { entry.mediaUrl.ifBlank { entry.sourceUrl } }}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (pending.size > 30)
                Text("… et ${pending.size - 30} autre(s).",
                    style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onClearPending, Modifier.fillMaxWidth()) {
                Text("Vider la liste LeafGIF (après envoi)")
            }
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Liens classés (${links.size})",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            TextButton(onClick = onSeeLinks) { Text("Voir en mosaïque") }
        }
        if (links.isEmpty()) Text("Aucun lien classé pour l'instant.")
        links.take(50).forEach { item ->
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleSmall)
                    if (item.board.isNotBlank())
                        Text("Tableau : ${item.board}",
                            style = MaterialTheme.typography.bodySmall)
                    if (item.description.isNotBlank())
                        Text(item.description, style = MaterialTheme.typography.bodySmall,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Row {
                        TextButton(onClick = { onOpenLink(item) }) {
                            Text(if (item.fromPinterest) "Ouvrir dans Pinterest"
                                 else "Ouvrir le lien")
                        }
                        TextButton(onClick = { onOptions(item) }) { Text("Options") }
                    }
                }
            }
        }
        if (links.size > 50)
            Text("… et ${links.size - 50} autre(s) lien(s), visibles en mosaïque.",
                style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlideshowDialog(items: List<MemeItem>, calmMode: Boolean,
                            onClose: () -> Unit) {
    var index by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(true) }
    var seconds by remember { mutableIntStateOf(if (calmMode) 5 else 3) }
    LaunchedEffect(playing, seconds, index) {
        if (playing && items.size > 1) {
            kotlinx.coroutines.delay(seconds * 1000L)
            index = (index + 1) % items.size
        }
    }
    val item = items[index.coerceIn(0, items.lastIndex)]
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Column(Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${index + 1} / ${items.size}", color = Color.LightGray)
                    }
                    TextButton(onClick = onClose) { Text("Fermer", color = Color.White) }
                }
                MemeImage(item, Modifier.weight(1f).fillMaxWidth(),
                    maxPx = 1400, contentScale = ContentScale.Fit)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        index = (index - 1 + items.size) % items.size
                    }) { Text("↑", color = Color.White) }
                    Button(onClick = { playing = !playing }, Modifier.weight(1f)) {
                        Text(if (playing) "Pause" else "Lecture")
                    }
                    OutlinedButton(onClick = { index = (index + 1) % items.size }) {
                        Text("↓", color = Color.White)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Vitesse", color = Color.LightGray)
                    listOf(2, 3, 5, 8).forEach { s ->
                        FilterChip(seconds == s, { seconds = s }, { Text("${s}s") })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun IdeasTab(items: List<MemeItem>, categories: List<MemeCategory>,
                     query: String, onQuery: (String) -> Unit,
                     onAdd: (String, String, String, String?) -> Unit,
                     onOptions: (MemeItem) -> Unit, onShare: (MemeItem) -> Unit,
                     onFavorite: (MemeItem) -> Unit) {
    var subject by remember { mutableStateOf("") }
    var top by remember { mutableStateOf("") }
    var bottom by remember { mutableStateOf("") }
    var categoryId by remember { mutableStateOf<String?>(categories.firstOrNull()?.id) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Idées de mèmes en texte", style = MaterialTheme.typography.headlineSmall)
        Text("Tes idées de l'ancienne version sont ici, avec leur catégorie. " +
            "Ajoute-en, puis applique le texte haut/bas sur une image depuis la bibliothèque.")
        OutlinedTextField(query, onQuery, Modifier.fillMaxWidth(),
            label = { Text("Rechercher une idée") }, singleLine = true)
        OutlinedTextField(subject, { subject = it }, Modifier.fillMaxWidth(),
            label = { Text("Sujet du mème") }, singleLine = true)
        OutlinedTextField(top, { top = it }, Modifier.fillMaxWidth(),
            label = { Text("Texte du haut") })
        OutlinedTextField(bottom, { bottom = it }, Modifier.fillMaxWidth(),
            label = { Text("Texte du bas") })
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(categories, key = { it.id }) { cat ->
                FilterChip(categoryId == cat.id, { categoryId = cat.id }, {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(cat.colorArgb)))
                        Spacer(Modifier.width(6.dp)); Text(cat.name)
                    }
                })
            }
        }
        Button(onClick = {
            if (subject.isNotBlank()) {
                onAdd(subject.trim(), top, bottom, categoryId)
                subject = ""; top = ""; bottom = ""
            }
        }, Modifier.fillMaxWidth(), enabled = subject.isNotBlank()) {
            Text("Enregistrer mon idée")
        }
        Text("Mes idées • ${items.size}", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.id }) { item ->
                val cat = categories.firstOrNull { it.id == item.categoryId }
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (cat != null) {
                                Box(Modifier.size(10.dp).clip(CircleShape)
                                    .background(Color(cat.colorArgb)))
                                Spacer(Modifier.width(6.dp))
                                Text(cat.name, style = MaterialTheme.typography.labelMedium)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(item.name, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f))
                            TextButton(onClick = { onFavorite(item) }) {
                                Text(if (item.favorite) "★" else "☆")
                            }
                        }
                        if (item.topText.isNotBlank()) Text(item.topText)
                        if (item.bottomText.isNotBlank()) Text(item.bottomText)
                        Row {
                            TextButton(onClick = { onShare(item) }) { Text("Partager") }
                            TextButton(onClick = { onOptions(item) }) { Text("Options") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerDialog(item: MemeItem, category: MemeCategory?, onClose: () -> Unit,
                         onShare: () -> Unit, onNavigate: (Int) -> Unit,
                         onFavorite: () -> Unit, onCreate: () -> Unit, onOptions: () -> Unit,
                         onWallpaper: (() -> Unit)? = null,
                         onOpenSource: () -> Unit = {}) {
    var scale by remember(item.id) { mutableFloatStateOf(1f) }
    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Column(Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (category != null) Text(
                            item.board.ifBlank { category.name },
                            color = Color(category.colorArgb))
                    }
                    TextButton(onClick = onClose) { Text("Fermer", color = Color.White) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(item.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            offset = if (scale <= 1f) Offset.Zero else offset + pan
                        }
                    }
                    .pointerInput(item.id) {
                        detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero })
                    }
                    .pointerInput(item.id) {
                        var dragged = 0f
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (scale <= 1f) {
                                    if (dragged < -120f) onNavigate(1)
                                    else if (dragged > 120f) onNavigate(-1)
                                }
                                dragged = 0f
                            }) { _, amount -> dragged += amount }
                    }, Alignment.Center) {
                    MemeImage(item, Modifier.fillMaxSize().graphicsLayer(
                        scaleX = scale, scaleY = scale,
                        translationX = offset.x, translationY = offset.y),
                        maxPx = 1400, contentScale = ContentScale.Fit)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { onNavigate(-1) }) {
                        Text("↑ Précédent", color = Color.White)
                    }
                    Text("Pince : zoom • double-touche : revenir • glisse vertical : défiler",
                        color = Color.LightGray, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { onNavigate(1) }) {
                        Text("↓ Suivant", color = Color.White)
                    }
                }
                if (item.description.isNotBlank())
                    Text(item.description, color = Color.LightGray)
                if (item.note.isNotBlank())
                    Text("Note : ${item.note}", color = Color.LightGray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onShare, Modifier.weight(1f)) {
                        Text("Partager")
                    }
                    OutlinedButton(onClick = onFavorite, Modifier.weight(1f)) {
                        Text(if (item.favorite) "★ Favori" else "☆ Favori")
                    }
                    OutlinedButton(onClick = onOptions, Modifier.weight(1f)) { Text("Options") }
                }
                if (!item.linkOnly) {
                    Button(onClick = onCreate, Modifier.fillMaxWidth()) {
                        Text("Créer : texte, autocollant, recadrage, filtres")
                    }
                    if (onWallpaper != null) OutlinedButton(onClick = onWallpaper,
                        Modifier.fillMaxWidth()) {
                        Text("Mettre en fond d'écran", color = Color.White)
                    }
                }
                if (item.sourceUrl.isNotBlank() || item.mediaUrl.isNotBlank()) {
                    TextButton(onClick = onOpenSource, Modifier.fillMaxWidth()) {
                        Text(if (item.fromPinterest) "Ouvrir dans Pinterest"
                             else "Ouvrir le lien d'origine", color = Color.LightGray)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptionDialog(item: MemeItem, onClose: () -> Unit,
                          onCreate: (MemeEdit) -> Unit) {
    val ctx = LocalContext.current
    val draftPrefs = remember { ctx.getSharedPreferences("leafmeme_draft", Context.MODE_PRIVATE) }
    var top by remember(item.id) { mutableStateOf(
        item.topText.ifBlank { draftPrefs.getString("top", "") ?: "" }) }
    var bottom by remember(item.id) { mutableStateOf(
        item.bottomText.ifBlank { draftPrefs.getString("bottom", "") ?: "" }) }
    var sizeRatio by remember { mutableFloatStateOf(draftPrefs.getFloat("size", 0.09f)) }
    var strokeRatio by remember { mutableFloatStateOf(draftPrefs.getFloat("stroke", 0.125f)) }
    var color by remember { mutableStateOf(Color.White) }
    var sticker by remember { mutableStateOf("") }
    var stickerPosition by remember { mutableStateOf("haut-droite") }
    var stickerSize by remember { mutableFloatStateOf(0.18f) }
    var crop by remember { mutableStateOf("original") }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(1f) }
    var grayscale by remember { mutableStateOf(false) }
    var draftSaved by remember { mutableStateOf(false) }
    val edit = MemeEdit(top, bottom, sizeRatio, color.toArgb(), strokeRatio,
        sticker, stickerPosition, stickerSize, crop, brightness, contrast, grayscale)
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Créer un mème") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MemeImage(item, Modifier.fillMaxWidth().aspectRatio(1.4f),
                    maxPx = 720, contentScale = ContentScale.Fit,
                    colorFilter = ColorFilter.colorMatrix(
                        androidx.compose.ui.graphics.ColorMatrix(
                            colorMatrixValues(brightness, contrast, grayscale))))
                OutlinedTextField(top, { top = it }, Modifier.fillMaxWidth(),
                    label = { Text("Texte du haut") })
                OutlinedTextField(bottom, { bottom = it }, Modifier.fillMaxWidth(),
                    label = { Text("Texte du bas") })
                Text("Modèles")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Triple("Quand", "et que…", ""),
                        Triple("Moi :", "Aussi moi :", ""),
                        Triple("Personne :", "Moi à 3 h du matin :", "etoile"),
                        Triple("Avant", "Après", ""),
                        Triple("Attends…", "Quoi ?!", "bulle"),
                        Triple("", "C'est validé", "coche"),
                        Triple("Regarde ça", "", "fleche")
                    ).forEach { (a, b, st) ->
                        FilterChip(false, { top = a; bottom = b; sticker = st },
                            { Text(listOf(a, b).filter { it.isNotBlank() }
                                .joinToString(" / ")) })
                    }
                }
                Text("Autocollant (forme simple)")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(sticker.isEmpty(), { sticker = "" }, { Text("Aucun") })
                    stickerKinds.forEach { (kind, label) ->
                        FilterChip(sticker == kind, { sticker = kind }, { Text(label) })
                    }
                }
                if (sticker.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("haut-gauche" to "Haut gauche",
                            "haut-droite" to "Haut droite", "centre" to "Centre",
                            "bas-gauche" to "Bas gauche",
                            "bas-droite" to "Bas droite").forEach { (pos, label) ->
                            FilterChip(stickerPosition == pos,
                                { stickerPosition = pos }, { Text(label) })
                        }
                    }
                    Text("Taille de l'autocollant")
                    Slider(stickerSize, { stickerSize = it }, valueRange = 0.08f..0.4f)
                }
                Text("Recadrage")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("original" to "Original", "carre" to "Carré 1:1",
                        "portrait" to "Portrait 4:5",
                        "paysage" to "Paysage 16:9").forEach { (ratio, label) ->
                        FilterChip(crop == ratio, { crop = ratio }, { Text(label) })
                    }
                }
                Text("Filtres")
                Text("Luminosité")
                Slider(brightness, { brightness = it }, valueRange = -0.5f..0.5f)
                Text("Contraste")
                Slider(contrast, { contrast = it }, valueRange = 0.5f..1.5f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Noir et blanc", Modifier.weight(1f))
                    Switch(grayscale, { grayscale = it })
                }
                Text("Taille du texte")
                Slider(sizeRatio, { sizeRatio = it }, valueRange = 0.05f..0.16f)
                Text("Épaisseur du contour")
                Slider(strokeRatio, { strokeRatio = it }, valueRange = 0f..0.3f)
                Text("Couleur du texte et de l'autocollant")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(Color.White, Color(0xFFFFD166), Color.Black,
                        Color(0xFFF97316), Color(0xFFDC2626),
                        Color(0xFF2563EB)).forEach { c ->
                        Box(Modifier.size(38.dp).clip(CircleShape).background(c)
                            .clickable { color = c }, Alignment.Center) {
                            if (c == color) Text("✓",
                                color = if (c == Color.White || c == Color(0xFFFFD166))
                                    Color.Black else Color.White,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
                OutlinedButton(onClick = {
                    draftPrefs.edit().putString("top", top).putString("bottom", bottom)
                        .putFloat("size", sizeRatio).putFloat("stroke", strokeRatio).apply()
                    draftSaved = true
                }, Modifier.fillMaxWidth()) {
                    Text(if (draftSaved) "Brouillon enregistré ✓"
                         else "Enregistrer comme brouillon")
                }
                Text("Le nouveau mème est ajouté à ta bibliothèque ; " +
                    "l'image d'origine n'est pas modifiée.")
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(edit) }, enabled = edit.hasChange) {
                Text("Créer le mème")
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler") } })
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ItemOptionsDialog(item: MemeItem, categories: List<MemeCategory>, onClose: () -> Unit,
                              onUpdate: (MemeItem) -> Unit, onMove: (Int) -> Unit,
                              onCreate: (() -> Unit)?, onPermanentDelete: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember(item.id) { mutableStateOf(item.name) }
    var tags by remember(item.id) { mutableStateOf(item.tags) }
    var note by remember(item.id) { mutableStateOf(item.note) }
    var description by remember(item.id) { mutableStateOf(item.description) }
    var board by remember(item.id) { mutableStateOf(item.board) }
    var top by remember(item.id) { mutableStateOf(item.topText) }
    var bottom by remember(item.id) { mutableStateOf(item.bottomText) }
    var confirmDelete by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Options") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true)
                OutlinedTextField(tags, { tags = it },
                    label = { Text("Étiquettes (pour la recherche)") }, singleLine = true)
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
                    label = { Text("Note personnelle sur ce mème") })
                OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(),
                    label = { Text("Description (venue de la source ou à toi)") })
                OutlinedTextField(board, { board = it }, Modifier.fillMaxWidth(),
                    label = { Text("Tableau / collection") }, singleLine = true)
                if (item.sourceUrl.isNotBlank() || item.mediaUrl.isNotBlank()) {
                    Text(if (item.fromPinterest)
                        "Venu de Pinterest : lien classé, image non téléchargée par LeafMeme."
                        else "Lien d'origine conservé.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = {
                        openExternal(ctx, item.sourceUrl.ifBlank { item.mediaUrl })
                    }, Modifier.fillMaxWidth()) {
                        Text(if (item.fromPinterest) "Ouvrir dans Pinterest"
                             else "Ouvrir le lien d'origine")
                    }
                }
                if (item.ideaOnly) {
                    OutlinedTextField(top, { top = it }, label = { Text("Texte du haut") })
                    OutlinedTextField(bottom, { bottom = it }, label = { Text("Texte du bas") })
                }
                Text("Catégorie", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(item.categoryId == null,
                        { onUpdate(item.copy(name = name.ifBlank { item.name }, tags = tags,
                            topText = top, bottomText = bottom, note = note,
                            description = description, board = board, categoryId = null)) },
                        { Text("Sans catégorie") })
                    categories.forEach { cat ->
                        FilterChip(item.categoryId == cat.id,
                            { onUpdate(item.copy(name = name.ifBlank { item.name }, tags = tags,
                                topText = top, bottomText = bottom, note = note,
                                description = description, board = board, categoryId = cat.id)) },
                            { Text(cat.name) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onMove(-1) }, Modifier.weight(1f)) {
                        Text("Monter")
                    }
                    OutlinedButton(onClick = { onMove(1) }, Modifier.weight(1f)) {
                        Text("Descendre")
                    }
                }
                if (onCreate != null) {
                    Button(onClick = onCreate, Modifier.fillMaxWidth()) {
                        Text("Créer un mème texte haut / bas")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!item.ideaOnly && !item.linkOnly) {
                        OutlinedButton(onClick = {
                            try {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(shareUriOf(ctx, item), item.mime)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            } catch (_: Exception) {}
                        }, Modifier.weight(1f)) { Text("Ouvrir ailleurs") }
                        OutlinedButton(onClick = {
                            val clipboard = ctx.getSystemService(
                                Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newUri(
                                ctx.contentResolver, item.name, shareUriOf(ctx, item)))
                            copied = true
                        }, Modifier.weight(1f)) { Text(if (copied) "Copié ✓" else "Copier") }
                    }
                }
                if (!item.trashed) {
                    OutlinedButton(onClick = { onUpdate(item.copy(trashed = true)) },
                        Modifier.fillMaxWidth()) { Text("Mettre à la corbeille") }
                } else {
                    OutlinedButton(onClick = { onUpdate(item.copy(trashed = false)) },
                        Modifier.fillMaxWidth()) { Text("Restaurer") }
                    if (!confirmDelete) {
                        Button(onClick = { confirmDelete = true }, Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error)) {
                            Text("Supprimer définitivement de LeafMeme")
                        }
                    } else {
                        Text("Confirmer ? Seule l'entrée LeafMeme est supprimée, " +
                            "le fichier d'origine reste sur ton téléphone.")
                        Button(onClick = onPermanentDelete, Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error)) {
                            Text("Oui, supprimer de LeafMeme")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onUpdate(item.copy(name = name.ifBlank { item.name }, tags = tags,
                    topText = top, bottomText = bottom, note = note,
                    description = description, board = board))
            }) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler") } })
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CategoryDialog(existing: MemeCategory?, all: List<MemeCategory>,
                           onClose: () -> Unit,
                           onDelete: (() -> Unit)? = null,
                           onSave: (String, Color, String?) -> Unit) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var parentId by remember(existing?.id) { mutableStateOf(existing?.parentId) }
    var color by remember(existing?.id) {
        mutableStateOf(existing?.let { Color(it.colorArgb) } ?: MemePalettes.swatches.first())
    }
    AlertDialog(onDismissRequest = onClose,
        title = { Text(if (existing == null) "Nouvelle catégorie" else "Modifier la catégorie") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it },
                    label = { Text("Nom de la catégorie") }, singleLine = true)
                Text("Couleur de la catégorie")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MemePalettes.swatches.forEach { swatch ->
                        Box(Modifier.size(38.dp).clip(CircleShape).background(swatch)
                            .clickable { color = swatch }, Alignment.Center) {
                            if (swatch == color) Text("✓", color = Color.White,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Text("Dossier parent (sous-catégorie, facultatif)")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(parentId == null, { parentId = null },
                        { Text("Aucun (catégorie principale)") })
                    all.filter { it.parentId == null && it.id != existing?.id }.forEach { p ->
                        FilterChip(parentId == p.id, { parentId = p.id }, { Text(p.name) })
                    }
                }
                if (existing != null && onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("Supprimer la catégorie (les mèmes restent, sans catégorie)",
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { if (name.isNotBlank()) onSave(name.trim(), color, parentId) },
                enabled = name.isNotBlank()) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Annuler") } })
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTab(theme: ThemeSettings, onTheme: (ThemeSettings) -> Unit,
                        items: List<MemeItem>, categories: List<MemeCategory>,
                        onTrashDuplicates: (List<String>) -> Unit,
                        onOpenRecent: (MemeItem) -> Unit,
                        onExportOrg: () -> Unit, onImportOrg: () -> Unit,
                        pendingCount: Int = 0,
                        onExportExchange: () -> Unit = {}) {
    val ctx = LocalContext.current
    var hex by remember { mutableStateOf("") }
    var crash by remember { mutableStateOf<String?>(null) }
    var dupReport by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Réglages", style = MaterialTheme.typography.headlineSmall)
        Text("Couleurs propres à LeafMeme, palette signature Soleil (jaune/orange).")
        Text("Palette", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MemePalettes.all.forEach { palette ->
                FilterChip(theme.paletteId == palette.id,
                    { onTheme(theme.copy(paletteId = palette.id)) }, {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(CircleShape)
                                .background(palette.lightPrimary))
                            Spacer(Modifier.width(6.dp)); Text(palette.name)
                        }
                    })
            }
        }
        Text("Mode", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(theme.mode == mode, { onTheme(theme.copy(mode = mode)) },
                    { Text(mode.label) })
            }
        }
        Text("Couleur d'accent libre", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MemePalettes.swatches.forEach { swatch ->
                Box(Modifier.size(38.dp).clip(CircleShape).background(swatch)
                    .clickable { onTheme(theme.copy(accentArgb = swatch.toArgb())) },
                    Alignment.Center) {
                    if (theme.accentArgb == swatch.toArgb())
                        Text("✓", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(hex, { hex = it }, Modifier.weight(1f),
                label = { Text("Accent en hexadécimal, ex. #F97316") }, singleLine = true)
            Button(onClick = {
                parseHexColor(hex)?.let { onTheme(theme.copy(accentArgb = it.toArgb())) }
            }) { Text("Appliquer") }
        }
        TextButton(onClick = { onTheme(theme.copy(accentArgb = null)) }) {
            Text("Revenir à l'accent de la palette")
        }
        HorizontalDivider()
        Text("Affichage", style = MaterialTheme.typography.titleMedium)
        Text("Disposition")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("mosaic" to "Mosaïque Pinterest", "grid" to "Grille",
                "list" to "Liste").forEach { (mode, label) ->
                FilterChip(theme.layoutMode == mode,
                    { onTheme(theme.copy(layoutMode = mode)) }, { Text(label) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Afficher les titres sous les images", Modifier.weight(1f))
            Switch(theme.showTitles, { onTheme(theme.copy(showTitles = it)) })
        }
        Text("Densité de la mosaïque / grille")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(96 to "Dense", 120 to "Normale", 150 to "Grande").forEach { (dp, label) ->
                FilterChip(theme.gridCellDp == dp,
                    { onTheme(theme.copy(gridCellDp = dp)) }, { Text(label) })
            }
        }
        Text("Taille du texte")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.9f to "Petit", 1f to "Normal", 1.15f to "Grand").forEach { (s, label) ->
                FilterChip(theme.textScale == s,
                    { onTheme(theme.copy(textScale = s)) }, { Text(label) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mode calme (sans animation de chargement)", Modifier.weight(1f))
            Switch(theme.calmMode, { onTheme(theme.copy(calmMode = it)) })
        }
        Text("À l'ouverture, tout est visible immédiatement : mosaïque, " +
            "catégories, recherche et compteurs, sans écran intermédiaire.",
            style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Statistiques", style = MaterialTheme.typography.titleMedium)
        val alive = items.filter { !it.trashed }
        val stats = computeStats(items, categories.size, pendingCount)
        var libraryBytes by remember(items.size) { mutableLongStateOf(-1L) }
        LaunchedEffect(items.size) {
            libraryBytes = withContext(Dispatchers.IO) {
                items.sumOf { item ->
                    item.localPath?.let { path ->
                        val f = File(path); if (f.exists()) f.length() else 0L
                    } ?: 0L
                }
            }
        }
        Text("${stats.images} image(s) • ${stats.links} lien(s) classé(s) • " +
            "${stats.pinterest} Pinterest • ${stats.boards} tableau(x) • " +
            "${stats.ideas} idée(s) • ${stats.favorites} favori(s) • " +
            "${stats.categories} catégorie(s) • ${stats.trashed} à la corbeille\n" +
            "${stats.views} ouverture(s) • ${stats.shares} partage(s)" +
            (if (pendingCount > 0) " • $pendingCount vidéo/GIF pour LeafGIF" else "") + "\n" +
            "Copies internes : " +
            if (libraryBytes < 0) "mesure…" else formatBytes(libraryBytes))
        Text("Historique récent", style = MaterialTheme.typography.titleMedium)
        val recents = alive.filter { !it.ideaOnly && it.lastViewedAt > 0 }
            .sortedByDescending { it.lastViewedAt }.take(8)
        if (recents.isEmpty()) Text("Aucune image ouverte pour l'instant.")
        recents.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.name, Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { onOpenRecent(item) }) { Text("Ouvrir") }
            }
        }
        HorizontalDivider()
        Text("Doublons", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = {
            val groups = duplicateGroups(items)
            dupReport = if (groups.isEmpty()) "Aucun doublon trouvé."
                else groups.joinToString("\n") { g ->
                    "• " + g.joinToString(", ") { it.name } }
        }, Modifier.fillMaxWidth()) { Text("Chercher les doublons") }
        dupReport?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (duplicateGroups(items).isNotEmpty()) {
            Button(onClick = {
                onTrashDuplicates(duplicateGroups(items).flatMap { it.drop(1) }.map { it.id })
            }, Modifier.fillMaxWidth()) {
                Text("Mettre les copies en trop à la corbeille (garder la première)")
            }
        }
        HorizontalDivider()
        Text("Sauvegarde de l'organisation", style = MaterialTheme.typography.titleMedium)
        Text("Exporte catégories, sous-catégories, noms, favoris, étiquettes, notes, " +
            "idées texte et réglages en JSON. Une sauvegarde automatique locale est " +
            "aussi écrite à chaque changement. Les fichiers images d'origine ne sont " +
            "jamais modifiés.")
        Button(onClick = onExportOrg, Modifier.fillMaxWidth()) {
            Text("Exporter l'organisation (JSON)")
        }
        OutlinedButton(onClick = onImportOrg, Modifier.fillMaxWidth()) {
            Text("Importer un JSON (organisation, LeafPinterestRecovery, échange Leaf)")
        }
        Button(onClick = onExportExchange, Modifier.fillMaxWidth()) {
            Text("Exporter l'échange Leaf Pinterest (JSON)")
        }
        Text("Pinterest : partage une épingle vers LeafMeme ou colle son lien " +
            "dans l'onglet Pinterest. LeafMeme ne télécharge rien depuis Pinterest " +
            "et ne récupère pas tes tableaux tout seul : les liens restent classés, " +
            "avec « Ouvrir dans Pinterest ». Les vidéos/GIF reçus sont mis de côté " +
            "pour LeafGIF, jamais perdus en silence.",
            style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Images seulement", style = MaterialTheme.typography.titleMedium)
        Text("LeafMeme range les images fixes de mèmes. Les GIF animés et courtes " +
            "vidéos-mèmes vont dans LeafGIF.")
        HorizontalDivider()
        Text("Journal de crash", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = {
            val file = File(ctx.filesDir, "crash.txt")
            crash = if (file.exists()) file.readText().take(4000)
                    else "Aucun crash enregistré. Tout va bien."
        }, Modifier.fillMaxWidth()) { Text("Voir le journal de crash") }
        crash?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                File(ctx.filesDir, "crash.txt").delete(); crash = "Journal effacé."
            }) { Text("Effacer le journal") }
        }
        Text("LeafMeme 0.3.0", style = MaterialTheme.typography.bodySmall)
    }
}
