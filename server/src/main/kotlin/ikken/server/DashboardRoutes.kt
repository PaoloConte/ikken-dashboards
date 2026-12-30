package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.dashboard.Dashboard
import ikken.core.dashboard.DashboardService
import ikken.core.dashboard.DocumentInput
import ikken.core.dashboard.Folder
import ikken.core.dashboard.FolderService
import ikken.core.dashboard.FilterOptionsResult
import ikken.core.dashboard.PanelQueryService
import ikken.core.dashboard.PanelRange
import ikken.core.dashboard.RenderTarget
import ikken.core.dashboard.VersionInfo
import ikken.core.dashboard.VersionedDashboard
import ikken.shared.AddPanelRequest
import ikken.shared.CreateDashboardRequest
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDto
import ikken.shared.FieldErrors
import ikken.shared.InlinedSql
import ikken.shared.FilterOptionsRequest
import ikken.shared.FilterOptionsResponse
import ikken.shared.FolderDto
import ikken.shared.MoveDashboardRequest
import ikken.shared.PanelOutcome
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.PreviewFilterOptionsRequest
import ikken.shared.PreviewQueryRequest
import ikken.shared.QueryResult
import ikken.shared.RestoreVersionRequest
import ikken.shared.VersionMessageRequest
import ikken.shared.SaveDashboardRequest
import ikken.shared.SaveFolderRequest
import ikken.shared.ValidateDashboardRequest
import ikken.shared.ValidationReport
import ikken.shared.VersionDto
import ikken.shared.VersionSource
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold

private val YAML = ContentType("application", "yaml")
private const val DEFAULT_VERSIONS_PAGE = 50

internal fun Route.folderRoutes(folders: FolderService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) =
    route("/folders") {
        get(authenticated { user -> call.respondResult(folders.list(user)) { list -> list.map { it.toDto() } } })
        post(authenticated { editor ->
            call.respondResult(folders.create(editor, call.receive<SaveFolderRequest>().name), HttpStatusCode.Created) { it.toDto() }
        })
        patch("/{folderId}", authenticated { editor ->
            val renamed = folders.rename(editor, call.pathParameter("folderId"), call.receive<SaveFolderRequest>().name)
            call.respondResult(renamed) { it.toDto() }
        })
        delete("/{folderId}", authenticated { editor ->
            call.respondNoContent(folders.delete(editor, call.pathParameter("folderId")))
        })
    }

/**
 * Dashboards of contract 06 §3 / §4. A document arrives as JSON inside the request object, or as the whole body
 * with `Content-Type: application/yaml`; then `folder_id`, `base_version` and `message` are query parameters.
 */
internal fun Route.dashboardRoutes(
    dashboards: DashboardService,
    panels: PanelQueryService,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
) = route("/dashboards") {
    get(authenticated { user ->
        val query = call.request.queryParameters
        val list = dashboards.list(user, query["folder"], query["search"], deleted = query["deleted"] == "true")
        call.respondResult(list) { found -> found.map { it.dashboard.toDto() } }
    })
    post(authenticated { editor ->
        val created = if (call.isYaml()) {
            val query = call.request.queryParameters
            dashboards.create(editor, DocumentInput.Yaml(call.receiveText()), query["folder_id"], query["message"], VersionSource.YAML_EDITOR)
        } else {
            val request = call.receive<CreateDashboardRequest>()
            dashboards.create(editor, DocumentInput.Json(request.document), request.folderId, request.message, VersionSource.API)
        }
        call.respondResult(created, HttpStatusCode.Created) { it.toDetails() }
    })
    post("/validate", authenticated { editor ->
        val input = if (call.isYaml()) DocumentInput.Yaml(call.receiveText()) else DocumentInput.Json(call.receive<ValidateDashboardRequest>().document)
        call.respondResult(dashboards.validate(editor, input)) { check ->
            val valid = check.errors.isEmpty()
            ValidationReport(valid, check.errors, check.warnings, check.document.takeIf { valid }, check.positions)
        }
    })
    // The chat's draft on its way to the YAML editor (M13): the YAML of a document that is saved nowhere.
    post("/yaml", authenticated { editor ->
        dashboards.yamlOf(editor, call.receive<ValidateDashboardRequest>().document)
            .fold({ call.respondText(it, YAML.withCharset(Charsets.UTF_8)) }, { call.respondError(it) })
    })
    // The YAML editor's preview: panels and filter options of a document that is saved nowhere, for editors only.
    post("/preview/query", cancelledWithClient(authenticated { editor ->
        val request = call.receive<PreviewQueryRequest>()
        val rendered = panels.render(
            editor, RenderTarget.Unsaved(request.document), tabId = null, request.panelIds, request.timeRange, request.filterValues, request.timezone, request.refresh,
            request.maxPoints,
        )
        call.respondResult(rendered) { run ->
            PanelQueryResponse(run.version, run.from, run.to, run.intervalSeconds, run.panels.map { it.outcome.toPanelOutcome(it.panel.id, it.inlinedSql, it.ownRange, it.usesTimeRange, it.variables) })
        }
    }))
    post("/preview/filter-options", cancelledWithClient(authenticated { editor ->
        val request = call.receive<PreviewFilterOptionsRequest>()
        val options = panels.unsavedFilterOptions(editor, request.document, request.filter, request.timeRange, request.filterValues, request.timezone, request.refresh)
        call.respondResult(options) { it.toResponse() }
    }))
    get("/recent", authenticated { user ->
        call.respondResult(dashboards.recentlyViewed(user)) { viewed -> viewed.map { it.toDto() } }
    })
    get("/favorites", authenticated { user ->
        call.respondResult(dashboards.favorites(user)) { starred -> starred.map { it.toDto() } }
    })
    route("/{dashboardId}") {
        // Only a person opening the dashboard in the web app counts as a view, not a script with an API token.
        get(authenticated { user ->
            val found = if (call.bearerToken() == null) dashboards.view(user, call.dashboardId()) else dashboards.get(user, call.dashboardId())
            call.respondResult(found) { it.toDetails() }
        })
        put(authenticated { editor ->
            val saved = if (call.isYaml()) {
                val baseVersion = call.intParameter("base_version")
                    ?: return@authenticated call.respondError(CoreError.Invalid(listOf(FieldErrors.required("base_version"))))
                val input = DocumentInput.Yaml(call.receiveText())
                dashboards.save(editor, call.dashboardId(), baseVersion, input, call.request.queryParameters["message"], VersionSource.YAML_EDITOR)
            } else {
                val request = call.receive<SaveDashboardRequest>()
                dashboards.save(editor, call.dashboardId(), request.baseVersion, DocumentInput.Json(request.document), request.message, VersionSource.API)
            }
            call.respondResult(saved) { it.toDetails() }
        })
        patch(authenticated { editor ->
            val moved = dashboards.move(editor, call.dashboardId(), call.receive<MoveDashboardRequest>().folderId)
            call.respondResult(moved) { it.toDto() }
        })
        delete(authenticated { editor -> call.respondNoContent(dashboards.delete(editor, call.dashboardId())) })
        post("/restore", authenticated { editor -> call.respondResult(dashboards.restore(editor, call.dashboardId())) { it.toDto() } })
        delete("/purge", authenticated { admin -> call.respondNoContent(dashboards.purge(admin, call.dashboardId())) })
        put("/favorite", authenticated { user -> call.respondNoContent(dashboards.setFavorite(user, call.dashboardId(), favorite = true)) })
        delete("/favorite", authenticated { user -> call.respondNoContent(dashboards.setFavorite(user, call.dashboardId(), favorite = false)) })

        get("/versions", authenticated { editor ->
            val versions = dashboards.versions(
                editor, call.dashboardId(), before = call.intParameter("before"), limit = call.intParameter("limit") ?: DEFAULT_VERSIONS_PAGE,
            )
            call.respondResult(versions) { list -> list.map { it.info.toDto(it.authorName) } }
        })
        get("/versions/{version}", authenticated { editor ->
            val version = call.pathParameter("version").toIntOrNull() ?: return@authenticated call.respondError(CoreError.NotFound)
            call.respondResult(dashboards.get(editor, call.dashboardId(), version)) { it.toDetails() }
        })
        post("/versions/{version}/restore", authenticated { editor ->
            val version = call.pathParameter("version").toIntOrNull() ?: return@authenticated call.respondError(CoreError.NotFound)
            val restored = dashboards.restoreVersion(editor, call.dashboardId(), version, call.receive<RestoreVersionRequest>().baseVersion)
            call.respondResult(restored) { it.toDetails() }
        })
        put("/versions/{version}/message", authenticated { editor ->
            val version = call.pathParameter("version").toIntOrNull() ?: return@authenticated call.respondError(CoreError.NotFound)
            val described = dashboards.setVersionMessage(editor, call.dashboardId(), version, call.receive<VersionMessageRequest>().message)
            call.respondResult(described) { it.toDto() }
        })
        post("/panels", authenticated { editor ->
            val request = call.receive<AddPanelRequest>()
            val added = dashboards.addPanel(editor, call.dashboardId(), request.baseVersion, request.tabId, request.panel)
            call.respondResult(added, HttpStatusCode.Created) { it.toDetails() }
        })
        get("/yaml", authenticated { editor ->
            dashboards.yaml(editor, call.dashboardId(), call.intParameter("version"))
                .fold({ call.respondText(it, YAML.withCharset(Charsets.UTF_8)) }, { call.respondError(it) })
        })

        post("/query", cancelledWithClient(authenticated { user ->
            val request = call.receive<PanelQueryRequest>()
            val results = panels.runPanels(
                user, call.dashboardId(), request.version, request.panelIds, request.timeRange, request.filterValues,
                request.timezone, request.refresh, request.maxPoints,
            )
            call.respondResult(results) { run ->
                PanelQueryResponse(
                    run.currentVersion, run.from, run.to, run.intervalSeconds,
                    run.outcomes.map { (panelId, outcome) -> outcome.toPanelOutcome(panelId, run.inlinedSql[panelId], run.ownRanges[panelId], panelId in run.timeRangeUsers, run.variables[panelId].orEmpty()) },
                )
            }
        }))
        post("/filter-options", cancelledWithClient(authenticated { user ->
            val request = call.receive<FilterOptionsRequest>()
            val options = panels.filterOptions(
                user, call.dashboardId(), request.version, request.filter, request.timeRange, request.filterValues,
                request.timezone, request.refresh,
            )
            call.respondResult(options) { it.toResponse() }
        }))
    }
}

private fun ApplicationCall.dashboardId() = pathParameter("dashboardId")

private fun ApplicationCall.isYaml() = request.contentType().match(YAML)

/** Null when the parameter is absent or not a number. */
private fun ApplicationCall.intParameter(name: String): Int? = request.queryParameters[name]?.toIntOrNull()

private fun Result<QueryResult, CoreError>.toPanelOutcome(panelId: String, inlined: InlinedSql?, ownRange: PanelRange?, usesTimeRange: Boolean, variables: List<String>) =
    fold({ PanelOutcome(panelId, result = it, inlined = inlined) }, { PanelOutcome(panelId, error = it.toApiError().second, inlined = inlined) })
        .copy(from = ownRange?.from, to = ownRange?.to, intervalSeconds = ownRange?.intervalSeconds, usesTimeRange = usesTimeRange, variables = variables)

private fun FilterOptionsResult.toResponse() =
    outcome.fold({ FilterOptionsResponse(currentVersion, result = it) }, { FilterOptionsResponse(currentVersion, error = it.toApiError().second) })

private fun Folder.toDto() = FolderDto(id, name, createdAt)

internal fun Dashboard.toDto() = DashboardDto(id, folderId, title, currentVersion, createdBy, createdAt, deletedAt, deletedBy, tabs)

private fun VersionInfo.toDto(authorName: String? = null) = VersionDto(version, authorId, authorName, createdAt, source, message, restoredFrom)

private fun VersionedDashboard.toDetails() = DashboardDetails(dashboard.toDto(), version.info.toDto(), version.document, warnings)
