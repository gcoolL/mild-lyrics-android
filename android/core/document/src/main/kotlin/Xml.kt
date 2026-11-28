package lyrics.document

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import javax.xml.parsers.DocumentBuilderFactory
import java.io.ByteArrayInputStream

/**
 * Just enough of ElementTree to port the TTML reader without rewriting it.
 *
 * Python's parser hands an element two pieces of text: `text`, what sits
 * between the start tag and the first child, and `tail`, what sits after the
 * end tag before the next sibling. The TTML reader leans on both -- a word
 * break is read from whether a span's tail has whitespace in it -- so the same
 * two are provided here rather than approximated.
 *
 * DOM is used because it is on Android and on the JVM alike. A pull parser
 * would be lighter, but the reader walks backwards and sideways through the
 * tree, and rebuilding that on a forward-only parser would be a redesign.
 */
internal class El(val node: Element) {

    /** Local name. Sources disagree about namespaces: amll-ttml-db writes its
     * `<div>` with `xmlns=""` so the lines are in no namespace at all, while
     * Apple's own files keep everything in the TTML one. */
    val tag: String get() = node.localName ?: node.nodeName.substringAfterLast(':')

    /** Attribute by local name, whatever prefix the file bound it to. */
    fun attr(name: String): String? {
        val attrs = node.attributes ?: return null
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val local = a.localName ?: a.nodeName.substringAfterLast(':')
            if (local == name) return a.nodeValue
        }
        return null
    }

    /** Text between the start tag and the first element child. */
    val text: String
        get() {
            val out = StringBuilder()
            var n: Node? = node.firstChild
            while (n != null && n.nodeType != Node.ELEMENT_NODE) {
                if (n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) {
                    out.append(n.nodeValue)
                }
                n = n.nextSibling
            }
            return out.toString()
        }

    /** Text after the end tag, before the next element sibling. */
    val tail: String
        get() {
            val out = StringBuilder()
            var n: Node? = node.nextSibling
            while (n != null && n.nodeType != Node.ELEMENT_NODE) {
                if (n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) {
                    out.append(n.nodeValue)
                }
                n = n.nextSibling
            }
            return out.toString()
        }

    val children: List<El>
        get() {
            val out = mutableListOf<El>()
            var n: Node? = node.firstChild
            while (n != null) {
                if (n.nodeType == Node.ELEMENT_NODE) out.add(El(n as Element))
                n = n.nextSibling
            }
            return out
        }

    /** Every piece of text inside, in order: own text, then each child's. */
    fun itertext(): String {
        val out = StringBuilder(text)
        for (c in children) {
            out.append(c.itertext())
            out.append(c.tail)
        }
        return out.toString()
    }

    /** This element and every descendant, in document order. */
    fun iter(): Sequence<El> = sequence {
        yield(this@El)
        for (c in children) yieldAll(c.iter())
    }

    companion object {
        fun parse(xml: String): El? = try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            // Nothing here should ever reach out for a DTD: these documents
            // come off the network.
            runCatching {
                f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
            runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            val doc: Document = f.newDocumentBuilder()
                .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            El(doc.documentElement)
        } catch (_: Throwable) {
            null
        }
    }
}
