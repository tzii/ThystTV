package com.github.andreyasadchy.xtra.model.ui

import kotlinx.serialization.Serializable

/** A category in a VoD and where it starts. It lasts until the next one. */
@Serializable
internal data class VodChapter(val id: String? = null, val name: String? = null, val startMs: Long? = null)
