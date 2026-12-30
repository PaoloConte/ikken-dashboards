package ikken.core.dashboard

import ikken.core.auth.Action
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.nameErrors
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock

/** Single-level folders with unique names (ADR 0017). */
class FolderService(private val store: FolderStore, private val clock: Clock, private val authorizer: Authorizer) {
    suspend fun list(actor: User): Result<List<Folder>, CoreError> {
        authorizer.check(actor, Action.VIEW_DASHBOARDS, Resource.System).onError { return it }
        return Ok(store.list())
    }

    suspend fun create(actor: User, name: String): Result<Folder, CoreError> {
        authorizer.check(actor, Action.MANAGE_FOLDERS, Resource.System).onError { return it }
        nameErrors("name", name).asInvalid()?.let { return it }
        val folder = Folder(UUID.randomUUID().toString(), name.trim(), clock.now())
        return if (store.insert(folder)) folder else NAME_TAKEN
    }

    suspend fun rename(actor: User, folderId: String, name: String): Result<Folder, CoreError> {
        authorizer.check(actor, Action.MANAGE_FOLDERS, Resource.Folder(folderId)).onError { return it }
        val folder = store.findById(folderId) ?: return CoreError.NotFound
        nameErrors("name", name).asInvalid()?.let { return it }
        return if (store.rename(folderId, name.trim())) folder.copy(name = name.trim()) else NAME_TAKEN
    }

    /** Refused while dashboards, deleted ones included, are in the folder. */
    suspend fun delete(actor: User, folderId: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_FOLDERS, Resource.Folder(folderId)).onError { return it }
        store.findById(folderId) ?: return CoreError.NotFound
        return if (store.deleteIfEmpty(folderId)) Ok else CoreError.Conflict(CoreError.Conflict.Reason.FOLDER_NOT_EMPTY)
    }

    private companion object {
        val NAME_TAKEN = CoreError.Conflict(CoreError.Conflict.Reason.FOLDER_NAME_TAKEN)
    }
}
