package dev.notypie.domain.common

import dev.notypie.domain.common.error.CommonErrorCode
import dev.notypie.domain.common.error.ExceptionArgument
import dev.notypie.domain.common.error.ValidationException
import dev.notypie.domain.common.error.ValidationExceptionWithName
import java.time.LocalDateTime

class ValidationBuilder {
    private val errors = mutableListOf<ExceptionArgument>()

    class Field<T> internal constructor(
        val name: String,
        val value: T,
    )

    infix fun <T> String.of(value: T): Field<T> = Field(name = this, value = value)

    fun notBlank(block: StringFieldsBuilder.() -> Unit) {
        val builder = StringFieldsBuilder()
        builder.block()
        builder.fields.forEach { (name, value) ->
            if (value.isBlank()) {
                errors.add(
                    ExceptionArgument(
                        fieldName = name,
                        value = value,
                        reason = "must not be blank",
                    ),
                )
            }
        }
    }

    class StringFieldsBuilder {
        val fields = mutableListOf<Pair<String, String>>()

        infix fun String.of(value: String) {
            fields.add(this to value)
        }
    }

    infix fun Field<String>.shouldBeShorterThan(max: Int): Field<String> {
        if (value.length > max) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value,
                    reason = "length must be less than $max (current: ${value.length})",
                ),
            )
        }
        return this
    }

    infix fun Field<Int>.shouldBeLessThanOrEqualTo(max: Int): Field<Int> {
        if (value > max) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = "must be less than or equal to $max",
                ),
            )
        }
        return this
    }

    infix fun Field<Int>.shouldBeGreaterThan(min: Int): Field<Int> {
        if (value <= min) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = "must be greater than $min",
                ),
            )
        }
        return this
    }

    infix fun Field<LocalDateTime>.shouldBeAfter(other: LocalDateTime): Field<LocalDateTime> {
        if (!value.isAfter(other)) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = "must be after $other",
                ),
            )
        }
        return this
    }

    infix fun <T, C : Collection<T>> Field<C>.shouldHaveMinSize(min: Int): Field<C> {
        if (value.size < min) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = "must have at least $min elements (current: ${value.size})",
                ),
            )
        }
        return this
    }

    infix fun <T, C : Collection<T>> Field<C>.shouldHaveMaxSize(max: Int): Field<C> {
        if (value.size > max) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = "must have at most $max elements (current: ${value.size})",
                ),
            )
        }
        return this
    }

    fun <T, C : Collection<T>> Field<C>.shouldNotBeEmpty(message: String = "must not be empty"): Field<C> {
        if (value.isEmpty()) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = "[]",
                    reason = message,
                ),
            )
        }
        return this
    }

    fun <T> Field<T>.shouldSatisfy(message: String, predicate: (T) -> Boolean): Field<T> {
        if (!predicate(value)) {
            errors.add(
                ExceptionArgument(
                    fieldName = name,
                    value = value.toString(),
                    reason = message,
                ),
            )
        }
        return this
    }

    fun getErrors(): List<ExceptionArgument> = errors.toList()

    fun validate(className: String = "") {
        if (errors.isNotEmpty()) {
            val details = getErrors()
            throw when {
                className.isBlank() -> {
                    ValidationException(
                        details = details,
                        errorCode = CommonErrorCode.VALIDATION_FAILED,
                    )
                }

                else -> {
                    ValidationExceptionWithName(
                        className = className,
                        details = details,
                        errorCode = CommonErrorCode.VALIDATION_FAILED,
                    )
                }
            }
        }
    }
}

fun validate(className: String = "", block: ValidationBuilder.() -> Unit) {
    ValidationBuilder().apply(block).validate(className = className)
}
