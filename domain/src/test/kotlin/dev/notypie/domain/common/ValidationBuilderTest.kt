package dev.notypie.domain.common

import dev.notypie.domain.common.error.CodeCompanionRuntimeException
import dev.notypie.domain.common.error.ExceptionArgument
import dev.notypie.domain.common.error.ValidationException
import dev.notypie.domain.common.error.ValidationExceptionWithName
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowExactly
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDateTime

private fun validateAndReturn(block: ValidationBuilder.() -> Unit): List<ExceptionArgument> =
    ValidationBuilder().apply(block).getErrors()

class ValidationBuilderTest :
    BehaviorSpec({

        given("Strings") {
            `when`("a blank string and a too long string are validated") {
                val validationResult =
                    validateAndReturn {
                        notBlank {
                            "emptyString" of ""
                            "okString" of "ok"
                        }
                        "string" of "teststr" shouldBeShorterThan 10
                        "longString" of "teststr" shouldBeShorterThan 3
                        "atMax" of "teststr" shouldBeShorterThan 7
                    }
                then("only the blank and the too long field are reported") {
                    validationResult.map { it.fieldName } shouldBe listOf("emptyString", "longString")
                }
                then("the reasons are user-facing sentences") {
                    validationResult.map { it.reason } shouldBe
                        listOf("must not be blank", "length must be less than 3 (current: 7)")
                    validationResult.last().value shouldBe "teststr"
                }
            }
        }

        given("Integers") {
            `when`("assert integer comparison") {
                val validationResult =
                    validateAndReturn {
                        "atLimit" of 5 shouldBeLessThanOrEqualTo 5
                        "overLimit" of 6 shouldBeLessThanOrEqualTo 5
                        "aboveMin" of 1 shouldBeGreaterThan 0
                        "atMin" of 0 shouldBeGreaterThan 0
                    }
                then("the boundary values behave as documented") {
                    validationResult.map { it.fieldName } shouldBe listOf("overLimit", "atMin")
                    validationResult.map { it.reason } shouldBe
                        listOf("must be less than or equal to 5", "must be greater than 0")
                    validationResult.map { it.value } shouldBe listOf("6", "0")
                }
            }
        }

        given("LocalDateTime") {
            val now = LocalDateTime.of(2026, 1, 1, 12, 0)
            `when`("assert time comparison") {
                val validationResult =
                    validateAndReturn {
                        "later" of now.plusHours(1) shouldBeAfter now
                        "same" of now shouldBeAfter now
                        "earlier" of now.minusHours(1) shouldBeAfter now
                    }
                then("only a strictly later time passes") {
                    validationResult.map { it.fieldName } shouldBe listOf("same", "earlier")
                    validationResult.first().reason shouldBe "must be after $now"
                }
            }
        }

        given("Collections") {
            val collection = listOf(1, 2, 3)
            `when`("assert collection size comparison") {
                val validationResult =
                    validateAndReturn {
                        "minOk" of collection shouldHaveMinSize 3
                        "minFail" of collection shouldHaveMinSize 4
                        "maxOk" of collection shouldHaveMaxSize 3
                        "maxFail" of collection shouldHaveMaxSize 2
                        ("notEmptyOk" of collection).shouldNotBeEmpty()
                        ("emptyDefault" of emptyList<Int>()).shouldNotBeEmpty()
                        ("emptyCustom" of emptyList<Int>()).shouldNotBeEmpty(message = "need at least one")
                    }
                then("each size rule reports only its own failure") {
                    validationResult.map { it.fieldName } shouldBe
                        listOf("minFail", "maxFail", "emptyDefault", "emptyCustom")
                    validationResult.map { it.reason } shouldBe
                        listOf(
                            "must have at least 4 elements (current: 3)",
                            "must have at most 2 elements (current: 3)",
                            "must not be empty",
                            "need at least one",
                        )
                }
            }
        }

        given("Custom validations") {
            `when`("asserting various types with shouldSatisfy") {
                val number = 10
                val text = "TestValue"
                val customObj =
                    object {
                        val id = "CC-123"

                        override fun toString() = id
                    }

                val validationResult =
                    validateAndReturn {
                        ("number" of number).shouldSatisfy("must be even") { it % 2 == 0 }
                        ("text" of text).shouldSatisfy("must start with Test") { it.startsWith("Test") }

                        ("failNumber" of number).shouldSatisfy("must be odd") { it % 2 != 0 }

                        ("failText" of text).shouldSatisfy("must be shorter than 5") { it.length < 5 }

                        ("customObj" of customObj).shouldSatisfy("must start with SO") { it.id.startsWith("SO") }
                    }

                then("should return accurate errors for all unsatisfied conditions") {
                    assertSoftly {
                        validationResult.size shouldBe 3

                        validationResult[0].fieldName shouldBe "failNumber"
                        validationResult[0].value shouldBe "10"
                        validationResult[0].reason shouldBe "must be odd"

                        validationResult[1].fieldName shouldBe "failText"
                        validationResult[1].value shouldBe "TestValue"

                        validationResult[2].fieldName shouldBe "customObj"
                        validationResult[2].value shouldBe "CC-123"
                    }
                }
            }

            `when`("using shouldSatisfy with a custom message") {
                val score = 40
                val customMessage = "Score must be at least 50 points"

                val member =
                    object {
                        val role = "GUEST"

                        override fun toString() = role
                    }
                val roleErrorMessage = "Only ADMIN can access this feature"

                val validationResult =
                    validateAndReturn {
                        ("score" of score).shouldSatisfy(customMessage) { it >= 50 }

                        ("member" of member).shouldSatisfy(roleErrorMessage) { it.role == "ADMIN" }
                    }

                then("the custom message and object value should be returned correctly") {
                    assertSoftly {
                        validationResult.size shouldBe 2

                        validationResult[0].fieldName shouldBe "score"
                        validationResult[0].reason shouldBe customMessage
                        validationResult[0].value shouldBe "40"

                        validationResult[1].fieldName shouldBe "member"
                        validationResult[1].reason shouldBe roleErrorMessage
                        validationResult[1].value shouldBe "GUEST"
                    }
                }
            }
        }

        given("validate") {
            `when`("a rule fails without a class name") {
                then("should throw ValidationException") {
                    shouldThrowExactly<ValidationException> {
                        validate { "test" of "1234" shouldBeShorterThan 3 }
                    }
                }
            }

            `when`("every rule passes") {
                then("should not throw") {
                    validate(className = "Probe") { "test" of "1234" shouldBeShorterThan 10 }
                }
            }
        }

        given("a builder whose validate() already threw") {
            listOf(
                Triple("", "unnamed", ValidationException::class),
                Triple("Probe", "named", ValidationExceptionWithName::class),
            ).forEach { (className, label, expectedType) ->
                `when`("another error is added to the same builder after the $label exception was thrown") {
                    val builder = ValidationBuilder()
                    with(builder) { "first" of "12345" shouldBeShorterThan 1 }
                    val thrown =
                        shouldThrow<CodeCompanionRuntimeException> { builder.validate(className = className) }
                    with(builder) { "second" of "12345" shouldBeShorterThan 1 }

                    then("the $label exception keeps only the errors present when it was thrown") {
                        thrown::class shouldBe expectedType
                        thrown.details.map { it.fieldName } shouldBe listOf("first")
                    }
                }
            }
        }
    })
