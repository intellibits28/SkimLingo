package ai.voxnexus.mt.demo.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ValuesMyLocalizationTest {
    private fun resolveResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        )
        return candidates.firstOrNull { File(it, "values/strings.xml").isFile }
            ?: error("Could not locate src/main/res from working dir ${File(".").absolutePath}")
    }

    private fun parseResources(file: File): ResourceCatalog {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = doc.documentElement
        val translatableFalse = mutableSetOf<String>()
        val strings = linkedMapOf<String, String>()
        val plurals = linkedMapOf<String, MutableMap<String, String>>()

        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val el = node as Element
            when (el.tagName) {
                "string" -> {
                    val name = el.getAttribute("name")
                    if (el.getAttribute("translatable") == "false") {
                        translatableFalse.add(name)
                    } else {
                        strings[name] = el.textContent
                    }
                }
                "plurals" -> {
                    val name = el.getAttribute("name")
                    val items = linkedMapOf<String, String>()
                    val itemNodes = el.getElementsByTagName("item")
                    for (j in 0 until itemNodes.length) {
                        val item = itemNodes.item(j) as Element
                        items[item.getAttribute("quantity")] = item.textContent
                    }
                    plurals[name] = items
                }
            }
        }
        return ResourceCatalog(strings = strings, plurals = plurals, translatableFalse = translatableFalse)
    }

    private fun extractFormatTokens(text: String): List<String> =
        Regex("%(?:[1-9][0-9]*\\$)?[sd%]").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun allTranslatableStringsAndPluralsMatchWithValidSpecifiers() {
        val resDir = resolveResDir()
        val defaultRes = parseResources(File(resDir, "values/strings.xml"))
        val myRes = parseResources(File(resDir, "values-my/strings.xml"))

        assertEquals(defaultRes.strings.keys, myRes.strings.keys)
        assertTrue(
            "values-my must omit translatable=false keys",
            myRes.strings.keys.intersect(defaultRes.translatableFalse).isEmpty(),
        )
        assertEquals(defaultRes.plurals.keys, myRes.plurals.keys)

        for ((key, defaultText) in defaultRes.strings) {
            val myText = myRes.strings.getValue(key)
            assertTrue("Blank translation for $key", myText.isNotBlank())
            assertEquals(
                "Format specifier mismatch for $key",
                extractFormatTokens(defaultText),
                extractFormatTokens(myText),
            )
        }

        for ((key, defaultItems) in defaultRes.plurals) {
            val myItems = myRes.plurals.getValue(key)
            val otherDefault = defaultItems.getValue("other")
            val otherMy = myItems["other"] ?: error("Missing quantity='other' in plurals/$key")
            assertTrue("Blank plurals/other for $key", otherMy.isNotBlank())
            assertEquals(
                "Plurals format specifier mismatch for $key",
                extractFormatTokens(otherDefault),
                extractFormatTokens(otherMy),
            )
        }
    }

    @Test
    fun usesPureUnicodeMyanmarWithoutZawgyi() {
        val resDir = resolveResDir()
        val myRes = parseResources(File(resDir, "values-my/strings.xml"))
        val myanmarScriptRegex = Regex("[\\u1000-\\u109F]")
        val zawgyiOnlyRegex = Regex("[\\u106A-\\u106D\\u107D\\u108F\\u1094-\\u1097\\uE000-\\uF8FF]")
        val zawgyiVisualERegex = Regex("(?<![\\u1000-\\u1021\\u1039\\u103B-\\u103E])\\u1031[\\u1000-\\u1021]")
        val zawgyiVisualRaRegex = Regex("(?<![\\u1000-\\u1021\\u1039])\\u103C[\\u1000-\\u1021]")
        val zawgyiDoubleMedialRegex = Regex("\\u103B\\u103C|\\u103C\\u103B")

        var myanmarEntries = 0
        val allValues = myRes.strings.entries.map { it.key to it.value } +
            myRes.plurals.flatMap { (name, items) -> items.map { (q, v) -> "$name[$q]" to v } }

        for ((key, value) in allValues) {
            if (myanmarScriptRegex.containsMatchIn(value)) {
                myanmarEntries++
            }
            assertTrue("Zawgyi-only or PUA codepoint detected in $key", !zawgyiOnlyRegex.containsMatchIn(value))
            assertTrue(
                "Visual-order Zawgyi vowel E detected in $key",
                !zawgyiVisualERegex.containsMatchIn(value),
            )
            assertTrue(
                "Visual-order Zawgyi medial Ra detected in $key",
                !zawgyiVisualRaRegex.containsMatchIn(value),
            )
            assertTrue(
                "Invalid Zawgyi double medial detected in $key",
                !zawgyiDoubleMedialRegex.containsMatchIn(value),
            )
        }
        assertTrue("Expected extensive Myanmar script coverage, found $myanmarEntries", myanmarEntries >= 250)
    }

    private data class ResourceCatalog(
        val strings: Map<String, String>,
        val plurals: Map<String, Map<String, String>>,
        val translatableFalse: Set<String>,
    )
}
