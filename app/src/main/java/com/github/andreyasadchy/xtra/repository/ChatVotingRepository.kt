package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.model.gql.chat.ChatVoteResult
import com.github.andreyasadchy.xtra.model.gql.chat.PollVoteResponse
import com.github.andreyasadchy.xtra.model.gql.chat.PredictionResponse
import com.github.andreyasadchy.xtra.util.C
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Votes in a channel's poll and makes predictions (#129), through the same one-shot path as
 * Channel Points rewards: a vote or a spend is never replayed by a retry or a redirect.
 *
 * Both throw when Twitch's answer can't say whether the request ran; the caller treats that
 * like [ChatVoteResult.Unknown].
 */
@Singleton
class ChatVotingRepository @Inject constructor(
    okHttpClient: OkHttpClient,
    private val json: Json,
) {
    internal val mutationClient = okHttpClient.oneShotMutationClient()

    /** Casts the viewer's free vote. [voteId] makes a retry of the same vote harmless. */
    suspend fun vote(headers: Map<String, String>, userId: String, pollId: String, choiceId: String, voteId: String): ChatVoteResult {
        require(!headers[C.HEADER_TOKEN].isNullOrBlank())
        require(userId.isNotBlank() && pollId.isNotBlank() && choiceId.isNotBlank() && voteId.isNotBlank())
        return when (val reply = mutationClient.sendOnce(headers, voteBody(userId, pollId, choiceId, voteId))) {
            is MutationReply.Refused -> ChatVoteResult.Refused("HTTP_${reply.status}")
            is MutationReply.Answered -> json.decodeFromString(PollVoteResponse.serializer(), reply.body).result()
        }
    }

    /** Spends [points] on [outcomeId]. [transactionId] makes a retry of the same spend harmless. */
    suspend fun predict(headers: Map<String, String>, eventId: String, outcomeId: String, points: Int, transactionId: String): ChatVoteResult {
        require(!headers[C.HEADER_TOKEN].isNullOrBlank())
        require(eventId.isNotBlank() && outcomeId.isNotBlank() && transactionId.isNotBlank() && points > 0)
        return when (val reply = mutationClient.sendOnce(headers, predictionBody(eventId, outcomeId, points, transactionId))) {
            is MutationReply.Refused -> ChatVoteResult.Refused("HTTP_${reply.status}")
            is MutationReply.Answered -> json.decodeFromString(PredictionResponse.serializer(), reply.body).result()
        }
    }

    // No tokens: the free vote only. Paid votes (Channel Points, Bits) are not offered.
    internal fun voteBody(userId: String, pollId: String, choiceId: String, voteId: String) = buildJsonObject {
        put("operationName", "VoteInPoll")
        put("query", "mutation VoteInPoll(\$input: VoteInPollInput!) { voteInPoll(input: \$input) { error { code } } }")
        putJsonObject("variables") {
            putJsonObject("input") {
                put("pollID", pollId)
                put("choiceID", choiceId)
                put("userID", userId)
                put("voteID", voteId)
            }
        }
    }.toString()

    internal fun predictionBody(eventId: String, outcomeId: String, points: Int, transactionId: String) = buildJsonObject {
        put("operationName", "MakePrediction")
        put("query", "mutation MakePrediction(\$input: MakePredictionInput!) { makePrediction(input: \$input) { error { code maxPointsPerEvent userPointsSpent } prediction { points } } }")
        putJsonObject("variables") {
            putJsonObject("input") {
                put("eventID", eventId)
                put("outcomeID", outcomeId)
                put("points", points)
                put("transactionID", transactionId)
            }
        }
    }.toString()
}
