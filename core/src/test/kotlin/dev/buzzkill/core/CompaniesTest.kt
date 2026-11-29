package dev.buzzkill.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompaniesTest {
    private val sigYaml = """
        company_identifiers:

          - value: 0x1157
            name: 'Springs Window Fashions, LLC'

          - value: 0x004C
            name: 'Apple, Inc.'

          - value: 0x0001
            name: 'O''Brien Ltd'
    """.trimIndent()

    private val ouiCsv = """
        Registry,Assignment,Organization Name,Organization Address
        MA-L,00000C,"Cisco Systems, Inc",170 West Tasman Dr. San Jose CA US 95134
        MA-L,3C5AB4,"Google, Inc.",1600 Amphitheatre Parkway Mountain View CA US 94043
    """.trimIndent()

    @Test fun parsesSig() {
        val c = CompanyParsers.parseSig(sigYaml)
        assertEquals(listOf("0x1157", "0x004C", "0x0001"), c.map { it.id })
        assertEquals("O'Brien Ltd", c[2].name)
    }

    @Test fun parsesOuiWithQuotedCommas() {
        val c = CompanyParsers.parseOui(ouiCsv)
        assertEquals("00:00:0C", c[0].id)
        assertEquals("Cisco Systems, Inc", c[0].name)
        assertEquals("3C:5A:B4", c[1].id)
        assertEquals("Google, Inc.", c[1].name)
    }

    @Test fun lookups() {
        val dir = CompanyDirectory(CompanyParsers.parseSig(sigYaml) + CompanyParsers.parseOui(ouiCsv))
        assertEquals("Apple, Inc.", dir.makerOf(Advert("7A:00:00:00:00:01", null, -50, manufacturerIds = listOf(0x4C)))?.name)
        assertEquals("Cisco Systems, Inc", dir.byAddress("00:00:0c:12:34:56")?.name)
        assertNull(dir.byAddress("02:00:0C:12:34:56")) // locally administered
        assertEquals(listOf("Apple, Inc."), dir.search("apple").map { it.name })
        assertEquals(1, dir.search("", Company.Source.IEEE_OUI, limit = 1).size)
    }
}
