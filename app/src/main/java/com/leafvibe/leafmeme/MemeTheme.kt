package com.leafvibe.leafmeme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/** Thème propre à LeafMeme : palette signature Soleil (jaune/orange). */
enum class ThemeMode(val label: String) {
    AUTO("Automatique"), LIGHT("Clair"), DARK("Sombre")
}

data class MemePalette(
    val id: String, val name: String,
    val lightPrimary: Color, val lightBackground: Color, val lightSurface: Color,
    val darkPrimary: Color, val darkBackground: Color, val darkSurface: Color,
    val accent: Color
)

object MemePalettes {
    val all: List<MemePalette> = listOf(
        MemePalette("soleil", "Soleil",
            Color(0xFFD97706), Color(0xFFFFF8E7), Color(0xFFFFFFFF),
            Color(0xFFFCD34D), Color(0xFF2A1D05), Color(0xFF3D2C0A), Color(0xFFF97316)),
        MemePalette("foret", "Forêt",
            Color(0xFF28734A), Color(0xFFF1F7F0), Color(0xFFFFFFFF),
            Color(0xFF8FD6A8), Color(0xFF0E2117), Color(0xFF183524), Color(0xFFD9A441)),
        MemePalette("ocean", "Océan",
            Color(0xFF0369A1), Color(0xFFEFF7FC), Color(0xFFFFFFFF),
            Color(0xFF7DD3FC), Color(0xFF08202E), Color(0xFF0E3145), Color(0xFF2DD4BF)),
        MemePalette("nuit", "Nuit",
            Color(0xFF4338CA), Color(0xFFF2F2FA), Color(0xFFFFFFFF),
            Color(0xFFA5B4FC), Color(0xFF10101F), Color(0xFF1B1B30), Color(0xFF818CF8)),
        MemePalette("bonbon", "Bonbon",
            Color(0xFFDB2777), Color(0xFFFFF0F6), Color(0xFFFFFFFF),
            Color(0xFFF9A8D4), Color(0xFF2B0E1C), Color(0xFF3D1730), Color(0xFFA78BFA)),
        MemePalette("terre", "Terre",
            Color(0xFF92400E), Color(0xFFFAF3EB), Color(0xFFFFFFFF),
            Color(0xFFFDBA74), Color(0xFF241407), Color(0xFF36220F), Color(0xFF65A30D))
    )
    fun byId(id: String): MemePalette = all.firstOrNull { it.id == id } ?: all.first()

    /** Couleurs proposées pour les catégories et l'accent libre. */
    val swatches: List<Color> = listOf(
        Color(0xFFD97706), Color(0xFFF97316), Color(0xFF28734A), Color(0xFF0369A1),
        Color(0xFFDB2777), Color(0xFF92400E), Color(0xFF0F766E), Color(0xFFDC2626),
        Color(0xFF2563EB), Color(0xFF65A30D), Color(0xFF9333EA), Color(0xFFEC4899)
    )
}

data class ThemeSettings(
    val paletteId: String = "soleil",
    val mode: ThemeMode = ThemeMode.AUTO,
    val accentArgb: Int? = null,
    val gridCellDp: Int = 120,
    val textScale: Float = 1f,
    val calmMode: Boolean = false,
    val layoutMode: String = "mosaic", // mosaic | grid | list
    val showTitles: Boolean = true,
    val loadingText: String = "LeafMeme — tes mèmes arrivent !",
    val showLoading: Boolean = true
)

class ThemeStore(context: Context) {
    private val prefs = context.getSharedPreferences("leafmeme_theme", Context.MODE_PRIVATE)
    fun load(): ThemeSettings = ThemeSettings(
        paletteId = MemePalettes.byId(prefs.getString("paletteId", "soleil") ?: "soleil").id,
        mode = ThemeMode.entries.firstOrNull { it.name == prefs.getString("mode", "AUTO") }
            ?: ThemeMode.AUTO,
        accentArgb = if (prefs.contains("accentArgb")) prefs.getInt("accentArgb", 0) else null,
        gridCellDp = prefs.getInt("gridCellDp", 120),
        textScale = prefs.getFloat("textScale", 1f),
        calmMode = prefs.getBoolean("calmMode", false),
        layoutMode = prefs.getString("layoutMode", "mosaic") ?: "mosaic",
        showTitles = prefs.getBoolean("showTitles", true),
        loadingText = prefs.getString("loadingText", "LeafMeme — tes mèmes arrivent !")
            ?: "LeafMeme — tes mèmes arrivent !",
        showLoading = prefs.getBoolean("showLoading", true)
    )
    fun save(s: ThemeSettings) {
        val e = prefs.edit().putString("paletteId", s.paletteId).putString("mode", s.mode.name)
        if (s.accentArgb == null) e.remove("accentArgb") else e.putInt("accentArgb", s.accentArgb)
        e.putInt("gridCellDp", s.gridCellDp).putFloat("textScale", s.textScale)
            .putBoolean("calmMode", s.calmMode).putString("layoutMode", s.layoutMode)
            .putBoolean("showTitles", s.showTitles).putString("loadingText", s.loadingText)
            .putBoolean("showLoading", s.showLoading)
        e.apply()
    }
}

@Composable
fun memeColorScheme(settings: ThemeSettings): ColorScheme {
    val palette = MemePalettes.byId(settings.paletteId)
    val dark = when (settings.mode) {
        ThemeMode.AUTO -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val accent = settings.accentArgb?.let { Color(it) } ?: palette.accent
    return if (dark) darkColorScheme(
        primary = palette.darkPrimary, secondary = accent,
        background = palette.darkBackground, surface = palette.darkSurface,
        onPrimary = Color(0xFF2A1D05)
    ) else lightColorScheme(
        primary = palette.lightPrimary, secondary = accent,
        background = palette.lightBackground, surface = palette.lightSurface,
        onPrimary = Color.White
    )
}

fun parseHexColor(text: String): Color? = try {
    val clean = text.trim().removePrefix("#")
    if (clean.length == 6) Color(("FF$clean").toLong(16).toInt()) else null
} catch (_: Exception) { null }

fun Color.argbInt(): Int = toArgb()
