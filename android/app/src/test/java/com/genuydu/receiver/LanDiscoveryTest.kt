package com.genuydu.receiver

import com.genuydu.receiver.domain.LanDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanDiscoveryTest {

    @Test
    fun ssdpYanitAyrimi() {
        val text = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age=1800
            LOCATION: http://192.168.1.50:1900/description.xml
            ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1
            SERVER: Linux/4.4 UPnP/1.0 minisatip/1.0
            USN: uuid:1234::urn:schemas-upnp-org:device:InternetGatewayDevice:1
        """.trimIndent()
        val headers = LanDiscovery.parseSsdpResponse(text)
        assertEquals("http://192.168.1.50:1900/description.xml", headers["location"])
        assertTrue(LanDiscovery.messageLooksLikeSatIp(headers))
    }

    @Test
    fun alakasizCihazElendi() {
        val headers = mapOf(
            "st" to "urn:schemas-upnp-org:service:ContentDirectory:1",
            "server" to "Samsung SmartTV"
        )
        assertFalse(LanDiscovery.messageLooksLikeSatIp(headers))
    }

    @Test
    fun aciklamaXmlIleTespit() {
        val xml = """<root><device><friendlyName>minisatip server (SATIP)</friendlyName></device></root>"""
        assertTrue(LanDiscovery.messageLooksLikeSatIp(emptyMap(), xml))
    }
}
