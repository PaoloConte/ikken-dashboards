package ikken.server

import ikken.core.auth.User
import ikken.core.source.SourceInput
import ikken.core.source.SourceService
import ikken.core.source.VisibleSource
import ikken.shared.SaveSourceRequest
import ikken.shared.SourceDto
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** Log sources (contract 06 §3). Reads are open to every role, writes are admin (ADR 0025). */
internal fun Route.sourceRoutes(
    sources: SourceService,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
) = route("/sources") {
    get(authenticated { user ->
        call.respondResult(sources.list(user)) { visible -> visible.map { it.toDto() } }
    })
    post(authenticated { admin ->
        val created = sources.create(admin, call.receive<SaveSourceRequest>().toInput())
        call.respondResult(created, HttpStatusCode.Created) { it.toDto() }
    })
    route("/{sourceId}") {
        get(authenticated { user ->
            call.respondResult(sources.get(user, call.pathParameter("sourceId"))) { it.toDto() }
        })
        put(authenticated { admin ->
            val updated = sources.update(admin, call.pathParameter("sourceId"), call.receive<SaveSourceRequest>().toInput())
            call.respondResult(updated) { it.toDto() }
        })
        delete(authenticated { admin ->
            call.respondNoContent(sources.delete(admin, call.pathParameter("sourceId")))
        })
        // The one introspection a viewer reaches, scoped to a table an admin exposed (ADR 0025).
        get("/columns", authenticated { user ->
            call.respondResult(sources.columns(user, call.pathParameter("sourceId"))) { it }
        })
        // The columns the logs page offers values of (contract 08 §3c), the automatic ones resolved.
        get("/facets", authenticated { user ->
            call.respondResult(sources.facets(user, call.pathParameter("sourceId"))) { it }
        })
    }
}

private fun VisibleSource.toDto() = SourceDto(
    id = source.id,
    name = source.name,
    slug = source.slug,
    dataType = source.dataType,
    connectionType = connectionType.orEmpty(),
    schema = source.schema,
    table = source.table,
    timestampColumn = source.timestampColumn,
    defaultSelect = source.defaultSelect,
    bodyColumn = source.bodyColumn,
    severityColumn = source.severityColumn,
    serviceColumn = source.serviceColumn,
    facetColumns = source.facetColumns,
    isDefault = source.isDefault,
    connection = connection,
    createdAt = source.createdAt.takeIf { detailed },
    updatedAt = source.updatedAt.takeIf { detailed },
)

private fun SaveSourceRequest.toInput() = SourceInput(
    name = name,
    connection = connection,
    dataType = dataType,
    schema = schema,
    table = table,
    timestampColumn = timestampColumn,
    defaultSelect = defaultSelect,
    bodyColumn = bodyColumn,
    severityColumn = severityColumn,
    serviceColumn = serviceColumn,
    facetColumns = facetColumns,
    isDefault = isDefault,
    slug = slug,
)
