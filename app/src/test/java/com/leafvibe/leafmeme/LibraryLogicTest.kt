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
