package ikken.core.auth

import ikken.shared.Role
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlin.time.Clock

class SetupService(
    private val users: UserStore,
    hasher: PasswordHasher,
    clock: Clock,
    private val audit: AuditLog,
) {
    private val userFactory = UserFactory(hasher, clock)

    /** Users are never deleted, so once setup is done it stays done. */
    @Volatile
    private var completed = false

    suspend fun isRequired(): Boolean {
        if (!completed) completed = users.exists()
        return !completed
    }

    suspend fun createFirstAdmin(email: String, displayName: String, password: String): Result<User, CoreError> {
        val admin = userFactory.create(email, displayName, password, Role.ADMIN).getOrElse { return it }
        if (!users.insertFirst(admin)) return CoreError.Conflict(CoreError.Conflict.Reason.SETUP_COMPLETED)
        completed = true
        audit.record("setup_completed", "user_id" to admin.id)
        return admin
    }
}
