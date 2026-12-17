package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Batch 6 (#6): both cloud backup and device-to-device transfer must exclude every data domain DSH
 * declares. device-transfer used to exclude only root, which let D2D carry files/databases/prefs
 * out of the device while cloud backup already excluded them.
 */
class DataExtractionRulesTest {
    private val res = File("src/main/res")

    @Test fun bothSectionsExcludeEveryDomain() {
        // Parse the XML instead of pattern-matching the raw text: a commented-out tag or an
        // attribute written in another order must not make this guard pass or fail spuriously.
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(res, "xml/data_extraction_rules.xml"))
        val root = doc.documentElement
        assertEquals("data-extraction-rules", root.tagName)
        val sections = mutableMapOf<String, List<Pair<String, String>>>()
        for (node in 0 until root.childNodes.length) {
            val sec = root.childNodes.item(node) as? Element ?: continue
            val excludes = mutableListOf<Pair<String, String>>()
            for (c in 0 until sec.childNodes.length) {
                val el = sec.childNodes.item(c) as? Element ?: continue
                if (el.tagName == "exclude") excludes += (el.getAttribute("domain") to el.getAttribute("path"))
            }
            sections[sec.tagName] = excludes
        }
        assertEquals(setOf("cloud-backup", "device-transfer"), sections.keys)
        for ((section, excludes) in sections) {
            for (d in listOf("root", "file", "database", "sharedpref")) {
                assertTrue("$section must exclude the whole $d domain", excludes.contains(d to "."))
            }
        }
    }
}
