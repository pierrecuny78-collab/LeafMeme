package com.leafvibe.leafmeme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLogicTest {
    private val items = listOf(
        MemeItem(id = "1", name = "Chat étonné", uri = "content://a", addedAt = 100,
            manualOrder = 0, tags = "fête"),
        MemeItem(id = "2", name = "Danse", uri = "content://b", addedAt = 300,
            manualOrder = 1, favorite = true, categoryId = "humour"),
        MemeItem(id = "3", name = "Ancien", uri = "content://c", addedAt = 200,
            manualOrder = 2, trashed = true),
        MemeItem(id = "4", name = "Idée chat", addedAt = 400, manualOrder = 3,
            topText = "Quand le chat", bottomText = "te regarde",
            ideaOnly = true, categoryId = "animaux")
    )

    @Test fun legacyTopicMigration() {
        assertEquals("Humour" to "chat qui rit", parseLegacyTopic("Humour • chat qui rit"))
        assertEquals("Jeux vidéo" to "boss final • partie 2",
            parseLegacyTopic("Jeux vidéo • boss final • partie 2"))
        val (cat, subject) = parseLegacyTopic("sujet sans catégorie")
        assertNull(cat); assertEquals("sujet sans catégorie", subject)
        val (cat2, subject2) = parseLegacyTopic(" • ")
        assertNull(cat2); assertTrue(subject2.isNotBlank() || subject2.isEmpty())
    }

    @Test fun searchIgnoresAccentsAndCoversCaptions() {
        assertEquals(listOf("1"), filterAndSort(items, "etonne", null, SortMode.MANUAL).map { it.id })
        assertEquals(listOf("1"), filterAndSort(items, "fete", null, SortMode.MANUAL).map { it.id })
        assertEquals(listOf("4"), filterAndSort(items, "regarde", "ideas", SortMode.MANUAL).map { it.id })
    }

    @Test fun scopesExcludeTrashAndIdeasFromImages() {
        assertEquals(setOf("1", "2"),
            filterAndSort(items, "", null, SortMode.MANUAL).map { it.id }.toSet())
        assertEquals(listOf("3"), filterAndSort(items, "", "trash", SortMode.MANUAL).map { it.id })
        assertEquals(listOf("2"), filterAndSort(items, "", "fav", SortMode.MANUAL).map { it.id })
        assertEquals(listOf("4"), filterAndSort(items, "", "ideas", SortMode.MANUAL).map { it.id })
        assertEquals(listOf("4"), filterAndSort(items, "", "animaux", SortMode.MANUAL).map { it.id })
    }

    @Test fun sorts() {
        assertEquals(listOf("2", "1"),
            filterAndSort(items, "", null, SortMode.DATE_DESC).map { it.id })
        assertEquals(listOf("1", "2"),
            filterAndSort(items, "", null, SortMode.NAME).map { it.id })
        assertEquals(listOf("2", "1"),
            filterAndSort(items, "", null, SortMode.FAVORITES).map { it.id })
    }

    @Test fun manualMove() {
        val moved = moveInManualOrder(items, "1", 1)
        assertEquals(listOf("2", "1", "3", "4"),
            moved.sortedBy { it.manualOrder }.map { it.id })
        assertEquals(items, moveInManualOrder(items, "1", -1))
    }

    @Test fun recentDuplicatesAndSubcategories() {
        val withRecent = items.map {
            if (it.id == "1") it.copy(lastViewedAt = 500) else it }
        assertEquals(listOf("1"),
            filterAndSort(withRecent, "", "recent", SortMode.MANUAL).map { it.id })
        val dup = listOf(
            MemeItem(id = "a", name = "A", uri = "content://x", hash = "h1"),
            MemeItem(id = "b", name = "B", uri = "content://y", hash = "h1"),
            MemeItem(id = "c", name = "C", uri = "content://z", hash = "h2"))
        assertEquals(1, duplicateGroups(dup).size)
        assertEquals(setOf("a", "b"), duplicateGroups(dup).first().map { it.id }.toSet())
        val cats = listOf(MemeCategory("p", "Parent", 0),
            MemeCategory("e", "Enfant", 0, parentId = "p"),
            MemeCategory("x", "Autre", 0))
        assertEquals(setOf("p", "e"), categoryWithChildren(cats, "p"))
        val inChild = listOf(MemeItem(id = "k", name = "K", uri = "content://k",
            categoryId = "e"))
        assertEquals(listOf("k"), filterAndSort(inChild, "", "p", SortMode.MANUAL,
            categoryWithChildren(cats, "p")).map { it.id })
    }

    @Test fun advancedSearchAndScopes() {
        val rich = listOf(
            MemeItem(id = "a", name = "Chat Pinterest", categoryId = "humour",
                favorite = true, board = "Chats", description = "Étonné",
                sourceUrl = "https://www.pinterest.fr/pin/1/",
                sourceKind = "pinterest-link"),
            MemeItem(id = "b", name = "Chien local", uri = "content://b",
                categoryId = "animaux", tags = "fête"),
            MemeItem(id = "c", name = "Idée", ideaOnly = true, topText = "chat")
        )
        val names = mapOf("humour" to "Humour", "animaux" to "Animaux")
        fun ids(q: String, scope: String? = null) =
            filterAndSort(rich, q, scope, SortMode.MANUAL,
                categoryNameById = names).map { it.id }
        assertEquals(listOf("a"), ids("source:pinterest"))
        assertEquals(listOf("a"), ids("type:lien"))
        assertEquals(listOf("b"), ids("type:image"))
        assertEquals(listOf("a"), ids("fav: chat"))
        assertEquals(listOf("a"), ids("tableau:chats"))
        assertEquals(listOf("b"), ids("cat:animaux"))
        assertEquals(listOf("b"), ids("tag:fete"))
        assertEquals(listOf("a"), ids("", "pinterest"))
        assertEquals(listOf("a"), ids("", "links"))
        assertEquals(listOf("a"), ids("", "board:Chats"))
        assertEquals(listOf("a"), ids("etonne"))
        assertTrue(rich[0].linkOnly && rich[0].fromPinterest)
    }

    @Test fun editorCropAndFilters() {
        assertEquals(CropRect(250, 0, 500, 500), centerCrop(1000, 500, "carre"))
        assertEquals(CropRect(0, 0, 1000, 500), centerCrop(1000, 500, "original"))
        val portrait = centerCrop(1000, 1000, "portrait")
        assertEquals(800, portrait.width); assertEquals(1000, portrait.height)
        val identity = colorMatrixValues(0f, 1f, false)
        assertEquals(1f, identity[0]); assertEquals(0f, identity[4])
        val gray = colorMatrixValues(0f, 1f, true)
        assertEquals(gray[0], gray[5]); assertEquals(gray[1], gray[6])
        assertTrue(MemeEdit(sticker = "etoile").hasChange)
        assertTrue(!MemeEdit().hasChange)
    }

    @Test fun statsAndBoards() {
        val rich = listOf(
            MemeItem(id = "a", name = "A", board = "Chats",
                sourceUrl = "https://pin.it/1", sourceKind = "pinterest-link",
                favorite = true, viewCount = 3),
            MemeItem(id = "b", name = "B", uri = "content://b", board = "Chats"),
            MemeItem(id = "c", name = "C", ideaOnly = true),
            MemeItem(id = "d", name = "D", uri = "content://d", trashed = true)
        )
        val stats = computeStats(rich, categoryCount = 5, pendingLeafGif = 2)
        assertEquals(1, stats.images); assertEquals(1, stats.links)
        assertEquals(1, stats.pinterest); assertEquals(1, stats.boards)
        assertEquals(1, stats.ideas); assertEquals(1, stats.trashed)
        assertEquals(2, stats.pendingLeafGif)
        assertEquals(listOf("Chats" to 2), boardCounts(rich))
        assertEquals("1.5 Mo", formatBytes(1536L * 1024))
    }

    @Test fun displayNameAndMime() {
        assertEquals("mon meme", cleanDisplayName("dossier/mon meme.jpg"))
        assertTrue(cleanDisplayName(null).isNotBlank())
        assertTrue(isAcceptedImageMime("image/jpeg"))
        assertTrue(isAcceptedImageMime("image/png"))
        assertFalse(isAcceptedImageMime("image/gif"))
        assertFalse(isAcceptedImageMime("video/mp4"))
        assertFalse(isAcceptedImageMime(null))
    }
}
