package com.github.andreyasadchy.xtra.util.chat

import android.content.Context
import androidx.core.content.ContextCompat
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.graphql.UserRecentMessagesQuery
import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChannelPointReward
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.eventCount
import com.github.andreyasadchy.xtra.model.chat.watchStreak
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlin.collections.set

object RecentMessageUtils {
    fun parseChatMessage(message: String, userNotice: Boolean): ChatMessage {
        val parts = message.substring(1).split(" ".toRegex(), 2)
        val prefixes = splitAndMakeMap(parts[0], ";", "=")
        val messageInfo = parts[1] //:<user>!<user>@<user>.tmi.twitch.tv PRIVMSG #<channelName> :<message>
        val userLogin = prefixes["login"] ?: try {
            messageInfo.substring(1, messageInfo.indexOf("!"))
        } catch (e: Exception) {
            null
        }
        val systemMsg = prefixes["system-msg"]?.replace("\\s", " ")
        val streak = prefixes.watchStreak(userNotice)
        val msgIndex = messageInfo.indexOf(" ", messageInfo.indexOf("#", messageInfo.indexOf(":") + 1) + 1)
        return if (msgIndex == -1 && userNotice) { // no user message & is user notice
            ChatMessage(
                id = prefixes["id"],
                msgId = prefixes["msg-id"],
                watchStreak = streak,
                userId = prefixes["user-id"],
                userLogin = userLogin,
                userName = prefixes["display-name"]?.replace("\\s", " "),
                systemMsg = systemMsg ?: messageInfo.takeIf { streak == null },
                timestamp = prefixes["tmi-sent-ts"]?.toLong(),
                fullMsg = message
            )
        } else {
            val userMessage: String
            val isAction: Boolean
            messageInfo.substring(if (messageInfo.substring(msgIndex + 1).startsWith(":")) msgIndex + 2 else msgIndex + 1).let { //from <message>
                if (!it.startsWith(ChatUtils.ACTION)) {
                    userMessage = it
                    isAction = false
                } else {
                    userMessage = it.substring(8, it.lastIndex)
                    isAction = true
                }
            }
            val emotesList = mutableListOf<TwitchEmote>()
            val emotes = prefixes["emotes"]
            if (emotes != null) {
                val entries = splitAndMakeMap(emotes, "/", ":").entries
                entries.forEach { emote ->
                    emote.value?.split(",")?.forEach { indexes ->
                        val index = indexes.split("-")
                        emotesList.add(TwitchEmote(id = emote.key, begin = index[0].toInt(), end = index[1].toInt()))
                    }
                }
            }
            val badgesList = mutableListOf<Badge>()
            val badges = prefixes["badges"]
            if (badges != null) {
                val entries = splitAndMakeMap(badges, ",", "/").entries
                entries.forEach {
                    it.value?.let { value ->
                        badgesList.add(Badge(it.key, value))
                    }
                }
            }
            ChatMessage(
                id = prefixes["id"],
                userId = prefixes["user-id"],
                userLogin = userLogin,
                userName = prefixes["display-name"]?.replace("\\s", " "),
                message = userMessage,
                color = prefixes["color"],
                emotes = emotesList,
                badges = badgesList,
                isAction = isAction,
                isFirst = prefixes["first-msg"] == "1",
                bits = prefixes["bits"].eventCount(),
                watchStreak = streak,
                systemMsg = systemMsg,
                msgId = prefixes["msg-id"],
                reward = prefixes["custom-reward-id"]?.let { ChannelPointReward(id = it) },
                reply = prefixes["reply-thread-parent-msg-id"]?.let {
                    Reply(
                        threadParentId = it,
                        userLogin = prefixes["reply-parent-user-login"],
                        userName = prefixes["reply-parent-display-name"]?.replace("\\s", " "),
                        message = prefixes["reply-parent-msg-body"]?.replace("\\s", " ")
                    )
                },
                timestamp = prefixes["tmi-sent-ts"]?.toLong(),
                fullMsg = message
            )
        }
    }

    fun parseClearMessage(message: String): Pair<ChatMessage, String?> {
        val parts = message.substring(1).split(" ".toRegex(), 2)
        val prefixes = splitAndMakeMap(parts[0], ";", "=")
        val login = prefixes["login"]
        val messageInfo = parts[1]
        val msgIndex = messageInfo.indexOf(":", messageInfo.indexOf(":") + 1)
        val index2 = messageInfo.indexOf(" ", messageInfo.indexOf("#") + 1)
        val msg = messageInfo.substring(if (msgIndex != -1) msgIndex + 1 else index2 + 1)
        return Pair(
            ChatMessage(
                userLogin = login,
                message = msg,
                timestamp = prefixes["tmi-sent-ts"]?.toLong(),
                fullMsg = message
            ), prefixes["target-msg-id"]
        )
    }

    fun parseClearChat(context: Context, message: String): ChatMessage {
        val parts = message.substring(1).split(" ".toRegex(), 2)
        val prefixes = splitAndMakeMap(parts[0], ";", "=")
        val duration = prefixes["ban-duration"]
        val messageInfo = parts[1]
        val userIndex = messageInfo.indexOf(":", messageInfo.indexOf(":") + 1)
        val index2 = messageInfo.indexOf(" ", messageInfo.indexOf("#") + 1)
        val login = if (userIndex != -1) messageInfo.substring(userIndex + 1) else if (index2 != -1) messageInfo.substring(index2 + 1) else null
        val text = if (login != null) {
            if (duration != null) {
                ContextCompat.getString(context, R.string.chat_timeout).format(login, TwitchApiHelper.getDurationFromSeconds(context, duration))
            } else {
                ContextCompat.getString(context, R.string.chat_ban).format(login)
            }
        } else {
            ContextCompat.getString(context, R.string.chat_clear)
        }
        return ChatMessage(
            userId = prefixes["target-user-id"],
            userLogin = login,
            systemMsg = text,
            timestamp = prefixes["tmi-sent-ts"]?.toLong(),
            fullMsg = message
        )
    }

    fun parseNotice(context: Context, message: String): ChatMessage {
        val parts = message.substring(1).split(" ".toRegex(), 2)
        val prefixes = splitAndMakeMap(parts[0], ";", "=")
        val messageInfo = parts[1]
        val msgId = prefixes["msg-id"]
        val msgIndex = messageInfo.indexOf(":", messageInfo.indexOf(":") + 1)
        val index2 = messageInfo.indexOf(" ", messageInfo.indexOf("#") + 1)
        val text = messageInfo.substring(if (msgIndex != -1) msgIndex + 1 else index2 + 1)
        return ChatMessage(
            systemMsg = TwitchApiHelper.getNoticeString(context, msgId, text),
            fullMsg = message
        )
    }

    /** A message from Twitch's own chat history (GraphQL), shaped like [parseChatMessage]'s result. */
    fun parseTwitchMessage(message: UserRecentMessagesQuery.RecentChatMessage): ChatMessage {
        val fragments = message.content?.fragments
        val text = StringBuilder()
        var bits: Int? = null
        val emotes = mutableListOf<TwitchEmote>()
        if (!fragments.isNullOrEmpty()) {
            fragments.forEach { fragment ->
                val fragmentText = fragment.text ?: return@forEach
                val cheer = fragment.content?.onCheermoteToken?.bitsAmount
                val emoteId = fragment.content?.onEmote?.id
                if (cheer != null) {
                    bits = (bits ?: 0) + cheer
                } else if (!emoteId.isNullOrBlank() && fragmentText.isNotEmpty()) {
                    // Positions in code points with an inclusive end, as in IRC's emotes tag.
                    val begin = text.codePointCount(0, text.length)
                    emotes.add(TwitchEmote(id = emoteId, begin = begin, end = begin + fragmentText.codePointCount(0, fragmentText.length) - 1))
                }
                text.append(fragmentText)
            }
        } else {
            message.content?.text?.let { text.append(it) }
        }
        return ChatMessage(
            id = message.id,
            userId = message.sender?.id,
            userLogin = message.sender?.login,
            userName = message.sender?.displayName,
            message = text.toString(),
            color = message.senderChatColor,
            emotes = emotes,
            badges = message.senderBadges?.mapNotNull { badge ->
                val setId = badge.setID
                val version = badge.version
                if (!setId.isNullOrBlank() && !version.isNullOrBlank()) Badge(setId, version) else null
            },
            bits = bits,
            reply = message.threadParentMessage?.id?.let {
                Reply(
                    threadParentId = it,
                    userLogin = message.parentMessage?.sender?.login,
                    userName = message.parentMessage?.sender?.displayName,
                    message = message.parentMessage?.content?.text,
                )
            },
            timestamp = message.sentAt?.toString()?.let { TwitchApiHelper.parseIso8601DateUTC(it) },
        )
    }

    private fun splitAndMakeMap(string: String, splitRegex: String, mapRegex: String): Map<String, String?> {
        val list = string.split(splitRegex.toRegex()).dropLastWhile { it.isEmpty() }
        val map = LinkedHashMap<String, String?>()
        for (pair in list) {
            val kv = pair.split(mapRegex.toRegex()).dropLastWhile { it.isEmpty() }
            map[kv[0]] = if (kv.size == 2) kv[1] else null
        }
        return map
    }
}
