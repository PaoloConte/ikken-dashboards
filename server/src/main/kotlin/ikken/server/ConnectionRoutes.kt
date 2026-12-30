package ikken.server

import ikken.core.auth.User
import ikken.core.connection.Connection
import ikken.core.connection.ConnectionService
import ikken.core.connection.VisibleConnection
import ikken.core.query.QueryService
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionTypeDto
import ikken.shared.ConnectionUsageDto
import ikken.shared.SavedQueryUseDto
import ikken.shared.SaveConnectionRequest
import ikken.shared.AlertConditionUseDto
import ikken.shared.SourceUseDto
import ikken.shared.TestConnectionRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

internal typealias Handler = suspend RoutingContext.() -> Unit

/** Connections and their schema browser (contract 06 §3). */
internal fun Route.connectionRoutes(
    connections: ConnectionService,
    queries: QueryService,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
) = route("/connections") {
    get(authenticated { user ->
        call.respondResult(connections.list(user)) { visible -> visible.map { it.toDto() } }
    })
    post(authenticated { admin ->
        val request = call.receive<SaveConnectionRequest>()
        val created =
            connections.create(admin, request.name, request.type, request.settings, request.password, request.knowledge, request.slug, request.limits)
        call.respondResult(created, HttpStatusCode.Created) { it.toDto() }
    })
    get("/types", authenticated { admin ->
        call.respondResult(connections.types(admin)) { factories ->
            factories.map { it.settingsSchema().let { schema ->
                    ConnectionTypeDto(it.type, schema.defaultPort, schema.defaultTlsPort, schema.usesEndpoint)
                } }
        }
    })
    post("/test", authenticated { admin ->
        val request = call.receive<TestConnectionRequest>()
        val report = connections.test(admin, request.type, request.settings, request.password, request.connectionId)
        call.respondResult(report) { it }
    })
    route("/{connectionId}") {
        put(authenticated { admin ->
            val request = call.receive<SaveConnectionRequest>()
            val updated = connections.update(
                admin,
                call.pathParameter("connectionId"),
                request.name,
                request.type,
                request.settings,
                request.password,
                request.knowledge,
                request.slug,
                request.limits,
            )
            call.respondResult(updated) { it.toDto() }
        })
        get("/usage", authenticated { admin ->
            call.respondResult(connections.usage(admin, call.pathParameter("connectionId"))) {
                ConnectionUsageDto(
                    it.dashboards.map { dashboard -> dashboard.toDto() },
                    it.savedQueries.map { use -> SavedQueryUseDto(use.ownerName, use.count) },
                    it.sources.map { source -> SourceUseDto(source.id, source.name, source.slug) },
                    it.conditions.map { condition -> AlertConditionUseDto(condition.id, condition.name, condition.policyId) },
                )
            }
        })
        // Without `?confirm=true` a connection that dashboards use answers 409 with those dashboards (contract 06 §3).
        delete(authenticated { admin ->
            val confirm = call.request.queryParameters["confirm"] == "true"
            call.respondNoContent(connections.delete(admin, call.pathParameter("connectionId"), confirm))
        })
        get("/schemas", authenticated { editor ->
            call.respondResult(queries.listSchemas(editor, call.pathParameter("connectionId"))) { it }
        })
        get("/schemas/{schema}/tables", authenticated { editor ->
            val tables = queries.listTables(editor, call.pathParameter("connectionId"), call.pathParameter("schema"))
            call.respondResult(tables) { it }
        })
        get("/schemas/{schema}/tables/{table}", authenticated { editor ->
            val details = queries.describeTable(
                editor, call.pathParameter("connectionId"), call.pathParameter("schema"), call.pathParameter("table"),
            )
            call.respondResult(details) { it }
        })
    }
}

private fun VisibleConnection.toDto() = details?.toDto() ?: ConnectionDto(id, name, slug, type)

private fun Connection.toDto() =
    ConnectionDto(id, name, slug, type, settings, readOnlyUserSql, guardLimitsSql, createdAt, updatedAt, knowledge, limits)
