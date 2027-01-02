package com.starchord.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class StateCipherTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesStateCipher { key }
    private val data = "fixture-password-示例".encodeToByteArray()

    @Test fun eachWriteIsRandomizedAndCanBeReadByAnotherInstance() {
        val first = cipher.encrypt(data, "credentials")
        val second = cipher.encrypt(data, "credentials")
        assertFalse(first.contentEquals(second))
        assertArrayEquals(data, AesStateCipher { key }.decrypt(first, "credentials"))
        assertArrayEquals(data, cipher.decrypt(second, "credentials"))
    }

    @Test fun emptyAndBinaryRecoveryCopiesRoundTripExactly() {
        for (original in listOf(byteArrayOf(), ByteArray(512 * 1024) { it.toByte() })) {
            val backup = cipher.encrypt(original, "recovery")
            assertArrayEquals(original, cipher.decrypt(backup, "recovery"))
        }
    }

    @Test fun purposeAndContentsAreAuthenticated() {
        val sealed = cipher.encrypt(data, "credentials")
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(sealed, "recovery") }
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(sealed, "credentials") }
    }

    @Test fun missingKeyOnReadNeverRequestsCreationOrChangesTheFileBytes() {
        val sealed = cipher.encrypt(data, "credentials")
        val original = sealed.copyOf()
        val requests = mutableListOf<Boolean>()
        val locked = AesStateCipher { create ->
            requests.add(create)
            throw KeyStoreException("Temporarily unavailable")
        }
        assertThrows(KeyStoreException::class.java) { locked.decrypt(sealed, "credentials") }
        assertEquals(listOf(false), requests)
        assertArrayEquals(original, sealed)
        assertArrayEquals(data, cipher.decrypt(sealed, "credentials"))
    }

    @Test fun disappearingKeyIsNeverRecreatedAfterFirstReadOrWrite() {
        val catalog = cipher.encrypt(data, "catalog")
        for (firstWrite in listOf(false, true)) {
            val requests = mutableListOf<Boolean>()
            val session = AesStateCipher { create ->
                requests.add(create)
                if (requests.size > 1) throw KeyStoreException("Key missing")
                key
            }
            if (firstWrite) session.encrypt(data, "recovery") else session.decrypt(catalog, "catalog")
            assertThrows(KeyStoreException::class.java) { session.encrypt(data, "light") }
            assertEquals(listOf(firstWrite, false), requests)
        }
    }

    @Test fun unsupportedOrIncompleteEnvelopesAreRejectedBeforeKeyAccess() {
        val invalid = cipher.encrypt(data, "credentials").also { it[0] = 99 }
        val unused = AesStateCipher { throw AssertionError("Key should not be requested") }
        for (malformed in listOf(invalid, invalid.copyOf(4), byteArrayOf())) {
            assertThrows(IllegalArgumentException::class.java) { unused.decrypt(malformed, "credentials") }
        }
    }
}
