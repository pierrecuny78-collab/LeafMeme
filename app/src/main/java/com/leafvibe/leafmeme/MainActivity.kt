package com.leafvibe.leafmeme

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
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
import java.io.PrintWriter
import java.io.StringWriter
import java.security.MessageDigest
import java.util.UUID

// ---------- Journal de crash lisible ----------
private fun installCrashJournal(ctx: Context) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        try {
            val sw = StringWriter(); error.printStackTrace(PrintWriter(sw))
            File(ctx.filesDir, "crash.txt").writeText(
                "LeafMeme — journal de crash\n${java.util.Date()}\n$sw")
        } catch (_: Exception) {}
        previous?.uncaughtException(thread, error)
    }
}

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
                        shareCount = o.optInt("shareCount")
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
                .put("viewCount", item.viewCount).put("shareCount", item.shareCount))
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
        if (item.ideaOnly) {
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

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf<Intent?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashJournal(this)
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

private fun decodeSampled(ctx: Context, item: MemeItem, maxPx: Int): Bitmap? = try {
    val uri = shareUriOf(ctx, item)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
} catch (_: Exception) { null } // élément fautif isolé : jamais de crash de la grille

@Composable
private fun MemeImage(item: MemeItem, modifier: Modifier, maxPx: Int = 360,
                      contentScale: ContentScale = ContentScale.Crop) {
    val ctx = LocalContext.current
    val cacheKey = item.id + "-" + maxPx
    var bitmap by remember(cacheKey) { mutableStateOf(ThumbCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            val decoded = decodeSemaphore.withPermit {
                withContext(Dispatchers.IO) { decodeSampled(ctx, item, maxPx) }
            }
            if (decoded != null) { ThumbCache.put(cacheKey, decoded); bitmap = decoded }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        val b = bitmap
        if (b == null) Text("Image", style = MaterialTheme.typography.labelLarge)
        else Image(b.asImageBitmap(), contentDescription = item.name,
            modifier = Modifier.fillMaxSize(), contentScale = contentScale)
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
    var loading by remember { mutableStateOf(themeStore.load().showLoading) }
    val scopeIo = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        if (loading) { kotlinx.coroutines.delay(900); loading = false }
    }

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

    fun addImported(uri: Uri, copyInside: Boolean) {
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
            val item = MemeItem(
                id = UUID.randomUUID().toString(),
                name = displayNameOf(ctx, uri), uri = finalUri, mime = mime,
                addedAt = System.currentTimeMillis(),
                manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                localPath = localPath, hash = hash
            )
            persistItems(listOf(item) + itemsState.value)
            status = "« ${item.name} » ajouté à ta bibliothèque."
        } catch (_: Exception) { status = "Impossible d'importer cette image." }
    }

    // Partage entrant depuis une autre application (ACTION_SEND / SEND_MULTIPLE)
    LaunchedEffect(incomingIntent) {
        val intent = incomingIntent ?: return@LaunchedEffect
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val uris: List<Uri> = when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                else -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            }
            uris.forEach { addImported(it, copyInside = true) }
            if (uris.isNotEmpty()) tab = 0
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
                    ideaOnly = idea, note = o.optString("note")))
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
                .put("note", item.note).put("favorite", item.favorite))
        }
        val th = themeState.value
        root.put("theme", JSONObject().put("paletteId", th.paletteId)
            .put("mode", th.mode.name).put("accentArgb", th.accentArgb ?: JSONObject.NULL)
            .put("gridCellDp", th.gridCellDp).put("textScale", th.textScale.toDouble())
            .put("calmMode", th.calmMode).put("loadingText", th.loadingText))
        pendingExport = root.put("categories", cats).put("items", arr).toString(2)
        exporter.launch("leafmeme-organisation.json")
    }

    fun createCaptioned(source: MemeItem, top: String, bottom: String,
                        textSizeRatio: Float, textColor: Color, strokeRatio: Float = 0.125f) {
        scopeIo.launch {
            val created = withContext(Dispatchers.IO) {
                try {
                    val base = decodeSampled(ctx, source, 1600) ?: return@withContext null
                    val out = base.copy(Bitmap.Config.ARGB_8888, true)
                    val canvas = Canvas(out)
                    val size = out.width * textSizeRatio
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = textColor.toArgb(); textSize = size
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        textAlign = Paint.Align.CENTER
                    }
                    val stroke = Paint(fill).apply {
                        style = Paint.Style.STROKE; strokeWidth = size * strokeRatio
                        color = if (textColor == Color.Black) Color.White.toArgb()
                                else Color.Black.toArgb()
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
                    drawCaption(top, size * 1.1f)
                    val bottomLines = if (bottom.isBlank()) 0
                        else wrapCaption(bottom.uppercase(), fill, out.width * 0.92f).size
                    drawCaption(bottom, out.height - size * 0.4f - (bottomLines - 1) * size * 1.1f)
                    val dir = File(ctx.filesDir, "imports").apply { mkdirs() }
                    val file = File(dir, "meme-${System.currentTimeMillis()}.png")
                    FileOutputStream(file).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    MemeItem(
                        id = UUID.randomUUID().toString(),
                        name = source.name + " (texte)",
                        uri = Uri.fromFile(file).toString(), mime = "image/png",
                        categoryId = source.categoryId,
                        addedAt = System.currentTimeMillis(),
                        manualOrder = (itemsState.value.maxOfOrNull { it.manualOrder } ?: -1) + 1,
                        localPath = file.absolutePath,
                        topText = top, bottomText = bottom)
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
        } else if (loading) {
            Box(Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("☀", style = MaterialTheme.typography.displayMedium)
                    Text(themeState.value.loadingText,
                        style = MaterialTheme.typography.titleLarge)
                    if (!themeState.value.calmMode) CircularProgressIndicator()
                    TextButton(onClick = { loading = false }) { Text("Entrer") }
                }
            }
        } else Scaffold(
            topBar = { CenterAlignedTopAppBar(
                title = { Text("LeafMeme", fontWeight = FontWeight.Bold) }) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(tab == 0, { tab = 0 }, { Text("▦") },
                        label = { Text("Images") })
                    NavigationBarItem(tab == 1, { tab = 1 }, { Text("✎") },
                        label = { Text("Idées") })
                    NavigationBarItem(tab == 2, { tab = 2 }, { Text("◈") },
                        label = { Text("Catégories") })
                    NavigationBarItem(tab == 3, { tab = 3 }, { Text("⚙") },
                        label = { Text("Réglages") })
                }
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                when (tab) {
                    0 -> {
                        val visible = filterAndSort(itemsState.value, query, scope, sort,
                            categoryIds = scope?.takeIf {
                                it !in listOf("fav", "trash", "ideas", "recent") }
                                ?.let { categoryWithChildren(categoriesState.value, it) })
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
                                label = { Text("Rechercher un mème, un mot, une étiquette") },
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
                                    val pool = itemsState.value.filter {
                                        !it.trashed && !it.ideaOnly }
                                    if (pool.isEmpty()) status = "Aucune image à tirer au hasard."
                                    else openViewer(pool.random(), pool)
                                }) { Text("🎲 Aléatoire") }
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
                                    "ou partage-en une vers LeafMeme depuis une autre application.",
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(themeState.value.gridCellDp.dp),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(visible, key = { it.id }) { item ->
                                    val cat = categoriesState.value
                                        .firstOrNull { it.id == item.categoryId }
                                    Card(Modifier.combinedClickable(
                                        onClick = {
                                            if (selectedIds.isNotEmpty()) {
                                                selectedIds = if (item.id in selectedIds)
                                                    selectedIds - item.id else selectedIds + item.id
                                            } else if (item.ideaOnly) optionsFor = item
                                            else openViewer(item, visible.filter { !it.ideaOnly })
                                        },
                                        onLongClick = {
                                            selectedIds = if (item.id in selectedIds)
                                                selectedIds - item.id else selectedIds + item.id
                                        })) {
                                        if (item.ideaOnly) {
                                            Box(Modifier.fillMaxWidth().aspectRatio(1f)
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                                .padding(10.dp), Alignment.Center) {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(item.topText.ifBlank { "Idée" },
                                                        style = MaterialTheme.typography.titleSmall,
                                                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                                                    if (item.bottomText.isNotBlank())
                                                        Text(item.bottomText,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            maxLines = 3,
                                                            overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                        } else {
                                            MemeImage(item, Modifier.fillMaxWidth().aspectRatio(1f))
                                        }
                                        Column(Modifier.padding(8.dp)) {
                                            Text((if (item.id in selectedIds) "☑ " else "") + item.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.titleSmall)
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (cat != null) {
                                                    Box(Modifier.size(8.dp).clip(CircleShape)
                                                        .background(Color(cat.colorArgb)))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(cat.name,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f))
                                                } else Spacer(Modifier.weight(1f))
                                                TextButton(onClick = {
                                                    updateItem(item.copy(favorite = !item.favorite))
                                                }) { Text(if (item.favorite) "★" else "☆") }
                                                TextButton(onClick = { shareAndCount(item) }) {
                                                    Text("Partager")
                                                }
                                                TextButton(onClick = { optionsFor = item }) {
                                                    Text("Options")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> IdeasTab(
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
                    2 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Mes catégories", style = MaterialTheme.typography.headlineSmall)
                        Text("Chaque catégorie a sa couleur. Ranger un mème ne déplace " +
                            "jamais le fichier d'origine.")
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
                        }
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
                onOptions = { optionsFor = item })
        }
        creatingOn?.let { item ->
            CaptionDialog(item, onClose = { creatingOn = null }) { top, bottom, ratio, color, stroke ->
                creatingOn = null
                createCaptioned(item, top, bottom, ratio, color, stroke)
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
                onCreate = if (item.ideaOnly) null else ({ creatingOn = item; optionsFor = null }),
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
                         onFavorite: () -> Unit, onCreate: () -> Unit, onOptions: () -> Unit) {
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
                        if (category != null) Text(category.name, color = Color(category.colorArgb))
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
                Button(onClick = onCreate, Modifier.fillMaxWidth()) {
                    Text("Créer un mème : texte haut / bas sur cette image")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptionDialog(item: MemeItem, onClose: () -> Unit,
                          onCreate: (String, String, Float, Color, Float) -> Unit) {
    val ctx = LocalContext.current
    val draftPrefs = remember { ctx.getSharedPreferences("leafmeme_draft", Context.MODE_PRIVATE) }
    var top by remember(item.id) { mutableStateOf(
        item.topText.ifBlank { draftPrefs.getString("top", "") ?: "" }) }
    var bottom by remember(item.id) { mutableStateOf(
        item.bottomText.ifBlank { draftPrefs.getString("bottom", "") ?: "" }) }
    var sizeRatio by remember { mutableFloatStateOf(draftPrefs.getFloat("size", 0.09f)) }
    var strokeRatio by remember { mutableFloatStateOf(draftPrefs.getFloat("stroke", 0.125f)) }
    var color by remember { mutableStateOf(Color.White) }
    var draftSaved by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose,
        title = { Text("Texte sur l'image") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MemeImage(item, Modifier.fillMaxWidth().aspectRatio(1.4f),
                    maxPx = 720, contentScale = ContentScale.Fit)
                OutlinedTextField(top, { top = it }, Modifier.fillMaxWidth(),
                    label = { Text("Texte du haut") })
                OutlinedTextField(bottom, { bottom = it }, Modifier.fillMaxWidth(),
                    label = { Text("Texte du bas") })
                Text("Modèles de texte")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Quand" to "et que…", "Moi :" to "Aussi moi :",
                        "Personne :" to "Moi à 3 h du matin :",
                        "Avant" to "Après", "Attends…" to "Quoi ?!").forEach { (a, b) ->
                        FilterChip(false, { top = a; bottom = b }, { Text("$a / $b") })
                    }
                }
                Text("Taille du texte")
                Slider(sizeRatio, { sizeRatio = it }, valueRange = 0.05f..0.16f)
                Text("Épaisseur du contour")
                Slider(strokeRatio, { strokeRatio = it }, valueRange = 0f..0.3f)
                Text("Couleur du texte")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(Color.White, Color(0xFFFFD166), Color.Black,
                        Color(0xFFF97316)).forEach { c ->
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
                    Text(if (draftSaved) "Brouillon enregistré ✓" else "Enregistrer comme brouillon")
                }
                Text("Le nouveau mème est ajouté à ta bibliothèque ; " +
                    "l'image d'origine n'est pas modifiée.")
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(top, bottom, sizeRatio, color, strokeRatio) },
                enabled = top.isNotBlank() || bottom.isNotBlank()) {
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
                if (item.ideaOnly) {
                    OutlinedTextField(top, { top = it }, label = { Text("Texte du haut") })
                    OutlinedTextField(bottom, { bottom = it }, label = { Text("Texte du bas") })
                }
                Text("Catégorie", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(item.categoryId == null,
                        { onUpdate(item.copy(name = name.ifBlank { item.name }, tags = tags,
                            topText = top, bottomText = bottom, note = note, categoryId = null)) },
                        { Text("Sans catégorie") })
                    categories.forEach { cat ->
                        FilterChip(item.categoryId == cat.id,
                            { onUpdate(item.copy(name = name.ifBlank { item.name }, tags = tags,
                                topText = top, bottomText = bottom, note = note, categoryId = cat.id)) },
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
                    if (!item.ideaOnly) {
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
                    topText = top, bottomText = bottom, note = note))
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
                        onExportOrg: () -> Unit, onImportOrg: () -> Unit) {
    val ctx = LocalContext.current
    var hex by remember { mutableStateOf("") }
    var crash by remember { mutableStateOf<String?>(null) }
    var loadingText by remember(theme.loadingText) { mutableStateOf(theme.loadingText) }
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
        Text("Densité de la grille")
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Écran de chargement à l'ouverture", Modifier.weight(1f))
            Switch(theme.showLoading, { onTheme(theme.copy(showLoading = it)) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(loadingText, { loadingText = it }, Modifier.weight(1f),
                label = { Text("Texte de chargement") }, singleLine = true)
            Button(onClick = { onTheme(theme.copy(loadingText = loadingText)) }) {
                Text("Appliquer")
            }
        }
        HorizontalDivider()
        Text("Statistiques", style = MaterialTheme.typography.titleMedium)
        val alive = items.filter { !it.trashed }
        Text("${alive.count { !it.ideaOnly }} image(s) • ${alive.count { it.ideaOnly }} idée(s) • " +
            "${alive.count { it.favorite }} favori(s) • ${categories.size} catégorie(s) • " +
            "${items.count { it.trashed }} à la corbeille\n" +
            "${alive.sumOf { it.viewCount }} ouverture(s) • ${alive.sumOf { it.shareCount }} partage(s)")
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
            Text("Importer l'organisation (JSON)")
        }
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
        Text("LeafMeme 0.2.0", style = MaterialTheme.typography.bodySmall)
    }
}
