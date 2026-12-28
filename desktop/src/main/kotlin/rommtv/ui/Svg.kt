package rommtv.ui

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * RomM's icons keep their colors in a style sheet inside the file (`.cls-1 { fill: #4d4c4d; }`), which the
 * drawing library ignores and so paints black. This writes those colors onto the shapes themselves.
 */
object Svg {
    private val comment = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
    private val rule = Regex("([^{}]+)\\{([^}]*)\\}")

    fun plain(bytes: ByteArray): ByteArray {
        if ("<style" !in bytes.decodeToString()) return bytes
        val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        // Never fetches anything a file points to
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        val doc = builder.parse(ByteArrayInputStream(bytes))
        val all = doc.getElementsByTagName("*").let { list -> (0 until list.length).map { list.item(it) as Element } }
        val sheets = all.filter { it.localName == "style" }

        val rules =
            sheets.flatMap { sheet ->
                rule.findAll(comment.replace(sheet.textContent, "")).flatMap { r ->
                    val settings = settings(r.groupValues[2])
                    r.groupValues[1].split(",").map { it.trim().removePrefix(".") to settings }
                }
            }
        for (e in all) {
            val classes = e.getAttribute("class").split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (classes.isEmpty()) continue
            // Later rules win over earlier ones, and a shape's own style wins over them all
            val found = LinkedHashMap<String, String>()
            for ((name, settings) in rules) if (name in classes) found += settings
            found += settings(e.getAttribute("style"))
            e.removeAttribute("style")
            found.forEach { (key, value) -> e.setAttribute(key, value) }
        }
        sheets.forEach { it.parentNode.removeChild(it) }
        return ByteArrayOutputStream().also { TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(it)) }.toByteArray()
    }

    private fun settings(text: String): Map<String, String> =
        text.split(";").filter { ":" in it }.associate { it.substringBefore(":").trim() to it.substringAfter(":").trim() }
}
