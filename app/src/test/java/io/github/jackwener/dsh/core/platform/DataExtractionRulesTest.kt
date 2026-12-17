package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Batch 6 (#6): both cloud backup and device-to-device transfer must exclude every data domain DSH
 * declares. device-transfer used to exclude only root, which let D2D carry files/databases/prefs
 * out of the device while cloud backup already excluded them.
 */
class DataExtractionRulesTest {
    private val res = File("src/main/res")

    @Test fun bothSectionsExcludeEveryDomain() {
        val xml = File(res, "xml/data_extraction_rules.xml").readText()
        val sections = Regex("""<(cloud-backup|device-transfer)>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }.toList().toMap()
        assertEquals(setOf("cloud-backup", "device-transfer"), sections.keys)
        for ((section, body) in sections) {
            val domains = Regex("""<exclude domain="([^"]+)" path="\.""")
                .findAll(body).map { it.groupValues[1] }.toSet()
            for (d in listOf("root", "file", "database", "sharedpref")) {
                assertTrue("$section must exclude $d", domains.contains(d))
            }
        }
    }
}
