package com.leafvibe.leafmeme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinterestLogicTest {

    @Test fun extractUrlsFromSharedText() {
        val text = "Regarde ça https://pin.it/abc123 et " +
            "(https://www.pinterest.fr/pin/123456789/) merci."
        assertEquals(
            listOf("https://pin.it/abc123", "https://www.pinterest.fr/pin/123456789/"),
            extractUrls(text))
        assertTrue(extractUrls("aucun lien").isEmpty())
        assertTrue(extractUrls(null).isEmpty())
    }

    @Test fun classifyPinterestLinks() {
        assertEquals(LinkKind.PINTEREST_PIN,
            classifyUrl("https://www.pinterest.fr/pin/123456789/"))
        assertEquals(LinkKind.PINTEREST_PIN, classifyUrl("https://pin.it/abc123"))
        assertEquals(LinkKind.PINTEREST_IMAGE,
            classifyUrl("https://i.pinimg.com/originals/ab/cd/chat.jpg"))
        assertEquals(LinkKind.GIF_URL,
            classifyUrl("https://i.pinimg.com/originals/ab/cd/danse.gif"))
        assertEquals(LinkKind.VIDEO_URL, classifyUrl("https://example.com/clip.mp4"))
        assertEquals(LinkKind.IMAGE_URL, classifyUrl("https://example.com/chat.png"))
        assertEquals(LinkKind.NOT_URL, classifyUrl("pas une adresse"))
        assertTrue(isPinterestUrl("https://fr.pinterest.com/pin/1/"))
    }

    @Test fun titleOnlyWhenUrlCarriesIt() {
        assertEquals("Chat drole",
            titleFromUrl("https://www.pinterest.fr/pin/chat-drole--123456/"))
        assertEquals("", titleFromUrl("https://www.pinterest.fr/pin/123456789/"))
        assertEquals("", titleFromUrl("https://pin.it/abc123"))
        assertEquals("",
            titleFromUrl("https://i.pinimg.com/originals/a1b2c3d4e5f6.jpg"))
    }

    @Test fun exchangeRoundTripKeepsMetadata() {
        val items = listOf(
            ExchangeItem("image", "Chat \"étonné\"", "Desc\nligne", "Humour",
                "Chats", "https://www.pinterest.fr/pin/1/",
                "https://i.pinimg.com/originals/chat.jpg"),
            ExchangeItem("video", "Danse", "", "", "Clips",
                "https://www.pinterest.fr/pin/2/", "https://example.com/danse.mp4"),
            ExchangeItem("gif", "", "", "", "", "", "https://example.com/x.gif")
        )
        val parsed = parseExchange(buildExchangeJson(items))
        assertEquals(items, parsed)
        val (images, others) = splitExchange(parsed!!)
        assertEquals(1, images.size)
        assertEquals(listOf("video", "gif"), others.map { it.type })
        assertEquals("Humour", images[0].categoryOrBoard)
        assertEquals("Clips", others[0].categoryOrBoard)
    }

    @Test fun exchangeRejectsOtherFormats() {
        assertNull(parseExchange("""{"app":"LeafMeme","items":[]}"""))
        assertNull(parseExchange("pas du json"))
        assertEquals(emptyList<ExchangeItem>(),
            parseExchange("""{"format":"leaf-pinterest-exchange","version":1,"items":[]}"""))
    }

    @Test fun recoveryExtractionWithBoards() {
        val json = """
        {"boards":[
          {"name":"Chats drôles","pins":[
            {"title":"Chat étonné","description":"Il regarde",
             "pinUrl":"https://www.pinterest.fr/pin/111/",
             "imageUrl":"https://i.pinimg.com/originals/chat.jpg"},
            {"title":"Danse","url":"https://www.pinterest.fr/pin/222/",
             "mediaUrl":"https://example.com/danse.mp4","type":"video"}
          ]},
          {"name":"Idées","pins":[
            {"name":"Sans titre source","link":"https://pin.it/xyz"}
          ]}
        ]}
        """.trimIndent()
        val items = extractRecoveryItems(json)
        assertEquals(3, items.size)
        val chat = items.first { it.title == "Chat étonné" }
        assertEquals("Chats drôles", chat.board)
        assertEquals("Il regarde", chat.description)
        assertEquals("image", chat.type)
        val danse = items.first { it.title == "Danse" }
        assertEquals("video", danse.type)
        assertTrue(danse.isForLeafGif)
        val sansTitre = items.first { it.sourceUrl == "https://pin.it/xyz" }
        assertEquals("Idées", sansTitre.board)
        // Métadonnée absente de la source : jamais inventée.
        assertEquals("", sansTitre.description)
    }

    @Test fun mediaTypeNormalization() {
        assertEquals("image", normalizeMediaType("photo", "", ""))
        assertEquals("gif", normalizeMediaType("image/gif", "", ""))
        assertEquals("video", normalizeMediaType("", "https://x.fr/a.webm", ""))
        assertEquals("", normalizeMediaType("", "https://pin.it/abc", ""))
    }
}
