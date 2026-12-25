package com.forevercast.app

import com.forevercast.app.dlna.DlnaControlClient
import com.forevercast.app.dlna.UpnpXmlParser
import com.forevercast.app.model.DlnaDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpnpXmlParserTest {

    @Test
    fun parsesForeverPremiumXDescriptionAndResolvesUrls() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>Forever Premium X</friendlyName>
                <manufacturer>Forever DVB</manufacturer>
                <modelName>Premium X HD</modelName>
                <UDN>uuid:12345678-1234-1234-1234-1234567890ab</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/AVTransport1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>upnp/control/RenderingControl1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
                    <controlURL>/upnp/control/ConnectionManager1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()

        val device = UpnpXmlParser.parseDeviceDescription(
            xml = xml,
            descriptionUrl = "http://192.168.1.50:49152/dmr/description.xml"
        )
        assertNotNull(device)
        device!!
        assertEquals("Forever Premium X", device.friendlyName)
        assertEquals("192.168.1.50", device.ipAddress)
        assertTrue(device.isForeverHint)
        assertEquals("http://192.168.1.50:49152/upnp/control/AVTransport1", device.avTransportControlUrl)
        assertEquals("http://192.168.1.50:49152/dmr/upnp/control/RenderingControl1", device.renderingControlUrl)
        assertEquals("http://192.168.1.50:49152/upnp/control/ConnectionManager1", device.connectionManagerUrl)
    }

    @Test
    fun parsesNestedMediaRendererAndUrlBase() {
        val xml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <URLBase>http://192.168.1.77:8080/</URLBase>
              <device>
                <deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
                <friendlyName>Living Room Box</friendlyName>
                <deviceList>
                  <device>
                    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                    <friendlyName>STB Renderer</friendlyName>
                    <UDN>uuid:nested-1</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                        <controlURL>/avt</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val device = UpnpXmlParser.parseDeviceDescription(xml, "http://192.168.1.77:8080/root.xml")
        assertNotNull(device)
        assertEquals("STB Renderer", device!!.friendlyName)
        assertEquals("http://192.168.1.77:8080/avt", device.avTransportControlUrl)
        assertTrue(device.isForeverHint)
    }

    @Test
    fun extractsUpnpFaultTags() {
        val fault = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body><s:Fault><detail>
                <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
                  <errorCode>714</errorCode>
                  <errorDescription>Illegal MIME-type</errorDescription>
                </UPnPError>
              </detail></s:Fault></s:Body>
            </s:Envelope>
        """.trimIndent()
        assertEquals("714", UpnpXmlParser.extractFirstTagValue(fault, "errorCode"))
        assertEquals("Illegal MIME-type", UpnpXmlParser.extractFirstTagValue(fault, "errorDescription"))
    }

    @Test
    fun rejectsMalformedOrXxeXml() {
        val xxe = """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><root>&xxe;</root>"""
        assertNull(UpnpXmlParser.parseDeviceDescription(xxe, "http://192.168.1.2/desc.xml"))
    }

    @Test
    fun dlnaClientRefusesDirectM3u8() = runTest {
        val client = DlnaControlClient()
        val dev = DlnaDevice(
            udn = "uuid:test",
            friendlyName = "Forever Premium X",
            ipAddress = "192.168.1.50",
            descriptionUrl = "http://192.168.1.50/desc.xml",
            avTransportControlUrl = "http://192.168.1.50/avt"
        )
        var threw = false
        try {
            client.setAvTransportUri(
                device = dev,
                uri = "https://example.com/live/channel.m3u8?token=abc",
                mimeType = "video/mp2t",
                title = "Live"
            )
        } catch (e: IllegalArgumentException) {
            threw = true
            assertTrue(e.message!!.contains("M3U8", ignoreCase = true))
        }
        assertTrue(threw)
        assertFalse(client.buildDidlLite("http://192.168.1.5/s.ts", "video/mp2t", "A & B", false, 1000, 5000, true).contains("A & B"))
    }
}
