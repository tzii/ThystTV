package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.model.gql.chat.ChannelPointRewardRedemptionResponse
import com.github.andreyasadchy.xtra.model.ui.ChannelPointRewardOption
import com.github.andreyasadchy.xtra.util.C
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChannelPointRewardsRepository @Inject constructor(
    private val graphQLRepository: GraphQLRepository,
    okHttpClient: OkHttpClient,
    private val json: Json,
) {
    // Spending must not be replayed by a transport retry or redirect. This isolated
    // mutation path deliberately uses OkHttp for every configured network backend.
    internal val mutationClient = okHttpClient.oneShotMutationClient()

    suspend fun load(networkLibrary: String?, headers: Map<String, String>, channelLogin: String) =
        graphQLRepository.loadChannelPointRewards(networkLibrary, headers, channelLogin).catalog()

    suspend fun redeem(headers: Map<String, String>, channelId: String, reward: ChannelPointRewardOption, text: String?, transactionId: String): ChannelPointRewardRedemptionResponse {
        require(!headers[C.HEADER_TOKEN].isNullOrBlank())
        require(channelId.isNotBlank() && transactionId.isNotBlank() && reward.available && reward.cost > 0)
        require(!reward.requiresInput || !text.isNullOrBlank())
        return when (val reply = mutationClient.sendOnce(headers, redemptionBody(channelId, reward, text, transactionId))) {
            // Refused before the mutation ran, so no points were spent.
            is MutationReply.Refused -> ChannelPointRewardRedemptionResponse.refused("HTTP_${reply.status}")
            is MutationReply.Answered -> json.decodeFromString(ChannelPointRewardRedemptionResponse.serializer(), reply.body)
        }
    }

    internal fun redemptionBody(channelId: String, reward: ChannelPointRewardOption, text: String?, transactionId: String) = buildJsonObject {
        put("operationName", "RedeemCommunityPointsCustomReward")
        put("query", "mutation RedeemCommunityPointsCustomReward(\$input: RedeemCommunityPointsCustomRewardInput!) { redeemCommunityPointsCustomReward(input: \$input) { error { code } } }")
        putJsonObject("variables") {
            putJsonObject("input") {
                put("channelID", channelId)
                put("rewardID", reward.id)
                put("title", reward.title)
                put("cost", reward.cost)
                put("prompt", reward.prompt)
                put("textInput", text?.takeIf { reward.requiresInput })
                put("transactionID", transactionId)
            }
        }
    }.toString()
}

/** Do not inherit debug BODY logging for authenticated reward catalog or message input. */
internal fun OkHttpClient.withoutRewardLogging(): OkHttpClient = newBuilder().apply {
    interceptors().removeAll { it is HttpLoggingInterceptor }
    networkInterceptors().removeAll { it is HttpLoggingInterceptor }
}.build()
