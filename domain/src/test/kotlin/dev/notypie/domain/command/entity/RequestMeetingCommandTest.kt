package dev.notypie.domain.command.entity

import dev.notypie.domain.TEST_NOW
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.command.createSlashInboundCommand
import dev.notypie.domain.command.dto.response.Status
import dev.notypie.domain.command.entity.slash.MeetingSubCommandDefinition
import dev.notypie.domain.command.entity.slash.RequestMeetingCommand
import dev.notypie.domain.command.exceptions.SubCommandParseException
import dev.notypie.domain.command.intent.CommandIntent
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.temporal.ChronoUnit
import java.util.UUID

class RequestMeetingCommandTest :
    BehaviorSpec({

        given("RequestMeetingCommand findSubCommandDefinition") {
            `when`("no subcommands provided") {
                val commandData = createSlashInboundCommand()
                val command =
                    RequestMeetingCommand(
                        idempotencyKey = UUID.randomUUID(),
                        commandData = commandData,
                        now = TEST_NOW,
                    )

                val definition = command.findSubCommandDefinition()

                then("should return MeetingSubCommandDefinition.NONE") {
                    definition shouldBe MeetingSubCommandDefinition.NONE
                }
            }

            `when`("subcommand is 'list'") {
                val commandData = createSlashInboundCommand(subCommands = listOf("list"))
                val command =
                    RequestMeetingCommand(
                        idempotencyKey = UUID.randomUUID(),
                        commandData = commandData,
                        now = TEST_NOW,
                    )

                val definition = command.findSubCommandDefinition()

                then("should return MeetingSubCommandDefinition.LIST") {
                    definition shouldBe MeetingSubCommandDefinition.LIST
                }
            }

            listOf("unknown_sub", "calendar").forEach { identifier ->
                `when`("subcommand is '$identifier', which /meetup does not define") {
                    val command =
                        RequestMeetingCommand(
                            idempotencyKey = UUID.randomUUID(),
                            commandData = createSlashInboundCommand(subCommands = listOf(identifier, "status")),
                            now = TEST_NOW,
                        )

                    then("the lookup still rejects it") {
                        shouldThrow<SubCommandParseException> {
                            command.findSubCommandDefinition()
                        }
                    }

                    then("handleEvent fails and answers the requester with the unknown name and /meetup's usage") {
                        val output = command.handleEvent()
                        output.ok shouldBe false
                        output.commandDetailType shouldBe CommandDetailType.ERROR_RESPONSE
                        command
                            .drainIntents()
                            .single()
                            .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                            .content
                            .shouldBeInstanceOf<MessageContent.Text>()
                            .markdown shouldBe
                            "Unknown subcommand `$identifier`.\nUsage:\n• `/meetup`\n" +
                            "• `/meetup list [today | tomorrow | week | month]`"
                    }
                }
            }
        }

        given("RequestMeetingCommand handleEvent with LIST sub command and range option") {
            `when`("subcommand text is 'list today'") {
                val commandData = createSlashInboundCommand(subCommands = listOf("list", "today"))
                val command =
                    RequestMeetingCommand(
                        idempotencyKey = UUID.randomUUID(),
                        commandData = commandData,
                        now = TEST_NOW,
                    )
                val result = command.handleEvent()
                val intents = command.drainIntents()

                then("should succeed and emit MeetingListRequest intent scoped to TODAY range") {
                    result.ok shouldBe true
                    result.status shouldBe Status.SUCCESS
                    intents.size shouldBe 1
                    val intent = intents.first().shouldBeInstanceOf<CommandIntent.MeetingListRequest>()
                    intent.publisherId shouldBe TEST_USER_ID
                    ChronoUnit.DAYS.between(intent.startDate, intent.endDate) shouldBe 1L
                    intent.startDate shouldBe TEST_NOW.toLocalDate().atStartOfDay()
                }
            }

            `when`("subcommand text is 'list bogus'") {
                val commandData = createSlashInboundCommand(subCommands = listOf("list", "bogus"))
                val command =
                    RequestMeetingCommand(
                        idempotencyKey = UUID.randomUUID(),
                        commandData = commandData,
                        now = TEST_NOW,
                    )
                val result = command.handleEvent()
                val intents = command.drainIntents()

                then("should fail and emit Ephemeral outbound with Unknown range message") {
                    result.ok shouldBe false
                    intents.size shouldBe 1
                    val ephemeral = intents.first().shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                    ephemeral.content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown
                        .contains("Unknown range 'bogus'") shouldBe true
                }
            }

            listOf(
                Triple("a broadcast mention", "<!channel>", "&lt;!channel&gt;"),
                Triple("a 60-character token", "y".repeat(n = 60), "${"y".repeat(n = 40)}…"),
            ).forEach { (label, token, echoed) ->
                `when`("the unknown range is $label") {
                    val command =
                        RequestMeetingCommand(
                            idempotencyKey = UUID.randomUUID(),
                            commandData = createSlashInboundCommand(subCommands = listOf("list", token)),
                            now = TEST_NOW,
                        )
                    val result = command.handleEvent()
                    val intents = command.drainIntents()

                    then("the reply echoes it escaped and clipped like any other echoed token") {
                        result.ok shouldBe false
                        intents
                            .single()
                            .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                            .content
                            .shouldBeInstanceOf<MessageContent.Text>()
                            .markdown shouldBe
                            "Unknown range '$echoed'. Usage: /meetup list [today | tomorrow | week | month]"
                    }
                }
            }
        }

        given("RequestMeetingCommand handleEvent with no subcommands") {
            val idempotencyKey = UUID.randomUUID()
            val commandData = createSlashInboundCommand()

            val command =
                RequestMeetingCommand(
                    idempotencyKey = idempotencyKey,
                    commandData = commandData,
                    now = TEST_NOW,
                )

            `when`("handleEvent") {
                val result = command.handleEvent()

                then("should return success") {
                    result.ok shouldBe true
                    result.status shouldBe Status.SUCCESS
                }
            }
        }
    })
