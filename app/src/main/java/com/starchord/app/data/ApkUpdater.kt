package com.starchord.app.data

import com.starchord.app.core.portal.AppReleaseInfo
import com.starchord.app.core.portal.PortalProtocol
import com.starchord.app.core.remote.LibraryTransport
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

internal class UpdateError(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class ReleaseChanged : IOException("版本信息已变更，请重新检查更新")

/** All I/O runs on Dispatchers.IO. Only this class chooses paths in the private updates directory. */
internal class ApkUpdater(
    private val portal: String,
    extraOrigins: String,
    private val installedVersion: Int,
    private val verifyIdentity: (File, Int) -> Unit,
    client: OkHttpClient = OkHttpClient()
) {
    // No library credentials, cookies, implicit redirects or transparent content decoding.
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val lock = Mutex()
    private val trusted = (extraOrigins.split(',').map { it.trim() } + portal)
        .filter(LibraryTransport::isHttps)
        .mapNotNull { it.toHttpUrlOrNull() }
        .map { it.host to it.port }.toSet()

    private fun trustedUrl(raw: String): HttpUrl {
        val url = raw.toHttpUrlOrNull()
        if (url == null || !LibraryTransport.isHttps(raw) || (url.host to url.port) !in trusted) {
            throw UpdateError("安装包下载来源未经授权")
        }
        return url
    }

    suspend fun latest(): AppReleaseInfo {
        val endpoint = PortalProtocol.buildEndpoint(portal, "/api/app/latest")
        return request(trustedUrl(endpoint), timeoutSeconds = 20) { response ->
            if (response.code != 200) throw UpdateError("检查更新失败（HTTP ${response.code}）")
            if (response.body.source().request(128 * 1024L + 1)) throw UpdateError("版本信息过大")
            val release = PortalProtocol.parseLatestRelease(response.body.string())
                ?: throw UpdateError("版本信息或安装包摘要无效")
            if (release.versionCode != 0) trustedUrl(release.downloadUrl)
            release
        }
    }

    private suspend fun <T> request(url: HttpUrl, timeoutSeconds: Long = 300, read: (Response) -> T): T {
        val req = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        val call = http.newCall(req)
        call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        return suspendCancellableCoroutine { continuation ->
            // Abort even while blocked in connect/read. The file stays locked until use() closes it.
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching { call.execute().use(read) })
        }
    }

    private fun target(dir: File, release: AppReleaseInfo): File {
        if (!PortalProtocol.isUpdateAvailable(release, installedVersion)) throw UpdateError("无效或过期的安装包信息")
        trustedUrl(release.downloadUrl)
        return File(dir, "StarChord-${release.versionCode}-${release.sha256.lowercase()}.apk")
    }

    suspend fun download(dir: File, release: AppReleaseInfo, progress: (Long, Long) -> Unit) = lock.withLock {
        val file = target(dir, release)
        if (!dir.isDirectory && !dir.mkdirs()) throw UpdateError("无法创建安装包缓存目录")
        if (file.isFile) {
            try {
                verify(file, release)
                progress(file.length(), file.length())
                return@withLock
            } catch (_: IOException) {
                file.delete()
            }
        }

        // PackageManager expects an .apk suffix. Nothing may reuse this file until it is verified.
        val temp = File.createTempFile("download-", ".apk", dir)
        try {
            receive(temp, release, progress)
            verify(temp, release)
            coroutineContext.ensureActive()
            if (!temp.renameTo(file)) throw UpdateError("无法保存安装包")
            prune(dir, release.versionCode)
            progress(file.length(), file.length())
        } finally {
            temp.delete()
        }
    }

    suspend fun forInstall(dir: File, release: AppReleaseInfo): File = lock.withLock {
        val file = target(dir, release)
        // The release may have changed while downloading or while Android's permission screen was open.
        val current = latest()
        if (release.versionCode != current.versionCode || release.sha256 != current.sha256 ||
            release.downloadUrl != current.downloadUrl || release.sizeBytes != current.sizeBytes
        ) throw ReleaseChanged()
        try {
            verify(file, release)
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        file
    }

    // Startup maintenance must not wait behind a network download or touch an active file.
    suspend fun clearStale(dir: File) {
        if (!lock.tryLock()) return
        try {
            prune(dir, installedVersion + 1)
        } finally {
            lock.unlock()
        }
    }

    private fun prune(dir: File, keepFrom: Int) {
        val cached = Regex("StarChord-([0-9]+)-[a-f0-9]{64}[.]apk")
        val owned = Regex("(?:download-[0-9]+|StarChord-[0-9]+(?:[.][0-9]+)+)[.]apk")
        dir.listFiles()?.forEach { file ->
            val code = cached.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
            if (file.isFile && ((code != null && code < keepFrom) || owned.matches(file.name))) {
                file.delete()
            }
        }
    }

    private suspend fun receive(temp: File, release: AppReleaseInfo, progress: (Long, Long) -> Unit) {
        var url = trustedUrl(release.downloadUrl)
        val context = coroutineContext
        repeat(6) {
            val next = request(url) { response ->
                when (response.code) {
                    301, 302, 303, 307, 308 -> {
                        val location = response.header("Location") ?: throw UpdateError("缺少下载跳转地址")
                        val resolved = try {
                            url.toUri().resolve(location)
                        } catch (_: IllegalArgumentException) {
                            throw UpdateError("无效的下载跳转地址")
                        }
                        trustedUrl(resolved.toString())
                    }
                    200 -> {
                        copyPackage(response.body, temp, release.sizeBytes, context, progress)
                        null
                    }
                    else -> throw UpdateError("下载安装包失败（HTTP ${response.code}）")
                }
            }
            url = next ?: return
        }
        throw UpdateError("安装包下载跳转次数过多")
    }

    private fun copyPackage(
        body: ResponseBody, temp: File, declared: Long?, context: CoroutineContext,
        progress: (Long, Long) -> Unit
    ) {
        val length = body.contentLength()
        val total = declared ?: length
        if (length != -1L && (length !in 1..PortalProtocol.MAX_APK_BYTES || length != total)) {
            throw UpdateError("安装包长度无效或超过 64 MiB")
        }
        var count = 0L
        var lastReport = 0L
        val input = body.byteStream()
        temp.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                context.ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                count += n
                if (count > PortalProtocol.MAX_APK_BYTES || (total >= 0 && count > total)) {
                    throw UpdateError("安装包超过预期大小或 64 MiB 上限")
                }
                output.write(buffer, 0, n)
                val now = System.nanoTime()
                if (lastReport == 0L || now - lastReport >= 120_000_000L) {
                    progress(count, total)
                    lastReport = now
                }
            }
        }
        if (total >= 0 && count != total) throw UpdateError("安装包下载不完整")
    }

    private suspend fun verify(file: File, release: AppReleaseInfo) {
        val size = file.length()
        if (!file.isFile || size !in 1..PortalProtocol.MAX_APK_BYTES ||
            (release.sizeBytes != null && size != release.sizeBytes)
        ) throw UpdateError("安装包不存在或大小不符，请重新下载")
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            var count = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                count += n
                if (count > size) throw UpdateError("安装包大小发生变化")
                digest.update(buffer, 0, n)
            }
            if (count != size) throw UpdateError("安装包不完整")
        }
        if (!PortalProtocol.isSha256Match(release.sha256, digest.digest().toHexString())) {
            throw UpdateError("安装包 SHA-256 校验失败，请重新下载")
        }
        verifyIdentity(file, release.versionCode)
    }
}
