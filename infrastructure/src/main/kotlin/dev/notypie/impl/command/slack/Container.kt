package dev.notypie.impl.command.slack

data class Container(
    val type: String,
    val isEphemeral: Boolean,
    val isAppUnfurl: Boolean? = null,
    val appUnfurlUrl: String? = null,
    val threadTs: String? = null,
    val attachmentId: Int? = null,
    val viewId: String? = null,
    val text: String? = null,
    val messageTs: String? = null,
)

data class Channel(
    val id: String,
    val name: String,
)

data class Enterprise(
    val id: String,
    val name: String,
)
