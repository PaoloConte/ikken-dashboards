package ikken.server

import ikken.core.auth.User
import ikken.core.savedquery.SavedQuery
import ikken.core.savedquery.SavedQueryContent
import ikken.core.savedquery.SavedQueryService
import ikken.shared.SaveSavedQueryRequest
import ikken.shared.SavedQueryDto
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** The caller's own saved queries (contract 06 §3). */
internal fun Route.savedQueryRoutes(queries: SavedQueryService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) =
    route("/saved-queries") {
        get(authenticated { editor -> call.respondResult(queries.list(editor)) { list -> list.map { it.toDto() } } })
        post(authenticated { editor ->
            val created = queries.create(editor, call.receive<SaveSavedQueryRequest>().toContent())
            call.respondResult(created, HttpStatusCode.Created) { it.toDto() }
        })
        route("/{savedQueryId}") {
            get(authenticated { editor -> call.respondResult(queries.get(editor, call.pathParameter("savedQueryId"))) { it.toDto() } })
            put(authenticated { editor ->
                val updated = queries.update(editor, call.pathParameter("savedQueryId"), call.receive<SaveSavedQueryRequest>().toContent())
                call.respondResult(updated) { it.toDto() }
            })
            delete(authenticated { editor -> call.respondNoContent(queries.delete(editor, call.pathParameter("savedQueryId"))) })
        }
    }

private fun SaveSavedQueryRequest.toContent() = SavedQueryContent(name, connectionId, sql, variables, timeRange, shown, table, chart)

private fun SavedQuery.toDto() = content.run {
    SavedQueryDto(id, name, connectionId, sql, variables, timeRange, shown, table, chart, createdAt, updatedAt)
}
