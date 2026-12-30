package ikken.server

import ikken.core.auth.User
import ikken.core.logs.LogSearchService
import ikken.shared.LogAttributeKeysRequest
import ikken.shared.LogCancelRequest
import ikken.shared.LogFacetValuesRequest
import ikken.shared.LogHistogramRequest
import ikken.shared.LogRowKeysRequest
import ikken.shared.LogRowRequest
import ikken.shared.LogSearchRequest
import ikken.shared.LogSourceOfQueryResponse
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/** The logs page (contract 06 §3). Every role may search, and may write the raw SQL condition (ADR 0025). */
internal fun Route.logRoutes(
    logs: LogSearchService,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
) = route("/logs") {
    post("/search", cancelledWithClient(authenticated { user ->
        call.respondResult(logs.search(user, call.receive<LogSearchRequest>())) { it }
    }))
    post("/histogram", cancelledWithClient(authenticated { user ->
        call.respondResult(logs.histogram(user, call.receive<LogHistogramRequest>())) { it }
    }))
    post("/facet-values", cancelledWithClient(authenticated { user ->
        call.respondResult(logs.facetValues(user, call.receive<LogFacetValuesRequest>())) { it }
    }))
    post("/attribute-keys", authenticated { user ->
        call.respondResult(logs.attributeKeys(user, call.receive<LogAttributeKeysRequest>())) { it }
    })
    post("/row", authenticated { user ->
        call.respondResult(logs.row(user, call.receive<LogRowRequest>())) { it }
    })
    // Which key columns a result lacks to read one of its rows whole from a named source (contract 08 §3e).
    post("/row-keys", authenticated { user ->
        call.respondResult(logs.rowKeys(user, call.receive<LogRowKeysRequest>())) { found ->
            LogSourceOfQueryResponse(
                sourceId = found.source.id,
                table = "${found.source.schema}.${found.source.table}",
                missingKeyColumns = found.missingKeyColumns,
            )
        }
    })
    post("/cancel", authenticated { user ->
        call.respondNoContent(logs.cancel(user, call.receive<LogCancelRequest>().runId))
    })
}
