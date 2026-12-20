package se.trackky.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** Where the API token lives. The value is a secret: never log it, never put it in UI state. */
interface TokenStore {
    fun get(): String?

    fun set(token: String)

    fun clear()

    fun isSet(): Boolean = get() != null
}

/**
 * The token, AES-256-GCM encrypted with Tink. The keyset is wrapped by a key in the Android Keystore
 * (see [keystoreAead]) and the ciphertext is a file under `files/secrets/`; both the file and the keyset's
 * `trackky_secrets.xml` are excluded from backups, and a ciphertext is useless without this device's
 * Keystore key anyway. A ciphertext that cannot be decrypted (keystore reset) reads as "no token".
 */
class EncryptedTokenStore(
    private val file: File,
    private val aead: Lazy<Aead>,
) : TokenStore {
    @Synchronized
    override fun get(): String? {
        if (!file.exists()) return null
        return try {
            String(aead.value.decrypt(file.readBytes(), ASSOCIATED_DATA), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            Timber.w("stored token cannot be decrypted (%s); treating it as not set", e.javaClass.simpleName)
            null
        } catch (e: IOException) {
            Timber.w("stored token cannot be read (%s)", e.javaClass.simpleName)
            null
        }
    }

    @Synchronized
    override fun set(token: String) {
        val encrypted = aead.value.encrypt(token.toByteArray(Charsets.UTF_8), ASSOCIATED_DATA)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("could not store the token")
        }
    }

    @Synchronized
    override fun clear() {
        file.delete()
    }

    companion object {
        private val ASSOCIATED_DATA = "trackky-api-token".toByteArray()

        /** Excluded from backups together with `secrets/` (backup_rules.xml, data_extraction_rules.xml). */
        const val KEYSET_PREFS = "trackky_secrets"

        fun secretsDir(context: Context): File = File(context.filesDir, "secrets")

        /** An AES-256-GCM [Aead] whose keyset is wrapped by the Android Keystore master key. */
        fun keystoreAead(context: Context): Aead {
            AeadConfig.register()
            val handle =
                AndroidKeysetManager
                    .Builder()
                    .withSharedPref(context, "trackky_token_keyset", KEYSET_PREFS)
                    .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                    .withMasterKeyUri("android-keystore://trackky_token_master")
                    .build()
                    .keysetHandle
            return handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }
}

/** The pinned certificate (a public certificate, not a secret) for the server the user confirmed. */
interface PinStore {
    fun get(): X509Certificate?

    /**
     * [fallback] marks a pin that is not a root on purpose (the server offers no root CA, the user was
     * told it may rotate). Without it a pin that is not self-signed is an old intermediate pin: see [PinStatus].
     */
    fun set(
        cert: X509Certificate,
        fallback: Boolean = false,
    )

    fun isFallback(): Boolean

    fun clear()
}

class FilePinStore(
    private val file: File,
) : PinStore {
    private val marker = File(file.parentFile, file.name + ".fallback")

    @Synchronized
    override fun get(): X509Certificate? =
        try {
            CertificateFactory
                .getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(file.readBytes())) as X509Certificate
        } catch (_: IOException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        }

    @Synchronized
    override fun set(
        cert: X509Certificate,
        fallback: Boolean,
    ) {
        file.parentFile?.mkdirs()
        file.writeBytes(cert.encoded)
        if (fallback) marker.writeText("fallback") else marker.delete()
    }

    @Synchronized
    override fun isFallback(): Boolean = get() != null && marker.exists()

    @Synchronized
    override fun clear() {
        file.delete()
        marker.delete()
    }
}

/** How often the periodic sync runs. [minutes] is null for manual only (no periodic work). */
enum class SyncInterval(
    val key: String,
    val minutes: Long?,
) {
    MIN_15("15m", 15),
    MIN_30("30m", 30),
    HOUR_1("1h", 60),
    HOUR_6("6h", 360),
    MANUAL("manual", null),
    ;

    companion object {
        val DEFAULT = MIN_15

        fun fromKey(key: String?): SyncInterval = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/** Which of the two server addresses answered: the home (LAN) one or the optional remote (Tailscale) one. */
enum class Via(
    val wireName: String,
) {
    HOME("home"),
    REMOTE("remote"),
    ;

    companion object {
        fun fromWire(name: String?): Via? = entries.firstOrNull { it.wireName == name }
    }
}

data class SyncSettings(
    val address: String = "",
    val allowPlainHttp: Boolean = false,
    val enabled: Boolean = false,
    val interval: SyncInterval = SyncInterval.DEFAULT,
    /** Optional second address, https only (Tailscale IP or MagicDNS name); empty for none. */
    val remoteAddress: String = "",
)

/** Everything the sync code persists besides the token and the pin. */
data class SyncState(
    val settings: SyncSettings = SyncSettings(),
    /** The `cursor` of the last merged response, sent back as `since`. */
    val cursor: String? = null,
    val lastSuccessEpochMs: Long? = null,
    /** Set by an auth/TLS/config failure: no scheduled attempt until the settings change. */
    val blockedReason: String? = null,
    /** The address the last successful sync went through. */
    val lastVia: Via? = null,
)

/**
 * Non-secret sync settings and bookkeeping in plain SharedPreferences (`trackky_sync`, excluded from
 * backups so a restored cursor can never run ahead of a restored database).
 */
class SyncPrefs(
    private val prefs: SharedPreferences,
) {
    private val flow = MutableStateFlow(load())
    val state: StateFlow<SyncState> = flow.asStateFlow()

    @Synchronized
    fun updateSettings(settings: SyncSettings) = save(flow.value.copy(settings = settings))

    @Synchronized
    fun setCursor(cursor: String?) = save(flow.value.copy(cursor = cursor))

    @Synchronized
    fun setLastSuccess(epochMs: Long) = save(flow.value.copy(lastSuccessEpochMs = epochMs))

    @Synchronized
    fun setBlocked(reason: String?) = save(flow.value.copy(blockedReason = reason))

    @Synchronized
    fun setLastVia(via: Via?) = save(flow.value.copy(lastVia = via))

    /** The server (or its trust) changed: the old cursor means nothing and the block is lifted. */
    @Synchronized
    fun resetForNewServer(settings: SyncSettings) =
        save(flow.value.copy(settings = settings, cursor = null, blockedReason = null, lastVia = null))

    private fun save(new: SyncState) {
        flow.value = new
        prefs.edit {
            putString(ADDRESS, new.settings.address)
            putBoolean(PLAIN, new.settings.allowPlainHttp)
            putBoolean(ENABLED, new.settings.enabled)
            putString(INTERVAL, new.settings.interval.key)
            putString(CURSOR, new.cursor)
            putLong(LAST_SUCCESS, new.lastSuccessEpochMs ?: NONE)
            putString(BLOCKED, new.blockedReason)
            putString(REMOTE, new.settings.remoteAddress)
            putString(LAST_VIA, new.lastVia?.wireName)
        }
    }

    private fun load() =
        SyncState(
            settings =
                SyncSettings(
                    address = prefs.getString(ADDRESS, "").orEmpty(),
                    allowPlainHttp = prefs.getBoolean(PLAIN, false),
                    enabled = prefs.getBoolean(ENABLED, false),
                    interval = SyncInterval.fromKey(prefs.getString(INTERVAL, null)),
                    remoteAddress = prefs.getString(REMOTE, "").orEmpty(),
                ),
            cursor = prefs.getString(CURSOR, null),
            lastSuccessEpochMs = prefs.getLong(LAST_SUCCESS, NONE).takeIf { it != NONE },
            blockedReason = prefs.getString(BLOCKED, null),
            lastVia = Via.fromWire(prefs.getString(LAST_VIA, null)),
        )

    companion object {
        const val FILE = "trackky_sync"
        private const val ADDRESS = "address"
        private const val PLAIN = "allow_plain_http"
        private const val ENABLED = "enabled"
        private const val INTERVAL = "interval"
        private const val CURSOR = "cursor"
        private const val LAST_SUCCESS = "last_success_ms"
        private const val BLOCKED = "blocked_reason"
        private const val REMOTE = "remote_address"
        private const val LAST_VIA = "last_via"
        private const val NONE = -1L
    }
}
