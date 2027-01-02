package com.starchord.app.data

import com.starchord.app.data.ApkIdentityVerifier.Identity
import com.starchord.app.data.ApkIdentityVerifier.verifyUpgrade
import org.junit.Assert.assertThrows
import org.junit.Test

class ApkIdentityVerifierTest {
    private val installed = Identity("com.starchord.app", 27, setOf("B"))
    private val candidate = installed.copy(versionCode = 28)

    private fun reject(current: Identity, apk: Identity, expected: Int = 28) {
        assertThrows(UpdateError::class.java) { verifyUpgrade(current, apk, expected) }
    }

    @Test fun sameKeyAllowsAnUpgradeWithoutRotationHistory() {
        verifyUpgrade(installed, candidate, 28)
        reject(installed, candidate.copy(signers = setOf("C")))
    }

    @Test fun packageMustMatchIncludingTheBuildVariant() {
        reject(installed, candidate.copy(packageName = "com.starchord.app.debug"))
        reject(installed.copy(packageName = "com.starchord.app.debug"), candidate)
    }

    @Test fun fullVersionCodeMustMatchTheManifestAndAdvanceTheInstalledVersion() {
        reject(installed, candidate, expected = 29)
        reject(installed, candidate.copy(versionCode = (1L shl 32) + 28))
        reject(installed, installed, expected = 27)
        reject(installed, candidate.copy(versionCode = 26), expected = 26)
    }

    @Test fun absentSigningInfoOnEitherSideFailsClosed() {
        val unsigned = candidate.copy(signers = emptySet())
        reject(installed, unsigned)
        reject(installed.copy(signers = emptySet()), candidate)
        reject(installed.copy(signers = emptySet()), unsigned)
    }

    @Test fun candidateMayProveForwardRotationIncludingSkippedReleases() {
        val current = installed.copy(previousSigners = setOf("A"))
        verifyUpgrade(current, candidate.copy(signers = setOf("C"), previousSigners = setOf("A", "B")), 28)
        verifyUpgrade(current, candidate.copy(signers = setOf("D"), previousSigners = setOf("A", "B", "C")), 28)
    }

    @Test fun rollbackAndSharedAncestorDoNotAuthorizeAnUpgrade() {
        val current = installed.copy(previousSigners = setOf("A"))
        reject(current, candidate.copy(signers = setOf("A")))
        reject(current, candidate.copy(signers = setOf("A"), previousSigners = setOf("B")))
        reject(current, candidate.copy(signers = setOf("C"), previousSigners = setOf("A")))
    }

    @Test fun multipleSignersMustMatchAsAnEntireUnorderedSet() {
        val current = installed.copy(signers = setOf("A", "B"))
        val next = candidate.copy(signers = setOf("B", "A"))
        verifyUpgrade(current, next, 28)
        reject(current, candidate)
        reject(installed, next)
        reject(current, next.copy(signers = setOf("B", "C")))
        reject(current, candidate.copy(signers = setOf("C"), previousSigners = setOf("A", "B")))
    }
}
