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
        (users.isNotEmpty() && hasSender(login)) ||
            (text != null && terms.any { it.containsMatchIn(text) })

    fun hasSender(login: String?) = login?.trim()?.lowercase() in users

    /** Leave the phrase setting and the spelling and order of all other usernames alone. */
    fun toggleSender(login: String): String {
        if (!hasSender(login)) return listOfNotNull(usernames?.takeIf { it.isNotBlank() }, login).joinToString(", ")
        return usernames.orEmpty().split('\n').mapNotNull { line ->
            line.split(',').filterNot { it.trim().removePrefix("@").equals(login, true) }
                .joinToString(",").trim().takeIf { it.isNotBlank() }
        }.joinToString("\n")
    }

    /** Something a viewer wrote, not a notice or the quoted line above a reply. */
    fun matchesChatLine(message: ChatMessage): Boolean =
        message.isViewerLine() && matches(message.userLogin, message.message)

    private fun entries(text: String?): List<String> =
        text.orEmpty().split(',', '\n').map(String::trim).filter(String::isNotEmpty).distinct()
}

internal fun ChatMessage.isViewerLine() =
    !isReply && systemMsg == null && msgId == null && !message.isNullOrBlank()

internal fun ChatMessage.highlightLogin() = userLogin?.trim()?.lowercase()?.takeIf {
    isViewerLine() && it.isNotEmpty() && it.all { char -> char in 'a'..'z' || char in '0'..'9' || char == '_' }
}

/** The renderer and Missed both check ordinary text tokens after skipping links and emotes. */
internal fun ChatMessage.mentionsViewer(token: String, viewer: String?): Boolean {
    if (viewer.isNullOrBlank() || userId == null || userLogin.equals(viewer, true)) return false
    var at = token.indexOf(viewer, ignoreCase = true)
    while (at >= 0) {
        if (!token.getOrNull(at - 1).isLoginChar() && !token.getOrNull(at + viewer.length).isLoginChar()) return true
        at = token.indexOf(viewer, at + 1, ignoreCase = true)
    }
    return false
}

private fun Char?.isLoginChar() = this == '_' || this?.isLetterOrDigit() == true
