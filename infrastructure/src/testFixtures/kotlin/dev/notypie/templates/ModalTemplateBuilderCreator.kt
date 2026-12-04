package dev.notypie.templates

import dev.notypie.domain.TEST_BOT_TOKEN
import dev.notypie.impl.command.RestRequester
import io.mockk.mockk
import java.time.Clock

fun createModalTemplateBuilder(
    restRequester: RestRequester = mockk(),
    clock: Clock = Clock.systemDefaultZone(),
): ModalTemplateBuilder =
    ModalTemplateBuilder(
        profileResolver =
            SlackUserProfileResolver(
                restRequester = restRequester,
                slackApiToken = TEST_BOT_TOKEN,
                clock = clock,
            ),
    )
