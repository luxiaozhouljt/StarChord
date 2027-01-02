package com.starchord.app.data

import com.starchord.app.core.portal.AppReleaseInfo
import com.starchord.app.core.portal.PortalProtocol
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class ApkUpdaterTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = folder.root
    private val portal = "https://portal.example"
    private val cdn = "https://cdn.example:8443"
    private val bytes = "signed package".toByteArray()
    private val release = AppReleaseInfo(
        versionCode = 28, versionName = "5.0", downloadUrl = "$portal/downloads/current.apk",
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(),
        sizeBytes = bytes.size.toLong(), forceUpdate = true
    )
    private var latest = release
    private val requests = mutableListOf<String>()
    private var identities = 0
    private var verify: (File, Int) -> Unit = { apk, code ->
        assertEquals(28, code)
        assertArrayEquals(bytes, apk.readBytes())
        identities++
    }
    private var respond: (Request) -> Response = { it.reply() }
    private val updater = ApkUpdater(
        portal, cdn, 27, { file, code -> verify(file, code) },
        OkHttpClient.Builder().addInterceptor {
            val request = it.request()
            assertEquals(null, request.header("Authorization"))
            assertEquals("identity", request.header("Accept-Encoding"))
            val url = request.url.toString()
            requests += url
            if (url == "$portal/api/app/latest") {
                val json = kotlinx.serialization.json.Json.encodeToString(AppReleaseInfo.serializer(), latest)
                request.reply(body = json.toResponseBody())
            } else respond(request)
        }.build()
    )

    private fun Request.reply(
        status: Int = 200, location: String? = null, body: ResponseBody = bytes.toResponseBody()
    ): Response = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(status).message("test").body(body)
        .apply { if (location != null) header("Location", location) }.build()

    private suspend fun download(info: AppReleaseInfo = latest) = updater.download(dir, info) { _, _ -> }

    private suspend fun rejected(block: suspend () -> Unit) {
        try {
            block()
            fail("The unverified package must not reach the installer")
        } catch (_: IOException) {
            // Only a controlled rejection is expected.
        }
    }

    @Test fun portalAndR2BothSupportVerifiedUpgradeAndCacheReuse() = runBlocking {
        for (url in listOf(release.downloadUrl, "$cdn/releases/app.apk")) {
            latest = release.copy(downloadUrl = url)
            val info = updater.latest()
            download(info)
            val apk = updater.forInstall(dir, info)
            assertEquals("StarChord-28-${release.sha256}.apk", apk.name)
            download(info)
            assertEquals(1, requests.count { it == url })
            assertTrue(apk.delete())
        }
        assertEquals(6, identities)
    }

    @Test fun invalidMetadataNeverStartsDownloadEvenWithReadyCache() = runBlocking {
        download()
        requests.clear()
        for (info in listOf(
            release.copy(versionCode = 27), release.copy(sha256 = ""),
            release.copy(sizeBytes = PortalProtocol.MAX_APK_BYTES + 1),
            release.copy(downloadUrl = "http://portal.example/app.apk"),
            release.copy(downloadUrl = "https://portal.example.fake/app.apk"),
            release.copy(downloadUrl = "https://cdn.example/app.apk")
        )) {
            rejected { download(info) }
            rejected { updater.forInstall(dir, info) }
        }
        assertTrue(requests.isEmpty())
        latest = release.copy(downloadUrl = "https://other.example/app.apk")
        rejected { updater.latest() }
    }

    @Test fun onlyExplicitHttpsOriginsAreAcceptedOnEveryHop() = runBlocking {
        respond = {
            when (it.url.encodedPath) {
                "/downloads/current.apk" -> it.reply(302, "/next")
                "/next" -> it.reply(307, "$cdn/file")
                else -> it.reply()
            }
        }
        download()
        assertEquals(listOf(release.downloadUrl, "$portal/next", "$cdn/file"), requests)
        assertTrue(dir.listFiles()!!.single().delete())
        for (bad in listOf("http://portal.example/file", "//cdn.example/file", "https://other.example/file",
            "https://user@portal.example/file", "https://@portal.example/file", "https://portal.example:/file", "$portal/file#fragment", "$portal/file?param=1", null)) {
            requests.clear()
            respond = { if (it.url.host == "portal.example") it.reply(301, "$cdn/first") else it.reply(308, bad) }
            rejected { download() }
            assertEquals(listOf(release.downloadUrl, "$cdn/first"), requests)
            assertTrue(dir.listFiles()!!.isEmpty())
        }
    }

    @Test fun redirectLoopsPartialResponsesAndUnfinishedBodiesAreClosed() = runBlocking {
        respond = { it.reply(302, it.url.toString()) }
        rejected { download() }
        assertEquals(6, requests.size)
        respond = { it.reply(206) }
        rejected { download() }
        respond = { it.reply(body = bytes.copyOf(4).inputStream().source().buffer().asResponseBody(null, bytes.size.toLong())) }
        rejected { download() }
        respond = { it.reply(body = object : InputStream() {
            override fun read(): Int = throw IOException("interrupted")
        }.source().buffer().asResponseBody()) }
        rejected { download() }
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(0, identities)
    }

    @Test fun wrongLengthOrHashNeverPublishesTemporaryFile() = runBlocking {
        rejected { download(release.copy(sha256 = "0".repeat(64))) }
        rejected { download(release.copy(sizeBytes = 1L)) }
        respond = { it.reply(body = bytes.inputStream().source().buffer().asResponseBody()) }
        rejected { download(release.copy(sizeBytes = 1L)) }
        rejected { download(release.copy(sizeBytes = 900L)) }
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(0, identities)
        latest = release.copy(sizeBytes = null)
        download()
        assertArrayEquals(bytes, updater.forInstall(dir, latest).readBytes())
    }

    @Test fun unknownLengthStreamStopsAtTheHardCapBeforeWritingOverflow() = runBlocking {
        var read = 0L
        val stream = object : InputStream() {
            override fun read(): Int = error("bulk reads only")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                read += length
                check(read <= PortalProtocol.MAX_APK_BYTES + 32768)
                return length
            }
        }
        val legacy = release.copy(sizeBytes = null)
        respond = { it.reply(body = stream.source().buffer().asResponseBody(null, PortalProtocol.MAX_APK_BYTES + 1)) }
        rejected { download(legacy) }
        assertEquals(0L, read)
        respond = { it.reply(body = stream.source().buffer().asResponseBody()) }
        rejected { download(legacy) }
        assertTrue(read > PortalProtocol.MAX_APK_BYTES)
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(0, identities)
    }

    @Test fun startupCleanupSkipsInFlightDownloadsAndOnlyTouchesOwnedFiles() = runBlocking {
        val keep = File(dir, "unmanaged.apk").apply { writeText("keep") }
        val obsolete = File(dir, "StarChord-26-${release.sha256}.apk").apply { writeBytes(bytes) }
        val original = verify
        verify = { apk, code ->
            runBlocking { updater.clearStale(dir) }
            assertTrue(obsolete.exists())
            original(apk, code)
        }
        download()
        assertFalse(obsolete.exists())
        updater.clearStale(dir)
        assertEquals("keep", keep.readText())
        assertTrue(File(dir, "StarChord-28-${release.sha256}.apk").exists())
    }

    @Test fun foregroundChecksLeaveTheCurrentUpdateDialogAlone() {
        val idle = com.starchord.app.viewmodel.AppUpdateUiState()
        val ready = idle.copy(showPrompt = true, availableRelease = release, apkReady = true)
        assertTrue(idle.canCheck(manual = false))
        assertFalse(ready.canCheck(manual = false))
        assertFalse(ready.installationBlocked(permission = true).canCheck(manual = false))
        assertTrue(ready.copy(showPrompt = false).canCheck(manual = false))
        assertTrue(ready.copy(apkReady = false, errorMessage = "retry").canCheck(manual = true))
        for (busy in listOf(idle.copy(isChecking = true), idle.copy(isDownloading = true), ready.copy(installPending = true))) {
            assertFalse(busy.canCheck(manual = true))
            assertFalse(busy.canCheck(manual = false))
        }
    }

    @Test fun completingEvenARequiredDownloadWaitsForExplicitInstall() {
        val complete = com.starchord.app.viewmodel.AppUpdateUiState(
            showPrompt = true, availableRelease = release.copy(forceUpdate = true), isDownloading = true
        ).downloadReady()
        assertTrue(complete.showPrompt && complete.apkReady)
        assertFalse(complete.busy || complete.installPending)
    }

    @Test fun installationPermissionFailureLeavesAForcedUpdateRetryable() {
        val state = com.starchord.app.viewmodel.AppUpdateUiState(
            showPrompt = true, availableRelease = release, apkReady = true, installPending = true
        )
        for (permission in listOf(true, false)) {
            val result = state.installationBlocked(permission)
            assertTrue(result.apkReady && result.showPrompt && result.availableRelease!!.forceUpdate)
            assertFalse(result.busy)
            assertFalse(result.errorMessage.isNullOrBlank())
        }
    }

    @Test fun cancellationDiscardsTemporaryDataAndAllowsRetry() = runBlocking {
        val job = launch { updater.download(dir, release) { _, _ -> cancel() } }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(dir.listFiles()!!.isEmpty())
        download()
        assertEquals(1, identities)
    }

    @Test fun wrongIdentityBlocksBothInitialAndFinalVerification() = runBlocking {
        val original = verify
        verify = { _, _ -> throw IOException("wrong application") }
        rejected { download() }
        assertTrue(dir.listFiles()!!.isEmpty())
        verify = original
        download()
        verify = { _, _ -> throw IOException("wrong signer") }
        rejected { updater.forInstall(dir, release) }
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun replacedMissingAndOldFilesCannotBeInstalled() = runBlocking {
        val legacy = File(dir, "StarChord-5.0.apk").apply { writeBytes(bytes) }
        val installed = File(dir, "StarChord-27-${release.sha256}.apk").apply { writeBytes(bytes) }
        rejected { updater.forInstall(dir, release) }
        updater.clearStale(dir)
        assertFalse(legacy.exists())
        assertFalse(installed.exists())
        download()
        val cached = dir.listFiles()!!.single()
        updater.clearStale(dir)
        assertTrue(cached.exists())
        cached.writeBytes(ByteArray(bytes.size))
        rejected { updater.forInstall(dir, release) }
        assertFalse(cached.exists())
        download()
        cached.writeBytes(ByteArray(bytes.size))
        download()
        assertEquals(3, requests.count { it == release.downloadUrl })
        assertArrayEquals(bytes, cached.readBytes())
    }

    @Test fun installationRechecksCurrentManifestAfterDownload() = runBlocking {
        download()
        for (changed in listOf(
            release.copy(sha256 = "0".repeat(64)), release.copy(versionCode = 29),
            release.copy(downloadUrl = "$cdn/file"), release.copy(sizeBytes = 1L), AppReleaseInfo()
        )) {
            latest = changed
            rejected { updater.forInstall(dir, release) }
        }
        assertEquals(1, identities)
    }
}
