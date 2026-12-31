package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import okio.BufferedSink
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Account-scoped Twitch VoD resume transport for opt-in position sync. */
@Singleton
class TwitchVodResumeRepository internal constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
    private val clockMs: () -> Long,
    private val validateUrl: String,
    private val graphqlUrl: String,
) {
    @Inject
    constructor(okHttpClient: OkHttpClient, json: Json) : this(
        okHttpClient = okHttpClient,
        json = json,
        clockMs = System::currentTimeMillis,
        validateUrl = "https://id.twitch.tv/oauth2/validate",
        graphqlUrl = TwitchEndpoints.GRAPHQL,
    )

    class Account(val id: String, headers: Map<String, String>) {
        val headers = headers.toMap()
        override fun toString() = "VodResumeAccount(redacted)"
    }

    enum class Failure {
        SIGN_IN_REQUIRED,
        ACCOUNT_MISMATCH,
        CLIENT_MISMATCH,
        SESSION_CHANGED,
        TOKEN_REJECTED,
        AUTHENTICATION,
        UNSUPPORTED_OPERATION,
        RATE_LIMITED,
        SERVER_ERROR,
        GRAPHQL,
        HTTP,
        NETWORK,
        INVALID_RESPONSE,
        UNAVAILABLE_VIDEO,
        INVALID_POSITION,
    }

    class ResumeException(val failure: Failure, val mutationUncertain: Boolean = false) : Exception(failure.name)

    data class Position(val videoId: String, val seconds: Long?)

    private data class ValidationCacheKey(val accountId: String, val tokenDigest: String, val clientId: String)

    // In-memory validation cache per process run (max 1 hour); never persists to disk.
    private val validationCache = ConcurrentHashMap<ValidationCacheKey, Long>()

    private class RequestSession(val isCurrent: () -> Boolean)
    private class SessionChanged : IOException()

    // Existing app transport, with request-local credentials and no raw authenticated logging.
    private val client = okHttpClient.newBuilder().apply {
        interceptors().removeAll { it is HttpLoggingInterceptor }
        networkInterceptors().removeAll { it is HttpLoggingInterceptor }
        // Dispatch and connection setup can outlive consent. Check before writing even the headers.
        addNetworkInterceptor { chain ->
            val request = chain.request()
            if (request.tag(RequestSession::class.java)?.isCurrent?.invoke() != true) throw SessionChanged()
            chain.proceed(request)
        }
    }.callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .build()

    suspend fun read(account: Account, videoId: String, isCurrent: () -> Boolean): Position = withContext(Dispatchers.IO) {
        if (!validId(videoId)) fail(Failure.UNAVAILABLE_VIDEO)
        validateIfNeeded(account, isCurrent)
        val data = try {
            operation(account, READ, buildJsonObject { put("videoId", videoId) }, isCurrent)
        } catch (error: ResumeException) {
            if (error.failure == Failure.AUTHENTICATION || error.failure == Failure.TOKEN_REJECTED) {
                invalidateValidationCache(account.id)
            }
            throw error
        }
        val video = data.obj("video") ?: fail(Failure.UNAVAILABLE_VIDEO)
        if (video.string("id") != videoId) fail(Failure.INVALID_RESPONSE)
        val self = video.obj("self") ?: fail(Failure.AUTHENTICATION)
        if (!self.containsKey("viewingHistory")) fail(Failure.INVALID_RESPONSE)
        val history = self["viewingHistory"]
        Position(
            videoId = videoId,
            seconds = when (history) {
                kotlinx.serialization.json.JsonNull -> null
                is JsonObject -> optionalPosition(history)
                else -> fail(Failure.INVALID_RESPONSE)
            },
        )
    }

    /** Sends a single one-shot position update mutation without read-back. Never retries. */
    suspend fun write(
        account: Account,
        videoId: String,
        positionSeconds: Long,
        isCurrent: () -> Boolean,
    ): Long = withContext(Dispatchers.IO) {
        if (positionSeconds !in 0..Int.MAX_VALUE.toLong()) fail(Failure.INVALID_POSITION)
        if (!validId(videoId)) fail(Failure.UNAVAILABLE_VIDEO)
        validateIfNeeded(account, isCurrent)
        val mutationUncertain = AtomicBoolean(false)
        try {
            val data = operation(
                account = account,
                operation = WRITE,
                variables = buildJsonObject {
                    putJsonObject("input") {
                        put("userID", account.id)
                        put("videoID", videoId)
                        put("videoType", "VOD")
                        put("position", positionSeconds)
                    }
                },
                isCurrent = isCurrent,
                onEnqueued = { mutationUncertain.set(true) },
                onRefused = { mutationUncertain.set(false) },
            )
            if (data.obj("updateUserViewedVideo")?.obj("video")?.string("id") != videoId) {
                fail(Failure.INVALID_RESPONSE)
            }
            positionSeconds
        } catch (error: ResumeException) {
            if (error.failure == Failure.AUTHENTICATION || error.failure == Failure.TOKEN_REJECTED) {
                invalidateValidationCache(account.id)
            }
            throw ResumeException(error.failure, mutationUncertain.get())
        }
    }

    private fun invalidateValidationCache(accountId: String) {
        val iterator = validationCache.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().accountId == accountId) {
                iterator.remove()
            }
        }
    }

    private suspend fun validateIfNeeded(account: Account, isCurrent: () -> Boolean) {
        checkCurrent(isCurrent)
        val authorization = account.headers.entries.lastOrNull { it.key.equals("Authorization", true) }?.value
        val parts = authorization?.split(' ', limit = 2)
        val token = parts?.getOrNull(1)?.takeIf { value -> value.isNotBlank() && value.none(Char::isWhitespace) }
        val prefix = parts?.firstOrNull()
        if (!validId(account.id) || token == null ||
            !(prefix.equals("OAuth", true) || prefix.equals("Bearer", true))
        ) fail(Failure.SIGN_IN_REQUIRED)
        val clientId = account.headers.entries.lastOrNull { it.key.equals("Client-ID", true) }?.value
            ?.takeIf { it.isNotBlank() } ?: fail(Failure.SIGN_IN_REQUIRED)

        val cacheKey = ValidationCacheKey(account.id, sha256Hex(token), clientId)
        val now = clockMs()
        val cachedExpiry = validationCache[cacheKey]
        if (cachedExpiry != null && now < cachedExpiry) {
            return
        }

        val validation = try {
            Request.Builder().url(validateUrl).header("Authorization", "OAuth $token").build()
        } catch (_: IllegalArgumentException) {
            fail(Failure.SIGN_IN_REQUIRED)
        }
        val data = try {
            request(validation, isCurrent) as? JsonObject ?: fail(Failure.INVALID_RESPONSE)
        } catch (error: ResumeException) {
            if (error.failure == Failure.AUTHENTICATION) fail(Failure.TOKEN_REJECTED)
            throw error
        }
        val userId = data.string("user_id") ?: fail(Failure.INVALID_RESPONSE)
        val tokenClientId = data.string("client_id") ?: fail(Failure.INVALID_RESPONSE)
        if (userId != account.id) fail(Failure.ACCOUNT_MISMATCH)
        if (tokenClientId != clientId) fail(Failure.CLIENT_MISMATCH)

        val expiryElement = data["expires_in"]
        val expiresInSec = if (expiryElement != null) {
            (expiryElement as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?.takeIf { it >= 0L } ?: fail(Failure.INVALID_RESPONSE)
        } else {
            null
        }
        // Cache for up to 1 hour (or less if Twitch reports a shorter positive expires_in).
        // Legacy expires_in=0 tokens are cached for at most the standard 1-hour window per process run,
        // never permanently.
        val ttlMs = when {
            expiresInSec == null || expiresInSec == 0L -> VALIDATION_CACHE_MAX_TTL_MS
            else -> minOf(VALIDATION_CACHE_MAX_TTL_MS, expiresInSec * 1000L)
        }
        if (ttlMs > 0L) {
            validationCache[cacheKey] = clockMs() + ttlMs
        }
    }

    private suspend fun operation(
        account: Account,
        operation: Pair<String, String>,
        variables: JsonObject,
        isCurrent: () -> Boolean,
        onEnqueued: (() -> Unit)? = null,
        onRefused: (() -> Unit)? = null,
    ): JsonObject {
        val body = JsonArray(listOf(buildJsonObject {
            put("operationName", operation.first)
            put("variables", variables)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") { put("version", 1); put("sha256Hash", operation.second) }
            }
        }))
        val bytes = body.toString().encodeToByteArray()
        val request = try {
            Request.Builder().url(graphqlUrl).apply {
                account.headers.forEach { (name, value) -> header(name, value) }
            }.post(object : RequestBody() {
                override fun contentType() = "application/json; charset=utf-8".toMediaType()
                override fun contentLength() = bytes.size.toLong()
                // One-shot body prevents OkHttp 503 Retry-After: 0 and 421 replays.
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
            }).build()
        } catch (_: IllegalArgumentException) {
            fail(Failure.AUTHENTICATION)
        }
        val envelope = request(request, isCurrent, onEnqueued, onRefused)
        val result = (envelope as? JsonArray)?.singleOrNull() as? JsonObject ?: fail(Failure.INVALID_RESPONSE)
        val errors = result["errors"]
        if (errors != null && errors !is kotlinx.serialization.json.JsonNull) {
            if (errors !is JsonArray) fail(Failure.INVALID_RESPONSE)
            if (errors.isNotEmpty()) {
                val text = errors.toString().lowercase()
                val failure = when {
                    "persistedquerynotfound" in text || "persistedquerynotsupported" in text -> Failure.UNSUPPORTED_OPERATION
                    "unauthorized" in text || "integrity" in text || "authentication" in text -> Failure.AUTHENTICATION
                    else -> Failure.GRAPHQL
                }
                if (failure == Failure.UNSUPPORTED_OPERATION || failure == Failure.AUTHENTICATION) {
                    onRefused?.invoke()
                }
                fail(failure)
            }
        }
        return result.obj("data") ?: fail(Failure.INVALID_RESPONSE)
    }

    private suspend fun request(
        request: Request,
        isCurrent: () -> Boolean,
        onEnqueued: (() -> Unit)? = null,
        onRefused: (() -> Unit)? = null,
    ): JsonElement {
        checkCurrent(isCurrent)
        val body = try {
            val guarded = request.newBuilder().tag(RequestSession::class.java, RequestSession(isCurrent)).build()
            readBody(guarded, onEnqueued, onRefused)
        } catch (_: SessionChanged) {
            onRefused?.invoke()
            fail(Failure.SESSION_CHANGED)
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            fail(Failure.NETWORK)
        }
        checkCurrent(isCurrent)
        return try {
            json.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            fail(Failure.INVALID_RESPONSE)
        }
    }

    private suspend fun readBody(
        request: Request,
        onEnqueued: (() -> Unit)?,
        onRefused: (() -> Unit)?,
    ): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        onEnqueued?.invoke()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (it.code in REFUSED_BEFORE_RUN) {
                            onRefused?.invoke()
                            val failure = when (it.code) {
                                401, 403 -> Failure.AUTHENTICATION
                                429 -> Failure.RATE_LIMITED
                                else -> Failure.HTTP
                            }
                            fail(failure)
                        }
                        if (it.code in 500..599) fail(Failure.SERVER_ERROR)
                        if (!it.isSuccessful) fail(Failure.HTTP)
                        val body = it.body
                        if (body.contentLength() > MAX_BYTES) fail(Failure.INVALID_RESPONSE)
                        val source = body.source()
                        if (source.request(MAX_BYTES + 1L)) fail(Failure.INVALID_RESPONSE)
                        source.readUtf8()
                    }
                }
                if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
            }
        })
    }

    private suspend fun checkCurrent(isCurrent: () -> Boolean) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) fail(Failure.SESSION_CHANGED)
    }

    private fun optionalPosition(history: JsonObject): Long? =
        if (history["position"] is kotlinx.serialization.json.JsonNull) null else position(history)

    private fun position(history: JsonObject): Long = (history["position"] as? JsonPrimitive)
        ?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..Int.MAX_VALUE.toLong() }
        ?: fail(Failure.INVALID_RESPONSE)

    private fun JsonObject.obj(key: String) = get(key) as? JsonObject
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        private const val MAX_BYTES = 512L * 1024L
        internal const val VALIDATION_CACHE_MAX_TTL_MS = 60L * 60L * 1000L
        private val REFUSED_BEFORE_RUN = setOf(400, 401, 403, 429)
        private val READ = "queryUserViewedVideo" to "86bf57f2a04e2f4705ce456d082bcffd80a372b6641a9c9120c409b10959a7a5"
        private val WRITE = "updateUserViewedVideo" to "bb58b1bd08a4ca0c61f2b8d323381a5f4cd39d763da8698f680ef1dfaea89ca1"

        internal fun validId(id: String): Boolean = id.isNotEmpty() && id.length <= 32 && id.all { it in '0'..'9' }
        private fun fail(failure: Failure): Nothing = throw ResumeException(failure)

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())
            val hex = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                hex.append(HEX_CHARS[v ushr 4])
                hex.append(HEX_CHARS[v and 0x0F])
            }
            return hex.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}
