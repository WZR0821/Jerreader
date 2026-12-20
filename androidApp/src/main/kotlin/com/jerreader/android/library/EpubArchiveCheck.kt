package com.jerreader.android.library

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Inspect the bounded staging copy, including archives whose container follows the cover. */
internal object EpubArchiveCheck {
    private const val CONTAINER = "META-INF/container.xml"
    private const val MAX_CONTAINER = 1024 * 1024

    fun accepts(file: File): Boolean = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(CONTAINER) ?: return false
            if (entry.size !in 1L..MAX_CONTAINER.toLong()) return false
            val bytes = zip.getInputStream(entry).use { input ->
                val data = ByteArray(entry.size.toInt())
                java.io.DataInputStream(input).readFully(data)
                if (input.read() != -1) return false
                data
            }
            // Container metadata never needs entity declarations, including UTF-16 XML.
            if (String(bytes, Charsets.ISO_8859_1).replace("\u0000", "").contains("<!DOCTYPE", true)) return false
            val stack = mutableListOf<String>()
            var found = false
            val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            parser.parse(bytes.inputStream(), object : DefaultHandler() {
                override fun resolveEntity(publicId: String?, systemId: String?) =
                    throw SAXException("External entity in EPUB container")

                override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                    stack.add(localName)
                    if (stack.size > 64) throw SAXException("Invalid EPUB container depth")
                    if (localName != "rootfile" || stack != listOf("container", "rootfiles", "rootfile")) return
                    val path = attributes.getValue("full-path") ?: return
                    if ('\\' in path || path.split('/').any { it.isEmpty() || it == ".." || it == "." }) return
                    val pkg = zip.getEntry(path) ?: return
                    if (!pkg.isDirectory && pkg.size > 0) found = true
                }

                override fun endElement(uri: String, localName: String, qName: String) {
                    stack.removeAt(stack.lastIndex)
                }
            })
            found
        }
    } catch (_: IOException) {
        false
    } catch (_: SAXException) {
        false
    }
}
