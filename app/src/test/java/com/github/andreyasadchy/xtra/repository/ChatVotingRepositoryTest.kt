package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.model.gql.chat.ChatVoteResult
import com.github.andreyasadchy.xtra.model.gql.chat.PollVoteResponse
import com.github.andreyasadchy.xtra.model.gql.chat.PredictionResponse
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ChatVotingRepositoryTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val headers = mapOf(C.HEADER_TOKEN to "OAuth fixture")
    private fun repository(client: OkHttpClient = OkHttpClient()) = ChatVotingRepository(client, json)

    private fun answering(code: Int = 200, body: String, onRequest: (String) -> Unit = {}) = OkHttpClient.Builder().addInterceptor { chain ->
        assertTrue(chain.request().body!!.isOneShot())
        onRequest(Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .body(body.toResponseBody()).build()
    }.build()

    @Test fun `a vote names the poll, the choice, the voter and the vote id, and spends nothing`() {
        val body = json.parseToJsonElement(repository().voteBody("viewer", "poll", "choice", "vote-id")).jsonObject
        assertEquals("VoteInPoll", body.getValue("operationName").jsonPrimitive.content)
        assertTrue(body.getValue("query").jsonPrimitive.content.contains("voteInPoll(input: \$input)"))
        val input = body.getValue("variables").jsonObject.getValue("input").jsonObject
        assertEquals("poll", input.getValue("pollID").jsonPrimitive.content)
        assertEquals("choice", input.getValue("choiceID").jsonPrimitive.content)
        assertEquals("viewer", input.getValue("userID").jsonPrimitive.content)
        assertEquals("vote-id", input.getValue("voteID").jsonPrimitive.content)
        // No Bits or Channel Points: the free vote only.
        assertFalse(input.containsKey("tokens"))
    }

    @Test fun `a prediction names the event, the outcome, the points and the transaction`() {
        val body = json.parseToJsonElement(repository().predictionBody("event", "outcome", 250, "tx")).jsonObject
        assertEquals("MakePrediction", body.getValue("operationName").jsonPrimitive.content)
        val input = body.getValue("variables").jsonObject.getValue("input").jsonObject
        assertEquals("event", input.getValue("eventID").jsonPrimitive.content)
        assertEquals("outcome", input.getValue("outcomeID").jsonPrimitive.content)
        assertEquals(250, input.getValue("points").jsonPrimitive.int)
        assertEquals("tx", input.getValue("transactionID").jsonPrimitive.content)
    }

    @Test fun `a vote is sent once with the given vote id`() = runTest {
        val requests = AtomicInteger()
        val client = answering(body = """{"data":{"voteInPoll":{"error":null}}}""") {
            requests.incrementAndGet()
            assertTrue(it.contains("\"voteID\":\"fixed\""))
        }
        assertEquals(ChatVoteResult.Done(), repository(client).vote(headers, "viewer", "poll", "choice", "fixed"))
        assertEquals(1, requests.get())
    }

    @Test fun `a prediction reports the viewer's total from Twitch`() = runTest {
        val client = answering(body = """{"data":{"makePrediction":{"error":null,"prediction":{"points":350}}}}""")
        assertEquals(ChatVoteResult.Done(350), repository(client).predict(headers, "event", "outcome", 100, "tx"))
    }

    @Test fun `a gateway refusal ran nothing, and a server error after sending can't tell`() = runTest {
        for (status in listOf(400, 401, 403, 429)) {
            assertEquals(ChatVoteResult.Refused("HTTP_$status"), repository(answering(status, "{}")).predict(headers, "e", "o", 10, "tx"))
        }
        try {
            repository(answering(502, "")).predict(headers, "e", "o", 10, "tx")
            fail("Expected an unclear answer")
        } catch (_: IOException) {
        }
    }

    @Test fun `a transport failure is not retried`() = runTest {
        val count = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { count.incrementAndGet(); throw IOException("fixture") }.build()
        try {
            repository(client).vote(headers, "viewer", "poll", "choice", "vote")
            fail("Expected an unclear answer")
        } catch (_: IOException) {
        }
        assertEquals(1, count.get())
    }

    @Test fun `nothing is sent without a token`() = runTest {
        val count = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { count.incrementAndGet(); throw IOException() }.build()
        for (send in listOf<suspend () -> Unit>(
            { repository(client).vote(emptyMap(), "viewer", "poll", "choice", "vote") },
            { repository(client).predict(emptyMap(), "event", "outcome", 10, "tx") },
        )) {
            try { send(); fail() } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, count.get())
    }

    @Test fun `the client never replays and never logs bodies`() {
        val logger = HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BODY }
        val inherited = OkHttpClient.Builder().retryOnConnectionFailure(true).followRedirects(true).followSslRedirects(true)
            .addInterceptor(logger).addNetworkInterceptor(logger).build()
        val client = repository(inherited).mutationClient
        assertFalse(client.retryOnConnectionFailure)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertTrue(client.interceptors.none { it is HttpLoggingInterceptor })
        assertTrue(client.networkInterceptors.none { it is HttpLoggingInterceptor })
    }

    @Test fun `vote answers map to done, refused or unknown`() {
        fun result(body: String) = json.decodeFromString(PollVoteResponse.serializer(), body).result()
        assertEquals(ChatVoteResult.Done(), result("""{"data":{"voteInPoll":{"error":null}}}"""))
        assertEquals(ChatVoteResult.Refused("TOKENS_REQUIRED"), result("""{"data":{"voteInPoll":{"error":{"code":"TOKENS_REQUIRED"}}}}"""))
        // An error object without a code, or Twitch's own UNKNOWN, can't say whether it counted.
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{"voteInPoll":{"error":{}}}}"""))
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{"voteInPoll":{"error":{"code":"UNKNOWN"}}}}"""))
        assertEquals(ChatVoteResult.Refused(ChatVoteResult.INTEGRITY), result("""{"errors":[{"message":"failed integrity check"}]}"""))
        // Twitch's answer to an expired or revoked token, before anything runs.
        assertEquals(
            ChatVoteResult.Refused(ChatVoteResult.UNAUTHENTICATED),
            result("""{"errors":[{"message":"unauthenticated","path":["voteInPoll"],"extensions":{"code":"Unauthenticated"}}],"data":{"voteInPoll":null}}"""),
        )
        assertEquals(ChatVoteResult.Unknown, result("""{"errors":[{"message":"service timeout"}],"data":{"voteInPoll":null}}"""))
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{}}"""))
    }

    @Test fun `prediction answers map to done, refused or unknown`() {
        fun result(body: String) = json.decodeFromString(PredictionResponse.serializer(), body).result()
        assertEquals(ChatVoteResult.Done(null), result("""{"data":{"makePrediction":{"error":null}}}"""))
        assertEquals(
            ChatVoteResult.Refused("MAX_POINTS_PER_EVENT", 250000, 249990),
            result("""{"data":{"makePrediction":{"error":{"code":"MAX_POINTS_PER_EVENT","maxPointsPerEvent":250000,"userPointsSpent":249990}}}}"""),
        )
        // Still running under this id: it may yet spend.
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{"makePrediction":{"error":{"code":"TRANSACTION_IN_PROGRESS"}}}}"""))
        // Only a retry reuses an id, so Twitch has the earlier try: it went through.
        assertEquals(ChatVoteResult.Done(null), result("""{"data":{"makePrediction":{"error":{"code":"DUPLICATE_TRANSACTION"}}}}"""))
        // Neither says whether points were spent.
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{"makePrediction":{"error":{"code":"UNKNOWN"}}}}"""))
        assertEquals(ChatVoteResult.Unknown, result("""{"data":{"makePrediction":{"error":{}}}}"""))
        assertEquals(ChatVoteResult.Refused(ChatVoteResult.INTEGRITY), result("""{"errors":[{"message":"failed integrity check"}]}"""))
        assertEquals(
            ChatVoteResult.Refused(ChatVoteResult.UNAUTHENTICATED),
            result("""{"errors":[{"message":"unauthenticated","path":["makePrediction"]}],"data":{"makePrediction":null}}"""),
        )
        assertEquals(ChatVoteResult.Unknown, result("""{"errors":[{"message":"service error"}]}"""))
    }
}
