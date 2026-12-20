package se.trackky.sync

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TokenStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before
    fun register() = AeadConfig.register()

    private fun newAead(): Aead =
        KeysetHandle
            .newBuilder()
            .addEntry(
                KeysetHandle
                    .generateEntryFromParameters(
                        PredefinedAeadParameters.AES256_GCM,
                    ).withRandomId()
                    .makePrimary(),
            ).build()
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    private fun store(
        file: File,
        aead: Aead,
    ) = EncryptedTokenStore(file, lazyOf(aead))

    @Test
    fun roundTrip_andCiphertextOnDiskDoesNotContainTheToken() {
        val file = File(tmp.root, "secrets/api_token.bin")
        val s = store(file, newAead())
        assertNull(s.get())
        assertFalse(s.isSet())
        s.set(TEST_TOKEN)
        assertEquals(TEST_TOKEN, s.get())
        assertTrue(s.isSet())
        val bytes = file.readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains(TEST_TOKEN))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Zx9Qp4"))
    }

    @Test
    fun aDifferentKey_cannotReadIt_andReadsAsNotSet() {
        val file = File(tmp.root, "api_token.bin")
        store(file, newAead()).set(TEST_TOKEN)
        assertNull(store(file, newAead()).get())
    }

    @Test
    fun aTamperedFile_readsAsNotSet() {
        val file = File(tmp.root, "api_token.bin")
        val aead = newAead()
        store(file, aead).set(TEST_TOKEN)
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertNull(store(file, aead).get())
    }

    @Test
    fun clear_removesTheFile_andReplaceOverwrites() {
        val file = File(tmp.root, "api_token.bin")
        val s = store(file, newAead())
        s.set("one-one-one-one")
        s.set("two-two-two-two")
        assertEquals("two-two-two-two", s.get())
        s.clear()
        assertFalse(file.exists())
        assertNull(s.get())
    }

    @Test
    fun sameTokenEncryptedTwice_differsOnDisk() {
        val aead = newAead()
        val a = File(tmp.root, "a.bin")
        val b = File(tmp.root, "b.bin")
        store(a, aead).set(TEST_TOKEN)
        store(b, aead).set(TEST_TOKEN)
        assertFalse(a.readBytes().contentEquals(b.readBytes()))
    }

    @Test
    fun pinStore_roundTripsACertificate() {
        val cert =
            okhttp3.tls.HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate
        val pins = FilePinStore(File(tmp.root, "secrets/pin.der"))
        assertNull(pins.get())
        pins.set(cert)
        assertEquals(cert, pins.get())
        pins.clear()
        assertNull(pins.get())
    }

    @Test
    fun pinStatus_tellsARootFromAFallbackFromAnOldIntermediatePin() {
        val root =
            okhttp3.tls.HeldCertificate
                .Builder()
                .commonName("root")
                .certificateAuthority(1)
                .build()
        val intermediate =
            okhttp3.tls.HeldCertificate
                .Builder()
                .commonName("int")
                .certificateAuthority(0)
                .signedBy(root)
                .build()
        val file = File(tmp.root, "secrets/pin.der")
        val pins = FilePinStore(file)
        assertEquals(PinStatus.NONE, pins.status())

        pins.set(root.certificate)
        assertEquals(PinStatus.ROOT, pins.status())

        // A pin written by an older version: an intermediate and no marker, so it needs a re-pin.
        pins.set(intermediate.certificate)
        assertEquals(PinStatus.OUTDATED, pins.status())
        assertFalse(pins.isFallback())

        pins.set(intermediate.certificate, fallback = true)
        assertEquals(PinStatus.FALLBACK, pins.status())
        assertTrue(FilePinStore(file).isFallback()) // survives a restart

        pins.set(root.certificate) // a new pin drops the marker
        assertEquals(PinStatus.ROOT, pins.status())
        pins.set(intermediate.certificate)
        assertEquals(PinStatus.OUTDATED, pins.status())

        pins.set(intermediate.certificate, fallback = true)
        pins.clear()
        assertEquals(PinStatus.NONE, pins.status())
        assertFalse(pins.isFallback())
    }
}
