package com.forevercast.app.dlna

import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.network.NetworkUtils
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.ByteArrayInputStream
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure JVM UPnP Device Description XML parser (safe against XXE, supports nested devices).
 */
object UpnpXmlParser {

    private val FOREVER_KEYWORDS = listOf(
        "forever", "premium x", "premium-x", "premiumx",
        "sunplus", "gx6605", "ali ", "dvb", "sat receiver", "set-top", "stb"
    )

    fun parseDeviceDescription(
        xml: String,
        descriptionUrl: String,
        dialApplicationUrl: String? = null
    ): DlnaDevice? {
        val doc = parseXmlSafely(xml) ?: return null
        val urlBase = directChildText(doc.documentElement, "URLBase")?.takeIf { it.isNotBlank() }

        val candidateDevices = collectDevices(doc.documentElement)
        for (deviceEl in candidateDevices) {
            val services = collectDirectServices(deviceEl)
            val avTransport = services.firstOrNull {
                it.serviceType.contains("AVTransport", ignoreCase = true)
            } ?: continue

            val rendering = services.firstOrNull {
                it.serviceType.contains("RenderingControl", ignoreCase = true)
            }
            val connMgr = services.firstOrNull {
                it.serviceType.contains("ConnectionManager", ignoreCase = true)
            }

            val friendlyName = directChildText(deviceEl, "friendlyName")?.trim().orEmpty()
                .ifBlank { "DLNA Renderer" }
            val manufacturer = directChildText(deviceEl, "manufacturer")?.trim().orEmpty()
            val modelName = directChildText(deviceEl, "modelName")?.trim().orEmpty()
            val modelDescription = directChildText(deviceEl, "modelDescription")?.trim().orEmpty()
            val udn = directChildText(deviceEl, "UDN")?.trim().orEmpty()
                .ifBlank { descriptionUrl }

            val base = urlBase ?: descriptionUrl
            val avControlUrl = resolveUrl(base, avTransport.controlUrl) ?: continue
            val rcControlUrl = rendering?.controlUrl?.let { resolveUrl(base, it) }
            val cmControlUrl = connMgr?.controlUrl?.let { resolveUrl(base, it) }
            val ip = NetworkUtils.extractHost(descriptionUrl)
                .ifBlank { NetworkUtils.extractHost(avControlUrl) }

            val combined = "$friendlyName $manufacturer $modelName $modelDescription".lowercase()
            val isForeverHint = FOREVER_KEYWORDS.any { combined.contains(it) }

            return DlnaDevice(
                udn = udn,
                friendlyName = friendlyName,
                ipAddress = ip,
                descriptionUrl = descriptionUrl,
                avTransportControlUrl = avControlUrl,
                avTransportServiceType = avTransport.serviceType,
                renderingControlUrl = rcControlUrl,
                renderingControlServiceType = rendering?.serviceType,
                connectionManagerUrl = cmControlUrl,
                connectionManagerServiceType = connMgr?.serviceType,
                manufacturer = manufacturer,
                modelName = modelName,
                modelDescription = modelDescription,
                dialApplicationUrl = dialApplicationUrl,
                isForeverHint = isForeverHint
            )
        }
        return null
    }

    fun extractFirstTagValue(xml: String, localTagName: String): String? {
        val doc = parseXmlSafely(xml) ?: return null
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.localName ?: node.nodeName.substringAfter(':')
            if (name.equals(localTagName, ignoreCase = true)) {
                return node.textContent?.trim()
            }
        }
        return null
    }

    fun resolveUrl(baseUrl: String, relativeOrAbsolute: String): String? {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.isEmpty()) return null
        return try {
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                URI(baseUrl).resolve(trimmed).toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun escapeXml(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun parseXmlSafely(xml: String): Document? {
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { isExpandEntityReferences = false }
            }
            val builder = factory.newDocumentBuilder()
            val cleaned = xml.trim().removePrefix("\uFEFF")
            builder.parse(ByteArrayInputStream(cleaned.toByteArray(Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
    }

    private data class ServiceInfo(
        val serviceType: String,
        val controlUrl: String
    )

    private fun collectDevices(root: Element): List<Element> {
        val result = mutableListOf<Element>()
        val nodeList = root.getElementsByTagName("*")
        for (i in 0 until nodeList.length) {
            val node = nodeList.item(i)
            val local = node.localName ?: node.nodeName.substringAfter(':')
            if (local.equals("device", ignoreCase = true) && node is Element) {
                result.add(node)
            }
        }
        return result
    }

    private fun collectDirectServices(deviceEl: Element): List<ServiceInfo> {
        val services = mutableListOf<ServiceInfo>()
        val serviceListEl = directChildElement(deviceEl, "serviceList") ?: return services
        val children = serviceListEl.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            val local = node.localName ?: node.nodeName.substringAfter(':')
            if (local.equals("service", ignoreCase = true) && node is Element) {
                val type = directChildText(node, "serviceType")?.trim().orEmpty()
                val ctrl = directChildText(node, "controlURL")?.trim().orEmpty()
                if (type.isNotEmpty() && ctrl.isNotEmpty()) {
                    services.add(ServiceInfo(type, ctrl))
                }
            }
        }
        return services
    }

    private fun directChildElement(parent: Element, localName: String): Element? {
        val children: NodeList = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val name = node.localName ?: node.nodeName.substringAfter(':')
                if (name.equals(localName, ignoreCase = true)) {
                    return node as Element
                }
            }
        }
        return null
    }

    private fun directChildText(parent: Element, localName: String): String? {
        return directChildElement(parent, localName)?.textContent
    }
}
