package dev.notypie.repository.outbox

import ch.qos.logback.classic.Level
import dev.notypie.domain.command.createApprovalContents
import dev.notypie.domain.command.createCommandBasicInfo
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.MessageRef
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.ResponseReplaceHandle
import dev.notypie.domain.command.outbound.UserRef
import dev.notypie.logging.captureLogs
import dev.notypie.logging.messagesAt
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class CodecOutboundMessagePortTargetMismatchTest :
    BehaviorSpec({
        val labels = mutableListOf<String>()
        val port = CodecOutboundMessagePort(onTargetMismatch = { label -> labels.add(label) })
        val basicInfo = createCommandBasicInfo()
        val matching = ConversationTarget(id = basicInfo.channel)
        val other = ConversationTarget(id = "C_OTHER")
        val text = MessageContent.Text(headline = null, markdown = "hi")

        fun ephemeral(target: ConversationTarget) =
            OutboundMessage.Ephemeral(target = target, recipient = UserRef(id = "U_X"), content = text)

        fun approval(target: ConversationTarget) =
            OutboundMessage.Approval(
                target = target,
                recipient = UserRef(id = "U_X"),
                approval = createApprovalContents(),
            )

        fun replace(fallback: OutboundMessage.Ephemeral?) =
            OutboundMessage.ReplaceMessage(
                handle = ResponseReplaceHandle(raw = "https://hooks.example.com/actions/1"),
                content = text,
                fallback = fallback,
            )

        val mismatching =
            mapOf(
                "channel_message" to OutboundMessage.ChannelMessage(target = other, content = text),
                "ephemeral" to ephemeral(target = other),
                "approval" to approval(target = other),
                "notice" to OutboundMessage.Notice(target = other, mentions = emptyList(), message = "n"),
                "replace_fallback_ephemeral" to replace(fallback = ephemeral(target = other)),
            )

        mismatching.forEach { (label, message) ->
            given("a $label whose target differs from basicInfo.channel") {
                `when`("it is turned into a row") {
                    labels.clear()
                    val (row, logs) =
                        captureLogs(loggerName = OutboundMessagePort::class.java.name) {
                            port.toRow(message = message, basicInfo = basicInfo)
                        }

                    then("it warns with the key, counts the label and stores the message unchanged") {
                        val warning = logs.messagesAt(level = Level.WARN).single()
                        warning shouldContain "target=C_OTHER"
                        warning shouldContain "basicInfo.channel=${basicInfo.channel}"
                        warning shouldContain "idempotencyKey=${basicInfo.idempotencyKey}"
                        labels shouldContainExactly listOf(label)
                        row.idempotencyKey shouldBe basicInfo.idempotencyKey.toString()
                        val stored = OutboundMessageCodec.decode(json = row.payload)
                        stored.basicInfo shouldBe basicInfo
                        stored.message shouldBe message
                    }
                }
            }
        }

        given("messages whose target equals basicInfo.channel or that carry no target") {
            val messages =
                listOf(
                    OutboundMessage.ChannelMessage(target = matching, content = text),
                    ephemeral(target = matching),
                    approval(target = matching),
                    OutboundMessage.Notice(target = matching, mentions = emptyList(), message = "n"),
                    OutboundMessage.DirectMessage(recipient = UserRef(id = "U_OTHER"), content = text),
                    OutboundMessage.UpdateMessage(
                        ref = MessageRef(conversation = other, messageId = "1.0"),
                        content = text,
                        detailType = createApprovalContents().commandDetailType,
                    ),
                    replace(fallback = ephemeral(target = matching)),
                    replace(fallback = null),
                )

            `when`("they are turned into rows") {
                labels.clear()
                val (_, logs) =
                    captureLogs(loggerName = OutboundMessagePort::class.java.name) {
                        messages.forEach { port.toRow(message = it, basicInfo = basicInfo) }
                    }

                then("nothing is logged at WARN and no counter moves") {
                    logs.messagesAt(level = Level.WARN).shouldBeEmpty()
                    labels.shouldBeEmpty()
                }
            }
        }

        given("a chain whose head matches and whose continuation part mismatches") {
            `when`("the head row is built, then the part is built as the next head") {
                labels.clear()
                val head = OutboundMessage.ChannelMessage(target = matching, content = text)
                val part = OutboundMessage.ChannelMessage(target = other, content = text)
                port.toRow(message = head, basicInfo = basicInfo, continuation = listOf(part))
                val afterHead = labels.toList()
                port.toRow(message = part, basicInfo = basicInfo)

                then("the part is reported once, when it becomes the head") {
                    afterHead.shouldBeEmpty()
                    labels shouldContainExactly listOf("channel_message")
                }
            }
        }
    })
