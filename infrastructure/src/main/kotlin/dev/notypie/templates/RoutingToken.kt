package dev.notypie.templates

import com.slack.api.model.block.HeaderBlock
import com.slack.api.model.block.LayoutBlock
import com.slack.api.model.block.SectionBlock
import com.slack.api.model.block.composition.MarkdownTextObject
import com.slack.api.model.block.composition.TextObject
import dev.notypie.domain.command.entity.CommandDetailType
import dev.notypie.domain.common.takeEntitySafe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

private const val FALLBACK_CUT_MARKER = "…"
private val SLACK_TOKEN_START = Regex(pattern = "<(?:[@#!]|https?:|mailto:)")

// SlackInteractionRequestParser splits on ",": an extra that is not URL-encoded shifts every position after it.
internal fun routingToken(
    idempotencyKey: UUID,
    commandDetailType: CommandDetailType,
    extras: List<String> = emptyList(),
): String =
    (listOf(idempotencyKey.toString(), commandDetailType.name) + extras.map(::encodeRoutingExtra))
        .joinToString(separator = ",")

private fun encodeRoutingExtra(extra: String): String = URLEncoder.encode(extra, StandardCharsets.UTF_8)

internal fun List<LayoutBlock>.fallbackText(): String {
    val lines =
        flatMap { block ->
            when (block) {
                is HeaderBlock -> listOfNotNull(block.text?.asMrkdwn())
                is SectionBlock ->
                    listOfNotNull(block.text?.asMrkdwn()) + block.fields.orEmpty().map { it.asMrkdwn() }
                else -> emptyList()
            }
        }.filter { it.isNotBlank() }
    val text = lines.joinToString(separator = "\n")
    if (text.length <= SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH) return text
    val cut =
        text.takeEntitySafe(maxLength = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH - FALLBACK_CUT_MARKER.length)
    return cut.take(n = text.startOfSlackTokenAcross(index = cut.length) ?: cut.length) + FALLBACK_CUT_MARKER
}

private fun TextObject.asMrkdwn(): String {
    val raw = text.orEmpty()
    return if (this is MarkdownTextObject) raw else raw.escapeMrkdwn()
}

private fun String.startOfSlackTokenAcross(index: Int): Int? =
    SLACK_TOKEN_START
        .findAll(input = this)
        .map { it.range.first }
        .lastOrNull { it < index }
        ?.takeIf { start -> indexOf(char = '>', startIndex = start) >= index }
