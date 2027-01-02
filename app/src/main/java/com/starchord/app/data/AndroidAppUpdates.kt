package com.starchord.app.data

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.starchord.app.BuildConfig
import com.starchord.app.core.portal.AppReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal class AndroidAppUpdates(private val app: Application) {
    private val updater by lazy {
        ApkUpdater(
            portal = PortalClient.portalBaseUrl(),
            extraOrigins = BuildConfig.APK_ORIGINS,
            installedVersion = BuildConfig.VERSION_CODE,
            verifyIdentity = { file, code -> ApkIdentityVerifier.verify(app, file, code) }
        )
    }
    private val directory get() = File(app.cacheDir, "updates")

    suspend fun latest() = withContext(Dispatchers.IO) { updater.latest() }

    suspend fun clearStale() = withContext(Dispatchers.IO) { updater.clearStale(directory) }

    suspend fun download(release: AppReleaseInfo, progress: (Long, Long) -> Unit) =
        withContext(Dispatchers.IO) { updater.download(directory, release, progress) }

    suspend fun installIntent(release: AppReleaseInfo): Intent = withContext(Dispatchers.IO) {
        val apk = updater.forInstall(directory, release)
        if (!app.packageManager.canRequestPackageInstalls()) {
            return@withContext Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", apk)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
