package dev.notypie.templates

import com.slack.api.model.block.ActionsBlock
import com.slack.api.model.block.ContextBlock
import com.slack.api.model.block.DividerBlock
import com.slack.api.model.block.HeaderBlock
import com.slack.api.model.block.InputBlock
import com.slack.api.model.block.SectionBlock
import com.slack.api.model.block.composition.MarkdownTextObject
import com.slack.api.model.block.element.ButtonElement
import com.slack.api.model.block.element.DatePickerElement
import com.slack.api.model.block.element.MultiStaticSelectElement
import com.slack.api.model.block.element.MultiUsersSelectElement
import com.slack.api.model.block.element.PlainTextInputElement
import com.slack.api.model.block.element.StaticSelectElement
import com.slack.api.model.block.element.TimePickerElement
import com.slack.api.model.view.View
import com.slack.api.util.json.GsonFactory
import dev.notypie.domain.TEST_BOT_TOKEN
import dev.notypie.domain.TEST_USER_ID
import dev.notypie.domain.command.createApprovalContents
import dev.notypie.domain.command.outbound.TopicOption
import dev.notypie.domain.meet.createMeetingDto
import dev.notypie.domain.meet.createMeetingParticipantDto
import dev.notypie.domain.meet.entity.Meeting
import dev.notypie.domain.meet.entity.RejectReason
import dev.notypie.domain.standup.createRoutineMemberDto
import dev.notypie.domain.standup.createStandupAnswerDto
import dev.notypie.domain.standup.entity.Routine
import dev.notypie.impl.command.RestRequester
import dev.notypie.impl.command.dto.SlackUserProfileDto
import dev.notypie.impl.command.dto.createProfile
import dev.notypie.impl.command.slack.ActionElementTypes
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import org.springframework.http.ResponseEntity
import org.springframework.web.client.RestClientException
import java.net.URLDecoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class ModalTemplateBuilderTest :
    BehaviorSpec({
        val restRequester = mockk<RestRequester>()

        val templateBuilder = createModalTemplateBuilder(restRequester = restRequester)

        val testIdempotencyKey = UUID.randomUUID()
        val testApprovalContents =
            createApprovalContents(
                idempotencyKey = testIdempotencyKey,
                reason = "Test Reason",
            )

        given("standupSummaryTemplate for a routine larger than one Slack message") {
            val questions = listOf("Yesterday?", "Today?", "Blockers?")
            val members = (1..60).map { createRoutineMemberDto(userId = "U$it") }
            val answers =
                members.map { member ->
                    createStandupAnswerDto(userId = member.userId, responses = List(size = 3) { "가".repeat(2_000) })
                }

            `when`("the summary is rendered") {
                val blocks =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = "Daily",
                            sessionDate = LocalDate.of(2026, 5, 1),
                            members = members,
                            answers = answers,
                            questions = questions,
                            skippedUserIds = emptySet(),
                        ).template
                val texts = blocks.map { it.shouldBeInstanceOf<SectionBlock>().text.text }

                then("it stays within Slack's 50 blocks and 3,000 characters per section") {
                    blocks.size shouldBe 50
                    texts.forEach { it.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET }
                }

                then("each shown member has a section and the rest are counted, not dropped silently") {
                    texts[1] shouldContain "<@U1>"
                    texts[48] shouldContain "<@U48>"
                    texts.last() shouldContain "12 more members"
                }
            }

            `when`("a small routine is rendered") {
                val texts =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = "Daily",
                            sessionDate = LocalDate.of(2026, 5, 1),
                            members =
                                listOf(
                                    createRoutineMemberDto(userId = "U1"),
                                    createRoutineMemberDto(userId = "U2"),
                                ),
                            answers =
                                listOf(
                                    createStandupAnswerDto(userId = "U1", responses = listOf("shipped", "")),
                                ),
                            questions = listOf("Yesterday?", "Today?"),
                            skippedUserIds = emptySet(),
                        ).template
                        .map { it.shouldBeInstanceOf<SectionBlock>().text.text }

                then("a title section and one section per member, with blanks and missing answers marked") {
                    texts shouldBe
                        listOf(
                            "*Daily — 2026-05-01*",
                            "<@U1>\n• *Yesterday?* shipped\n• *Today?* (blank)",
                            "<@U2> _(no response)_",
                        )
                }
            }
        }

        given("standupSummaryTemplate for members who skipped the prompt") {
            `when`("one member skipped without answering and another answered after skipping") {
                val texts =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = "Daily",
                            sessionDate = LocalDate.of(2026, 5, 1),
                            members =
                                listOf(
                                    createRoutineMemberDto(userId = "U1"),
                                    createRoutineMemberDto(userId = "U2"),
                                    createRoutineMemberDto(userId = "U3"),
                                ),
                            answers = listOf(createStandupAnswerDto(userId = "U2", responses = listOf("shipped"))),
                            questions = listOf("Yesterday?"),
                            skippedUserIds = setOf("U1", "U2"),
                        ).template
                        .map { it.shouldBeInstanceOf<SectionBlock>().text.text }

                then("the skip is marked, an answer wins over a skip, and a silent member still has no response") {
                    texts shouldBe
                        listOf(
                            "*Daily — 2026-05-01*",
                            "<@U1> _(skipped)_",
                            "<@U2>\n• *Yesterday?* shipped",
                            "<@U3> _(no response)_",
                        )
                }
            }
        }

        given("standupSummaryTemplate escaping and section budget") {
            val sessionDate = LocalDate.of(2026, 5, 4)

            `when`("the routine name, a question and an answer carry mrkdwn control sequences") {
                val hostile = "<!channel> R&D <https://evil.example|docs>"
                val escaped = "&lt;!channel&gt; R&amp;D &lt;https://evil.example|docs&gt;"
                val texts =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = hostile,
                            sessionDate = sessionDate,
                            members = listOf(createRoutineMemberDto(userId = "U_ESC")),
                            answers = listOf(createStandupAnswerDto(userId = "U_ESC", responses = listOf(hostile))),
                            questions = listOf(hostile),
                            skippedUserIds = emptySet(),
                        ).template
                        .map { (it.shouldBeInstanceOf<SectionBlock>().text as MarkdownTextObject).text }

                then("each value is escaped while the bold markers and the member mention stay markup") {
                    texts[0] shouldBe "*$escaped — 2026-05-04*"
                    texts[1] shouldBe "<@U_ESC>\n• *$escaped* $escaped"
                }
            }

            `when`("a full routine answers the longest questions at the modal's answer cap") {
                val questions = (1..8).map { index -> "Q$index " + "q".repeat(n = 196) }
                val answerCap =
                    standupAnswerMaxLengths(
                        json =
                            templateBuilder.standupModalViewJson(
                                routineName = "Daily",
                                sessionDate = sessionDate,
                                sessionUid = UUID.randomUUID(),
                                userId = "U_ANY",
                                noticeChannel = "D_NOTICE",
                                noticeMessageTs = "1700000000.000400",
                                questions = questions,
                            ),
                    ).first()
                val members = (1..30).map { createRoutineMemberDto(userId = "U0123456789$it") }
                val texts =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = "R".repeat(n = 59),
                            sessionDate = sessionDate,
                            members = members,
                            answers =
                                members.map { member ->
                                    createStandupAnswerDto(
                                        userId = member.userId,
                                        responses = questions.map { "b".repeat(n = answerCap) },
                                    )
                                },
                            questions = questions,
                            skippedUserIds = emptySet(),
                        ).template
                        .map { (it.shouldBeInstanceOf<SectionBlock>().text as MarkdownTextObject).text }

                then("every member section fits the section budget without being cut") {
                    texts.size shouldBe 31
                    texts.forEach {
                        it.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                        it shouldNotContain SlackBlockLimits.TRUNCATION_MARKER
                    }
                }
            }

            `when`("a stored answer is longer than a section, written before the modal capped it") {
                val memberText =
                    templateBuilder
                        .standupSummaryTemplate(
                            routineName = "Daily",
                            sessionDate = sessionDate,
                            members = listOf(createRoutineMemberDto(userId = "U_LONG")),
                            answers =
                                listOf(
                                    createStandupAnswerDto(
                                        userId = "U_LONG",
                                        responses = listOf("c".repeat(n = 5_000)),
                                    ),
                                ),
                            questions = listOf("Yesterday?"),
                            skippedUserIds = emptySet(),
                        ).template[1]
                        .let { (it.shouldBeInstanceOf<SectionBlock>().text as MarkdownTextObject).text }

                then("that member's section is cut to the budget and marked") {
                    memberText.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                    memberText shouldEndWith SlackBlockLimits.TRUNCATION_MARKER
                }
            }
        }

        given("standupSummaryParts") {
            val sessionDate = LocalDate.of(2026, 5, 4)

            `when`("a full routine's answers do not fit one message") {
                val questions = (1..8).map { index -> "Q$index " + "q".repeat(n = 196) }
                val members = (1..30).map { createRoutineMemberDto(userId = "U0123456789$it") }
                val answers =
                    members.map { member ->
                        createStandupAnswerDto(
                            userId = member.userId,
                            responses = questions.map { "b".repeat(n = 300) },
                        )
                    }
                val parts =
                    ModalTemplateBuilder.standupSummaryParts(
                        routineName = "Daily",
                        sessionDate = sessionDate,
                        members = members,
                        answers = answers,
                        questions = questions,
                        skippedUserIds = emptySet(),
                    )

                then("every part renders within the message block-text budget and block count") {
                    parts.size shouldBeGreaterThan 1
                    parts.forEach { part ->
                        val blocks =
                            templateBuilder
                                .standupSummaryTemplate(
                                    routineName = part.routineName,
                                    sessionDate = part.sessionDate,
                                    members = part.members,
                                    answers = part.answers,
                                    questions = part.questions,
                                    skippedUserIds = part.skippedUserIds,
                                ).template
                        blocks.size shouldBeLessThanOrEqual SlackBlockLimits.MESSAGE_MAX_BLOCKS
                        blocks.sumOf {
                            (it.shouldBeInstanceOf<SectionBlock>().text as MarkdownTextObject).text.length
                        } shouldBeLessThanOrEqual
                            SlackBlockLimits.MESSAGE_TEXT_BUDGET
                    }
                }

                then(
                    "members keep their order across parts, each carrying only its own answers, and parts are labelled",
                ) {
                    parts.flatMap { part -> part.members.map { it.userId } } shouldBe members.map { it.userId }
                    parts.forEach { part -> part.answers.map { it.userId } shouldBe part.members.map { it.userId } }
                    parts.mapIndexed { index, part -> part.routineName shouldBe "Daily (${index + 1}/${parts.size})" }
                }
            }

            `when`("a small routine fits one message, or the routine has no members") {
                val small =
                    ModalTemplateBuilder.standupSummaryParts(
                        routineName = "Daily",
                        sessionDate = sessionDate,
                        members = listOf(createRoutineMemberDto(userId = "U1"), createRoutineMemberDto(userId = "U2")),
                        answers = listOf(createStandupAnswerDto(userId = "U1", responses = listOf("shipped"))),
                        questions = listOf("Yesterday?"),
                        skippedUserIds = emptySet(),
                    )
                val empty =
                    ModalTemplateBuilder.standupSummaryParts(
                        routineName = "Daily",
                        sessionDate = sessionDate,
                        members = emptyList(),
                        answers = emptyList(),
                        questions = listOf("Yesterday?"),
                        skippedUserIds = emptySet(),
                    )

                then("there is exactly one part with the plain routine name") {
                    small.map { it.routineName } shouldBe listOf("Daily")
                    small.single().members.map { it.userId } shouldBe listOf("U1", "U2")
                    empty.map { it.routineName } shouldBe listOf("Daily")
                    empty.single().members shouldBe emptyList()
                }
            }

            `when`("members skipped in a routine whose summary is split") {
                val questions = (1..8).map { index -> "Q$index " + "q".repeat(n = 196) }
                val members = (1..30).map { createRoutineMemberDto(userId = "U0123456789$it") }
                val parts =
                    ModalTemplateBuilder.standupSummaryParts(
                        routineName = "Daily",
                        sessionDate = sessionDate,
                        members = members,
                        answers =
                            members.drop(n = 1).dropLast(n = 1).map { member ->
                                createStandupAnswerDto(
                                    userId = member.userId,
                                    responses = questions.map { "b".repeat(n = 300) },
                                )
                            },
                        questions = questions,
                        skippedUserIds =
                            setOf(
                                members.first().userId,
                                members[1].userId,
                                members.last().userId,
                                "U_NOT_A_MEMBER",
                            ),
                    )

                then("each part carries only the unanswered skips of its own members") {
                    parts.size shouldBeGreaterThan 1
                    parts.first().skippedUserIds shouldBe setOf(members.first().userId)
                    parts.last().skippedUserIds shouldBe setOf(members.last().userId)
                    parts.drop(n = 1).dropLast(n = 1).forEach { part -> part.skippedUserIds shouldBe emptySet() }
                }
            }
        }

        given("requestMeetingFormTemplate") {
            `when`("called with default parameters") {
                val result =
                    templateBuilder.requestMeetingFormTemplate(
                        approvalContents = testApprovalContents,
                    )

                then(
                    "interactionStates should contain checkbox, multiUser, datePicker, timePicker, and approval states",
                ) {
                    val stateTypes = result.interactionStates.map { it.type }
                    stateTypes.shouldContainAll(
                        ActionElementTypes.CHECKBOX,
                        ActionElementTypes.MULTI_USERS_SELECT,
                        ActionElementTypes.DATE_PICKER,
                        ActionElementTypes.TIME_PICKER,
                        ActionElementTypes.APPLY_BUTTON,
                        ActionElementTypes.REJECT_BUTTON,
                    )
                }

                then("template should not be empty") {
                    result.template.size shouldBe 10
                }
            }
        }

        given("approvalTemplate") {
            `when`("called with valid parameters") {
                val mockProfile = createProfile()
                every {
                    restRequester.safeGet(
                        uri = "users.profile.get?user={user}",
                        authorizationHeader = TEST_BOT_TOKEN,
                        responseType = SlackUserProfileDto::class.java,
                        uriVariables = mapOf("user" to TEST_USER_ID),
                    )
                } returns Result.success(ResponseEntity.ok(SlackUserProfileDto(ok = true, profile = mockProfile)))

                val result =
                    templateBuilder.approvalTemplate(
                        headLineText = "Approval Request",
                        approvalContents = testApprovalContents,
                        routingExtras = emptyList(),
                    )

                then("interactionStates should contain approval and reject states") {
                    val stateTypes = result.interactionStates.map { it.type }
                    stateTypes.shouldContainAll(
                        ActionElementTypes.APPLY_BUTTON,
                        ActionElementTypes.REJECT_BUTTON,
                    )
                }

                then("interactionStates size should be 2") {
                    result.interactionStates.size shouldBe 2
                }

                then("template should contain header, divider, userThumbnail, and approval blocks") {
                    result.template.size shouldBe 4
                }

                then("no section renders the literal ** for the blank subtitle") {
                    result.template
                        .filterIsInstance<SectionBlock>()
                        .flatMap { block -> listOfNotNull(block.text?.text) + block.fields.map { it.text } }
                        .forEach { text -> text shouldNotContain "**" }
                }
            }

            `when`("the subtitle is not blank") {
                every {
                    restRequester.safeGet(
                        uri = "users.profile.get?user={user}",
                        authorizationHeader = TEST_BOT_TOKEN,
                        responseType = SlackUserProfileDto::class.java,
                        uriVariables = mapOf("user" to TEST_USER_ID),
                    )
                } returns Result.success(ResponseEntity.ok(SlackUserProfileDto(ok = true, profile = createProfile())))

                val result =
                    templateBuilder.approvalTemplate(
                        headLineText = "Approval Request",
                        approvalContents = testApprovalContents.copy(subTitle = "Sprint Planning"),
                        routingExtras = emptyList(),
                    )

                then("the title section is rendered between the publisher and the buttons") {
                    result.template.size shouldBe 5
                    result.template[3]
                        .shouldBeInstanceOf<SectionBlock>()
                        .fields
                        .single()
                        .text shouldBe "*Sprint Planning*"
                }
            }

            `when`("the profile name and the subtitle carry Slack control sequences") {
                val profileRequester = mockk<RestRequester>()
                every {
                    profileRequester.safeGet(
                        uri = any(),
                        authorizationHeader = any(),
                        responseType = SlackUserProfileDto::class.java,
                        uriVariables = any(),
                    )
                } returns
                    Result.success(
                        ResponseEntity.ok(
                            SlackUserProfileDto(ok = true, profile = createProfile(displayName = "<!here> R&D")),
                        ),
                    )
                val result =
                    createModalTemplateBuilder(restRequester = profileRequester).approvalTemplate(
                        headLineText = "Approval Request",
                        approvalContents = testApprovalContents.copy(subTitle = "<!channel> <https://evil.example|x>"),
                        routingExtras = emptyList(),
                    )

                then("both are escaped") {
                    result.template[2]
                        .shouldBeInstanceOf<ContextBlock>()
                        .elements
                        .filterIsInstance<MarkdownTextObject>()
                        .map { it.text } shouldContain "*&lt;!here&gt; R&amp;D* "
                    result.template[3]
                        .shouldBeInstanceOf<SectionBlock>()
                        .fields
                        .single()
                        .text shouldBe "*&lt;!channel&gt; &lt;https://evil.example|x&gt;*"
                }
            }

            `when`("the profile lookup fails") {
                val failingRequester = mockk<RestRequester>()
                every {
                    failingRequester.safeGet(
                        uri = any(),
                        authorizationHeader = any(),
                        responseType = SlackUserProfileDto::class.java,
                        uriVariables = any(),
                    )
                } returns Result.failure(RestClientException("429 Too Many Requests"))
                val degradedBuilder = createModalTemplateBuilder(restRequester = failingRequester)

                val result =
                    degradedBuilder.approvalTemplate(
                        headLineText = "Approval Request",
                        approvalContents = testApprovalContents,
                        routingExtras = emptyList(),
                    )

                then("the message still renders, naming the publisher by mention and without a thumbnail") {
                    result.template.size shouldBe 4
                    val publisherBlock = result.template[2].shouldBeInstanceOf<ContextBlock>()
                    publisherBlock.elements.size shouldBe 2
                    publisherBlock.elements
                        .filterIsInstance<MarkdownTextObject>()
                        .map { it.text }
                        .contains("*<@$TEST_USER_ID>* ") shouldBe true
                }
            }
        }

        given("onlyTextTemplate") {
            `when`("called with a simple message") {
                val result = templateBuilder.onlyTextTemplate(message = "Hello", isMarkDown = false)

                then("interactionStates should be empty") {
                    result.interactionStates shouldBe emptyList()
                }

                then("template should contain one block") {
                    result.template.size shouldBe 1
                }
            }
        }

        given("simpleTextResponseTemplate") {
            `when`("called with headline and body") {
                val result =
                    templateBuilder.simpleTextResponseTemplate(
                        headLineText = "Title",
                        body = "Body text",
                        isMarkDown = true,
                    )

                then("interactionStates should be empty") {
                    result.interactionStates shouldBe emptyList()
                }

                then("template should contain header, divider, and text blocks") {
                    result.template.size shouldBe 3
                }
            }

            `when`("the body is longer than one section") {
                val body = (1..200).joinToString(separator = "\n") { "- step $it: ${"detail ".repeat(n = 5)}" }
                val result =
                    templateBuilder.simpleTextResponseTemplate(headLineText = "Title", body = body, isMarkDown = true)
                val sectionTexts = result.template.drop(n = 2).map { it.shouldBeInstanceOf<SectionBlock>().text.text }

                then("the body is split into sections within the budget, in order, with nothing dropped") {
                    sectionTexts.size shouldBeGreaterThan 1
                    sectionTexts.forEach { it.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET }
                    sectionTexts.joinToString(separator = "\n") shouldBe body
                }
            }

            `when`("the headline is blank") {
                val result =
                    templateBuilder.simpleTextResponseTemplate(headLineText = "", body = "Body", isMarkDown = true)

                then("no header or divider is rendered, only the body section") {
                    result.template shouldHaveSize 1
                    result.template.single().shouldBeInstanceOf<SectionBlock>()
                }
            }

            `when`("each part of a split 40,000-character answer is rendered") {
                val answer =
                    buildString {
                        var index = 0
                        while (length < 40_000) {
                            append("Step $index: see <https://example.com/$index|docs> and run `make $index`\n")
                            if (index % 40 == 0) append("```\n").append("x".repeat(n = 2_000)).append("\n```\n")
                            index++
                        }
                    }.take(n = 40_000)
                val parts = splitMessageText(text = answer, maxMessages = 8)
                val rendered =
                    parts.mapIndexed { index, part ->
                        templateBuilder.simpleTextResponseTemplate(
                            headLineText = "CodeCompanion — AI assistant (${index + 1}/${parts.size})",
                            body = part,
                            isMarkDown = true,
                        )
                    }

                then("every message keeps its whole part and stays within the message text budget") {
                    parts.size shouldBeGreaterThan 1
                    rendered.forEach { layout ->
                        val texts =
                            layout.template.mapNotNull { block ->
                                when (block) {
                                    is HeaderBlock -> block.text.text
                                    is SectionBlock -> block.text.text
                                    else -> null
                                }
                            }
                        texts.sumOf { it.length } shouldBeLessThanOrEqual SlackBlockLimits.MESSAGE_TEXT_BUDGET
                        texts.forEach { it shouldNotContain SlackBlockLimits.TRUNCATION_MARKER }
                    }
                }
            }
        }

        given("onlyTextTemplate with a body longer than one section") {
            `when`("the message is rendered") {
                val message = (1..300).joinToString(separator = "\n") { "entry $it ${"z".repeat(n = 30)}" }
                val result = templateBuilder.onlyTextTemplate(message = message, isMarkDown = true)

                then("it renders as several sections within the budget and no other blocks") {
                    result.template.size shouldBeGreaterThan 1
                    result.template.forEach { block ->
                        val text = block.shouldBeInstanceOf<SectionBlock>().text.text
                        text.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                    }
                }
            }
        }

        given("meetingListFormTemplate") {
            `when`("called with an empty meeting list") {
                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = emptyList(),
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("template has header, divider, and empty-state section (3 blocks)") {
                    result.template.size shouldBe 3
                    result.template[0].shouldBeInstanceOf<HeaderBlock>()
                    result.template[1].shouldBeInstanceOf<DividerBlock>()
                    val emptySection = result.template[2].shouldBeInstanceOf<SectionBlock>()
                    val mrkdwn = emptySection.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "No upcoming meetings found"
                }

                then("interactionStates is empty") {
                    result.interactionStates shouldBe emptyList()
                }
            }

            `when`("called with a single non-canceled meeting (viewer is not the host)") {
                val meetingUid = UUID.fromString("11111111-2222-3333-4444-555555555555")
                val meeting =
                    createMeetingDto(
                        meetingUid = meetingUid,
                        title = "Project sync",
                        startAt = LocalDateTime.of(2026, 4, 20, 10, 0),
                        endAt = LocalDateTime.of(2026, 4, 20, 11, 0),
                        participants =
                            listOf(
                                createMeetingParticipantDto(userId = "U1"),
                                createMeetingParticipantDto(userId = "U2"),
                                createMeetingParticipantDto(userId = "U3"),
                            ),
                        isCanceled = false,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("template has header + divider + single meeting section (3 blocks, no trailing divider)") {
                    result.template.size shouldBe 3
                    result.template[0].shouldBeInstanceOf<HeaderBlock>()
                    result.template[1].shouldBeInstanceOf<DividerBlock>()
                    result.template[2].shouldBeInstanceOf<SectionBlock>()
                }

                then("meeting section renders title, times, accepted/total count, and meetingUid in backticks") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "*Project sync*"
                    mrkdwn.text shouldContain "2026-04-20 10:00"
                    mrkdwn.text shouldContain "~ 2026-04-20 11:00"
                    mrkdwn.text shouldContain "Participants: 4/4"
                    mrkdwn.text shouldContain "`$meetingUid`"
                }

                then("no CANCELED marker appears") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text as MarkdownTextObject
                    (mrkdwn.text.contains("CANCELED")) shouldBe false
                }
            }

            `when`("a participant has declined the invitation") {
                val meeting =
                    createMeetingDto(
                        title = "Mixed response",
                        participants =
                            listOf(
                                createMeetingParticipantDto(userId = "U1", isAttending = true),
                                createMeetingParticipantDto(
                                    userId = "U2",
                                    isAttending = false,
                                    absentReason = RejectReason.SCHEDULE_CONFLICT,
                                ),
                                createMeetingParticipantDto(userId = "U3", isAttending = true),
                            ),
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("decliner is subtracted from accepted but stays in the denominator") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "Participants: 3/4"
                }

                then("the decliner is listed as a mention with their reason") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "Declined:"
                    mrkdwn.text shouldContain "<@U2> — ${RejectReason.SCHEDULE_CONFLICT.showMessage}"
                    mrkdwn.text.contains("<@U1>") shouldBe false
                }
            }

            `when`("a participant declined with the Other reason and a free-text detail") {
                val meeting =
                    createMeetingDto(
                        title = "Other decline",
                        participants =
                            listOf(
                                createMeetingParticipantDto(
                                    userId = "U2",
                                    isAttending = false,
                                    absentReason = RejectReason.OTHER,
                                    absentReasonDetail = "Visa appointment overseas",
                                ),
                            ),
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("the free-text detail is shown alongside the Other reason") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "<@U2> — ${RejectReason.OTHER.showMessage}"
                    mrkdwn.text shouldContain "Visa appointment overseas"
                }
            }

            `when`("the title and a decline detail carry Slack control sequences") {
                val meeting =
                    createMeetingDto(
                        title = "<!channel> R&D",
                        participants =
                            listOf(
                                createMeetingParticipantDto(
                                    userId = "U2",
                                    isAttending = false,
                                    absentReason = RejectReason.OTHER,
                                    absentReasonDetail = "<https://evil.example|agenda>",
                                ),
                            ),
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("both are escaped while the template's own emphasis and mentions stay markup") {
                    val text = (result.template[2] as SectionBlock).text.text
                    text shouldContain "*&lt;!channel&gt; R&amp;D*"
                    text shouldContain
                        "<@U2> — ${RejectReason.OTHER.showMessage} (_&lt;https://evil.example|agenda&gt;_)"
                }
            }

            `when`("meeting has no participants") {
                val meeting =
                    createMeetingDto(
                        title = "Solo sync",
                        participants = emptyList(),
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("participant line renders host-only count") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "Participants: 1/1"
                }
            }

            `when`("called with a canceled meeting") {
                val meeting =
                    createMeetingDto(
                        title = "Standup",
                        isCanceled = true,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("meeting section includes [CANCELED] marker") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "*[CANCELED]*"
                }
            }

            `when`("viewer is the host of an active meeting") {
                val meetingUid = UUID.fromString("99999999-aaaa-bbbb-cccc-dddddddddddd")
                val listKey = UUID.fromString("aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb")
                val meeting =
                    createMeetingDto(
                        meetingUid = meetingUid,
                        creator = TEST_USER_ID,
                        title = "My standup",
                        startAt = LocalDateTime.of(2026, 11, 3, 10, 0),
                        isCanceled = false,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = listKey,
                    )

                then("an inline host-actions block is appended right after the meeting section") {
                    result.template.size shouldBe 4
                    result.template[0].shouldBeInstanceOf<HeaderBlock>()
                    result.template[1].shouldBeInstanceOf<DividerBlock>()
                    result.template[2].shouldBeInstanceOf<SectionBlock>()
                    result.template[3].shouldBeInstanceOf<ActionsBlock>()
                }

                then(
                    "the buttons carry the routing values the parser expects, edit ending in the start, end and title",
                ) {
                    val actionsBlock = result.template[3] as ActionsBlock
                    actionsBlock.blockId shouldBe "${MeetingActionIds.CANCEL_BLOCK_ID}_$meetingUid"
                    val buttons = actionsBlock.elements.map { it as ButtonElement }
                    buttons.map { it.text.text } shouldBe
                        listOf("Edit", "Add participant", "Remove participant", "Cancel")

                    val rescheduleButton = buttons[0]
                    rescheduleButton.actionId shouldBe "${MeetingActionIds.RESCHEDULE_ACTION_ID}_$meetingUid"
                    rescheduleButton.style shouldBe "primary"
                    rescheduleButton.value shouldBe
                        "$listKey,MEETING_RESCHEDULE_REQUEST,$meetingUid,2026-11-03T10%3A00%3A00," +
                        "2026-11-03T11%3A00%3A00,My+standup"

                    val addParticipantButton = buttons[1]
                    addParticipantButton.actionId shouldBe "${MeetingActionIds.ADD_PARTICIPANT_ACTION_ID}_$meetingUid"
                    addParticipantButton.value shouldBe "$listKey,MEETING_ADD_PARTICIPANT_REQUEST,$meetingUid"

                    val removeParticipantButton = buttons[2]
                    removeParticipantButton.actionId shouldBe
                        "${MeetingActionIds.REMOVE_PARTICIPANT_ACTION_ID}_$meetingUid"
                    removeParticipantButton.value shouldBe "$listKey,MEETING_REMOVE_PARTICIPANT_REQUEST,$meetingUid"

                    val cancelButton = buttons[3]
                    cancelButton.actionId shouldBe "${MeetingActionIds.CANCEL_ACTION_ID}_$meetingUid"
                    cancelButton.style shouldBe "danger"
                    cancelButton.value shouldBe "$listKey,CANCEL_MEETING,$meetingUid"
                }

                then(
                    "the interactionStates expose the edit, add and remove (APPLY) and cancel (REJECT) buttons",
                ) {
                    val stateTypes = result.interactionStates.map { it.type }
                    stateTypes shouldBe
                        listOf(
                            ActionElementTypes.APPLY_BUTTON,
                            ActionElementTypes.APPLY_BUTTON,
                            ActionElementTypes.APPLY_BUTTON,
                            ActionElementTypes.REJECT_BUTTON,
                        )
                }
            }

            `when`("a title is at the length limit, over it, or the meeting has no end") {
                val longestTitle = "\uD55C".repeat(Meeting.MAX_TITLE_LENGTH)

                fun editButtonValue(title: String, endAt: LocalDateTime?): String =
                    templateBuilder
                        .meetingListFormTemplate(
                            meetings =
                                listOf(
                                    createMeetingDto(
                                        creator = TEST_USER_ID,
                                        title = title,
                                        startAt = LocalDateTime.of(2026, 11, 3, 10, 0),
                                        endAt = endAt,
                                    ),
                                ),
                            currentUserId = TEST_USER_ID,
                            listIdempotencyKey = UUID.randomUUID(),
                        ).template
                        .filterIsInstance<ActionsBlock>()
                        .single()
                        .elements
                        .map { it as ButtonElement }
                        .first()
                        .value

                val end = LocalDateTime.of(2026, 11, 3, 11, 0)

                then("the longest title fits Slack's button value limit") {
                    val value = editButtonValue(title = longestTitle, endAt = end)
                    value.length shouldBeLessThanOrEqual SlackBlockLimits.BUTTON_VALUE_MAX_LENGTH
                    URLDecoder.decode(value.split(",").last(), Charsets.UTF_8) shouldBe longestTitle
                }

                then("a stored title the modal could not pre-fill is left out instead of breaking the list") {
                    editButtonValue(title = "x".repeat(255), endAt = end).split(",").last() shouldBe ""
                }

                then("a missing end keeps its slot blank so the title stays in place") {
                    editButtonValue(title = "Sync", endAt = null).split(",").drop(n = 3) shouldBe
                        listOf("2026-11-03T10%3A00%3A00", "", "Sync")
                }
            }

            `when`("the host owns multiple active meetings in one list") {
                val listKey = UUID.fromString("aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb")
                val firstUid = UUID.fromString("11111111-aaaa-bbbb-cccc-dddddddddddd")
                val secondUid = UUID.fromString("22222222-aaaa-bbbb-cccc-dddddddddddd")
                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings =
                            listOf(
                                createMeetingDto(meetingUid = firstUid, creator = TEST_USER_ID, title = "First"),
                                createMeetingDto(meetingUid = secondUid, creator = TEST_USER_ID, title = "Second"),
                            ),
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = listKey,
                    )

                then("every block_id and action_id is unique so Slack does not reject with invalid_blocks") {
                    val actionsBlocks = result.template.filterIsInstance<ActionsBlock>()
                    actionsBlocks.size shouldBe 2

                    val blockIds = actionsBlocks.map { it.blockId }
                    blockIds shouldBe blockIds.distinct()

                    val actionIds =
                        actionsBlocks
                            .flatMap { it.elements }
                            .map { (it as ButtonElement).actionId }
                    actionIds.size shouldBe 8
                    actionIds shouldBe actionIds.distinct()
                }
            }

            `when`("viewer is the host but the meeting is already canceled") {
                val meeting =
                    createMeetingDto(
                        creator = TEST_USER_ID,
                        title = "Postmortem",
                        isCanceled = true,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("the cancel button is suppressed so the user can't double-cancel") {
                    val actionsCount = result.template.count { it is ActionsBlock }
                    actionsCount shouldBe 0
                    result.interactionStates shouldBe emptyList()
                }
            }

            `when`("viewer is the host of one meeting and a participant in another") {
                val hostMeetingUid = UUID.randomUUID()
                val listKey = UUID.randomUUID()
                val hostMeeting =
                    createMeetingDto(
                        meetingUid = hostMeetingUid,
                        creator = TEST_USER_ID,
                        title = "Mine",
                        startAt = LocalDateTime.of(2026, 11, 3, 10, 0, 30),
                        isCanceled = false,
                    )
                val participantMeeting =
                    createMeetingDto(
                        creator = "U_OTHER",
                        title = "Theirs",
                        isCanceled = false,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(hostMeeting, participantMeeting),
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = listKey,
                    )

                then("only the host's row gets a host-actions block carrying edit, add, remove and cancel") {
                    val actionsBlocks =
                        result.template
                            .filterIsInstance<ActionsBlock>()
                    actionsBlocks.size shouldBe 1
                    val buttons =
                        actionsBlocks
                            .single()
                            .elements
                            .map { it as ButtonElement }
                    buttons.map { it.value } shouldBe
                        listOf(
                            "$listKey,MEETING_RESCHEDULE_REQUEST,$hostMeetingUid,2026-11-03T10%3A00%3A30," +
                                "2026-11-03T11%3A00%3A30,Mine",
                            "$listKey,MEETING_ADD_PARTICIPANT_REQUEST,$hostMeetingUid",
                            "$listKey,MEETING_REMOVE_PARTICIPANT_REQUEST,$hostMeetingUid",
                            "$listKey,CANCEL_MEETING,$hostMeetingUid",
                        )
                }
            }

            `when`("called with multiple meetings (viewer is not the host)") {
                val meetings =
                    listOf(
                        createMeetingDto(title = "First"),
                        createMeetingDto(title = "Second"),
                        createMeetingDto(title = "Third"),
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = meetings,
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("template has header + divider + (section+divider)*2 + section (7 blocks)") {
                    result.template.size shouldBe 7
                }

                then("dividers separate consecutive meetings but not the last") {
                    result.template[0].shouldBeInstanceOf<HeaderBlock>()
                    result.template[1].shouldBeInstanceOf<DividerBlock>()
                    result.template[2].shouldBeInstanceOf<SectionBlock>()
                    result.template[3].shouldBeInstanceOf<DividerBlock>()
                    result.template[4].shouldBeInstanceOf<SectionBlock>()
                    result.template[5].shouldBeInstanceOf<DividerBlock>()
                    result.template[6].shouldBeInstanceOf<SectionBlock>()
                }
            }

            `when`("called with more meetings than MAX_MEETINGS_PER_LIST (viewer is not the host)") {
                val overflowSize = ModalTemplateBuilder.MAX_MEETINGS_PER_LIST + 5
                val meetings = (1..overflowSize).map { createMeetingDto(title = "M$it") }

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = meetings,
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("renders only the first MAX meetings plus a truncation notice") {
                    val sectionCount = result.template.count { it is SectionBlock }
                    sectionCount shouldBe ModalTemplateBuilder.MAX_MEETINGS_PER_LIST + 1
                    val lastBlock = result.template.last()
                    val lastSection = lastBlock.shouldBeInstanceOf<SectionBlock>()
                    val mrkdwn = lastSection.text.shouldBeInstanceOf<MarkdownTextObject>()
                    mrkdwn.text shouldContain "Showing the first ${ModalTemplateBuilder.MAX_MEETINGS_PER_LIST}"
                    mrkdwn.text shouldContain "5 more omitted"
                }

                then("total block count must not exceed Slack's 50-block message limit") {
                    (result.template.size <= 50) shouldBe true
                }
            }

            `when`("called with more meetings than MAX_MEETINGS_PER_LIST (viewer IS the host)") {
                val overflowSize = ModalTemplateBuilder.MAX_MEETINGS_PER_LIST + 3
                val meetings = (1..overflowSize).map { createMeetingDto(title = "H$it") }

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = meetings,
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("total block count must not exceed Slack's 50-block message limit") {
                    (result.template.size <= 50) shouldBe true
                }

                then("each rendered meeting carries an inline cancel actions block") {
                    val actionsCount = result.template.count { it is ActionsBlock }
                    actionsCount shouldBe ModalTemplateBuilder.MAX_MEETINGS_PER_LIST
                }
            }

            `when`("the meetings fit the count cap but their sections overflow one message's text budget") {
                val meetings =
                    (1..ModalTemplateBuilder.MAX_MEETINGS_PER_LIST).map { index ->
                        createMeetingDto(
                            title = "D$index",
                            participants =
                                (1..10).map { participant ->
                                    createMeetingParticipantDto(
                                        userId = "U%010d".format(participant),
                                        isAttending = false,
                                        absentReason = RejectReason.OTHER,
                                        absentReasonDetail = "d".repeat(n = RejectReason.MAX_DETAIL_LENGTH),
                                    )
                                },
                        )
                    }

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = meetings,
                        currentUserId = TEST_USER_ID,
                        listIdempotencyKey = UUID.randomUUID(),
                    )
                val sections = result.template.filterIsInstance<SectionBlock>()
                val shown = sections.size - 1

                then("it stops before the meeting that would pass the budget and says how many it left out") {
                    (shown in 1 until meetings.size) shouldBe true
                    sections.last().text.text shouldBe
                        "_Showing the first $shown of ${meetings.size} meetings. " +
                        "${meetings.size - shown} more omitted — narrow the range to see them._"
                    sections.sumOf { it.text.text.length } shouldBeLessThanOrEqual SlackBlockLimits.MESSAGE_TEXT_BUDGET
                }
            }

            `when`("meeting has no endAt") {
                val meeting =
                    createMeetingDto(
                        title = "Half-open",
                        startAt = LocalDateTime.of(2026, 4, 20, 10, 0),
                        endAt = null,
                    )

                val result =
                    templateBuilder.meetingListFormTemplate(
                        meetings = listOf(meeting),
                        currentUserId = "U_OTHER",
                        listIdempotencyKey = UUID.randomUUID(),
                    )

                then("section omits the end-time suffix") {
                    val section = result.template[2] as SectionBlock
                    val mrkdwn = section.text as MarkdownTextObject
                    mrkdwn.text shouldContain "2026-04-20 10:00"
                    (mrkdwn.text.contains("~")) shouldBe false
                }
            }
        }

        given("errorNoticeTemplate") {
            `when`("called without details") {
                val result =
                    templateBuilder.errorNoticeTemplate(
                        headLineText = "Error",
                        errorMessage = "Something failed",
                        details = null,
                    )

                then("template should contain header, divider, and text blocks") {
                    result.template.size shouldBe 3
                }
            }

            `when`("called with details") {
                val result =
                    templateBuilder.errorNoticeTemplate(
                        headLineText = "Error",
                        errorMessage = "Err",
                        details = "Detail info",
                    )

                then("template should contain header, divider, text, and detail blocks") {
                    result.template.size shouldBe 4
                }
            }

            `when`("the error message is longer than a section field") {
                val result =
                    templateBuilder.errorNoticeTemplate(
                        headLineText = "Error",
                        errorMessage = "e".repeat(n = 5_000),
                        details = null,
                    )
                val reason =
                    result.template[2]
                        .shouldBeInstanceOf<SectionBlock>()
                        .fields
                        .last()
                        .text

                then("the reason field is cut to the field limit with an ellipsis") {
                    reason.length shouldBe SlackBlockLimits.SECTION_FIELD_MAX_LENGTH
                    reason shouldEndWith "…"
                }
            }

            `when`("the details are longer than one section") {
                val result =
                    templateBuilder.errorNoticeTemplate(
                        headLineText = "Error",
                        errorMessage = "Err",
                        details = "at frame\n".repeat(n = 1_000),
                    )

                then("the details become several sections within the budget") {
                    result.template.size shouldBeGreaterThan 4
                    result.template.drop(n = 3).forEach { block ->
                        val text = block.shouldBeInstanceOf<SectionBlock>().text.text
                        text.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                    }
                }
            }
        }

        given("declineReasonModalViewJson") {
            val meetingKey = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
            val participantUserId = "U_PARTICIPANT"
            val noticeChannel = "C_NOTICE"
            val noticeMessageTs = "1700000000.000100"

            `when`("called with a non-blank meeting title") {
                val json =
                    templateBuilder.declineReasonModalViewJson(
                        meetingTitle = "Project sync",
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        noticeChannel = noticeChannel,
                        noticeMessageTs = noticeMessageTs,
                    )

                then("the view envelope carries modal metadata plus the tokenized private_metadata") {
                    json shouldContain "\"type\":\"modal\""
                    json shouldContain "\"callback_id\":\"decline_reason_modal\""
                    json shouldContain
                        "\"private_metadata\":\"$meetingKey,MEETING_DECLINE_REASON," +
                        "$participantUserId,$noticeChannel,$noticeMessageTs\""
                    json shouldContain "\"title\""
                    json shouldContain "Why can't you attend?"
                    json shouldContain "\"submit\""
                    json shouldContain "\"close\""
                }

                then("a title section is rendered before the input block") {
                    json shouldContain "*Project sync*"
                }

                then("the input block uses the agreed block_id and action_id so parser can read state") {
                    json shouldContain "\"block_id\":\"decline_reason_block\""
                    json shouldContain "\"action_id\":\"decline_reason_select\""
                    json shouldContain "\"type\":\"static_select\""
                    json shouldContain "\"placeholder\""
                }

                then("dropdown options include all reject reasons except ATTENDING") {
                    json shouldContain "\"value\":\"SCHEDULE_CONFLICT\""
                    json shouldContain "\"value\":\"UNEXPECTED_EMERGENCY\""
                    json shouldContain "\"value\":\"HEALTH_ISSUE\""
                    json shouldContain "\"value\":\"PRIOR_COMMITMENT\""
                    json shouldContain "\"value\":\"REQUEST_DELAY\""
                    json shouldContain "\"value\":\"VACATION\""
                    json shouldContain "\"value\":\"PERSONAL_REASON\""
                    json shouldContain "\"value\":\"OTHER\""
                    (json.contains("\"value\":\"ATTENDING\"")) shouldBe false
                }
            }

            `when`("called with a blank meeting title") {
                val json =
                    templateBuilder.declineReasonModalViewJson(
                        meetingTitle = "",
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        noticeChannel = noticeChannel,
                        noticeMessageTs = noticeMessageTs,
                    )

                then("the meeting-title section is omitted so the modal is dropdown-only") {
                    (json.contains("\"type\":\"section\"")) shouldBe false
                    json shouldContain "\"type\":\"static_select\""
                }
            }

            `when`("called with blank notice channel and message_ts") {
                val json =
                    templateBuilder.declineReasonModalViewJson(
                        meetingTitle = "Project sync",
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        noticeChannel = "",
                        noticeMessageTs = "",
                    )

                then("private_metadata keeps all 5 positions so parser indices stay stable") {
                    json shouldContain
                        "\"private_metadata\":\"$meetingKey,MEETING_DECLINE_REASON," +
                        "$participantUserId,,\""
                }
            }

            `when`("the emitted JSON is fed back through the Slack SDK's view deserializer") {
                val json =
                    templateBuilder.declineReasonModalViewJson(
                        meetingTitle = "Project sync",
                        meetingIdempotencyKey = meetingKey,
                        participantUserId = participantUserId,
                        noticeChannel = noticeChannel,
                        noticeMessageTs = noticeMessageTs,
                    )
                val view =
                    GsonFactory
                        .createSnakeCase()
                        .fromJson(json, View::class.java)

                then("top-level envelope parses into a View with the callback_id and private_metadata") {
                    view.type shouldBe "modal"
                    view.callbackId shouldBe DeclineReasonModalIds.CALLBACK_ID
                    view.privateMetadata shouldBe
                        "$meetingKey,MEETING_DECLINE_REASON,$participantUserId," +
                        "$noticeChannel,$noticeMessageTs"
                    view.title.text shouldBe "Why can't you attend?"
                    view.submit.text shouldBe "Submit"
                    view.close.text shouldBe "Cancel"
                }

                then("blocks include the title section and the dropdown input with the expected action_id") {
                    val inputBlock =
                        view.blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == DeclineReasonModalIds.BLOCK_ID }
                    val dropdown = inputBlock.element as StaticSelectElement
                    dropdown.actionId shouldBe DeclineReasonModalIds.ACTION_ID
                    dropdown.options.size shouldBe 8
                }

                then("blocks include an optional free-text detail input for the Other reason") {
                    val detailBlock =
                        view.blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == DeclineReasonModalIds.DETAIL_BLOCK_ID }
                    detailBlock.isOptional shouldBe true
                    val textInput = detailBlock.element as PlainTextInputElement
                    textInput.actionId shouldBe DeclineReasonModalIds.DETAIL_ACTION_ID
                }

                then("the detail input is capped at the stored detail length") {
                    val detailBlock =
                        view.blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == DeclineReasonModalIds.DETAIL_BLOCK_ID }
                    val textInput = detailBlock.element as PlainTextInputElement
                    textInput.maxLength shouldBe RejectReason.MAX_DETAIL_LENGTH
                }
            }

            `when`("the meeting title carries mrkdwn control sequences") {
                val view =
                    GsonFactory
                        .createSnakeCase()
                        .fromJson(
                            templateBuilder.declineReasonModalViewJson(
                                meetingTitle = "<!channel> R&D <https://evil.example|docs>",
                                meetingIdempotencyKey = meetingKey,
                                participantUserId = participantUserId,
                                noticeChannel = noticeChannel,
                                noticeMessageTs = noticeMessageTs,
                            ),
                            View::class.java,
                        )

                then("the title section shows it as literal text") {
                    (
                        view.blocks
                            .first()
                            .shouldBeInstanceOf<SectionBlock>()
                            .text as MarkdownTextObject
                    ).text shouldBe
                        "*&lt;!channel&gt; R&amp;D &lt;https://evil.example|docs&gt;*"
                }
            }
        }

        given("rescheduleMeetingModalViewJson") {
            val meetingUid = UUID.fromString("12121212-3434-5656-7878-909090909090")
            val requesterId = "U_HOST"
            val channel = "C_LIST"
            val currentStartAt = LocalDateTime.of(2026, 7, 1, 14, 30)

            fun view(json: String): View =
                GsonFactory
                    .createSnakeCase()
                    .fromJson(json, View::class.java)

            `when`("opened from a /meetup list row whose response URL holds reserved characters") {
                val json =
                    templateBuilder.rescheduleMeetingModalViewJson(
                        meetingUid = meetingUid,
                        currentStartAt = currentStartAt,
                        currentEndAt = null,
                        currentTitle = "",
                        requesterId = requesterId,
                        channel = channel,
                        listResponseUrl = "https://hooks.slack.com/actions/T1/2/a,b",
                    )

                then("the URL is appended as one URL-encoded token after the channel") {
                    view(json = json).privateMetadata shouldBe
                        "$meetingUid,MEETING_RESCHEDULE_SUBMIT,$requesterId,$channel," +
                        "https%3A%2F%2Fhooks.slack.com%2Factions%2FT1%2F2%2Fa%2Cb"
                }
            }

            `when`("called with the meeting uid, current start, requester, and channel") {
                val json =
                    templateBuilder.rescheduleMeetingModalViewJson(
                        meetingUid = meetingUid,
                        currentStartAt = currentStartAt,
                        currentEndAt = null,
                        currentTitle = "",
                        requesterId = requesterId,
                        channel = channel,
                        listResponseUrl = "",
                    )

                then("private_metadata routes the submission to MEETING_RESCHEDULE_SUBMIT with the channel") {
                    json shouldContain "\"callback_id\":\"${RescheduleMeetingModalIds.CALLBACK_ID}\""
                    json shouldContain
                        "\"private_metadata\":\"$meetingUid,MEETING_RESCHEDULE_SUBMIT,$requesterId,$channel\""
                }

                then("no fifth token is written when there is no list to close, so the wire shape is unchanged") {
                    view(json = json).privateMetadata.split(",").size shouldBe 4
                }

                then("the date and time pickers are pre-filled from the current start") {
                    json shouldContain "\"type\":\"datepicker\""
                    json shouldContain "\"initial_date\":\"2026-07-01\""
                    json shouldContain "\"type\":\"timepicker\""
                    json shouldContain "\"initial_time\":\"14:30\""
                }

                then("the emitted JSON round-trips through the Slack SDK view deserializer") {
                    val view =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                    val inputs = view.blocks.filterIsInstance<InputBlock>()
                    val blockIds = inputs.map { it.blockId }

                    view.type shouldBe "modal"
                    view.callbackId shouldBe RescheduleMeetingModalIds.CALLBACK_ID
                    view.privateMetadata shouldBe "$meetingUid,MEETING_RESCHEDULE_SUBMIT,$requesterId,$channel"
                    view.title.text shouldBe "Edit meeting"
                    view.submit.text shouldBe "Save"
                    view.close.text shouldBe "Cancel"
                    blockIds shouldBe
                        listOf(
                            RescheduleMeetingModalIds.TITLE_BLOCK_ID,
                            RescheduleMeetingModalIds.DATE_BLOCK_ID,
                            RescheduleMeetingModalIds.TIME_BLOCK_ID,
                            RescheduleMeetingModalIds.END_TIME_BLOCK_ID,
                        )
                    inputs.filter { it.isOptional }.map { it.blockId } shouldBe
                        listOf(RescheduleMeetingModalIds.TITLE_BLOCK_ID, RescheduleMeetingModalIds.END_TIME_BLOCK_ID)
                    val datePicker =
                        inputs
                            .single { it.blockId == RescheduleMeetingModalIds.DATE_BLOCK_ID }
                            .element as DatePickerElement
                    datePicker.actionId shouldBe RescheduleMeetingModalIds.DATE_ACTION_ID
                    val timePicker =
                        inputs
                            .single { it.blockId == RescheduleMeetingModalIds.TIME_BLOCK_ID }
                            .element as TimePickerElement
                    timePicker.actionId shouldBe RescheduleMeetingModalIds.TIME_ACTION_ID
                }
            }

            `when`("the current end and title are known or not") {
                fun inputsFor(currentEndAt: LocalDateTime?, currentTitle: String): Map<String, InputBlock> =
                    view(
                        json =
                            templateBuilder.rescheduleMeetingModalViewJson(
                                meetingUid = meetingUid,
                                currentStartAt = currentStartAt,
                                currentEndAt = currentEndAt,
                                currentTitle = currentTitle,
                                requesterId = requesterId,
                                channel = channel,
                                listResponseUrl = "",
                            ),
                    ).blocks.filterIsInstance<InputBlock>().associateBy { it.blockId }

                fun titleInputFor(currentTitle: String) =
                    inputsFor(currentEndAt = null, currentTitle = currentTitle)
                        .getValue(RescheduleMeetingModalIds.TITLE_BLOCK_ID)
                        .element as PlainTextInputElement

                fun endHintWithEmptyPicker(currentEndAt: LocalDateTime?): String? {
                    val input =
                        inputsFor(currentEndAt = currentEndAt, currentTitle = "Sync")
                            .getValue(RescheduleMeetingModalIds.END_TIME_BLOCK_ID)
                    (input.element as TimePickerElement).initialTime.shouldBeNull()
                    return input.hint?.text
                }

                then("the title is pre-filled and its input stops at the domain limit; an unknown one is left empty") {
                    val titleInput = titleInputFor(currentTitle = "R&D <sync>")
                    titleInput.initialValue shouldBe "R&D <sync>"
                    titleInput.maxLength shouldBe Meeting.MAX_TITLE_LENGTH
                    titleInputFor(currentTitle = "").initialValue.shouldBeNull()
                }

                then("a same-day end is shown as a time hint and the picker stays empty") {
                    endHintWithEmptyPicker(currentEndAt = currentStartAt.plusMinutes(45L)) shouldBe
                        "Now ends at 15:15."
                }

                then("an end on another day is shown with its date and the picker stays empty") {
                    endHintWithEmptyPicker(currentEndAt = currentStartAt.plusHours(10L)) shouldBe
                        "Now ends at 2026-07-02 00:30."
                }

                then("an unknown end, or one not after the start, gives no hint and the picker stays empty") {
                    listOf(null, currentStartAt, currentStartAt.minusHours(1L)).forEach { end ->
                        endHintWithEmptyPicker(currentEndAt = end).shouldBeNull()
                    }
                }
            }
        }

        given("removeParticipantModalViewJson") {
            val meetingUid = UUID.randomUUID()

            `when`("opened from a host's list row") {
                val view =
                    GsonFactory
                        .createSnakeCase()
                        .fromJson(
                            templateBuilder.removeParticipantModalViewJson(
                                meetingUid = meetingUid,
                                requesterId = "U_HOST",
                                channel = "C_ORIGIN",
                                listResponseUrl = "",
                            ),
                            View::class.java,
                        )

                then("it asks for the people to remove and routes to the remove submission") {
                    view.callbackId shouldBe RemoveParticipantModalIds.CALLBACK_ID
                    view.privateMetadata shouldBe "$meetingUid,MEETING_REMOVE_PARTICIPANT_SUBMIT,U_HOST,C_ORIGIN"
                    view.title.text shouldBe "Remove participants"
                    view.submit.text shouldBe "Remove"
                    val input = view.blocks.filterIsInstance<InputBlock>().single()
                    input.blockId shouldBe RemoveParticipantModalIds.USERS_BLOCK_ID
                    input.isOptional shouldBe false
                    input.element.shouldBeInstanceOf<MultiUsersSelectElement>()
                }
            }
        }

        given("the text length the meeting list budgets for a host row") {
            `when`("a host row is rendered") {
                val buttons =
                    templateBuilder
                        .meetingListFormTemplate(
                            meetings = listOf(createMeetingDto(creator = TEST_USER_ID)),
                            currentUserId = TEST_USER_ID,
                            listIdempotencyKey = UUID.randomUUID(),
                        ).template
                        .filterIsInstance<ActionsBlock>()
                        .single()
                        .elements
                        .filterIsInstance<ButtonElement>()

                then("it is the length of every button label") {
                    buttons.sumOf { it.text.text.length } shouldBe ModalBlockBuilder.HOST_MEETING_ACTIONS_TEXT_LENGTH
                }
            }
        }

        given("standupModalViewJson") {
            val sessionUid = UUID.randomUUID()

            `when`("called with routine questions") {
                val json =
                    templateBuilder.standupModalViewJson(
                        routineName = "Daily Standup",
                        sessionDate = LocalDate.of(2026, 5, 4),
                        sessionUid = sessionUid,
                        userId = "U_STANDUP",
                        noticeChannel = "D_NOTICE",
                        noticeMessageTs = "1700000000.000400",
                        questions =
                            listOf(
                                "What did you do yesterday?",
                                "What are you doing today?",
                            ),
                    )

                then("private_metadata routes the submission to STANDUP_ANSWER_SUBMIT") {
                    json shouldContain "\"callback_id\":\"${StandupModalIds.CALLBACK_ID}\""
                    json shouldContain
                        "\"private_metadata\":\"$sessionUid,STANDUP_ANSWER_SUBMIT," +
                        "U_STANDUP,D_NOTICE,1700000000.000400\""
                }

                then("each question is rendered as a multiline plain_text_input") {
                    json shouldContain "\"block_id\":\"${StandupModalIds.BLOCK_ID_PREFIX}0\""
                    json shouldContain "\"action_id\":\"${StandupModalIds.ACTION_ID_PREFIX}0\""
                    json shouldContain "\"type\":\"plain_text_input\""
                    json shouldContain "\"multiline\":true"
                    json shouldContain "What are you doing today?"
                }

                then("the emitted JSON parses as a Slack View") {
                    val view =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                    val inputs = view.blocks.filterIsInstance<InputBlock>()

                    view.type shouldBe "modal"
                    view.callbackId shouldBe StandupModalIds.CALLBACK_ID
                    inputs.size shouldBe 2
                }

                then("each answer input carries a max_length sized so the member's summary section fits") {
                    val maxLengths = standupAnswerMaxLengths(json = json)
                    maxLengths.distinct().size shouldBe 1
                    val fixed =
                        32 + listOf("What did you do yesterday?", "What are you doing today?").sumOf { it.length + 6 }
                    (fixed + maxLengths.sum()) shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                    maxLengths.first() shouldBeLessThanOrEqual SlackBlockLimits.PLAIN_TEXT_INPUT_MAX_LENGTH
                }
            }

            `when`("the questions escape to more than the whole section budget") {
                val questions = (1..8).map { "&".repeat(n = 199) }
                val json =
                    templateBuilder.standupModalViewJson(
                        routineName = "Daily",
                        sessionDate = LocalDate.of(2026, 5, 4),
                        sessionUid = sessionUid,
                        userId = "U_STANDUP",
                        noticeChannel = "D_NOTICE",
                        noticeMessageTs = "1700000000.000400",
                        questions = questions,
                    )

                then("each answer keeps the usable floor instead of collapsing to one character") {
                    standupAnswerMaxLengths(json = json).distinct() shouldBe
                        listOf(ModalTemplateBuilder.STANDUP_ANSWER_MIN_LENGTH)
                }

                then("a member answering at that floor is cut to the section budget by the summary instead") {
                    val text =
                        templateBuilder
                            .standupSummaryTemplate(
                                routineName = "Daily",
                                sessionDate = LocalDate.of(2026, 5, 4),
                                members = listOf(createRoutineMemberDto(userId = "U_MEMBER")),
                                answers =
                                    listOf(
                                        createStandupAnswerDto(
                                            userId = "U_MEMBER",
                                            responses =
                                                questions.map {
                                                    "a".repeat(
                                                        n = ModalTemplateBuilder.STANDUP_ANSWER_MIN_LENGTH,
                                                    )
                                                },
                                        ),
                                    ),
                                questions = questions,
                                skippedUserIds = emptySet(),
                            ).template
                            .last()
                            .let { (it.shouldBeInstanceOf<SectionBlock>().text as MarkdownTextObject).text }
                    text.length shouldBeLessThanOrEqual SlackBlockLimits.SECTION_TEXT_BUDGET
                    text shouldContain SlackBlockLimits.TRUNCATION_MARKER
                }
            }

            `when`("the routine name carries mrkdwn control sequences") {
                val view =
                    GsonFactory
                        .createSnakeCase()
                        .fromJson(
                            templateBuilder.standupModalViewJson(
                                routineName = "<!channel> R&D <https://evil.example|docs>",
                                sessionDate = LocalDate.of(2026, 5, 4),
                                sessionUid = sessionUid,
                                userId = "U_STANDUP",
                                noticeChannel = "D_NOTICE",
                                noticeMessageTs = "1700000000.000400",
                                questions = listOf("Q1"),
                            ),
                            View::class.java,
                        )

                then("the header section shows it as literal text") {
                    (
                        view.blocks
                            .first()
                            .shouldBeInstanceOf<SectionBlock>()
                            .text as MarkdownTextObject
                    ).text shouldBe
                        "*&lt;!channel&gt; R&amp;D &lt;https://evil.example|docs&gt;* — 2026-05-04"
                }
            }
        }

        given("standupSetupModalViewJson") {
            val setupKey = UUID.randomUUID()

            `when`("called with the invoking creator and channel") {
                val json =
                    templateBuilder.standupSetupModalViewJson(
                        idempotencyKey = setupKey,
                        creatorId = "U_CREATOR",
                        commandChannel = "C_COMMAND",
                    )

                then("private_metadata routes the submission to STANDUP_SETUP_SUBMIT") {
                    json shouldContain "\"callback_id\":\"${StandupSetupModalIds.CALLBACK_ID}\""
                    json shouldContain
                        "\"private_metadata\":\"$setupKey,STANDUP_SETUP_SUBMIT,U_CREATOR,C_COMMAND\""
                }

                then("the emitted JSON round-trips through the Slack SDK view deserializer") {
                    val view =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                    val inputs = view.blocks.filterIsInstance<InputBlock>()
                    val blockIds = inputs.map { it.blockId }

                    view.type shouldBe "modal"
                    view.callbackId shouldBe StandupSetupModalIds.CALLBACK_ID
                    view.title.text shouldBe "Standup setup"
                    view.submit.text shouldBe "Create"
                    view.close.text shouldBe "Cancel"
                    blockIds shouldContainAll
                        listOf(
                            StandupSetupModalIds.NAME_BLOCK_ID,
                            StandupSetupModalIds.QUESTIONS_BLOCK_ID,
                            StandupSetupModalIds.MEMBERS_BLOCK_ID,
                            StandupSetupModalIds.SUMMARY_CHANNEL_BLOCK_ID,
                            StandupSetupModalIds.WEEKDAYS_BLOCK_ID,
                            StandupSetupModalIds.TIME_BLOCK_ID,
                            StandupSetupModalIds.CUTOFF_BLOCK_ID,
                            StandupSetupModalIds.TIMEZONE_BLOCK_ID,
                        )
                }

                then("the routine name input is capped at the routine name limit") {
                    val nameInput =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                            .blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == StandupSetupModalIds.NAME_BLOCK_ID }
                            .element
                            .shouldBeInstanceOf<PlainTextInputElement>()
                    nameInput.maxLength shouldBe Routine.MAX_NAME_LENGTH
                }

                then("each Block Kit element type is rendered") {
                    json shouldContain "\"type\":\"multi_users_select\""
                    json shouldContain "\"type\":\"conversations_select\""
                    json shouldContain "\"type\":\"multi_static_select\""
                    json shouldContain "\"type\":\"timepicker\""
                    json shouldContain "\"type\":\"static_select\""
                    json shouldContain "\"type\":\"plain_text_input\""
                }
            }
        }

        given("cveSubscribeModalViewJson") {
            val subscribeKey = UUID.randomUUID()

            `when`("called with active topics") {
                val json =
                    templateBuilder.cveSubscribeModalViewJson(
                        idempotencyKey = subscribeKey,
                        topics =
                            listOf(
                                TopicOption(key = "kotlin", label = "Kotlin"),
                                TopicOption(key = "spring", label = "Spring Framework"),
                            ),
                    )

                then("private_metadata routes the submission to CVE_SUBSCRIBE_SUBMIT") {
                    json shouldContain "\"callback_id\":\"${CveSubscriptionModalIds.SUBSCRIBE_CALLBACK_ID}\""
                    json shouldContain "\"private_metadata\":\"$subscribeKey,CVE_SUBSCRIBE_SUBMIT\""
                }

                then("the multi-select renders an option per topic with value = topic key") {
                    val view =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                    view.type shouldBe "modal"
                    view.callbackId shouldBe CveSubscriptionModalIds.SUBSCRIBE_CALLBACK_ID
                    view.submit.text shouldBe "Subscribe"
                    val input =
                        view.blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == CveSubscriptionModalIds.SUBSCRIBE_TOPICS_BLOCK_ID }
                    val select = input.element as MultiStaticSelectElement
                    select.actionId shouldBe CveSubscriptionModalIds.SUBSCRIBE_TOPICS_ACTION_ID
                    select.options.map { it.value } shouldBe listOf("kotlin", "spring")
                }
            }
        }

        given("a topic picker with more topics than a select holds and names longer than an option") {
            `when`("the subscribe modal is rendered") {
                val json =
                    templateBuilder.cveSubscribeModalViewJson(
                        idempotencyKey = UUID.randomUUID(),
                        topics =
                            (1..120).map { index ->
                                TopicOption(key = "topic-$index", label = "Topic $index " + "n".repeat(n = 110))
                            },
                    )
                val options =
                    GsonFactory
                        .createSnakeCase()
                        .fromJson(json, View::class.java)
                        .blocks
                        .filterIsInstance<InputBlock>()
                        .single()
                        .element
                        .shouldBeInstanceOf<MultiStaticSelectElement>()
                        .options

                then("the first 100 topics are offered, labels cut to 75 characters and keys unchanged") {
                    options.size shouldBe SlackBlockLimits.MAX_OPTIONS
                    options.forEach { it.text.text.length shouldBe SlackBlockLimits.OPTION_TEXT_MAX_LENGTH }
                    options.first().text.text shouldEndWith "…"
                    options.map { it.value } shouldBe (1..100).map { "topic-$it" }
                }
            }
        }

        given("cveUnsubscribeModalViewJson") {
            val unsubscribeKey = UUID.randomUUID()

            `when`("called with the user's subscribed topics") {
                val json =
                    templateBuilder.cveUnsubscribeModalViewJson(
                        idempotencyKey = unsubscribeKey,
                        topics = listOf(TopicOption(key = "cve-java", label = "Java CVE")),
                    )

                then("private_metadata routes the submission to CVE_UNSUBSCRIBE_SUBMIT") {
                    json shouldContain "\"callback_id\":\"${CveSubscriptionModalIds.UNSUBSCRIBE_CALLBACK_ID}\""
                    json shouldContain "\"private_metadata\":\"$unsubscribeKey,CVE_UNSUBSCRIBE_SUBMIT\""
                }

                then("the emitted JSON round-trips through the Slack SDK view deserializer") {
                    val view =
                        GsonFactory
                            .createSnakeCase()
                            .fromJson(json, View::class.java)
                    view.submit.text shouldBe "Unsubscribe"
                    val input =
                        view.blocks
                            .filterIsInstance<InputBlock>()
                            .single { it.blockId == CveSubscriptionModalIds.UNSUBSCRIBE_TOPICS_BLOCK_ID }
                    val select = input.element as MultiStaticSelectElement
                    select.actionId shouldBe CveSubscriptionModalIds.UNSUBSCRIBE_TOPICS_ACTION_ID
                    select.options.single().value shouldBe "cve-java"
                }
            }
        }
    })

private fun standupAnswerMaxLengths(json: String): List<Int> =
    GsonFactory
        .createSnakeCase()
        .fromJson(json, View::class.java)
        .blocks
        .filterIsInstance<InputBlock>()
        .filter { it.blockId.startsWith(StandupModalIds.BLOCK_ID_PREFIX) }
        .map { (it.element as PlainTextInputElement).maxLength }
