package com.starchord.app.data

import com.starchord.app.core.model.RemoteServerConfig
import com.starchord.app.core.model.RemoteServerType
import com.starchord.app.core.remote.WebDavProtocol
import com.starchord.app.core.remote.WebDavScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WebDavScanTest {
    private val server = RemoteServerConfig(
        "one", "Library", RemoteServerType.WEBDAV, "https://dav.invalid", rootPath = "/Music"
    )
    private val root = WebDavScope(server).rootUrl

    private fun listing(url: String, vararg children: String) = WebDavProtocol.requireListing(
        rawXml = (listOf(url) + children).joinToString(
            separator = "", prefix = """<multistatus xmlns="DAV:">""", postfix = "</multistatus>"
        ) { "<response><href>$it</href></response>" },
        requestedUrl = url, server = server
    )

    @Test fun onlyACompleteWalkMayReturnAnEmptyList() = runBlocking {
        assertEquals(CatalogResult.Complete(emptyList()), WebDavScan.scan(root) { listing(it) })
        val failed = WebDavScan.scan(root) { WebDavProtocol.requireListing("<html/>", it, server) }
        assertTrue(failed is CatalogResult.Failed)
        val subset = WebDavScan.scan(root) {
            if (it == root) listing(it, "complete.flac", "bad/") else WebDavProtocol.requireListing("", it, server)
        }
        assertTrue(subset is CatalogResult.Partial)
    }

    @Test fun fourChildLevelsAreCompleteButAFifthCannotBeSilentlyIgnored() = runBlocking {
        for (maxDepth in 4..5) {
            var requests = 0
            val result = WebDavScan.scan(root) { url ->
                val depth = requests++
                if (depth < maxDepth) listing(url, "track.flac", "next/")
                else listing(url, "track.flac", root)
            }
            assertEquals(5, requests)
            if (maxDepth == 4) assertEquals(5, (result as CatalogResult.Complete).tracks.size)
            else assertTrue((result as CatalogResult.Partial).reason.contains("4"))
        }
    }

    @Test fun oneHundredDirectoriesIncludeRootAndARealOverflowNeverReturnsAPrefix() = runBlocking {
        for (total in 100..101) {
            val visited = mutableSetOf<String>()
            val result = WebDavScan.scan(root) { url ->
                assertTrue(visited.add(url))
                if (url == root) {
                    val children = (1 until total).map { "folder-$it/" }
                    listing(url, *children.toTypedArray(), "folder-1/", "%66older-2/")
                } else {
                    listing(url, "song.flac", root)
                }
            }
            assertTrue(visited.size <= 100)
            if (total == 100) {
                assertEquals(100, visited.size)
                assertEquals(99, (result as CatalogResult.Complete).tracks.size)
            } else assertTrue((result as CatalogResult.Partial).reason.contains("100"))
        }
    }

    @Test fun missingChildDoesNotLeakItsAddressOrPublishPreviouslyCollectedTracks() = runBlocking {
        val result = WebDavScan.scan(root) { url ->
            when (url) {
                root -> listing(url, "A/", "a/")
                root + "A/" -> listing(url, "sample.flac")
                else -> throw IOException("fixture-secret $url")
            }
        }
        val reason = (result as CatalogResult.Partial).reason
        assertFalse(reason.contains("fixture-secret"))
        assertFalse(reason.contains(root))
    }

    @Test fun cancellationEscapesWithoutBecomingAPartialOrFailedResult() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                WebDavScan.scan(root) {
                    if (it == root) listing(root, "sample.flac", "next/") else throw CancellationException()
                }
            }
        }
    }
}
