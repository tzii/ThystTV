package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.ChatMessage

/**
 * Finds chat by exact username, or by whole word or phrase, ignoring case. Both lists are the
 * comma or line separated text of a setting. Hiding and highlighting chat share these rules.
 */
internal data class ChatMessageMatcher(private val usernames: String?, private val phrases: String?) {
    private val users = entries(usernames).map { it.removePrefix("@").lowercase() }.filter(String::isNotEmpty).toSet()
    private val terms = entries(phrases).map { phrase ->
        Regex("(?<![\\p{L}\\p{N}_])${Regex.escape(phrase)}(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    }

    fun matches(login: String?, text: String?): Boolean =
        (users.isNotEmpty() && login?.lowercase() in users) ||
            (text != null && terms.any { it.containsMatchIn(text) })

    /** Something a viewer wrote, not a notice or the quoted line above a reply. */
    fun matchesChatLine(message: ChatMessage): Boolean =
        !message.isReply && message.systemMsg == null && !message.message.isNullOrBlank() &&
            matches(message.userLogin, message.message)

    private fun entries(text: String?): List<String> =
        text.orEmpty().split(',', '\n').map(String::trim).filter(String::isNotEmpty).distinct()
}
