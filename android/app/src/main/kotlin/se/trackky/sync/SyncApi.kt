package se.trackky.sync

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import se.trackky.Clock
import timber.log.Timber
import java.io.IOException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The five classes of the task, plus `config` for a setup that cannot even make a request. */
enum class ErrorKind(
    val wireName: String,
) {
    NETWORK("network"),
    AUTH("auth"),
    TLS("tls"),
    SERVER("server"),
    BAD_REQUEST("bad_request"),
    CONFIG("config"),

    /** The local network permission is missing; nothing was sent. Lifted once it is granted. */
    PERMISSION("permission"),
    ;

    /** Retrying cannot help until the user changes something (token, pin, address, permission). */
    val blocksUntilSettingsChange: Boolean get() = this == AUTH || this == TLS || this == CONFIG || this == PERMISSION

    /** Worth retrying later with backoff. */
    val retryable: Boolean get() = this == NETWORK || this == SERVER
}

class ApiFailure(
    val kind: ErrorKind,
    /** Exception class name or the API's stable error `code`; goes to SyncRecord.errorClass. */
    val detail: String,
    override val message: String,
    val httpStatus: Int? = null,
    val requestId: String? = null,
) : Exception(message)

/** Thrown by the interceptor before anything is sent when the address breaks the plain-HTTP rules. */
class EndpointRejectedException(
    val problem: AddressProblem,
) : IOException("endpoint not allowed: $problem")

/** Builds the HTTP client for one server. Tests substitute their own. */
fun interface ApiFactory {
    fun create(
        url: HttpUrl,
        pin: X509Certificate?,
        allowPlainHttp: () -> Boolean,
    ): SyncApi

    /** Like [create], with an optional https-only [remote] address to fall back to when [url] cannot be connected to. */
    fun createRouted(
        url: HttpUrl,
        remote: HttpUrl?,
        pin: X509Certificate?,
        allowPlainHttp: () -> Boolean,
    ): SyncApi = create(url, pin, allowPlainHttp)
}

data class ApiTimeouts(
    val connectMs: Long = 10_000,
    val readMs: Long = 30_000,
    val callMs: Long = 90_000,
    /** Connect timeout of the first address when a second one exists, so a dead home address costs little. */
    val firstTryConnectMs: Long = 3_000,
)

/**
 * Remembers, per network, which address answered last, in memory only. [networkId] identifies the current
 * network (the `ConnectivityManager` network handle); when it differs from the remembered one the choice is
 * forgotten. Without a provider every call counts as the same network.
 */
class AddressMemory(
    private val networkId: () -> Long?,
) {
    private var network: Long? = null
    private var known = false
    private var via: Via? = null

    /** The order to try the addresses in: the one that worked last on this network first, else home first. */
    @Synchronized
    fun order(): List<Via> {
        val now = networkId()
        if (!known || now != network) {
            network = now
            known = true
            via = null
        }
        return if (via == Via.REMOTE) listOf(Via.REMOTE, Via.HOME) else listOf(Via.HOME, Via.REMOTE)
    }

    @Synchronized
    fun worked(via: Via) {
        network = networkId()
        known = true
        this.via = via
    }
}

/** The addresses one client may use, and which one answered. [remote] is null when there is no remote address. */
class AddressRoute(
    val home: HttpUrl,
    val remote: HttpUrl?,
    private val memory: AddressMemory,
) {
    /** The address that answered the latest request (any HTTP response counts: the server was reached). */
    @Volatile
    var used: Via? = null
        private set

    /** The host (only the host) of [used]. */
    val usedHost: String? get() = used?.let { urlOf(it).host }

    /** At most two entries; just home when there is no remote address. */
    fun order(): List<Via> = if (remote == null) listOf(Via.HOME) else memory.order()

    fun urlOf(via: Via): HttpUrl = if (via == Via.REMOTE) checkNotNull(remote) else home

    fun reached(via: Via) {
        used = via
        memory.worked(via)
    }
}

class DefaultApiFactory(
    private val clock: Clock,
    private val clientVersion: String,
    private val timeouts: ApiTimeouts = ApiTimeouts(),
    networkId: () -> Long? = { null },
) : ApiFactory {
    private val memory = AddressMemory(networkId)

    override fun create(
        url: HttpUrl,
        pin: X509Certificate?,
        allowPlainHttp: () -> Boolean,
    ): SyncApi = createRouted(url, null, pin, allowPlainHttp)

    override fun createRouted(
        url: HttpUrl,
        remote: HttpUrl?,
        pin: X509Certificate?,
        allowPlainHttp: () -> Boolean,
    ): SyncApi {
        val route = AddressRoute(url, remote, memory)
        return SyncApi(client(pin, allowPlainHttp, clock, timeouts, route), url, clientVersion, route)
    }

    companion object {
        /**
         * Never uses the system trust store: [PinnedTrustManager] is the only trust decision, and the
         * default hostname verifier stays on. Redirects are not followed so the token cannot be forwarded
         * to another host. The interceptor re-checks the plain-HTTP rules on every request.
         *
         * With a [route] that has a remote address, a request is tried on the first address (short connect
         * timeout) and, only when no connection was made at all (refused, unreachable, DNS, connect timeout),
         * once on the other. Anything that got a connection is final: HTTP errors, TLS failures and read
         * timeouts are reported as they are. At most two attempts, never a loop.
         */
        fun client(
            pin: X509Certificate?,
            allowPlainHttp: () -> Boolean,
            clock: Clock,
            timeouts: ApiTimeouts = ApiTimeouts(),
            route: AddressRoute? = null,
        ): OkHttpClient {
            val trust = PinnedTrustManager(pin, clock)
            val calls = ConnectionTracker()
            return OkHttpClient
                .Builder()
                .eventListenerFactory { calls.listener() }
                .sslSocketFactory(PinnedTrustManager.sslContext(trust).socketFactory, trust)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(timeouts.connectMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeouts.readMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeouts.readMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeouts.callMs, TimeUnit.MILLISECONDS)
                .addInterceptor(
                    Interceptor { chain ->
                        if (route?.remote == null) {
                            ServerAddress.violation(chain.request().url, allowPlainHttp())?.let {
                                throw EndpointRejectedException(it)
                            }
                            chain.proceed(chain.request())
                        } else {
                            proceedWithFallback(chain, route, allowPlainHttp, timeouts, calls)
                        }
                    },
                ).build()
        }

        private fun proceedWithFallback(
            chain: Interceptor.Chain,
            route: AddressRoute,
            allowPlainHttp: () -> Boolean,
            timeouts: ApiTimeouts,
            calls: ConnectionTracker,
        ): Response {
            val order = route.order()
            val original = chain.request()
            var failure: IOException? = null
            for ((i, via) in order.withIndex()) {
                val base = route.urlOf(via)
                val problem =
                    if (via == Via.REMOTE) {
                        AddressProblem.REMOTE_NOT_HTTPS.takeIf { !base.isHttps }
                    } else {
                        ServerAddress.violation(base, allowPlainHttp())
                    }
                if (problem != null) throw EndpointRejectedException(problem)
                val target =
                    original
                        .newBuilder()
                        .url(
                            original.url
                                .newBuilder()
                                .scheme(base.scheme)
                                .host(base.host)
                                .port(base.port)
                                .build(),
                        ).build()
                val last = i == order.lastIndex
                val hop =
                    if (last) {
                        chain
                    } else {
                        chain.withConnectTimeout(
                            timeouts.firstTryConnectMs.toInt(),
                            TimeUnit.MILLISECONDS,
                        )
                    }
                calls.reset(chain.call())
                try {
                    return hop.proceed(target).also { route.reached(via) }
                } catch (e: IOException) {
                    val noConnection = !calls.connected(chain.call()) && !chain.call().isCanceled()
                    if (last || !noConnection || e is SSLException) throw e
                    Timber.w(
                        "sync: %s address %s is not reachable (%s), trying the other",
                        via.wireName,
                        base.host,
                        e.javaClass.simpleName,
                    )
                    failure = e
                }
            }
            throw failure ?: IOException("no address to try")
        }
    }
}

/** Per call: did OkHttp get a connection at all? Distinguishes "could not connect" from "failed after connecting". */
internal class ConnectionTracker {
    private val states = java.util.concurrent.ConcurrentHashMap<Call, java.util.concurrent.atomic.AtomicBoolean>()

    fun listener(): okhttp3.EventListener =
        object : okhttp3.EventListener() {
            override fun connectionAcquired(
                call: Call,
                connection: okhttp3.Connection,
            ) {
                states
                    .getOrPut(call) {
                        java.util.concurrent.atomic
                            .AtomicBoolean()
                    }.set(true)
            }

            override fun callEnd(call: Call) {
                states.remove(call)
            }

            override fun callFailed(
                call: Call,
                ioe: IOException,
            ) {
                states.remove(call)
            }
        }

    fun reset(call: Call) {
        states
            .getOrPut(call) {
                java.util.concurrent.atomic
                    .AtomicBoolean()
            }.set(false)
    }

    fun connected(call: Call): Boolean = states[call]?.get() == true
}

class SyncApi(
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl,
    private val clientVersion: String,
    private val route: AddressRoute? = null,
) {
    /** Which address answered the latest request, when there is a remote address to choose from. */
    val usedVia: Via? get() = route?.used

    /** Host (only) of [usedVia]. */
    val usedHost: String? get() = route?.usedHost

    /** `GET /api/health`: no token is sent. */
    suspend fun health(requestId: String): Health =
        call(
            Request
                .Builder()
                .url(baseUrl.resolve("/api/health")!!)
                .header("X-Request-ID", requestId)
                .header("X-Client-Version", clientVersion)
                .get()
                .build(),
            requestId,
        ) { Wire.json.decodeFromString(Health.serializer(), it) }

    /** `POST /api/sync`. The token is only ever placed in the Authorization header. */
    suspend fun sync(
        token: String,
        requestId: String,
        request: SyncRequest,
    ): SyncResponse {
        val body =
            Wire.json
                .encodeToString(SyncRequest.serializer(), request)
                .toRequestBody(JSON)
        return call(
            Request
                .Builder()
                .url(baseUrl.resolve("/api/sync")!!)
                .header("Authorization", "Bearer $token")
                .header("X-Request-ID", requestId)
                .header("X-Client-Version", clientVersion)
                .post(body)
                .build(),
            requestId,
        ) { Wire.json.decodeFromString(SyncResponse.serializer(), it) }
    }

    private suspend fun <T> call(
        request: Request,
        requestId: String,
        parse: (String) -> T,
    ): T {
        val response = send(request, requestId)
        response.use { r ->
            val rid = r.header("X-Request-ID") ?: requestId
            val text =
                try {
                    r.body.source().let { src ->
                        src.request(MAX_BODY + 1)
                        if (src.buffer.size > MAX_BODY) throw MalformedResponseException("response too large")
                        src.buffer.readUtf8()
                    }
                } catch (e: IOException) {
                    throw ApiFailure(ErrorKind.NETWORK, e.javaClass.simpleName, e.message ?: "I/O error", r.code, rid)
                } catch (e: MalformedResponseException) {
                    throw ApiFailure(ErrorKind.SERVER, "malformed_response", e.message.orEmpty(), r.code, rid)
                }
            if (!r.isSuccessful) throw failure(r.code, text, rid)
            try {
                return parse(text)
            } catch (e: SerializationException) {
                throw ApiFailure(ErrorKind.SERVER, "malformed_response", "the response is not valid", r.code, rid)
            } catch (e: IllegalArgumentException) {
                throw ApiFailure(ErrorKind.SERVER, "malformed_response", "the response is not valid", r.code, rid)
            }
        }
    }

    /** Sends [request] and maps transport failures to [ApiFailure]; the caller must close the response. */
    private suspend fun send(
        request: Request,
        requestId: String,
    ): Response {
        val call = client.newCall(request)
        return try {
            call.await()
        } catch (e: EndpointRejectedException) {
            throw ApiFailure(
                ErrorKind.CONFIG,
                e.problem.name.lowercase(),
                "address not allowed",
                requestId = requestId,
            )
        } catch (e: SSLException) {
            throw ApiFailure(ErrorKind.TLS, e.javaClass.simpleName, tlsMessage(e), requestId = requestId)
        } catch (e: IOException) {
            throw ApiFailure(
                ErrorKind.NETWORK,
                e.javaClass.simpleName,
                e.message ?: "I/O error",
                requestId = requestId,
            )
        }
    }

    private fun iconRequest(
        token: String,
        requestId: String,
        key: String,
    ): Request.Builder {
        require(
            se.trackky.icons.CustomIcons
                .isCustomKey(key),
        ) { "not a custom icon key" }
        return Request
            .Builder()
            .url(baseUrl.resolve("/api/icons/$key")!!)
            .header("Authorization", "Bearer $token")
            .header("X-Request-ID", requestId)
            .header("X-Client-Version", clientVersion)
    }

    /** `HEAD /api/icons/{key}`: true when the server has the icon, false on 404. */
    suspend fun hasIcon(
        token: String,
        requestId: String,
        key: String,
    ): Boolean =
        send(iconRequest(token, requestId, key).head().build(), requestId).use { r ->
            when {
                r.isSuccessful -> true
                r.code == HTTP_NOT_FOUND -> false
                else -> throw failure(r.code, "", r.header("X-Request-ID") ?: requestId)
            }
        }

    /** `PUT /api/icons/{key}` with the raw PNG. Idempotent: an icon the server has already is a success. */
    suspend fun putIcon(
        token: String,
        requestId: String,
        key: String,
        png: ByteArray,
    ) {
        val request = iconRequest(token, requestId, key).put(png.toRequestBody(PNG)).build()
        send(request, requestId).use { r ->
            if (!r.isSuccessful) throw failure(r.code, boundedText(r), r.header("X-Request-ID") ?: requestId)
        }
    }

    /** `GET /api/icons/{key}`: the PNG, or null on 404. At most [maxBytes] are read, more is a failure. */
    suspend fun getIcon(
        token: String,
        requestId: String,
        key: String,
        maxBytes: Long,
    ): ByteArray? =
        send(iconRequest(token, requestId, key).get().build(), requestId).use { r ->
            val rid = r.header("X-Request-ID") ?: requestId
            when {
                r.code == HTTP_NOT_FOUND -> {
                    null
                }

                !r.isSuccessful -> {
                    throw failure(r.code, boundedText(r), rid)
                }

                else -> {
                    try {
                        val src = r.body.source()
                        src.request(maxBytes + 1)
                        if (src.buffer.size > maxBytes) {
                            throw ApiFailure(ErrorKind.SERVER, "malformed_response", "icon too large", r.code, rid)
                        }
                        src.buffer.readByteArray()
                    } catch (e: IOException) {
                        throw ApiFailure(
                            ErrorKind.NETWORK,
                            e.javaClass.simpleName,
                            e.message ?: "I/O error",
                            r.code,
                            rid,
                        )
                    }
                }
            }
        }

    private fun boundedText(r: Response): String =
        try {
            val src = r.body.source()
            src.request(ERROR_BODY_MAX)
            src.buffer.readUtf8(minOf(src.buffer.size, ERROR_BODY_MAX))
        } catch (_: IOException) {
            ""
        }

    private fun failure(
        status: Int,
        body: String,
        requestId: String,
    ): ApiFailure {
        val error =
            try {
                Wire.json.decodeFromString(ApiError.serializer(), body)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        val code = error?.code ?: "http_$status"
        val kind =
            when (status) {
                HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> ErrorKind.AUTH
                HTTP_TOO_MANY -> ErrorKind.SERVER
                in SERVER_RANGE -> ErrorKind.SERVER
                else -> ErrorKind.BAD_REQUEST
            }
        val shown = error?.error?.let { "$code: $it" } ?: "HTTP $status"
        return ApiFailure(kind, code, shown, status, error?.requestId ?: requestId)
    }

    private fun tlsMessage(e: SSLException): String = "TLS: ${e.message ?: e.javaClass.simpleName}"

    private suspend fun Call.await(): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        cont.resumeWithException(e)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        cont.resume(response)
                    }
                },
            )
        }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val PNG = "image/png".toMediaType()
        const val ERROR_BODY_MAX = 64L * 1024
        const val HTTP_NOT_FOUND = 404
        const val MAX_BODY = 32L * 1024 * 1024
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY = 429
        val SERVER_RANGE = 500..599
    }
}
