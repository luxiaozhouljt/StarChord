package com.starchord.app.core.remote

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.TrackSourceType
import com.starchord.app.core.text.MojibakeRepair
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CancellationException
import javax.xml.parsers.SAXParserFactory

class WebDavListingLimitExceeded : IllegalArgumentException("WebDAV 目录响应超出解析上限")

data class WebDavEntry(
    val href: String,
    val absoluteUrl: String,
    val name: String,
    val isDirectory: Boolean,
    val contentType: String?,
    val contentLength: Long,
    val resourcePath: String = name
)

data class WebDavDirectoryListing(
    val subdirectories: List<WebDavEntry>,
    val tracks: List<Track>
)

/**
 * Pure Kotlin/JVM WebDAV PROPFIND multistatus parser supporting Alist/OpenList,
 * Caddy, Rclone, Nginx WebDAV, Synology/QNAP/fnOS NAS.
 */
object WebDavProtocol {

    private val audioExtensions = setOf("flac", "wav", "mp3", "m4a", "aac", "ogg", "opus")
    private val coverFileNames = setOf("cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "front.png", "album.jpg")

    fun buildBasicAuthHeader(username: String, password: String): String? {
        if (username.isBlank() && password.isBlank()) return null
        val raw = "$username:$password".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun buildDirectoryUrl(server: RemoteServerConfig, relativeOrPath: String = server.rootPath): String {
        val base = SubsonicProtocol.normalizeBaseUrl(server.baseUrl).trimEnd('/')
        val trimmed = relativeOrPath.trim()
        if (trimmed.isEmpty() || trimmed == "/") return "$base/"
        val encodedPath = trimmed.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
        return "$base/$encodedPath/"
    }

    private fun encodePathSegment(segment: String): String {
        val sb = StringBuilder(segment.length)
        var i = 0
        while (i < segment.length) {
            val ch = segment[i]
            // Preserve existing percent-encoding (%XX)
            if (ch == '%' && i + 2 < segment.length &&
                segment[i + 1].isHexDigit() && segment[i + 2].isHexDigit()
            ) {
                sb.append(segment, i, i + 3)
                i += 3
                continue
            }
            if (isUnreservedOrSubDelim(ch)) {
                sb.append(ch)
            } else {
                val end = segment.offsetByCodePoints(i, 1)
                val bytes = segment.substring(i, end).toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    sb.append('%')
                    sb.append(String.format(Locale.US, "%02X", b.toInt() and 0xFF))
                }
                i = end
                continue
            }
            i++
        }
        return sb.toString()
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun isUnreservedOrSubDelim(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
            c == '-' || c == '.' || c == '_' || c == '~' ||
            c == '!' || c == '$' || c == '&' || c == '\'' ||
            c == '(' || c == ')' || c == '*' || c == '+' ||
            c == ',' || c == ';' || c == '=' || c == ':' || c == '@'

    /** Legacy display helper. A catalog commit must use [requireListing] and propagate failures. */
    fun parsePropfindXml(
        xmlContent: String,
        requestedDirUrl: String,
        server: RemoteServerConfig
    ): WebDavDirectoryListing = try {
        requireListing(xmlContent, requestedDirUrl, server)
    } catch (_: IllegalArgumentException) {
        WebDavDirectoryListing(emptyList(), emptyList())
    }

    /** An empty library still needs a valid, in-scope DAV response (normally the directory itself). */
    fun requireListing(
        rawXml: String,
        requestedUrl: String,
        server: RemoteServerConfig,
        checkActive: () -> Unit = {}
    ): WebDavDirectoryListing {
        val scope = WebDavScope(server)
        val requestedUri = requireNotNull(scope.checkedUri(requestedUrl)) { "WebDAV 目录未获授权" }
        // A PROPFIND target is a directory even when a server omitted its final slash.
        val directory = if (requestedUri.rawPath.endsWith('/')) requestedUri else {
            requireNotNull(scope.checkedUri(requestedUrl.substringBefore('?') + "/")) { "WebDAV 目录未获授权" }
        }
        val requestedPath = requestedUri.path.trimEnd('/')
        val root = parseDocument(rawXml, checkActive)
        require(root.isDav("multistatus") && root.children("error").isEmpty() && root.status() == null) {
            INVALID_LISTING
        }
        val responses = root.children("response")
        require(responses.isNotEmpty()) { INVALID_LISTING }
        val entries = mutableListOf<WebDavEntry>()
        var sawSelf = false
        var filtered = false

        for (response in responses) {
            checkActive()
            val hrefRaw = response.children("href").singleOrNull()?.textContent?.trim().orEmpty()
            require(hrefRaw.isNotEmpty()) { INVALID_LISTING }
            val resolvedUri = scope.resolve(directory, hrefRaw)
            if (resolvedUri == null) {
                // Known external references are not part of this library. A broken href is not evidence
                // of a missing song and must not shrink a previously complete catalog.
                try {
                    URI(hrefRaw.replace(" ", "%20"))
                } catch (_: URISyntaxException) {
                    throw IllegalArgumentException(INVALID_LISTING)
                }
                filtered = true
                continue
            }
            val properties = response.successfulProperties()
            fun property(name: String) = properties.firstNotNullOfOrNull { it.children(name).firstOrNull() }

            val entryPath = resolvedUri.path.trimEnd('/')
            if (entryPath == requestedPath) {
                sawSelf = true
                continue
            }

            val isCollection = resolvedUri.path.endsWith("/") ||
                property("resourcetype")?.children("collection")?.isNotEmpty() == true
            require(!isCollection || resolvedUri.rawQuery == null) { INVALID_LISTING }
            val contentType = property("getcontenttype")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            val contentLength = property("getcontentlength")?.textContent?.trim()?.toLongOrNull() ?: 0L
            val filename = entryPath.substringAfterLast('/')
            val label = property("displayname")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            // A friendly display label may omit the audio extension. Keep matching by filename
            // so a change in optional metadata cannot remove tracks and sidecars from the catalog.
            val extension = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val displayName = when {
                label == null -> filename
                isCollection -> label
                '.' !in label && '.' in filename -> filename
                filename.lowercase(Locale.ROOT) in coverFileNames -> filename
                (extension in audioExtensions || extension == "lrc") &&
                    !label.substringAfterLast('.', "").equals(extension, ignoreCase = true) -> filename
                else -> label
            }

            entries += WebDavEntry(
                href = hrefRaw,
                absoluteUrl = resolvedUri.toASCIIString(),
                name = displayName,
                isDirectory = isCollection,
                contentType = contentType,
                contentLength = contentLength,
                resourcePath = entryPath
            )
        }

        require(entries.isNotEmpty() || (sawSelf && !filtered)) { INVALID_LISTING }
        val dirs = entries.filter { it.isDirectory }
        val files = entries.filterNot { it.isDirectory }

        val folderCoverUrl = files.firstOrNull {
            it.name.lowercase(Locale.ROOT) in coverFileNames
        }?.absoluteUrl

        // displayname may be a friendly label. Match the actual siblings by decoded path,
        // preferring exact case and retaining case-insensitive fallback only when unambiguous.
        fun WebDavEntry.stem() = resourcePath.substringBeforeLast('/') + "/" +
            resourcePath.substringAfterLast('/').substringBeforeLast('.')
        fun String.foldFilename() = substringBeforeLast('/') + "/" + substringAfterLast('/').lowercase(Locale.ROOT)
        val lyrics = files.filter { it.name.endsWith(".lrc", ignoreCase = true) }
            .distinctBy { it.absoluteUrl }
        val byPath = lyrics.groupBy { it.stem() }
        val byFoldedPath = lyrics.groupBy { it.stem().foldFilename() }
        val audio = files.filter { it.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in audioExtensions }
        val ambiguous = if (lyrics.isEmpty()) emptySet() else audio.asSequence().map { it.stem() }
            .distinct().groupingBy { it.foldFilename() }.eachCount().filterValues { it > 1 }.keys

        val folderLabel = requestedPath.substringAfterLast('/').ifBlank { server.name }

        val tracks = audio.map { file ->
            val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)

            val baseName = file.name.substringBeforeLast('.')
            val (artist, title) = splitArtistTitle(baseName)
            val lrcUrl = if (lyrics.isEmpty()) null else {
                val path = file.stem()
                val key = path.foldFilename()
                val match = byPath[path] ?: if (key !in ambiguous) byFoldedPath[key] else null
                match?.singleOrNull()?.absoluteUrl
            }

            Track(
                id = "dav_${server.id}_${Track.shortHash(file.absoluteUrl)}",
                title = MojibakeRepair.fixGbkMojibake(title),
                artist = MojibakeRepair.fixGbkMojibake(artist),
                album = MojibakeRepair.fixGbkMojibake(folderLabel),
                uri = file.absoluteUrl,
                durationMs = 0L,
                artworkUri = folderCoverUrl,
                sourceType = TrackSourceType.WEBDAV,
                mimeType = file.contentType,
                fileSuffix = ext,
                folderName = folderLabel,
                sidecarLyricUri = lrcUrl,
                remoteServerId = server.id
            )
        }

        return WebDavDirectoryListing(subdirectories = dirs, tracks = tracks)
    }

    private fun splitArtistTitle(baseName: String): Pair<String, String> {
        val cleaned = baseName.replace(Regex("^\\d{1,3}\\s*[-._]\\s*"), "").trim()
        val dashIdx = cleaned.indexOf(" - ")
        return if (dashIdx > 0) {
            val artist = cleaned.substring(0, dashIdx).trim().ifEmpty { "未知艺术家" }
            val title = cleaned.substring(dashIdx + 3).trim().ifEmpty { cleaned }
            artist to title
        } else {
            "未知艺术家" to cleaned.ifEmpty { baseName }
        }
    }

    private const val INVALID_LISTING = "WebDAV 目录响应无效或不完整"
    private val statusLine = Regex("""HTTP/\d+(?:\.\d+)?\s+(\d{3})(?:\s+.*)?""", RegexOption.IGNORE_CASE)

    private const val MAX_RESPONSES = 10_000
    private const val MAX_DEPTH = 32
    private const val MAX_ELEMENTS = 150_000
    private const val MAX_FIELD_CHARS = 64 * 1024

    private class Element(val namespace: String?, val name: String) {
        val children = ArrayList<Element>(0)
        private var text: StringBuilder? = null
        val textContent: String get() = text?.toString().orEmpty()

        fun isDav(expected: String) = name == expected && (namespace == "DAV:" || namespace.isNullOrEmpty())
        fun children(name: String) = children.filter { it.isDav(name) }

        fun append(chars: CharArray, start: Int, length: Int) {
            when (name) {
                "href", "status", "displayname", "getcontenttype", "getcontentlength" -> {
                    val buffer = text ?: StringBuilder().also { text = it }
                    if (length > MAX_FIELD_CHARS - buffer.length) throw WebDavListingLimitExceeded()
                    buffer.append(chars, start, length)
                }
            }
        }
    }

    // Bound construction during SAX callbacks instead of allocating a DOM before counting nodes.
    // Read characters from a StringReader only. DTDs are rejected before invoking any provider,
    // including Android implementations without a disallow-doctype-decl feature.
    private fun parseDocument(raw: String, checkActive: () -> Unit): Element {
        checkActive()
        if (raw.length > 8 * 1024 * 1024) throw WebDavListingLimitExceeded()
        require(raw.isNotBlank() && !raw.contains("<!DOCTYPE", ignoreCase = true)) { INVALID_LISTING }
        val root = Element(null, "")
        val stack = ArrayDeque<Element>().apply { add(root) }
        var elements = 0
        var responses = 0
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String, qName: String?, attributes: Attributes) {
                if (++elements > MAX_ELEMENTS || stack.size > MAX_DEPTH) throw WebDavListingLimitExceeded()
                if (elements % 128 == 0) checkActive()
                if (uri == "http://www.w3.org/2001/XInclude") throw SAXException()
                if (localName == "response" && ++responses > MAX_RESPONSES) throw WebDavListingLimitExceeded()
                val element = Element(uri, localName)
                stack.last().children.add(element)
                stack.addLast(element)
            }

            override fun characters(chars: CharArray, start: Int, length: Int) {
                stack.last().append(chars, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                stack.removeLast()
            }

            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException()
            override fun skippedEntity(name: String?) = throw SAXException()
            override fun error(e: SAXParseException) = throw e
            override fun fatalError(e: SAXParseException) = throw e
        }
        try {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
            }
            factory.newSAXParser().parse(InputSource(StringReader(raw.removePrefix("\uFEFF"))), handler)
            checkActive()
            return requireNotNull(root.children.singleOrNull()) { INVALID_LISTING }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: WebDavListingLimitExceeded) {
            throw limit
        } catch (_: Exception) {
            throw IllegalArgumentException(INVALID_LISTING)
        }
    }

    private fun Element.status(): Int? {
        val nodes = children("status")
        if (nodes.isEmpty()) return null
        val value = requireNotNull(nodes.singleOrNull()) { INVALID_LISTING }.textContent.trim()
        return requireNotNull(statusLine.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()) { INVALID_LISTING }
    }

    private fun Element.successfulProperties(): List<Element> {
        val direct = status()
        require(children("error").isEmpty() && (direct == null || direct == 200)) { INVALID_LISTING }
        val blocks = children("propstat")
        // Several supported servers return bare hrefs or omit status on a successful propstat.
        if (blocks.isEmpty()) return emptyList()
        val usable = blocks.mapNotNull { block ->
            val prop = requireNotNull(block.children("prop").singleOrNull()) { INVALID_LISTING }
            when (block.status()) {
                null, 200 -> {
                    require(block.children("error").isEmpty()) { INVALID_LISTING }
                    prop
                }
                404 -> {
                    // Optional display name, MIME type or length may be absent. Never treat a
                    // failed resource-type lookup or a response made entirely of failures as valid.
                    require(prop.children("resourcetype").isEmpty()) { INVALID_LISTING }
                    null
                }
                else -> throw IllegalArgumentException(INVALID_LISTING)
            }
        }
        require(usable.isNotEmpty()) { INVALID_LISTING }
        return usable
    }
}
