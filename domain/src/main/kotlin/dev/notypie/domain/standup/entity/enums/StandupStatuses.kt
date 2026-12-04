package dev.notypie.domain.standup.entity.enums

enum class SessionStatus {
    COLLECTING,
    SUMMARIZED,
    SKIPPED,
}

enum class DispatchStatus {
    PENDING,
    SENDING,
    SENT,
    FAILED,
    ;

    companion object {
        const val SKIPPED_REASON_PREFIX: String = "skipped: "
    }
}
