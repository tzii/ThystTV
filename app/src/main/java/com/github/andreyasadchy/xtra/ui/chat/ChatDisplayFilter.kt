package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage

internal class ChatDisplayFilter(usernames: String?, phrases: String?) {
    private val matcher = ChatMessageMatcher(usernames, phrases)

    fun visibleLine(message: ChatMessage): ChatMessage? {
        if (hides(message)) return null
        if (message.systemMsg != null && message.message != null && hidesContent(message.userLogin, message.message)) {
            return ChatMessage(systemMsg = message.systemMsg, msgId = message.msgId, timestamp = message.timestamp)
        }
        return message
    }

    fun hides(message: ChatMessage): Boolean {
        if (message.isReply) {
            return message.replyParent?.let(::hidesChatLine) == true ||
                hidesContent(message.reply?.userLogin, message.reply?.message)
        }
        return hidesChatLine(message)
    }

    private fun hidesChatLine(message: ChatMessage): Boolean =
        message.systemMsg == null && (message.userId != null || message.userLogin != null) &&
            hidesContent(message.userLogin, message.message)

    fun hidesContent(login: String?, text: String?): Boolean = matcher.matches(login, text)
}
