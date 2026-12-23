package dev.notypie.repository.outbox

import dev.notypie.domain.command.dto.CommandBasicInfo
import dev.notypie.domain.command.outbound.ConversationTarget
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.repository.outbox.schema.OutboxMessage
import dev.notypie.repository.outbox.schema.OutboxSchemaVersion
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.LocalDateTime
import java.util.UUID

private val log = KotlinLogging.logger {}

interface OutboundMessagePort {
    fun toRow(
        message: OutboundMessage,
        basicInfo: CommandBasicInfo,
        transport: Transport = Transport.SLACK,
        continuation: List<OutboundMessage> = emptyList(),
    ): OutboxMessage
}

fun OutboundMessagePort.toChainHead(messages: List<OutboundMessage>, basicInfo: CommandBasicInfo): OutboxMessage =
    toRow(message = messages.first(), basicInfo = basicInfo, continuation = messages.drop(n = 1))

class CodecOutboundMessagePort(
    private val onTargetMismatch: (label: String) -> Unit = {},
) : OutboundMessagePort {
    override fun toRow(
        message: OutboundMessage,
        basicInfo: CommandBasicInfo,
        transport: Transport,
        continuation: List<OutboundMessage>,
    ): OutboxMessage {
        reportTargetMismatch(message = message, basicInfo = basicInfo)
        val envelope = OutboundEnvelope(message = message, basicInfo = basicInfo, continuation = continuation)
        return OutboxMessage(
            eventId = UUID.randomUUID().toString(),
            idempotencyKey = basicInfo.idempotencyKey.toString(),
            publisherId = basicInfo.publisherId,
            transport = transport.name,
            payload = OutboundMessageCodec.encode(envelope = envelope),
            createdAt = LocalDateTime.now(),
            schemaVersion = OutboxSchemaVersion.V7,
        )
    }

    private fun reportTargetMismatch(message: OutboundMessage, basicInfo: CommandBasicInfo) {
        val (label, target) = message.labeledTarget() ?: return
        if (target.id == basicInfo.channel) return
        log.warn {
            "Outbound $label target=${target.id} differs from basicInfo.channel=${basicInfo.channel} " +
                "idempotencyKey=${basicInfo.idempotencyKey}; the renderer ignores target"
        }
        onTargetMismatch(label)
    }
}

private fun OutboundMessage.labeledTarget(): Pair<String, ConversationTarget>? =
    when (this) {
        is OutboundMessage.ChannelMessage -> "channel_message" to target
        is OutboundMessage.Ephemeral -> "ephemeral" to target
        is OutboundMessage.Approval -> "approval" to target
        is OutboundMessage.Notice -> "notice" to target
        is OutboundMessage.ReplaceMessage -> fallback?.let { "replace_fallback_ephemeral" to it.target }
        is OutboundMessage.DirectMessage,
        is OutboundMessage.UpdateMessage,
        is OutboundMessage.OpenModal,
        -> null
    }
