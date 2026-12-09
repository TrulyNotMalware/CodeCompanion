package dev.notypie.impl.command.event

import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.dto.response.Status

fun failOutput(event: SlackEventPayload, reason: String): CommandOutput =
    CommandOutput(
        ok = false,
        apiAppId = event.apiAppId,
        status = Status.FAILED,
        channel = event.channel,
        commandDetailType = event.commandDetailType,
        idempotencyKey = event.idempotencyKey,
        publisherId = event.publisherId,
        errorReason = reason,
    )

fun successOutput(payload: SlackEventPayload, messageTs: String = ""): CommandOutput =
    CommandOutput(
        ok = true,
        apiAppId = payload.apiAppId,
        status = Status.SUCCESS,
        channel = payload.channel,
        commandDetailType = payload.commandDetailType,
        idempotencyKey = payload.idempotencyKey,
        publisherId = payload.publisherId,
        messageTs = messageTs,
    )
