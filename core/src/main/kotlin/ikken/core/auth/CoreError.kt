package ikken.core.auth

import ikken.core.alert.Policy
import ikken.core.dashboard.Dashboard
import ikken.shared.FieldError
import io.paoloconte.itsok.ItsError
import kotlin.time.Duration

sealed interface CoreError : ItsError<CoreError> {
    data object Unauthenticated : CoreError
    data object InvalidCredentials : CoreError
    data class Throttled(val retryAfter: Duration) : CoreError
    data object Forbidden : CoreError
    data object NotFound : CoreError
    data class Invalid(val errors: List<FieldError>) : CoreError
    data class Conflict(val reason: Reason) : CoreError {
        enum class Reason {
            SETUP_COMPLETED, EMAIL_TAKEN, LAST_ADMIN, CONNECTION_NAME_TAKEN, FOLDER_NAME_TAKEN, FOLDER_NOT_EMPTY, DASHBOARD_DELETED,
            SAVED_QUERY_NAME_TAKEN, RUN_ID_IN_USE, AI_NOT_CONFIGURED, MAIL_NOT_CONFIGURED, SOURCE_NAME_TAKEN,
            /** Panels cannot be shared by link without an https public URL (ADR 0034). */
            SHARING_NOT_CONFIGURED,
        }
    }

    /** A save based on a version that is no longer the current one (ADR 0017). */
    data class StaleVersion(val currentVersion: Int) : CoreError

    /**
     * Deleting the connection needs a confirmation: current versions of [dashboards] query it, and so do
     * [savedQueries], which are private: only their number per owner is told (contract 01 §2), and [sources], the
     * log tables an admin exposed through it (contract 08 §1).
     */
    data class ConnectionInUse(
        val dashboards: List<Dashboard>,
        val savedQueries: List<SavedQueryUse>,
        val sources: List<ikken.core.source.Source> = emptyList(),
        /** The alert conditions that query it (contract 09 Q15). */
        val conditions: List<ikken.core.alert.Condition> = emptyList(),
    ) : CoreError

    data class SavedQueryUse(val ownerName: String, val count: Int)

    /** Deleting the destination needs a confirmation: these alert policies send to it (contract 09 §6). */
    data class DestinationInUse(val policies: List<Policy>) : CoreError

    /** Saving the destination needs a confirmation: these alert policies chose options it no longer has (contract 09 §6). */
    data class OptionsInUse(val policies: List<Policy>) : CoreError

    /** A policy that these alert conditions refer to cannot be deleted (contract 09 Q16). */
    data class PolicyInUse(val conditions: List<ikken.core.alert.Condition>) : CoreError

    /** The chat cannot start a turn (ADR 0021): refused before anything is streamed. */
    data class ChatUnavailable(val reason: Reason) : CoreError {
        enum class Reason {
            /** No admin configured the chat, or it is turned off. */
            NOT_CONFIGURED,
        }
    }

    /** The LLM provider of the chat refused a request or cannot be reached (ADR 0021); [message] is shown to admins. */
    data class AiProviderFailed(val message: String) : CoreError

    /** The mail server refused a message or cannot be reached (ADR 0023); [message] is shown to admins. */
    data class MailFailed(val message: String) : CoreError

    /** Slack refused a message or cannot be reached (ADR 0027 §8); [message] is Slack's error code or what failed, for admins. */
    data class SlackFailed(val message: String) : CoreError

    /** The link of an invitation that is over its 48 hours (ADR 0023). */
    data object InvitationExpired : CoreError
}

/**
 * Error kinds of contract 03 §9. Part of [CoreError] because an `ItsError` belongs to one hierarchy only: functions
 * returning them are typed `Result<T, CoreError>`. Messages come from the template checks or from the database and
 * are shown to editors and admins.
 */
sealed interface QueryError : CoreError {
    data class InvalidTemplate(val message: String) : QueryError
    data class UnsetVariable(val name: String) : QueryError
    data class StatementNotAllowed(val message: String) : QueryError
    data object ConnectionNotFound : QueryError

    /** The server cannot be reached or refuses the credentials, or the stored secret cannot be decrypted. */
    data class ConnectionFailed(val message: String) : QueryError
    data object Timeout : QueryError

    /**
     * The connection already ran [limit] queries and this one waited for a place until its own time limit ran out, with
     * [waiting] others still behind the running ones. Nothing was sent to the database.
     */
    data class Busy(val limit: Int, val waiting: Int) : QueryError {
        val message: String
            get() = "The database answered, but all the places of this connection (at most $limit at once) were " +
                "taken for longer than this query could wait; $waiting more were waiting."
    }

    /** The caller cancelled the run (`QueryService.cancelAdHoc`). */
    data object Cancelled : QueryError

    /** The database refused a statement because of the read-only guard. */
    data class ReadOnlyViolation(val message: String) : QueryError
    data class DatabaseError(val message: String) : QueryError
}
