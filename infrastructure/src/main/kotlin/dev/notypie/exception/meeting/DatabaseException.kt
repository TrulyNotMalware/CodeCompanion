package dev.notypie.exception.meeting

import dev.notypie.domain.common.error.CodeCompanionRuntimeException
import dev.notypie.domain.common.error.ErrorCode
import dev.notypie.domain.common.error.ExceptionArgument

class DatabaseException(
    val tableName: String,
    errorCode: ErrorCode,
    details: List<ExceptionArgument>,
) : CodeCompanionRuntimeException(
        errorCode = errorCode,
        details = details,
    )

enum class JpaErrorCode(
    override val message: String,
) : ErrorCode {
    TABLE_NOT_FOUND(message = "Table not found."),
}

inline fun <reified T : Any> T?.throwIfSchemaNotFound(fieldName: String, fieldValue: Any, reason: String? = null): T =
    this ?: throw DatabaseException(
        tableName = T::class.simpleName ?: "Unknown",
        errorCode = JpaErrorCode.TABLE_NOT_FOUND,
        details =
            listOf(
                ExceptionArgument(
                    fieldName = fieldName,
                    value = fieldValue.toString(),
                    reason = reason ?: "${T::class.simpleName} with $fieldName=$fieldValue not found.",
                ),
            ),
    )
