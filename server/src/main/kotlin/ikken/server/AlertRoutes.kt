package ikken.server

import ikken.core.alert.toDto
import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.shared.ConditionRowsDto
import ikken.shared.FieldErrors
import ikken.shared.IssueDetailsDto
import ikken.shared.IssueRowsQueriesResponse
import ikken.shared.IssueState
import ikken.shared.PreviewConditionRequest
import ikken.shared.SaveConditionRequest
import ikken.shared.SetConditionEnabledRequest
import ikken.shared.SaveDestinationRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.SignalRowsDto
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/**
 * Alerts (contract 09 §6). Every role reads policies, conditions and issues and closes issues; editors write policies
 * and conditions and preview them; admins manage destinations. The services decide.
 */
internal fun Route.alertRoutes(
    alerts: AlertServices,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
) = route("/alerts") {
    route("/destinations") {
        get(authenticated { admin ->
            call.respondResult(alerts.destinations.list(admin)) { destinations -> destinations.map { it.toDto() } }
        })
        post(authenticated { admin ->
            call.respondResult(alerts.destinations.create(admin, call.receive<SaveDestinationRequest>()), HttpStatusCode.Created) { it.toDto() }
        })
        route("/{destinationId}") {
            get(authenticated { admin ->
                call.respondResult(alerts.destinations.find(admin, call.pathParameter("destinationId"))) { it.toDto() }
            })
            // Without `?confirm=true`, removing options that policies chose answers 409 with those policies.
            put(authenticated { admin ->
                val confirm = call.request.queryParameters["confirm"] == "true"
                val updated = alerts.destinations.update(admin, call.pathParameter("destinationId"), call.receive<SaveDestinationRequest>(), confirm)
                call.respondResult(updated) { it.toDto() }
            })
            // Without `?confirm=true` a destination that policies send to answers 409 with those policies.
            delete(authenticated { admin ->
                val confirm = call.request.queryParameters["confirm"] == "true"
                call.respondNoContent(alerts.destinations.delete(admin, call.pathParameter("destinationId"), confirm))
            })
            post("/test", authenticated { admin ->
                call.respondNoContent(alerts.destinations.test(admin, call.pathParameter("destinationId")))
            })
        }
    }

    route("/policies") {
        get(authenticated { user ->
            call.respondResult(alerts.policies.list(user)) { policies -> policies.map { it.toDto() } }
        })
        post(authenticated { editor ->
            call.respondResult(alerts.policies.create(editor, call.receive<SavePolicyRequest>()), HttpStatusCode.Created) { it.toDto() }
        })
        route("/{policyId}") {
            get(authenticated { user ->
                call.respondResult(alerts.policies.find(user, call.pathParameter("policyId"))) { it.toDto() }
            })
            put(authenticated { editor ->
                call.respondResult(alerts.policies.update(editor, call.pathParameter("policyId"), call.receive<SavePolicyRequest>())) { it.toDto() }
            })
            delete(authenticated { editor ->
                call.respondNoContent(alerts.policies.delete(editor, call.pathParameter("policyId")))
            })
        }
    }

    route("/conditions") {
        // Every condition (contract 09 Q16).
        get(authenticated { user ->
            call.respondResult(alerts.conditions.list(user)) { conditions -> conditions.map { it.toDto() } }
        })
        post(authenticated { editor ->
            call.respondResult(alerts.conditions.create(editor, call.receive<SaveConditionRequest>()), HttpStatusCode.Created) { it.toDto() }
        })
        // Both before `/{conditionId}`, which would otherwise take their names for ids.
        post("/preview", authenticated { editor ->
            call.respondResult(alerts.conditions.preview(editor, call.receive<PreviewConditionRequest>())) { it }
        })
        get("/starter", authenticated { editor ->
            val connection = call.request.queryParameters["connection"]
                ?: return@authenticated call.respondError(CoreError.Invalid(listOf(FieldErrors.required("connection"))))
            call.respondResult(alerts.conditions.starter(editor, connection)) { it }
        })
        route("/{conditionId}") {
            get(authenticated { user ->
                call.respondResult(alerts.conditions.find(user, call.pathParameter("conditionId"))) { it.toDto() }
            })
            put(authenticated { editor ->
                val updated = alerts.conditions.update(editor, call.pathParameter("conditionId"), call.receive<SaveConditionRequest>())
                call.respondResult(updated) { it.toDto() }
            })
            delete(authenticated { editor ->
                call.respondNoContent(alerts.conditions.delete(editor, call.pathParameter("conditionId")))
            })
            put("/enabled", authenticated { editor ->
                val request = call.receive<SetConditionEnabledRequest>()
                call.respondResult(alerts.conditions.setEnabled(editor, call.pathParameter("conditionId"), request.enabled)) { it.toDto() }
            })
        }
    }

    route("/issues") {
        get(authenticated { user ->
            val parameters = call.request.queryParameters
            val state = when (parameters["state"]) {
                null -> null
                "open" -> IssueState.OPEN
                "closed" -> IssueState.CLOSED
                else -> return@authenticated call.respondError(CoreError.Invalid(listOf(FieldErrors.invalidValue("state", listOf("open", "closed")))))
            }
            call.respondResult(alerts.issues.list(user, state, parameters["condition"])) { issues -> issues.map { it.toDto() } }
        })
        route("/{issueId}") {
            get(authenticated { user ->
                call.respondResult(alerts.issues.details(user, call.pathParameter("issueId"))) { (issue, events) ->
                    IssueDetailsDto(issue.toDto(), events.map { it.toDto() })
                }
            })
            post("/close", authenticated { user ->
                call.respondResult(alerts.issues.close(user, call.pathParameter("issueId"))) { it.toDto() }
            })
            // *Show logs*: each condition's query rewritten as one of the rows behind its buckets (ADR 0031).
            get("/rows-queries", authenticated { editor ->
                call.respondResult(alerts.issueRows.rowsQueries(editor, call.pathParameter("issueId"))) { conditions ->
                    IssueRowsQueriesResponse(
                        conditions.map { found ->
                            ConditionRowsDto(
                                condition = found.conditionId,
                                queries = found.queries.map { (signal, sql) -> SignalRowsDto(signal, sql) },
                                refusal = found.refused?.refusal,
                                column = found.refused?.column,
                            )
                        },
                    )
                }
            })
        }
    }
}
