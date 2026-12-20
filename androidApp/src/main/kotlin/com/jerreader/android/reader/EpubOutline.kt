package com.jerreader.android.reader

import android.util.Xml
import java.io.File
import java.net.URI
import java.util.zip.ZipFile
import org.readium.r2.shared.publication.Href
import org.readium.r2.shared.publication.Link
import org.xmlpull.v1.XmlPullParser

/** Read only declared navigation resources. Never extract an entry or follow an external URL. */
internal object EpubOutline {
    const val GROUP = "jerreader:heading"

    fun displayTitle(outlineTitle: String?, fallback: String): String =
        outlineTitle?.trim()?.takeIf(String::isNotEmpty) ?: fallback

    private const val MAX_BYTES = 2 * 1024 * 1024
    private class Node(val name: String, val attributes: Map<String, String>) {
        val children = mutableListOf<Node>()
        val label = StringBuilder()
        fun child(tag: String) = children.firstOrNull { it.name == tag }
        fun nested(tag: String): Sequence<Node> = sequence {
            for (child in children) {
                if (child.name == tag) yield(child)
                yieldAll(child.nested(tag))
            }
        }
    }

    private fun read(zip: ZipFile, path: String): Node {
        val entry = requireNotNull(zip.getEntry(path))
        require(entry.size in 1L..MAX_BYTES.toLong())
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        val root = Node("", emptyMap())
        val stack = mutableListOf(root)
        var remaining = 12000
        zip.getInputStream(entry).use { input ->
            // Also cap inflated bytes when the archive's length metadata is wrong.
            val bytes = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                require(bytes.size() + n <= MAX_BYTES)
                bytes.write(chunk, 0, n)
            }
            parser.setInput(bytes.toByteArray().inputStream(), null)
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        require(stack.size <= 40 && --remaining > 0)
                        val node = Node(parser.name, (0 until parser.attributeCount).associate {
                            parser.getAttributeName(it) to parser.getAttributeValue(it)
                        })
                        stack.last().children.add(node)
                        stack.add(node)
                    }
                    XmlPullParser.TEXT -> if (stack.last().label.length < 512)
                        stack.last().label.append(parser.text.take(512))
                    XmlPullParser.END_TAG -> {
                        val child = stack.removeAt(stack.lastIndex)
                        if (stack.last().label.length < 512 && child.name !in listOf("ol", "navPoint"))
                            stack.last().label.append(child.label.take(512))
                    }
                }
            }
        }
        return root
    }

    private fun resolvePath(base: String, ref: String): URI? = runCatching {
        val uri = URI(null, null, base, null).resolve(ref.replace(" ", "%20")).normalize()
        uri.takeIf { !it.isAbsolute && it.authority == null && !it.path.startsWith("/") &&
            it.path.split('/').none { part -> part == ".." || '\\' in part } }
    }.getOrNull()

    fun resolve(file: File, declared: List<Link>, spine: List<Link>): List<Link> {
        if (spine.isEmpty()) return declared
        fun key(link: Link) = link.url().toString().substringBefore('#').substringBefore('?').removePrefix("/")
        val byPath = spine.associateBy { android.net.Uri.decode(key(it)) }
        fun group(title: String?, children: List<Link>): Link? =
            children.firstOrNull()?.copy(title = title, rels = setOf(GROUP), children = children)
        fun checked(links: List<Link>, depth: Int): List<Link> =
            if (depth > 24) emptyList() else links.mapNotNull {
                val children = checked(it.children, depth + 1)
                if (android.net.Uri.decode(key(it)) in byPath) it.copy(children = children)
                else group(it.title, children)
            }
        val primary = checked(declared, 0)
        if (primary.isNotEmpty()) return primary
        val recovered = runCatching {
            ZipFile(file).use { zip ->
                val opfPath = read(zip, "META-INF/container.xml").nested("rootfile").first().attributes.getValue("full-path")
                val packageDoc = read(zip, opfPath)
                val tocId = packageDoc.nested("spine").firstOrNull()?.attributes?.get("toc")
                val manifest = packageDoc.nested("item").toList()
                val ncx = manifest.firstOrNull { tocId != null && it.attributes["id"] == tocId }
                    ?: manifest.firstOrNull { it.attributes["media-type"] == "application/x-dtbncx+xml" }
                val nav = manifest.firstOrNull { "nav" in it.attributes["properties"].orEmpty().split(' ') }
                for (item in listOfNotNull(ncx, nav)) {
                    val path = resolvePath(opfPath, item.attributes["href"] ?: continue)?.path ?: continue
                    val tree = runCatching { read(zip, path) }.getOrNull() ?: continue
                    val legacy = item === ncx
                    val container = if (legacy) tree.nested("navMap").firstOrNull() else
                        tree.nested("nav").firstOrNull {
                            it.attributes["id"] == "toc" || "toc" in it.attributes["type"].orEmpty().split(' ')
                        }?.child("ol")
                    fun entries(parent: Node): List<Link> = parent.children.filter {
                        it.name == if (legacy) "navPoint" else "li"
                    }.mapNotNull { row ->
                        val children = if (legacy) entries(row) else row.child("ol")?.let(::entries).orEmpty()
                        val title = (if (legacy) row.child("navLabel") else row.child("a") ?: row.child("span"))
                            ?.label?.toString()?.trim()?.take(256)
                        val ref = if (legacy) row.child("content")?.attributes?.get("src") else row.child("a")?.attributes?.get("href")
                        val target = ref?.let { resolvePath(path, it) }
                        val link = byPath[target?.path] ?: return@mapNotNull group(title, children)
                        val fragment = target?.rawFragment?.let { "#$it" }.orEmpty()
                        val href = Href(key(link) + fragment) ?: return@mapNotNull null
                        link.copy(href = href, title = title ?: link.title, children = children)
                    }
                    val links = container?.let(::entries).orEmpty()
                    if (links.isNotEmpty()) return@use links
                }
                emptyList()
            }
        }.getOrNull().orEmpty()
        return recovered.ifEmpty {
            if (spine.size == 1) emptyList() else spine.mapIndexed { index, link ->
                link.copy(title = link.title?.takeIf { it.isNotBlank() } ?: "第 ${index + 1} 节", children = emptyList())
            }
        }
    }
}
