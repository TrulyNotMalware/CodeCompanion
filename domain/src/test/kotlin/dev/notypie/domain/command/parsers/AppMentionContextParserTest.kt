package dev.notypie.domain.command.parsers

import dev.notypie.domain.TEST_MESSAGE_TS
import dev.notypie.domain.TEST_THREAD_TS
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.TEST_USER_NAME
import dev.notypie.domain.command.authorization.UserRole
import dev.notypie.domain.command.createIntentQueue
import dev.notypie.domain.command.createMentionInboundCommand
import dev.notypie.domain.command.entity.context.AgentChatContext
import dev.notypie.domain.command.entity.context.IntentContext
import dev.notypie.domain.command.entity.context.NoticeContext
import dev.notypie.domain.command.entity.context.StatusContext
import dev.notypie.domain.command.entity.context.TextResponseContext
import dev.notypie.domain.command.entity.parsers.AppMentionContextParser
import dev.notypie.domain.command.inbound.MentionInvocation
import dev.notypie.domain.command.inbound.MessageHandle
import dev.notypie.domain.command.intent.CommandIntent
import dev.notypie.domain.command.intent.IntentQueue
import dev.notypie.domain.command.outbound.MessageContent
import dev.notypie.domain.command.outbound.OutboundMessage
import dev.notypie.domain.command.outbound.UserRef
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.UUID

class AppMentionContextParserTest :
    BehaviorSpec({
        val idempotencyKey = UUID.randomUUID()
        val intents = createIntentQueue()

        fun createParser(
            mention: MentionInvocation,
            intentQueue: IntentQueue = intents,
            actorRole: UserRole = UserRole.ADMIN,
        ): AppMentionContextParser =
            AppMentionContextParser(
                commandData = createMentionInboundCommand(),
                mention = mention,
                idempotencyKey = idempotencyKey,
                intents = intentQueue,
                actorRole = actorRole,
            )

        fun mentionOf(
            tokens: List<String>,
            userIds: List<String> = emptyList(),
            hasCommandStructure: Boolean = true,
            message: MessageHandle? = null,
            thread: MessageHandle? = null,
            text: String = "",
        ) = MentionInvocation(
            mentionedUserIds = userIds,
            commandTokens = tokens,
            hasCommandStructure = hasCommandStructure,
            message = message,
            thread = thread,
            text = text,
        )

        given("parseContext") {
            `when`("a notice body spans several lines") {
                val noticeIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("notice", "Hello", "team", "Line2"),
                                userIds = listOf(TEST_USER_ID),
                                text = "notice <@$TEST_USER_ID> Hello   team\nLine2",
                            ),
                        intentQueue = noticeIntents,
                    )
                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("the notice keeps the line break and drops the mention markup") {
                    result.runCommand()
                    val notice = noticeIntents.snapshot().single().shouldBeInstanceOf<OutboundMessage.Notice>()
                    notice.message shouldBe "Hello team\nLine2"
                    notice.mentions shouldBe listOf(UserRef(id = TEST_USER_ID))
                }
            }

            `when`("command is 'notice' with users") {
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("notice", "hello", "world"),
                                userIds = listOf(TEST_USER_ID),
                            ),
                    )

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return NoticeContext") {
                    result.shouldBeInstanceOf<NoticeContext>()
                }
            }

            `when`("command is 'help'") {
                val helpIntents = createIntentQueue()
                val parser = createParser(mention = mentionOf(tokens = listOf("help")), intentQueue = helpIntents)

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return TextResponseContext for the help reply") {
                    result.shouldBeInstanceOf<TextResponseContext>()
                }

                then("the help reply is an ephemeral addressed to the requester") {
                    result.runCommand()
                    val reply = helpIntents.snapshot().single().shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                    reply.recipient shouldBe UserRef(id = TEST_USER_ID)
                    reply.content shouldBe
                        MessageContent.Text(headline = null, markdown = AppMentionContextParser.HELP_MESSAGE)
                }

                then("the placeholders reach Slack escaped, never as raw angle brackets") {
                    result.runCommand()
                    val markdown =
                        helpIntents
                            .snapshot()
                            .last()
                            .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                            .content
                            .shouldBeInstanceOf<MessageContent.Text>()
                            .markdown
                    markdown shouldContain "&lt;question&gt;"
                    markdown shouldContain "&lt;user|ai_user|developer|admin&gt;"
                    markdown shouldNotContain "<question>"
                }
            }

            `when`("command is 'status'") {
                val parser = createParser(mention = mentionOf(tokens = listOf("status")))

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return StatusContext so the listener renders fresh metrics") {
                    result.shouldBeInstanceOf<StatusContext>()
                }
            }

            `when`("command is 'ask' followed by a question") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "up"),
                                message = MessageHandle(raw = TEST_MESSAGE_TS),
                            ),
                        intentQueue = askIntents,
                    )

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return AgentChatContext") {
                    result.shouldBeInstanceOf<AgentChatContext>()
                }

                then("the keyword is stripped and the mention message anchors the conversation") {
                    result.runCommand()
                    val intent = askIntents.snapshot().first().shouldBeInstanceOf<CommandIntent.AgentConverse>()
                    intent.prompt shouldBe "what is up"
                    intent.threadId shouldBe TEST_MESSAGE_TS
                    intent.requesterName shouldBe TEST_USER_NAME
                    intent.channelName shouldBe "general"
                }
            }

            `when`("command is 'ask' followed by a no-break space in the restored text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "X"),
                                text = "ask\u00A0what is X",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the keyword and the separator are stripped from the prompt") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is X"
                }
            }

            `when`("command is 'ask' followed by a line separator in the restored text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "X"),
                                text = "ask\u2028what is X",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the keyword and the separator are stripped from the prompt") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is X"
                }
            }

            `when`("command is 'ask' followed by a next-line character in the restored text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "X"),
                                text = "ask\u0085what is X",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the keyword and the separator are stripped from the prompt") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is X"
                }
            }

            `when`("command is 'ask' followed by a line feed and a next-line character in the restored text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "X"),
                                text = "ask\n\u0085what is X",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("every separator after the keyword is consumed, so the prompt is exactly the question") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is X"
                }
            }

            `when`("command is 'ask' followed by an information separator in the restored text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "what", "is", "X"),
                                text = "ask\u001Fwhat is X",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the keyword and the separator are stripped from the prompt") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is X"
                }
            }

            `when`("command is 'ask' and the transport restored the whole message text") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            MentionInvocation(
                                mentionedUserIds = listOf("U_ALICE"),
                                commandTokens = listOf("ask", "summarize"),
                                hasCommandStructure = true,
                                message = MessageHandle(raw = TEST_MESSAGE_TS),
                                text = "ask summarize https://example.com/log for <@U_ALICE>\n```\nval x = 1\n```",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the prompt is the restored text without the keyword, link, mention and code block included") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "summarize https://example.com/log for <@U_ALICE>\n```\nval x = 1\n```"
                }
            }

            `when`("command is 'ask' and the restored text leads with another person's mention") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            MentionInvocation(
                                mentionedUserIds = listOf("U_ALICE"),
                                commandTokens = listOf("ask", "why", "is", "the", "task", "red?"),
                                hasCommandStructure = true,
                                message = MessageHandle(raw = TEST_MESSAGE_TS),
                                text = "<@U_ALICE> ask why is the task red?\n> ask later",
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("only the first whole-word occurrence of the command word is removed; the mention stays") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "<@U_ALICE> why is the task red?\n> ask later"
                }
            }

            `when`("free text arrives with the restored message text") {
                val freeTextIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            MentionInvocation(
                                mentionedUserIds = emptyList(),
                                commandTokens = listOf("what", "is"),
                                hasCommandStructure = true,
                                text = "  what is <#C_OPS> for?  ",
                            ),
                        intentQueue = freeTextIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the whole restored text, trimmed, becomes the prompt") {
                    freeTextIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what is <#C_OPS> for?"
                }
            }

            `when`("command is 'ask' inside an existing thread") {
                val askIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention =
                            mentionOf(
                                tokens = listOf("ask", "continue"),
                                message = MessageHandle(raw = TEST_MESSAGE_TS),
                                thread = MessageHandle(raw = TEST_THREAD_TS),
                            ),
                        intentQueue = askIntents,
                    )

                parser.parseContext(idempotencyKey = idempotencyKey).runCommand()

                then("the enclosing thread wins as the conversation anchor") {
                    askIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .threadId shouldBe TEST_THREAD_TS
                }
            }

            `when`("command is unknown free text") {
                val fallbackIntents = createIntentQueue()
                val parser =
                    createParser(
                        mention = mentionOf(tokens = listOf("what", "does", "status", "mean")),
                        intentQueue = fallbackIntents,
                    )

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should fall back to AgentChatContext") {
                    result.shouldBeInstanceOf<AgentChatContext>()
                }

                then("the full text — first token included — becomes the prompt") {
                    result.runCommand()
                    fallbackIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<CommandIntent.AgentConverse>()
                        .prompt shouldBe "what does status mean"
                }
            }

            `when`("mention has no command structure") {
                val parser =
                    createParser(
                        mention = mentionOf(tokens = emptyList(), hasCommandStructure = false),
                    )

                val result = parser.parseContext(idempotencyKey = idempotencyKey)

                then("should return TextResponseContext (not supported)") {
                    result.shouldBeInstanceOf<TextResponseContext>()
                }
            }

            `when`("command structure is present but there are no tokens (only user mentions)") {
                val parser =
                    createParser(
                        mention = mentionOf(tokens = emptyList(), userIds = listOf(TEST_USER_ID)),
                    )

                then("should throw IllegalArgumentException (empty command queue)") {
                    shouldThrow<IllegalArgumentException> {
                        parser.parseContext(idempotencyKey = idempotencyKey)
                    }
                }
            }
        }

        given("command authorization") {
            fun deniedMarkdown(tokens: List<String>, actorRole: UserRole): String {
                val denialIntents = createIntentQueue()
                val result =
                    createParser(
                        mention = mentionOf(tokens = tokens),
                        intentQueue = denialIntents,
                        actorRole = actorRole,
                    ).parseContext(idempotencyKey = idempotencyKey)
                result.shouldBeInstanceOf<TextResponseContext>()
                result.runCommand()
                val reply = denialIntents.snapshot().first().shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                reply.recipient shouldBe UserRef(id = TEST_USER_ID)
                return reply.content.shouldBeInstanceOf<MessageContent.Text>().markdown
            }

            `when`("a USER runs `status`") {
                then("the command is denied with the command name") {
                    deniedMarkdown(tokens = listOf("status"), actorRole = UserRole.USER) shouldBe
                        "You don't have permission to use `status`. Ask an admin to grant you access."
                }
            }

            `when`("a USER runs `usage`") {
                then("the operations command is denied with the command name") {
                    deniedMarkdown(tokens = listOf("usage"), actorRole = UserRole.USER) shouldBe
                        "You don't have permission to use `usage`. Ask an admin to grant you access."
                }
            }

            `when`("a USER runs `notice`") {
                then("the command is denied") {
                    deniedMarkdown(tokens = listOf("notice", "hi"), actorRole = UserRole.USER) shouldBe
                        "You don't have permission to use `notice`. Ask an admin to grant you access."
                }
            }

            `when`("a USER sends free text (the ask fallback)") {
                then("the AI lane is denied") {
                    deniedMarkdown(tokens = listOf("what", "is", "up"), actorRole = UserRole.USER) shouldBe
                        "You don't have permission to use the AI assistant. Ask an admin to grant you access."
                }
            }

            `when`("a USER runs `help`") {
                val result =
                    createParser(
                        mention = mentionOf(tokens = listOf("help")),
                        actorRole = UserRole.USER,
                    ).parseContext(idempotencyKey = idempotencyKey)

                then("the BASIC command still routes") {
                    result.shouldBeInstanceOf<TextResponseContext>()
                }
            }

            `when`("an AI_USER runs `ask`") {
                val result =
                    createParser(
                        mention = mentionOf(tokens = listOf("ask", "hello")),
                        intentQueue = createIntentQueue(),
                        actorRole = UserRole.AI_USER,
                    ).parseContext(idempotencyKey = idempotencyKey)

                then("the AI lane routes") {
                    result.shouldBeInstanceOf<AgentChatContext>()
                }
            }

            `when`("an AI_USER runs `status`") {
                then("the operational command is denied") {
                    deniedMarkdown(tokens = listOf("status"), actorRole = UserRole.AI_USER) shouldBe
                        "You don't have permission to use `status`. Ask an admin to grant you access."
                }
            }

            `when`("a DEVELOPER runs `grant`") {
                then("the administration command is denied") {
                    deniedMarkdown(tokens = listOf("grant", "developer"), actorRole = UserRole.DEVELOPER) shouldBe
                        "You don't have permission to use `grant`. Ask an admin to grant you access."
                }
            }

            `when`("a DEVELOPER runs `notice` and `ask`") {
                val noticeResult =
                    createParser(
                        mention = mentionOf(tokens = listOf("notice", "hi"), userIds = listOf(TEST_USER_ID)),
                        intentQueue = createIntentQueue(),
                        actorRole = UserRole.DEVELOPER,
                    ).parseContext(idempotencyKey = idempotencyKey)
                val askResult =
                    createParser(
                        mention = mentionOf(tokens = listOf("ask", "hello")),
                        intentQueue = createIntentQueue(),
                        actorRole = UserRole.DEVELOPER,
                    ).parseContext(idempotencyKey = idempotencyKey)

                then("both operational and AI commands route") {
                    noticeResult.shouldBeInstanceOf<NoticeContext>()
                    askResult.shouldBeInstanceOf<AgentChatContext>()
                }
            }
        }

        given("role management commands (as ADMIN)") {
            fun firstEffectOf(tokens: List<String>, userIds: List<String> = emptyList()): Any {
                val queue = createIntentQueue()
                createParser(
                    mention = mentionOf(tokens = tokens, userIds = userIds),
                    intentQueue = queue,
                ).parseContext(idempotencyKey = idempotencyKey).runCommand()
                return queue.snapshot().first()
            }

            `when`("`grant @user developer` is well-formed") {
                then("a GrantRole intent carries the target and parsed role") {
                    firstEffectOf(tokens = listOf("grant", "developer"), userIds = listOf(TEST_USER_ID)) shouldBe
                        CommandIntent.GrantRole(targetUserId = TEST_USER_ID, role = UserRole.DEVELOPER)
                }
            }

            `when`("`grant` has no mentioned user") {
                then("the usage text is returned instead of an intent") {
                    firstEffectOf(tokens = listOf("grant", "developer"))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.GRANT_USAGE
                }
            }

            `when`("the grant usage text is rendered") {
                then("its role placeholder is escaped") {
                    AppMentionContextParser.GRANT_USAGE shouldContain "&lt;user|ai_user|developer|admin&gt;"
                    AppMentionContextParser.GRANT_USAGE shouldNotContain "<user"
                }
            }

            `when`("`grant` carries extra trailing tokens") {
                then("the usage text is returned instead of mutating state") {
                    firstEffectOf(tokens = listOf("grant", "developer", "extra"), userIds = listOf(TEST_USER_ID))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.GRANT_USAGE
                }
            }

            `when`("`grant` names an unknown role") {
                then("the usage text is returned") {
                    firstEffectOf(tokens = listOf("grant", "superuser"), userIds = listOf(TEST_USER_ID))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.GRANT_USAGE
                }
            }

            `when`("`revoke @user` is well-formed") {
                then("a RevokeRole intent carries the target") {
                    firstEffectOf(tokens = listOf("revoke"), userIds = listOf(TEST_USER_ID)) shouldBe
                        CommandIntent.RevokeRole(targetUserId = TEST_USER_ID)
                }
            }

            `when`("`revoke` has no mentioned user") {
                then("the usage text is returned") {
                    firstEffectOf(tokens = listOf("revoke"))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.REVOKE_USAGE
                }
            }

            `when`("`revoke` carries extra trailing tokens") {
                then("the usage text is returned instead of mutating state") {
                    firstEffectOf(tokens = listOf("revoke", "extra"), userIds = listOf(TEST_USER_ID))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.REVOKE_USAGE
                }
            }

            `when`("`roles` is issued") {
                then("a ListRoles intent is emitted") {
                    firstEffectOf(tokens = listOf("roles")) shouldBe CommandIntent.ListRoles
                }
            }

            `when`("`roles` carries arguments") {
                then("the usage text is returned") {
                    firstEffectOf(tokens = listOf("roles", "extra"))
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe AppMentionContextParser.ROLES_USAGE
                }
            }

            `when`("a well-formed role management command is parsed") {
                fun contextOf(tokens: List<String>, userIds: List<String> = emptyList()) =
                    createParser(
                        mention = mentionOf(tokens = tokens, userIds = userIds),
                        intentQueue = createIntentQueue(),
                    ).parseContext(idempotencyKey = idempotencyKey)

                then("grant, revoke and roles all route to IntentContext") {
                    listOf(
                        contextOf(tokens = listOf("grant", "developer"), userIds = listOf(TEST_USER_ID)),
                        contextOf(tokens = listOf("revoke"), userIds = listOf(TEST_USER_ID)),
                        contextOf(tokens = listOf("roles")),
                    ).map { it::class } shouldBe List(size = 3) { IntentContext::class }
                }
            }
        }

        given("cve operations commands (as ADMIN)") {
            fun firstEffectOf(tokens: List<String>): Any {
                val queue = createIntentQueue()
                createParser(mention = mentionOf(tokens = tokens), intentQueue = queue)
                    .parseContext(idempotencyKey = idempotencyKey)
                    .runCommand()
                return queue.snapshot().first()
            }

            fun usageOf(tokens: List<String>): String =
                firstEffectOf(tokens = tokens)
                    .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                    .content
                    .shouldBeInstanceOf<MessageContent.Text>()
                    .markdown

            `when`("`cve topics` is issued") {
                then("a CveListTopics intent is emitted") {
                    firstEffectOf(tokens = listOf("cve", "topics")) shouldBe CommandIntent.CveListTopics
                }
            }

            `when`("`cve topic activate <key>` is well-formed") {
                then("a CveSetTopicActive intent carries the key and active=true") {
                    firstEffectOf(tokens = listOf("cve", "topic", "activate", "spring")) shouldBe
                        CommandIntent.CveSetTopicActive(topicKey = "spring", active = true)
                }
            }

            `when`("`cve topic deactivate <key>` is well-formed") {
                then("a CveSetTopicActive intent carries the key and active=false") {
                    firstEffectOf(tokens = listOf("cve", "topic", "deactivate", "spring")) shouldBe
                        CommandIntent.CveSetTopicActive(topicKey = "spring", active = false)
                }
            }

            `when`("`cve retry all` is issued") {
                then("a CveRetryDeadLetters intent is emitted") {
                    firstEffectOf(tokens = listOf("cve", "retry", "all")) shouldBe CommandIntent.CveRetryDeadLetters
                }
            }

            `when`("`cve retry <event-id>` names a numeric id") {
                then("a CveRetryDeadLetter intent carries the parsed id") {
                    firstEffectOf(tokens = listOf("cve", "retry", "42")) shouldBe
                        CommandIntent.CveRetryDeadLetter(eventId = 42L)
                }
            }

            `when`("`cve retry` names a non-numeric id") {
                then("the usage text is returned instead of an intent") {
                    usageOf(tokens = listOf("cve", "retry", "nope")) shouldBe AppMentionContextParser.CVE_USAGE
                }
            }

            `when`("`cve` is issued with no sub-command") {
                then("the usage text is returned") {
                    usageOf(tokens = listOf("cve")) shouldBe AppMentionContextParser.CVE_USAGE
                }
            }

            `when`("`cve` carries an unknown sub-command") {
                then("the usage text is returned") {
                    usageOf(tokens = listOf("cve", "bogus", "thing")) shouldBe AppMentionContextParser.CVE_USAGE
                }
            }

            `when`("the `cve` usage text is rendered") {
                then("its placeholders are escaped") {
                    AppMentionContextParser.CVE_USAGE shouldContain "&lt;topic-key&gt;"
                    AppMentionContextParser.CVE_USAGE shouldContain "&lt;event-id&gt;"
                    AppMentionContextParser.CVE_USAGE shouldNotContain "<topic"
                }
            }

            `when`("a DEVELOPER runs `cve topics`") {
                val denialIntents = createIntentQueue()
                val result =
                    createParser(
                        mention = mentionOf(tokens = listOf("cve", "topics")),
                        intentQueue = denialIntents,
                        actorRole = UserRole.DEVELOPER,
                    ).parseContext(idempotencyKey = idempotencyKey)

                then("the administration command is denied with the permission message") {
                    result.shouldBeInstanceOf<TextResponseContext>()
                    result.runCommand()
                    denialIntents
                        .snapshot()
                        .first()
                        .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                        .content
                        .shouldBeInstanceOf<MessageContent.Text>()
                        .markdown shouldBe "You don't have permission to use `cve`. Ask an admin to grant you access."
                }
            }

            `when`("the subcommands are typed with mixed case") {
                then("they resolve to the same intents as the lowercase form") {
                    firstEffectOf(tokens = listOf("cve", "Topics")) shouldBe CommandIntent.CveListTopics
                    firstEffectOf(tokens = listOf("cve", "Topic", "Activate", "spring")) shouldBe
                        CommandIntent.CveSetTopicActive(topicKey = "spring", active = true)
                    firstEffectOf(tokens = listOf("cve", "RETRY", "All")) shouldBe CommandIntent.CveRetryDeadLetters
                }
            }

            `when`("`cve topic activate` carries an upper-cased key") {
                then("the key is normalized to the lowercase convention") {
                    firstEffectOf(tokens = listOf("cve", "topic", "activate", "Kotlin")) shouldBe
                        CommandIntent.CveSetTopicActive(topicKey = "kotlin", active = true)
                }
            }
        }

        given("usage command (as DEVELOPER)") {
            fun parse(tokens: List<String>, queue: IntentQueue) =
                createParser(mention = mentionOf(tokens = tokens), intentQueue = queue, actorRole = UserRole.DEVELOPER)
                    .parseContext(idempotencyKey = idempotencyKey)

            fun reportOf(tokens: List<String>): Any {
                val queue = createIntentQueue()
                val result = parse(tokens = tokens, queue = queue)
                result.shouldBeInstanceOf<IntentContext>()
                result.runCommand()
                return queue.snapshot().first()
            }

            fun usageOf(tokens: List<String>): String {
                val queue = createIntentQueue()
                val result = parse(tokens = tokens, queue = queue)
                result.shouldBeInstanceOf<TextResponseContext>()
                result.runCommand()
                return queue
                    .snapshot()
                    .first()
                    .shouldBeInstanceOf<OutboundMessage.Ephemeral>()
                    .content
                    .shouldBeInstanceOf<MessageContent.Text>()
                    .markdown
            }

            `when`("`usage` is issued without a window") {
                then("an AgentUsageReport intent asks for the default 7 days") {
                    reportOf(tokens = listOf("usage")) shouldBe CommandIntent.AgentUsageReport(days = 7)
                }
            }

            `when`("`usage 30` names a window") {
                then("the AgentUsageReport intent carries the parsed window") {
                    reportOf(tokens = listOf("usage", "30")) shouldBe CommandIntent.AgentUsageReport(days = 30)
                }
            }

            `when`("`usage` names the edges of the allowed range") {
                then("1 and 90 are both accepted") {
                    reportOf(tokens = listOf("usage", "1")) shouldBe CommandIntent.AgentUsageReport(days = 1)
                    reportOf(tokens = listOf("usage", "90")) shouldBe CommandIntent.AgentUsageReport(days = 90)
                }
            }

            `when`("`usage` names a non-numeric window") {
                then("the usage text is returned instead of an intent") {
                    usageOf(tokens = listOf("usage", "abc")) shouldBe AppMentionContextParser.USAGE_USAGE
                }
            }

            `when`("`usage` names a window outside 1..90") {
                then("the usage text is returned for 0 and for 91") {
                    usageOf(tokens = listOf("usage", "0")) shouldBe AppMentionContextParser.USAGE_USAGE
                    usageOf(tokens = listOf("usage", "91")) shouldBe AppMentionContextParser.USAGE_USAGE
                }
            }

            `when`("`usage` carries extra tokens") {
                then("the usage text is returned") {
                    usageOf(tokens = listOf("usage", "7", "extra")) shouldBe AppMentionContextParser.USAGE_USAGE
                }
            }
        }
    })
