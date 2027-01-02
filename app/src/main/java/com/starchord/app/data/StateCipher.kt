package com.starchord.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface StateCipher {
    fun encrypt(cleartext: ByteArray, purpose: String): ByteArray
    fun decrypt(ciphertext: ByteArray, purpose: String): ByteArray
}

internal class AndroidStateCipher : StateCipher by AesStateCipher(AndroidStateKey::get)

private object AndroidStateKey {
    private const val ALIAS = "starchord.state.v1"
    private const val PROVIDER = "AndroidKeyStore"

    // Serialize first use across the player and UI. Never replace an inaccessible key.
    @Synchronized
    fun get(createIfMissing: Boolean): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (store.containsAlias(ALIAS)) {
            return store.getKey(ALIAS, null) as? SecretKey
                ?: throw KeyStoreException("State key unavailable")
        }
        if (!createIfMissing) throw KeyStoreException("State key missing")

        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(spec)
        }.generateKey()
    }
}

/** Format: version, provider-generated IV, ciphertext with authentication tag. */
internal class AesStateCipher(private val key: (createIfMissing: Boolean) -> SecretKey) : StateCipher {
    // A later write can reuse catalog or recovery data sealed under the first key.
    // Remember only whether a key was found. Always ask the provider for the actual key.
    private var keyWasFound = false

    @Synchronized
    private fun resolveKey(allowCreation: Boolean): SecretKey =
        key(allowCreation && !keyWasFound).also { keyWasFound = true }

    override fun encrypt(cleartext: ByteArray, purpose: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, resolveKey(allowCreation = true))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        cipher.updateAAD(purpose.encodeToByteArray())
        val output = ByteArray(HEADER_BYTES + cleartext.size + TAG_BYTES)
        output[0] = VERSION
        iv.copyInto(output, 1)
        val count = cipher.doFinal(cleartext, 0, cleartext.size, output, HEADER_BYTES)
        check(count == cleartext.size + TAG_BYTES)
        return output
    }

    override fun decrypt(ciphertext: ByteArray, purpose: String): ByteArray {
        require(ciphertext.size >= HEADER_BYTES + TAG_BYTES && ciphertext[0] == VERSION) {
            "Invalid state envelope"
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val params = GCMParameterSpec(TAG_BYTES * 8, ciphertext, 1, IV_BYTES)
        cipher.init(Cipher.DECRYPT_MODE, resolveKey(allowCreation = false), params)
        cipher.updateAAD(purpose.encodeToByteArray())
        return cipher.doFinal(ciphertext, HEADER_BYTES, ciphertext.size - HEADER_BYTES)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val HEADER_BYTES = 1 + IV_BYTES
        const val TAG_BYTES = 16
    }
}
