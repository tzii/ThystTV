package com.github.andreyasadchy.xtra.model.gql.chat

import com.github.andreyasadchy.xtra.model.gql.Error
import kotlinx.serialization.Serializable

/** What Twitch said about a poll vote or a prediction. */
sealed interface ChatVoteResult {
    /** Counted. For a prediction, [points] is the viewer's total on it now, when Twitch said. */
    data class Done(val points: Int? = null) : ChatVoteResult

    /**
     * Twitch refused it, so nothing was counted or spent. [code] is Twitch's error code,
     * `HTTP_<status>` for a gateway refusal, [INTEGRITY] or [UNAUTHENTICATED].
     */
    data class Refused(val code: String, val maxPoints: Int? = null, val pointsSpent: Int? = null) : ChatVoteResult

    /** No answer either way: it may have been counted. Twitch's own `UNKNOWN` error is this too. */
    data object Unknown : ChatVoteResult

    companion object {
        const val INTEGRITY = "INTEGRITY"
        const val UNAUTHENTICATED = "UNAUTHENTICATED"
    }
}

/**
 * Twitch refuses an unverified client, or a token it doesn't accept (expired or revoked),
 * before running the mutation, so nothing ran.
 */
private fun List<Error>?.refusal() = when {
    this?.any { it.message == "failed integrity check" } == true -> ChatVoteResult.INTEGRITY
    this?.any { it.message == "unauthenticated" } == true -> ChatVoteResult.UNAUTHENTICATED
    else -> null
}

/** Twitch's `UNKNOWN` code, or an error with no code, doesn't say whether anything ran. */
private fun String?.isUnclear() = this == null || this == "UNKNOWN"

@Serializable
class PollVoteResponse(val errors: List<Error>? = null, val data: Data? = null) {
    @Serializable class Data(val voteInPoll: Payload? = null)
    @Serializable class Payload(val error: VoteError?)
    @Serializable class VoteError(val code: String? = null)

    // A present error object with no code is still an error, never success.
    fun result(): ChatVoteResult {
        val payload = data?.voteInPoll
        val refusal = errors.refusal()
        return when {
            payload?.error != null && payload.error.code.isUnclear() -> ChatVoteResult.Unknown
            payload?.error?.code != null -> ChatVoteResult.Refused(payload.error.code)
            refusal != null -> ChatVoteResult.Refused(refusal)
            !errors.isNullOrEmpty() || payload == null -> ChatVoteResult.Unknown
            else -> ChatVoteResult.Done()
        }
    }
}

@Serializable
class PredictionResponse(val errors: List<Error>? = null, val data: Data? = null) {
    @Serializable class Data(val makePrediction: Payload? = null)
    @Serializable class Payload(val error: PredictionError?, val prediction: Made? = null)
    @Serializable class PredictionError(val code: String? = null, val maxPointsPerEvent: Int? = null, val userPointsSpent: Int? = null)
    @Serializable class Made(val points: Int? = null)

    fun result(): ChatVoteResult {
        val payload = data?.makePrediction
        val error = payload?.error
        val refusal = errors.refusal()
        return when {
            // Another request with this transaction id is still running: it may yet spend.
            error?.code == "TRANSACTION_IN_PROGRESS" -> ChatVoteResult.Unknown
            // Only a retry reuses a transaction id: Twitch already has the earlier try, so it went through.
            error?.code == "DUPLICATE_TRANSACTION" -> ChatVoteResult.Done()
            error != null && error.code.isUnclear() -> ChatVoteResult.Unknown
            error?.code != null -> ChatVoteResult.Refused(error.code, error.maxPointsPerEvent, error.userPointsSpent)
            refusal != null -> ChatVoteResult.Refused(refusal)
            !errors.isNullOrEmpty() || payload == null -> ChatVoteResult.Unknown
            else -> ChatVoteResult.Done(payload.prediction?.points)
        }
    }
}
