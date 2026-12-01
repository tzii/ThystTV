package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers.Companion.toHeaders
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Twitch's answer to a mutation sent once with [sendOnce]. */
internal sealed interface MutationReply {
    /** The gateway refused the request with this HTTP status before running the mutation. */
    class Refused(val status: Int) : MutationReply

    /** The mutation ran (or may have): Twitch's JSON answer. */
    class Answered(val body: String) : MutationReply
}

/**
 * A client for mutations that spend points or cast votes: a transport retry or redirect must
 * never replay one, and debug body logging must never see the token or the request.
 */
internal fun OkHttpClient.oneShotMutationClient(): OkHttpClient = withoutRewardLogging().newBuilder()
    .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()

/**
 * Posts [body] to Twitch GQL once, through a one-shot request body. Throws [IOException] when
 * the answer can't tell whether the mutation ran (a transport failure or a server error after
 * dispatch).
 */
internal suspend fun OkHttpClient.sendOnce(headers: Map<String, String>, body: String): MutationReply {
    val bytes = body.toByteArray(Charsets.UTF_8)
    val request = Request.Builder().url(TwitchEndpoints.GRAPHQL).headers(headers.toHeaders())
        .post(object : RequestBody() {
            override fun contentType() = "application/json; charset=utf-8".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }).build()
    return suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        when {
                            // The gateway answers these before running the mutation, so nothing ran.
                            it.code in REFUSED_BEFORE_RUN -> MutationReply.Refused(it.code)
                            !it.isSuccessful -> throw IOException("Mutation response unavailable")
                            else -> MutationReply.Answered(it.body.string())
                        }
                    }
                    if (continuation.isActive) continuation.resume(reply)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        })
    }
}

// Bad request, invalid token, forbidden and rate limited. Other failures may follow execution.
private val REFUSED_BEFORE_RUN = setOf(400, 401, 403, 429)
