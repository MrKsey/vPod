package app.vpod.console.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM-тесты разбора `esxcli system service list` (этап 14). */
class ServiceListParserTest {

    @Test
    fun parseKeyValue_returnsServicesAndRunning() {
        val text = """
            Service: TSM-SSH
              Enabled: true
              Running: true

            Service: ntpd
              Enabled: false
              Running: false
        """.trimIndent()
        val list = ServiceListParser.parse(text)
        assertEquals(listOf("TSM-SSH", "ntpd"), list.map { it.id })
        assertEquals(listOf(true, false), list.map { it.running })
    }

    @Test
    fun parseTable_returnsServicesAndRunning() {
        val text = """
            Name                     Enabled  Running
            TSM-SSH                  true     true
            TSM                      true     false
            hostd                    true     true
        """.trimIndent()
        val list = ServiceListParser.parse(text)
        assertEquals(listOf("TSM-SSH", "TSM", "hostd"), list.map { it.id })
        assertEquals(listOf(true, false, true), list.map { it.running })
    }

    @Test
    fun parseEmpty_returnsEmpty() {
        assertEquals(emptyList<ServiceListParser.ServiceEntry>(), ServiceListParser.parse(""))
        assertEquals(emptyList<ServiceListParser.ServiceEntry>(), ServiceListParser.parse("random text"))
    }
}
