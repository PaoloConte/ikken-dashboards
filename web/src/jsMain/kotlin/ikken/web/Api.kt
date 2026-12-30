package ikken.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ApiErrorDetails
import ikken.shared.ApiErrorResponse
import ikken.shared.ChangePasswordRequest
import ikken.shared.CreatePanelShareRequest
import ikken.shared.PanelShareResponse
import ikken.shared.ConditionDto
import ikken.shared.ConditionStarterDto
import ikken.shared.ConnectionDto
import ikken.shared.DestinationDto
import ikken.shared.IssueDetailsDto
import ikken.shared.IssueDto
import ikken.shared.IssueRowsQueriesResponse
import ikken.shared.IssueState
import ikken.shared.PolicyDto
import ikken.shared.PreviewConditionRequest
import ikken.shared.PreviewConditionResponse
import ikken.shared.SaveConditionRequest
import ikken.shared.SetConditionEnabledRequest
import ikken.shared.SaveDestinationRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionTypeDto
import ikken.shared.ConnectionUsageDto
import ikken.shared.CreateTokenRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.DashboardDetails
import ikken.shared.DashboardDto
import ikken.shared.ErrorKind
import ikken.shared.FilterOptionsRequest
import ikken.shared.FilterOptionsResponse
import ikken.shared.FolderDto
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.MoveDashboardRequest
import ikken.shared.PanelQueryRequest
import ikken.shared.PanelQueryResponse
import ikken.shared.PreviewFilterOptionsRequest
import ikken.shared.PreviewQueryRequest
import ikken.shared.RestoreVersionRequest
import ikken.shared.ValidationReport
import ikken.shared.VersionDto
import ikken.shared.VersionMessageRequest
import ikken.shared.VERSION_HEADER
import ikken.shared.Preferences
import ikken.shared.ResetPasswordRequest
import ikken.shared.SaveConnectionRequest
import ikken.shared.SaveFolderRequest
import ikken.shared.ProductInfo
import ikken.shared.ServerInfo
import ikken.shared.SetupRequest
import ikken.shared.SetupStatus
import ikken.shared.TestConnectionRequest
import ikken.shared.OAuthGrantDto
import ikken.shared.OAuthRedirectResponse
import ikken.shared.OAuthRequestDto
import ikken.shared.TokenDto
import ikken.shared.UpdateUserRequest
import ikken.shared.UserDto
import ikken.shared.AcceptInvitationRequest
import ikken.shared.AddPanelRequest
import ikken.shared.CreateInvitationRequest
import ikken.shared.CreatedInvitationResponse
import ikken.shared.InvitationDto
import ikken.shared.InvitationInfoDto
import ikken.shared.MailSettingsDto
import ikken.shared.MailTestResult
import ikken.shared.SaveMailSettingsRequest
import ikken.shared.SendTestMailRequest
import ikken.shared.AiModelsResponse
import ikken.shared.AiSettingsDto
import ikken.shared.AiTestResult
import ikken.shared.ChatEvent
import ikken.shared.ChatStatus
import ikken.shared.SaveAiSettingsRequest
import ikken.shared.CreateDashboardRequest
import ikken.shared.SaveDashboardRequest
import ikken.shared.ValidateDashboardRequest
import ikken.shared.ExploreCancelRequest
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreQueryResponse
import ikken.shared.ExploreVariablesRequest
import ikken.shared.ExploreVariablesResponse
import ikken.shared.QueryResult
import ikken.shared.SaveSavedQueryRequest
import ikken.shared.SavedQueryDto
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.LogCancelRequest
import ikken.shared.LogAttributeKeysRequest
import ikken.shared.LogAttributeKeysResponse
import ikken.shared.LogFacetValuesRequest
import ikken.shared.LogFacetValuesResponse
import ikken.shared.LogHistogramRequest
import ikken.shared.LogHistogramResponse
import ikken.shared.LogRowKeysRequest
import ikken.shared.LogRowRequest
import ikken.shared.LogRowResponse
import ikken.shared.LogSearchRequest
import ikken.shared.LogSourceOfQueryRequest
import ikken.shared.LogSourceOfQueryResponse
import ikken.shared.LogSearchResponse
import ikken.shared.SaveSourceRequest
import ikken.shared.SourceDto
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.khronos.webgl.Uint8Array
import org.w3c.fetch.Headers
import org.w3c.fetch.RequestInit

sealed interface ApiResult<out T> {
    data class Success<T>(val value: T) : ApiResult<T>

    /**
     * [kind] is an `ErrorKind` of the API; [message] is the untranslated text the server sent with it;
     * [retryAfterSeconds] is the `Retry-After` of a `throttled` answer.
     */
    data class Failure(
        val kind: String,
        val details: ApiErrorDetails? = null,
        val message: String? = null,
        val retryAfterSeconds: Int? = null,
    ) : ApiResult<Nothing>
}

object Api {
    private val json = Json { ignoreUnknownKeys = true }
    private const val YAML = "application/yaml"
    const val VERSIONS_PAGE = 50

    /** Called when an authenticated call answers `401 unauthorized`: the session has ended. */
    var onSessionEnded: () -> Unit = {}

    suspend fun setupStatus(): ApiResult<SetupStatus> = request("GET", "/api/setup", null) { json.decodeFromString(it) }

    suspend fun setup(request: SetupRequest): ApiResult<MeResponse> =
        request("POST", "/api/setup", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun login(request: LoginRequest): ApiResult<MeResponse> =
        request("POST", "/api/auth/login", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun logout(): ApiResult<Unit> = request("POST", "/api/auth/logout", null) { }

    suspend fun me(): ApiResult<MeResponse> = request("GET", "/api/me", null) { json.decodeFromString(it) }

    suspend fun changePassword(request: ChangePasswordRequest): ApiResult<Unit> =
        request("POST", "/api/me/password", json.encodeToString(request)) { }

    suspend fun updatePreferences(preferences: Preferences): ApiResult<MeResponse> =
        request("PUT", "/api/me/preferences", json.encodeToString(preferences)) { json.decodeFromString(it) }

    suspend fun tokens(): ApiResult<List<TokenDto>> = request("GET", "/api/me/tokens", null) { json.decodeFromString(it) }

    suspend fun createToken(request: CreateTokenRequest): ApiResult<CreatedTokenResponse> =
        request("POST", "/api/me/tokens", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun revokeToken(id: String): ApiResult<Unit> = request("DELETE", "/api/me/tokens/$id", null) { }

    /** Connected apps (OAuth, milestone M12); `not_found` on a server without an `https` public URL. */
    suspend fun oauthGrants(): ApiResult<List<OAuthGrantDto>> = request("GET", "/api/me/oauth-grants", null) { json.decodeFromString(it) }

    suspend fun revokeOAuthGrant(id: String): ApiResult<Unit> = request("DELETE", "/api/me/oauth-grants/$id", null) { }

    suspend fun oauthRequest(id: String): ApiResult<OAuthRequestDto> = request("GET", "/api/oauth/requests/$id", null) { json.decodeFromString(it) }

    /** Answers the request for good; the result is where the browser goes next. */
    suspend fun answerOAuthRequest(id: String, allow: Boolean): ApiResult<OAuthRedirectResponse> =
        request("POST", "/api/oauth/requests/$id/${if (allow) "approve" else "deny"}", null) { json.decodeFromString(it) }

    suspend fun users(): ApiResult<List<UserDto>> = request("GET", "/api/users", null) { json.decodeFromString(it) }

    suspend fun createUser(request: CreateUserRequest): ApiResult<UserDto> =
        request("POST", "/api/users", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun updateUser(id: String, request: UpdateUserRequest): ApiResult<UserDto> =
        request("PUT", "/api/users/$id", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun resetPassword(userId: String, request: ResetPasswordRequest): ApiResult<Unit> =
        request("POST", "/api/users/$userId/password", json.encodeToString(request)) { }

    suspend fun userTokens(userId: String): ApiResult<List<TokenDto>> =
        request("GET", "/api/users/$userId/tokens", null) { json.decodeFromString(it) }

    suspend fun revokeUserToken(userId: String, tokenId: String): ApiResult<Unit> =
        request("DELETE", "/api/users/$userId/tokens/$tokenId", null) { }

    suspend fun userOAuthGrants(userId: String): ApiResult<List<OAuthGrantDto>> =
        request("GET", "/api/users/$userId/oauth-grants", null) { json.decodeFromString(it) }

    suspend fun revokeUserOAuthGrant(userId: String, grantId: String): ApiResult<Unit> =
        request("DELETE", "/api/users/$userId/oauth-grants/$grantId", null) { }

    suspend fun logoutEverywhere(userId: String): ApiResult<Unit> =
        request("POST", "/api/users/$userId/logout-everywhere", null) { }

    suspend fun connections(): ApiResult<List<ConnectionDto>> = request("GET", "/api/connections", null) { json.decodeFromString(it) }

    suspend fun connectionTypes(): ApiResult<List<ConnectionTypeDto>> =
        request("GET", "/api/connections/types", null) { json.decodeFromString(it) }

    /** Creates the connection, or updates the one with [id]. */
    suspend fun saveConnection(id: String?, request: SaveConnectionRequest): ApiResult<ConnectionDto> =
        request(if (id == null) "POST" else "PUT", "/api/connections" + id?.let { "/$it" }.orEmpty(), json.encodeToString(request)) {
            json.decodeFromString(it)
        }

    /** The dashboards and saved queries that name the connection today: what a changed slug would leave behind. */
    suspend fun connectionUsage(id: String): ApiResult<ConnectionUsageDto> =
        request("GET", "/api/connections/$id/usage", null) { json.decodeFromString(it) }

    suspend fun testConnection(request: TestConnectionRequest): ApiResult<ConnectionReport> =
        request("POST", "/api/connections/test", json.encodeToString(request)) { json.decodeFromString(it) }

    /** Without [confirm], a connection that dashboards use is not deleted: the `conflict` lists them in its details. */
    suspend fun deleteConnection(id: String, confirm: Boolean): ApiResult<Unit> =
        request("DELETE", "/api/connections/$id?confirm=$confirm", null) { }

    suspend fun info(): ApiResult<ServerInfo> = request("GET", "/api/info", null) { json.decodeFromString(it) }

    /** The part of `/api/info` anyone may read, with or without a session. */
    suspend fun productInfo(): ApiResult<ProductInfo> = request("GET", "/api/info", null) { json.decodeFromString(it) }

    suspend fun folders(): ApiResult<List<FolderDto>> = request("GET", "/api/folders", null) { json.decodeFromString(it) }

    /** Creates the folder, or renames the one with [id]. */
    suspend fun saveFolder(id: String?, name: String): ApiResult<FolderDto> =
        request(if (id == null) "POST" else "PATCH", "/api/folders" + id?.let { "/$it" }.orEmpty(), json.encodeToString(SaveFolderRequest(name))) {
            json.decodeFromString(it)
        }

    suspend fun deleteFolder(id: String): ApiResult<Unit> = request("DELETE", "/api/folders/$id", null) { }

    suspend fun dashboards(deleted: Boolean = false): ApiResult<List<DashboardDto>> =
        request("GET", "/api/dashboards?deleted=$deleted", null) { json.decodeFromString(it) }

    suspend fun recentDashboards(): ApiResult<List<DashboardDto>> =
        request("GET", "/api/dashboards/recent", null) { json.decodeFromString(it) }

    suspend fun favoriteDashboards(): ApiResult<List<DashboardDto>> =
        request("GET", "/api/dashboards/favorites", null) { json.decodeFromString(it) }

    suspend fun setFavoriteDashboard(id: String, favorite: Boolean): ApiResult<Unit> =
        request(if (favorite) "PUT" else "DELETE", "/api/dashboards/$id/favorite", null) { }

    suspend fun dashboard(id: String): ApiResult<DashboardDetails> =
        request("GET", "/api/dashboards/$id", null) { json.decodeFromString(it) }

    suspend fun moveDashboard(id: String, folderId: String?): ApiResult<DashboardDto> =
        request("PATCH", "/api/dashboards/$id", json.encodeToString(MoveDashboardRequest(folderId))) { json.decodeFromString(it) }

    suspend fun deleteDashboard(id: String): ApiResult<Unit> = request("DELETE", "/api/dashboards/$id", null) { }

    suspend fun purgeDashboard(id: String): ApiResult<Unit> = request("DELETE", "/api/dashboards/$id/purge", null) { }

    suspend fun restoreDashboard(id: String): ApiResult<DashboardDto> =
        request("POST", "/api/dashboards/$id/restore", null) { json.decodeFromString(it) }

    suspend fun runPanels(dashboardId: String, query: PanelQueryRequest): ApiResult<PanelQueryResponse> =
        request("POST", "/api/dashboards/$dashboardId/query", json.encodeToString(query)) { json.decodeFromString(it) }

    /** ADR 0034: one new link to a picture of the panel at each call. */
    suspend fun sharePanel(dashboardId: String, panelId: String, share: CreatePanelShareRequest): ApiResult<PanelShareResponse> =
        request("POST", "/api/dashboards/$dashboardId/panels/$panelId/shares", json.encodeToString(share)) { json.decodeFromString(it) }

    suspend fun filterOptions(dashboardId: String, query: FilterOptionsRequest): ApiResult<FilterOptionsResponse> =
        request("POST", "/api/dashboards/$dashboardId/filter-options", json.encodeToString(query)) { json.decodeFromString(it) }

    suspend fun previewPanels(query: PreviewQueryRequest): ApiResult<PanelQueryResponse> =
        request("POST", "/api/dashboards/preview/query", json.encodeToString(query)) { json.decodeFromString(it) }

    suspend fun previewFilterOptions(query: PreviewFilterOptionsRequest): ApiResult<FilterOptionsResponse> =
        request("POST", "/api/dashboards/preview/filter-options", json.encodeToString(query)) { json.decodeFromString(it) }

    suspend fun dashboardVersion(id: String, version: Int): ApiResult<DashboardDetails> =
        request("GET", "/api/dashboards/$id/versions/$version", null) { json.decodeFromString(it) }

    /** One page of [VERSIONS_PAGE], newest first, below [before] when given; versions pruned by the retention are not listed. */
    suspend fun versions(id: String, before: Int?): ApiResult<List<VersionDto>> =
        request("GET", "/api/dashboards/$id/versions?limit=$VERSIONS_PAGE" + before?.let { "&before=$it" }.orEmpty(), null) { json.decodeFromString(it) }

    suspend fun restoreVersion(id: String, version: Int, baseVersion: Int): ApiResult<DashboardDetails> =
        request("POST", "/api/dashboards/$id/versions/$version/restore", json.encodeToString(RestoreVersionRequest(baseVersion))) { json.decodeFromString(it) }

    /** A blank [message] takes the description away. */
    suspend fun setVersionMessage(id: String, version: Int, message: String): ApiResult<VersionDto> =
        request("PUT", "/api/dashboards/$id/versions/$version/message", json.encodeToString(VersionMessageRequest(message))) { json.decodeFromString(it) }

    suspend fun dashboardYaml(id: String, version: Int?): ApiResult<String> =
        request("GET", "/api/dashboards/$id/yaml" + version?.let { "?version=$it" }.orEmpty(), null) { it }

    suspend fun validateYaml(yaml: String): ApiResult<ValidationReport> =
        request("POST", "/api/dashboards/validate", yaml, YAML) { json.decodeFromString(it) }

    /** The same check for an unsaved JSON [document]: what the visual editor's draft is validated with. */
    suspend fun validateDocument(document: JsonElement): ApiResult<ValidationReport> =
        request("POST", "/api/dashboards/validate", json.encodeToString(ValidateDashboardRequest(document))) { json.decodeFromString(it) }

    /** Creates the dashboard from [yaml], or saves it as a new version of [id] based on [baseVersion]. */
    /** [folderId] is where a new dashboard goes; a save of an existing one does not move it. */
    suspend fun saveYaml(id: String?, baseVersion: Int?, yaml: String, message: String, folderId: String?): ApiResult<DashboardDetails> {
        val query = listOfNotNull(
            baseVersion?.let { "base_version=$it" },
            message.takeIf { it.isNotBlank() }?.let { "message=${encodeUriComponent(it)}" },
            folderId.takeIf { id == null }?.let { "folder_id=${encodeUriComponent(it)}" },
        )
        return request(if (id == null) "POST" else "PUT", "/api/dashboards" + id?.let { "/$it" }.orEmpty() + "?" + query.joinToString("&"), yaml, YAML) {
            json.decodeFromString(it)
        }
    }

    suspend fun schemas(connectionId: String): ApiResult<List<SchemaInfo>> =
        request("GET", "/api/connections/$connectionId/schemas", null) { json.decodeFromString(it) }

    suspend fun tables(connectionId: String, schema: String): ApiResult<List<TableInfo>> =
        request("GET", "/api/connections/$connectionId/schemas/${encodeUriComponent(schema)}/tables", null) { json.decodeFromString(it) }

    suspend fun tableDetails(connectionId: String, schema: String, table: String): ApiResult<TableDetails> =
        request("GET", "/api/connections/$connectionId/schemas/${encodeUriComponent(schema)}/tables/${encodeUriComponent(table)}", null) {
            json.decodeFromString(it)
        }

    suspend fun exploreQuery(query: ExploreQueryRequest): ApiResult<ExploreQueryResponse> =
        request("POST", "/api/explore/query", json.encodeToString(query)) { json.decodeFromString(it) }

    /** Ends the caller's run that was sent with this `run_id`, if it is still on its way. */
    suspend fun cancelExploreQuery(runId: String): ApiResult<Unit> =
        request("POST", "/api/explore/cancel", json.encodeToString(ExploreCancelRequest(runId))) { }

    /** The `{{…}}` placeholders of [query] as the server lexes them, built-ins included. */
    suspend fun exploreVariables(query: ExploreVariablesRequest): ApiResult<ExploreVariablesResponse> =
        request("POST", "/api/explore/variables", json.encodeToString(query)) { json.decodeFromString(it) }

    suspend fun savedQueries(): ApiResult<List<SavedQueryDto>> = request("GET", "/api/saved-queries", null) { json.decodeFromString(it) }

    suspend fun savedQuery(id: String): ApiResult<SavedQueryDto> = request("GET", "/api/saved-queries/$id", null) { json.decodeFromString(it) }

    /** Creates the saved query, or replaces the one with [id]. */
    suspend fun saveSavedQuery(id: String?, query: SaveSavedQueryRequest): ApiResult<SavedQueryDto> =
        request(if (id == null) "POST" else "PUT", "/api/saved-queries" + id?.let { "/$it" }.orEmpty(), json.encodeToString(query)) {
            json.decodeFromString(it)
        }

    suspend fun deleteSavedQuery(id: String): ApiResult<Unit> = request("DELETE", "/api/saved-queries/$id", null) { }

    // Alerts (contract 09 §6).
    /** Admins get every field; editors the names only, to choose from in a policy. */
    suspend fun alertDestinations(): ApiResult<List<DestinationDto>> = request("GET", "/api/alerts/destinations", null) { json.decodeFromString(it) }

    /** Without [confirm], removing options that policies chose answers `conflict` naming them in `alert_policies`. */
    suspend fun saveAlertDestination(id: String?, request: SaveDestinationRequest, confirm: Boolean): ApiResult<DestinationDto> =
        request(
            if (id == null) "POST" else "PUT",
            "/api/alerts/destinations" + id?.let { "/$it" }.orEmpty() + if (confirm) "?confirm=true" else "",
            json.encodeToString(request),
        ) {
            json.decodeFromString(it)
        }

    /** Without [confirm], a destination that policies send to answers `conflict` naming them in `alert_policies`. */
    suspend fun deleteAlertDestination(id: String, confirm: Boolean): ApiResult<Unit> =
        request("DELETE", "/api/alerts/destinations/$id" + if (confirm) "?confirm=true" else "", null) { }

    suspend fun testAlertDestination(id: String): ApiResult<Unit> = request("POST", "/api/alerts/destinations/$id/test", null) { }

    suspend fun alertPolicies(): ApiResult<List<PolicyDto>> = request("GET", "/api/alerts/policies", null) { json.decodeFromString(it) }

    suspend fun alertPolicy(id: String): ApiResult<PolicyDto> = request("GET", "/api/alerts/policies/$id", null) { json.decodeFromString(it) }

    suspend fun saveAlertPolicy(id: String?, request: SavePolicyRequest): ApiResult<PolicyDto> =
        request(if (id == null) "POST" else "PUT", "/api/alerts/policies" + id?.let { "/$it" }.orEmpty(), json.encodeToString(request)) {
            json.decodeFromString(it)
        }

    suspend fun deleteAlertPolicy(id: String): ApiResult<Unit> = request("DELETE", "/api/alerts/policies/$id", null) { }

    /** Every condition, by name. */
    suspend fun alertConditions(): ApiResult<List<ConditionDto>> = request("GET", "/api/alerts/conditions", null) { json.decodeFromString(it) }

    suspend fun alertCondition(id: String): ApiResult<ConditionDto> = request("GET", "/api/alerts/conditions/$id", null) { json.decodeFromString(it) }

    suspend fun saveAlertCondition(id: String?, request: SaveConditionRequest): ApiResult<ConditionDto> =
        request(if (id == null) "POST" else "PUT", "/api/alerts/conditions" + id?.let { "/$it" }.orEmpty(), json.encodeToString(request)) {
            json.decodeFromString(it)
        }

    suspend fun setAlertConditionEnabled(id: String, enabled: Boolean): ApiResult<ConditionDto> =
        request("PUT", "/api/alerts/conditions/$id/enabled", json.encodeToString(SetConditionEnabledRequest(enabled))) { json.decodeFromString(it) }

    suspend fun deleteAlertCondition(id: String): ApiResult<Unit> = request("DELETE", "/api/alerts/conditions/$id", null) { }

    suspend fun previewAlertCondition(request: PreviewConditionRequest): ApiResult<PreviewConditionResponse> =
        request("POST", "/api/alerts/conditions/preview", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun alertConditionStarter(connection: String): ApiResult<ConditionStarterDto> =
        request("GET", "/api/alerts/conditions/starter?connection=${encodeUriComponent(connection)}", null) { json.decodeFromString(it) }

    /** Newest first; null filters are left out. */
    suspend fun alertIssues(state: IssueState?): ApiResult<List<IssueDto>> =
        request("GET", "/api/alerts/issues" + state?.let { "?state=${it.name.lowercase()}" }.orEmpty(), null) { json.decodeFromString(it) }

    suspend fun alertIssue(id: String): ApiResult<IssueDetailsDto> = request("GET", "/api/alerts/issues/$id", null) { json.decodeFromString(it) }

    /** *Show logs* on the issue page (ADR 0031): editors and admins only. */
    suspend fun alertIssueRowsQueries(id: String): ApiResult<IssueRowsQueriesResponse> =
        request("GET", "/api/alerts/issues/$id/rows-queries", null) { json.decodeFromString(it) }

    suspend fun closeAlertIssue(id: String): ApiResult<IssueDto> = request("POST", "/api/alerts/issues/$id/close", null) { json.decodeFromString(it) }

    suspend fun sources(): ApiResult<List<SourceDto>> = request("GET", "/api/sources", null) { json.decodeFromString(it) }

    /** Creates the source, or updates the one with [id]. */
    suspend fun saveSource(id: String?, source: SaveSourceRequest): ApiResult<SourceDto> =
        request(if (id == null) "POST" else "PUT", "/api/sources" + id?.let { "/$it" }.orEmpty(), json.encodeToString(source)) {
            json.decodeFromString(it)
        }

    suspend fun deleteSource(id: String): ApiResult<Unit> = request("DELETE", "/api/sources/$id", null) { }

    /** The columns of a source's table: the only introspection a viewer reaches (ADR 0025). */
    suspend fun sourceColumns(id: String): ApiResult<TableDetails> =
        request("GET", "/api/sources/$id/columns", null) { json.decodeFromString(it) }

    /** The columns the logs page offers values of (contract 08 §3c), the automatic ones resolved by the server. */
    suspend fun sourceFacets(id: String): ApiResult<List<String>> =
        request("GET", "/api/sources/$id/facets", null) { json.decodeFromString(it) }

    suspend fun logAttributeKeys(request: LogAttributeKeysRequest): ApiResult<LogAttributeKeysResponse> =
        request("POST", "/api/logs/attribute-keys", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun logFacetValues(request: LogFacetValuesRequest): ApiResult<LogFacetValuesResponse> =
        request("POST", "/api/logs/facet-values", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun searchLogs(search: LogSearchRequest): ApiResult<LogSearchResponse> =
        request("POST", "/api/logs/search", json.encodeToString(search)) { json.decodeFromString(it) }

    suspend fun logHistogram(request: LogHistogramRequest): ApiResult<LogHistogramResponse> =
        request("POST", "/api/logs/histogram", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun logRow(request: LogRowRequest): ApiResult<LogRowResponse> =
        request("POST", "/api/logs/row", json.encodeToString(request)) { json.decodeFromString(it) }

    /** Which key columns a result lacks to read one of its rows whole from the source it names (contract 08 §3e). */
    suspend fun logRowKeys(request: LogRowKeysRequest): ApiResult<LogSourceOfQueryResponse> =
        request("POST", "/api/logs/row-keys", json.encodeToString(request)) { json.decodeFromString(it) }

    /** Which log source gave the rows of an Explore result, so one of them can be opened whole (contract 08 §3e). */
    suspend fun exploreLogSource(request: LogSourceOfQueryRequest): ApiResult<LogSourceOfQueryResponse> =
        request("POST", "/api/explore/log-source", json.encodeToString(request)) { json.decodeFromString(it) }

    /** Ends the caller's search that was sent with this `run_id`, if it is still on its way. */
    suspend fun cancelLogSearch(runId: String): ApiResult<Unit> =
        request("POST", "/api/logs/cancel", json.encodeToString(LogCancelRequest(runId))) { }

    suspend fun addPanel(dashboardId: String, panel: AddPanelRequest): ApiResult<DashboardDetails> =
        request("POST", "/api/dashboards/$dashboardId/panels", json.encodeToString(panel)) { json.decodeFromString(it) }

    /** Saves the JSON [request] document as a new version of [id]: what the chat's draft is saved with. */
    /** Makes a dashboard from a typed document, as the visual editor saves one (`api`, not `yaml_editor`). */
    suspend fun createDashboard(request: CreateDashboardRequest): ApiResult<DashboardDetails> =
        request("POST", "/api/dashboards", json.encodeToString(request)) { json.decodeFromString(it) }

    suspend fun saveDashboard(id: String, request: SaveDashboardRequest): ApiResult<DashboardDetails> =
        request("PUT", "/api/dashboards/$id", json.encodeToString(request)) { json.decodeFromString(it) }

    /** The YAML of the unsaved [document], which must be valid like a save. */
    suspend fun documentYaml(document: JsonElement): ApiResult<String> =
        request("POST", "/api/dashboards/yaml", json.encodeToString(ValidateDashboardRequest(document))) { it }

    suspend fun aiSettings(): ApiResult<AiSettingsDto> = request("GET", "/api/admin/ai", null) { json.decodeFromString(it) }

    suspend fun saveAiSettings(settings: SaveAiSettingsRequest): ApiResult<AiSettingsDto> =
        request("PUT", "/api/admin/ai", json.encodeToString(settings)) { json.decodeFromString(it) }

    /** The models of the saved provider; `ai_provider_error` carries the provider's message. */
    /** The models of the provider in [form], saved or not. */
    suspend fun aiModels(form: SaveAiSettingsRequest): ApiResult<AiModelsResponse> =
        request("POST", "/api/admin/ai/models", json.encodeToString(form)) { json.decodeFromString(it) }

    /** One tiny request with the saved settings. */
    suspend fun testAi(form: SaveAiSettingsRequest): ApiResult<AiTestResult> =
        request("POST", "/api/admin/ai/test", json.encodeToString(form)) { json.decodeFromString(it) }

    suspend fun mailSettings(): ApiResult<MailSettingsDto> = request("GET", "/api/admin/email", null) { json.decodeFromString(it) }

    suspend fun saveMailSettings(settings: SaveMailSettingsRequest): ApiResult<MailSettingsDto> =
        request("PUT", "/api/admin/email", json.encodeToString(settings)) { json.decodeFromString(it) }

    /** Sends a test email with what the form holds, saved or not; a refusal of the mail server is in the result. */
    suspend fun testMail(test: SendTestMailRequest): ApiResult<MailTestResult> =
        request("POST", "/api/admin/email/test", json.encodeToString(test)) { json.decodeFromString(it) }

    suspend fun invitations(): ApiResult<List<InvitationDto>> = request("GET", "/api/invitations", null) { json.decodeFromString(it) }

    suspend fun invite(invitation: CreateInvitationRequest): ApiResult<CreatedInvitationResponse> =
        request("POST", "/api/invitations", json.encodeToString(invitation)) { json.decodeFromString(it) }

    /** A new link and new 48 hours; the old link stops working. */
    suspend fun renewInvitation(id: String): ApiResult<CreatedInvitationResponse> =
        request("POST", "/api/invitations/$id/renew", null) { json.decodeFromString(it) }

    suspend fun deleteInvitation(id: String): ApiResult<Unit> = request("DELETE", "/api/invitations/$id", null) { }

    /** Without a session: the invitation of the link [token]. */
    suspend fun invitationInfo(token: String): ApiResult<InvitationInfoDto> =
        request("GET", "/api/invitations/accept/${encodeUriComponent(token)}", null) { json.decodeFromString(it) }

    /** Creates the invited user with [password]; the answer is that of a login. */
    suspend fun acceptInvitation(token: String, password: String): ApiResult<MeResponse> =
        request("POST", "/api/invitations/accept/${encodeUriComponent(token)}", json.encodeToString(AcceptInvitationRequest(password))) {
            json.decodeFromString(it)
        }

    suspend fun chatStatus(): ApiResult<ChatStatus> = request("GET", "/api/chat/status", null) { json.decodeFromString(it) }

    /**
     * One turn of the chat (ADR 0021): posts [body] to [path] and hands every event of the `text/event-stream` answer
     * to [onEvent] as it arrives. A refusal before the stream is a [ApiResult.Failure] like that of any other call; so
     * is a connection that breaks. A call whose coroutine is cancelled aborts its HTTP request, which ends the turn.
     */
    suspend fun chat(path: String, body: String, onEvent: (ChatEvent) -> Unit): ApiResult<Unit> {
        val abort: dynamic = js("new AbortController()")
        return try {
            val headers = Headers().apply {
                append("X-Ikken-Request", "1")
                append("Content-Type", "application/json")
            }
            val init = RequestInit(method = "POST", headers = headers, body = body)
            init.asDynamic().signal = abort.signal
            val response = window.fetch(path, init).await()
            if (!response.ok) {
                val error = json.decodeFromString<ApiErrorResponse>(response.text().await()).error
                if (error.kind == ErrorKind.UNAUTHORIZED) onSessionEnded()
                return ApiResult.Failure(error.kind, error.details, error.message)
            }
            val reader: dynamic = response.asDynamic().body.getReader()
            val decoder: dynamic = js("new TextDecoder()")
            val options: dynamic = js("({ stream: true })")
            val frames = SseFrames { name, data -> ChatEvent.decode(name, data)?.let(onEvent) }
            while (true) {
                val chunk: dynamic = (reader.read() as kotlin.js.Promise<dynamic>).await()
                if (chunk.done as Boolean) break
                frames.feed(decoder.decode(chunk.value as Uint8Array, options) as String)
            }
            ApiResult.Success(Unit)
        } catch (e: CancellationException) {
            abort.abort()
            throw e
        } catch (e: Throwable) {
            // The request or its stream broke: a restarted server, a proxy, the network. Not an error of the server.
            console.error(e)
            ApiResult.Failure(CHAT_CONNECTION_LOST)
        }
    }

    /** A call whose coroutine is cancelled aborts its HTTP request. */
    private suspend fun <T> request(method: String, path: String, body: String?, contentType: String = "application/json", decode: (String) -> T): ApiResult<T> {
        val abort: dynamic = js("new AbortController()")
        return try {
            val headers = Headers().apply {
                append("X-Ikken-Request", "1")
                if (body != null) append("Content-Type", contentType)
            }
            val init = RequestInit(method = method, headers = headers, body = body)
            init.asDynamic().signal = abort.signal
            val response = window.fetch(path, init).await()
            ServerUpdate.check(response.headers.get(VERSION_HEADER))
            val text = response.text().await()
            if (response.ok) {
                ApiResult.Success(decode(text))
            } else {
                val error = json.decodeFromString<ApiErrorResponse>(text).error
                if (error.kind == ErrorKind.UNAUTHORIZED) onSessionEnded()
                ApiResult.Failure(error.kind, error.details, error.message, response.headers.get("Retry-After")?.toIntOrNull())
            }
        } catch (e: CancellationException) {
            abort.abort()
            throw e
        } catch (e: Throwable) {
            // Network failure or a body that is not ours (e.g. a proxy error page).
            console.error(e)
            ApiResult.Failure(ErrorKind.INTERNAL)
        }
    }
}

/**
 * Whether the server now runs another release than the one this page was built from (contract 07 §2): every API
 * answer names its release, so the page learns of an update at its next request, and offers a reload.
 */
object ServerUpdate {
    var available by mutableStateOf(false)
        private set

    /** [version] is the header of an answer; a server too old to send one says nothing. */
    fun check(version: String?) {
        if (version != null && version != BUNDLE_VERSION) available = true
    }
}

fun encodeUriComponent(text: String): String = js("encodeURIComponent")(text) as String

/**
 * Splits a `text/event-stream` into frames, whatever the chunks it arrives in: `event:` and `data:` lines, a blank
 * line ends a frame, lines that start with `:` are comments (keep-alives). [onFrame] gets the event name and its data.
 */
class SseFrames(private val onFrame: (name: String, data: String) -> Unit) {
    private var pending = ""
    private var name = ""
    private val data = mutableListOf<String>()

    fun feed(text: String) {
        pending += text
        while (true) {
            val end = pending.indexOf('\n')
            if (end < 0) return
            line(pending.substring(0, end).removeSuffix("\r"))
            pending = pending.substring(end + 1)
        }
    }

    private fun line(line: String) {
        when {
            line.isEmpty() -> {
                if (name.isNotEmpty() || data.isNotEmpty()) onFrame(name, data.joinToString("\n"))
                name = ""
                data.clear()
            }
            line.startsWith(":") -> {}
            line.startsWith("event:") -> name = line.removePrefix("event:").trim()
            line.startsWith("data:") -> data += line.removePrefix("data:").removePrefix(" ")
        }
    }
}
