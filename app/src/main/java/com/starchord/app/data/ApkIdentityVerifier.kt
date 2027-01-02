package com.starchord.app.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

internal object ApkIdentityVerifier {
    @Suppress("DEPRECATION") // API 26–27 only expose GET_SIGNATURES.
    fun verify(context: Context, file: File, expectedVersionCode: Int) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        try {
            val pm = context.packageManager
            val installed = pm.getPackageInfo(context.packageName, flags)
            val candidate = pm.getPackageArchiveInfo(file.absolutePath, flags)
                ?: throw UpdateError("无法解析安装包或验证其签名")
            verifyUpgrade(installed.identity(), candidate.identity(), expectedVersionCode)
        } catch (e: PackageManager.NameNotFoundException) {
            throw UpdateError("无法读取当前应用信息", e)
        } catch (e: RuntimeException) {
            throw UpdateError("系统无法验证安装包信息", e)
        }
    }

    internal data class Identity(
        val packageName: String,
        val versionCode: Long,
        val signers: Set<String>,
        val previousSigners: Set<String> = emptySet()
    )

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): Identity {
        val code = PackageInfoCompat.getLongVersionCode(this)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return Identity(packageName, code, signatures.certificates().toSet())
        }
        val info = signingInfo ?: throw UpdateError("缺少应用签名信息")
        if (info.hasMultipleSigners()) {
            return Identity(packageName, code, info.apkContentsSigners.certificates().toSet())
        }
        // Android returns the verified rotation history oldest first, current signer last.
        val history = info.signingCertificateHistory.certificates()
        return Identity(packageName, code, setOf(history.last()), history.dropLast(1).toSet())
    }

    private fun Array<out Signature>?.certificates(): List<String> {
        val certs = orEmpty().map { it.toCharsString() }
        if (certs.isEmpty() || certs.any { it.isBlank() } || certs.distinct().size != certs.size) {
            throw UpdateError("应用签名信息无效")
        }
        return certs
    }

    internal fun verifyUpgrade(installed: Identity, candidate: Identity, expectedVersionCode: Int) {
        if (candidate.packageName != installed.packageName) {
            throw UpdateError("安装包与当前应用的包名不一致，请保留当前应用并核对下载来源")
        }
        if (candidate.versionCode != expectedVersionCode.toLong() || candidate.versionCode <= installed.versionCode) {
            throw UpdateError("安装包版本与更新信息不符或已过期")
        }
        if (installed.signers.isEmpty() || candidate.signers.isEmpty()) {
            throw UpdateError("缺少应用签名信息")
        }
        if (installed.signers == candidate.signers) return

        // Rotation must proceed from the installed current key. A shared ancestor is insufficient.
        val oldKey = installed.signers.singleOrNull()
        val newKey = candidate.signers.singleOrNull()
        if (oldKey == null || newKey == null ||
            oldKey !in candidate.previousSigners || newKey in installed.previousSigners
        ) {
            throw UpdateError("安装包签名不匹配。请勿卸载当前应用，以免丢失歌单和下载")
        }
    }
}
