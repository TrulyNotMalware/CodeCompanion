package dev.notypie.templates

import com.slack.api.model.block.LayoutBlock
import dev.notypie.domain.command.entity.CommandDetailType
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import java.util.UUID

class RoutingTokenTest :
    BehaviorSpec({
        val blockBuilder = ModalBlockBuilder()

        given("routingToken") {
            val key = UUID.fromString("11111111-2222-3333-4444-555555555555")

            `when`("there are no extras") {
                then("it is the key and the detail type name") {
                    routingToken(idempotencyKey = key, commandDetailType = CommandDetailType.STANDUP_PROMPT) shouldBe
                        "11111111-2222-3333-4444-555555555555,STANDUP_PROMPT"
                }
            }

            `when`("an extra contains the separator") {
                then("the extra is URL-encoded and the token still has one comma per boundary") {
                    routingToken(
                        idempotencyKey = key,
                        commandDetailType = CommandDetailType.MEETING_APPROVAL_REQUEST,
                        extras = listOf("a,b", "C1"),
                    ) shouldBe "11111111-2222-3333-4444-555555555555,MEETING_APPROVAL_REQUEST,a%2Cb,C1"
                }
            }
        }

        given("fallbackText") {
            `when`("a message has a header, a mrkdwn section, plain fields and blocks without text") {
                val blocks: List<LayoutBlock> =
                    listOf(
                        blockBuilder.headerBlock(text = "<!channel> R&D"),
                        blockBuilder.dividerBlock(),
                        blockBuilder.simpleText(text = "<@U012ABCDEFG> *asked*", isMarkDown = true),
                        blockBuilder.textBlock("type = exception", "reason = a < b"),
                        blockBuilder.userNameWithThumbnailBlock(userName = "Publisher", userThumbnailUrl = null),
                    )

                then("text blocks join line by line: plain text is escaped, mrkdwn is kept, the rest is skipped") {
                    blocks.fallbackText() shouldBe
                        "&lt;!channel&gt; R&amp;D\n<@U012ABCDEFG> *asked*\ntype = exception\nreason = a &lt; b"
                }
            }

            `when`("no block carries text") {
                then("the fallback is empty") {
                    listOf<LayoutBlock>(blockBuilder.dividerBlock()).fallbackText() shouldBe ""
                }
            }

            `when`("the text is longer than the fallback budget and the cut lands inside a mention") {
                val filler = "x".repeat(n = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH - 5)
                val blocks: List<LayoutBlock> =
                    listOf(blockBuilder.simpleText(text = "$filler<@U012ABCDEFG> tail", isMarkDown = true))

                then("the half mention is dropped and the cut is marked") {
                    val fallback = blocks.fallbackText()
                    fallback shouldBe "$filler…"
                    fallback shouldNotContain "<"
                }
            }

            `when`("the cut lands inside the scheme of a link") {
                val filler = "x".repeat(n = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH - 5)
                val text = "$filler<https://example.com|link> tail"
                val blocks: List<LayoutBlock> = listOf(blockBuilder.simpleText(text = text, isMarkDown = true))

                then("no piece of the link is left behind") {
                    blocks.fallbackText() shouldBe "$filler…"
                }
            }

            `when`("the text is longer than the fallback budget") {
                val blocks: List<LayoutBlock> =
                    listOf(blockBuilder.simpleText(text = "가".repeat(n = 1_000), isMarkDown = true))

                then("it is cut to the budget, marker included") {
                    val fallback = blocks.fallbackText()
                    fallback.length shouldBeLessThanOrEqual SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH
                    fallback shouldEndWith "…"
                }
            }

            `when`("a long text has a less-than sign that opens no Slack token") {
                val text = "if x < 10 " + "y".repeat(n = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH)
                val blocks: List<LayoutBlock> = listOf(blockBuilder.simpleText(text = text, isMarkDown = true))

                then("only the budget cuts it") {
                    blocks.fallbackText() shouldBe
                        text.take(n = SlackBlockLimits.FALLBACK_TEXT_MAX_LENGTH - 1) + "…"
                }
            }
        }
    })
