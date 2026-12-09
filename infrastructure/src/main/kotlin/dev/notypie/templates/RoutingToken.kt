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

// SlackInteractionRequestParser splits the token on ","; every extra is URL-encoded so a comma inside one cannot
// shift the positions.
internal fun routingToken(
    idempotencyKey: UUID,
    commandDetailType: CommandDetailType,
    extras: List<String> = emptyList(),
): String =
    (listOf(idempotencyKey.toString(), commandDetailType.name) + extras.map(::encodeRoutingExtra))
        .joinToString(separator = ",")

private fun encodeRoutingExtra(extra: String): String = URLEncoder.encode(extra, StandardCharsets.UTF_8)

// The `text` Slack shows in notifications and wherever blocks cannot render.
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
    return text.takeEntitySafe(maxLength = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH).dropOpenEntity() +
        FALLBACK_CUT_MARKER
}

private fun TextObject.asMrkdwn(): String {
    val raw = text.orEmpty()
    return if (this is MarkdownTextObject) raw else raw.escapeMrkdwn()
}

private fun String.dropOpenEntity(): String {
    val open = lastIndexOf(char = '<')
    val unclosed = open >= 0 && indexOf(char = '>', startIndex = open) < 0
    return if (unclosed) substring(startIndex = 0, endIndex = open) else this
}
