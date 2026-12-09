package dev.notypie.domain.dto

import dev.notypie.domain.command.dto.response.CommandOutput
import dev.notypie.domain.command.dto.response.Status
import dev.notypie.domain.command.entity.CommandDetailType

fun CommandOutput.isEmpty(): Boolean =
    apiAppId.isEmpty() &&
        publisherId.isEmpty() &&
        channel.isEmpty() &&
        commandDetailType == CommandDetailType.NOTHING && !ok &&
        status == Status.DO_NOTHING && errorReason.isEmpty()
