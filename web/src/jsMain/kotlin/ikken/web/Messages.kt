package ikken.web

import androidx.compose.runtime.staticCompositionLocalOf
import ikken.shared.AiProvider
import ikken.shared.Align
import ikken.shared.ChatErrorKind
import ikken.shared.ConnectionDto
import ikken.shared.ErrorKind
import ikken.shared.FilterPosition
import ikken.shared.FieldErrorCode
import ikken.shared.FormatKind
import ikken.shared.Language
import ikken.shared.LogSuggestionKind
import ikken.shared.MIN_PASSWORD_LENGTH
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.Role
import ikken.shared.Theme
import ikken.shared.QueryKind
import ikken.shared.TlsVerify
import ikken.shared.VersionSource
import ikken.web.alerts.AlertTexts
import ikken.web.alerts.EnglishAlertTexts
import ikken.web.alerts.ItalianAlertTexts
import ikken.web.chat.ToolStatus
import kotlinx.browser.window

/** Message catalog: every string shown by the UI comes from here (contract 07 §7). */
/** Not a kind of the server: the browser lost the connection while an answer was being streamed. */
const val CHAT_CONNECTION_LOST = "connection_lost"

interface Messages {
    /** BCP 47 tag, for the `lang` attribute and `Intl`. */
    val languageTag: String

    /** The alert pages (contract 09 §8). */
    val alerts: AlertTexts

    // Setup and login
    val setupTitle: String
    val setupIntro: String
    val setupAlreadyCompleted: String
    val createAdmin: String
    val loginTitle: String
    val logIn: String
    fun logInWith(provider: String): String

    /** Why the identity provider's login opened no session; [code] is the server's (contract 06 §1b). */
    fun ssoError(code: String): String
    val sessionExpiredTitle: String
    val sessionExpiredText: String
    val sessionExpiredLogIn: String
    val sessionExpiredFailed: String
    val passwordOptionalHint: String
    val ssoLinked: String
    val logOut: String
    val email: String
    val displayName: String
    val password: String
    val passwordHint: String

    // Common
    val loading: String
    val cancel: String
    val close: String
    val done: String
    val retry: String
    val copy: String
    val copied: String
    val never: String
    val notFoundTitle: String
    val notFoundText: String
    val backToDashboards: String

    // App shell
    val mainNavigation: String
    val openNavigation: String
    val collapseSidebar: String
    val expandSidebar: String
    val dashboards: String
    val dashboardsIntro: String
    val noDashboardsTitle: String
    val explore: String
    val admin: String
    val users: String
    val connections: String

    // Preferences
    val preferences: String
    val preferencesIntro: String
    val preferencesSaved: String
    val appearance: String
    val appearanceIntro: String
    val theme: String
    val languageAndRegion: String
    val languageAndRegionIntro: String
    val language: String
    val timezone: String
    val timezoneHint: String
    fun browserDefault(value: String): String

    // Change password
    val changePassword: String
    val changePasswordIntro: String
    val currentPassword: String
    val newPassword: String
    val passwordChanged: String

    // API tokens
    val apiTokens: String
    val apiTokensIntro: String
    val newToken: String
    val noTokensTitle: String
    val noTokensText: String
    val tokenName: String
    val tokenNameHint: String
    val tokenPrefix: String
    val created: String
    val lastUsed: String
    val expires: String
    val expired: String
    val expiryDate: String
    val expiryDateHint: String
    val createToken: String
    val tokenCreatedTitle: String
    val tokenShownOnce: String
    val mcpConnectTitle: String
    val mcpConnectIntro: String
    val mcpEndpoint: String
    val mcpClaudeCode: String
    val mcpJsonConfig: String
    val mcpTokenPlaceholder: String
    val revoke: String
    val tokenRevoked: String
    fun revokeTokenTitle(name: String): String
    val revokeTokenText: String

    // Users
    val usersIntro: String
    val newUser: String
    val createUser: String
    val userCreated: String
    val role: String
    val roleHint: String
    val status: String
    val active: String
    val disabled: String
    val you: String
    val actions: String
    val edit: String
    val save: String
    val changesSaved: String
    fun editTitle(name: String): String
    val accountEnabled: String
    val accountEnabledHint: String
    val emailTaken: String
    val lastAdmin: String
    val resetPassword: String
    fun resetPasswordTitle(name: String): String
    val resetPasswordText: String
    val passwordReset: String
    fun userTokensTitle(name: String): String
    val noUserTokens: String

    // OAuth (milestone M12)
    fun oauthConsentTitle(client: String): String
    fun oauthConsentIntro(user: String): String
    fun oauthClientHost(host: String): String
    fun oauthRedirectHost(host: String): String
    val oauthLoopbackWarning: String
    val oauthViewerCannotAllow: String
    val oauthAllow: String
    val oauthDeny: String
    val oauthRequestGoneTitle: String
    val oauthRequestGoneText: String
    val connectedApps: String
    val connectedAppsIntro: String
    val noConnectedApps: String
    val connectedApp: String
    val connectedAppHost: String
    val revokeAppText: String
    val appRevoked: String
    val logOutEverywhere: String
    fun logOutEverywhereTitle(name: String): String
    val logOutEverywhereText: String
    val loggedOutEverywhere: String

    // Connections
    val connectionsIntro: String
    val newConnection: String
    val noConnectionsTitle: String
    val noConnectionsText: String
    val general: String
    val connectionName: String
    val connectionNameHint: String
    val connectionSlug: String
    val connectionSlugHint: String
    val connectionSlugKeptHint: String
    fun connectionSlugChanged(old: String, dashboards: Int, savedQueries: Int, sources: Int, conditions: Int): String
    fun alertConditionsOf(names: List<String>): String
    val connectionType: String
    val server: String
    val host: String
    val port: String
    val database: String
    val databaseUser: String
    val databaseUserHint: String
    val keepPasswordHint: String
    val apiKey: String
    val apiKeyHint: String
    val serviceAccountKey: String
    val serviceAccountKeyHint: String
    val encryption: String
    val encryptionIntro: String
    val useTls: String
    val serverCertificate: String
    fun tlsVerify(verify: TlsVerify): String
    val caCertificate: String
    val caCertificateHint: String
    val tlsInsecure: String
    val testConnection: String
    val connectionSuccessful: String
    fun serverVersion(version: String): String
    val connectionSaved: String
    val connectionSavedWithWarnings: String
    val canWrite: String
    val writeCapableTitle: String
    fun writeCapableTitle(connection: String): String
    val writeCapableText: String
    val limitedGuards: String
    val degradedGuardsTitle: String
    fun degradedGuardsTitle(connection: String): String
    val degradedGuardsText: String
    val createConnection: String
    val connectionCreated: String
    val connectionNameTaken: String
    val delete: String
    fun deleteConnectionTitle(name: String): String
    val deleteConnectionText: String
    val connectionDeleted: String

    // Dashboards home
    val noDashboardsViewerText: String
    val noDashboardsEditorText: String
    val searchDashboards: String
    fun noDashboardOrTabMatches(query: String): String
    val recentlyViewed: String
    val favorites: String
    val addToFavorites: String
    val removeFromFavorites: String
    val favorite: String
    val withoutFolder: String
    val noFolder: String
    val emptyFolder: String
    val newFolder: String
    val folderName: String
    val createFolder: String
    val folderCreated: String
    val rename: String
    fun renameFolderTitle(name: String): String
    val folderRenamed: String
    val folderNameTaken: String
    fun deleteFolderTitle(name: String): String
    val deleteFolderText: String
    val folderDeleted: String
    val folderNotEmpty: String
    val trash: String
    val trashIntro: String
    val trashEmptyTitle: String
    val trashEmptyText: String
    val dashboard: String
    val deleted: String
    val restore: String
    val dashboardRestored: String

    // Dashboard page
    val breadcrumb: String
    val description: String
    val tabs: String
    val dashboardActions: String
    val editYaml: String
    val versionHistory: String
    val moveToFolder: String
    val dashboardName: String
    fun renameDashboardTitle(name: String): String
    fun renamedTo(name: String): String
    val dashboardRenamed: String
    val renameConflict: String
    fun moveDashboardTitle(name: String): String
    val folder: String
    val move: String
    val dashboardMoved: String
    fun deleteDashboardTitle(name: String): String
    val deleteDashboardText: String
    val dashboardDeleted: String
    val deletePermanently: String
    fun purgeDashboardTitle(name: String): String
    val purgeDashboardText: String
    val dashboardPurged: String
    val dashboardInTrash: String
    val newerVersionTitle: String
    val newerVersionText: String
    val reload: String
    val appUpdated: String

    // Time range picker
    val timeRange: String
    val relativeRange: String
    val defaultRange: String
    /** "5 minutes"; [unit] is `m`, `h`, `d`, `w` or `M` (contract 02 §1). */
    fun duration(count: Int, unit: Char): String
    /** "Last 5 minutes". */
    fun lastDuration(count: Int, unit: Char): String
    val setCustom: String
    val customRangeTitle: String
    val rangeStart: String
    val rangeEnd: String
    val setEndToNow: String
    val apply: String
    val rangeStartNotBeforeEnd: String
    val recentlyUsed: String
    val noRecentRanges: String
    val changeSettings: String

    // Refresh
    val refreshNow: String
    val refreshPanel: String
    val panelMenu: String
    val viewQuery: String
    val panelQuery: String
    val panelQueryText: String
    val sharePanel: String
    val sharePanelTitle: String
    val shareCapturing: String
    fun shareReady(expires: String): String
    val shareWaitForPanel: String
    val shareCaptureFailed: String
    val shareImageTooLarge: String
    val copyPanelImage: String
    val panelImageCopied: String
    val panelImageCopyFailed: String
    val maximizePanel: String
    val restorePanel: String
    val exploreQuery: String
    val autoRefresh: String
    val refreshOff: String
    val fullWidth: String
    fun refreshEvery(count: Int, unit: Char): String

    // Filter bar
    val filters: String
    val searchOptions: String
    val noOptions: String
    val noMatches: String
    val optionsFailed: String
    val clearSelection: String
    val only: String
    fun onlyOption(label: String): String
    val noneSelected: String
    val notSelected: String
    val allValues: String

    // Panels
    val noData: String
    val noDataText: String
    fun selectFilter(label: String): String
    val selectFilterText: String
    val connectionNotFoundTitle: String
    val connectionNotFoundText: String
    val askEditor: String
    val truncated: String
    fun truncatedHint(rows: String): String
    val ownTimeRangeHint: String
    fun filteredBy(label: String, values: String): String
    fun filterCount(count: Int): String
    fun chartLabel(bars: Boolean, title: String): String
    fun chartSummary(series: List<String>, from: String, to: String): String
    fun donutLabel(title: String): String
    fun donutSummary(slices: List<String>, total: String): String
    val donutTotal: String
    val chartNotDrawable: String
    fun missingColumn(name: String): String
    fun rowRange(first: String, last: String, total: String): String
    val previousPage: String
    val nextPage: String

    // Explore
    val newQuery: String
    val unsavedChanges: String
    val schemaBrowser: String
    val connection: String
    val filterTables: String
    val noTables: String
    val noMatchingTables: String
    val noColumns: String
    fun expand(name: String): String
    val insertName: String
    val sqlEditor: String
    val timeRangeUnused: String
    val timeRangeUnusedHint: String
    val run: String
    val cancelRun: String

    /** The button beside Run on the logs page, and why its one entry is not ready yet. */
    val runOptions: String
    val exploreNeedsRun: String
    /** [shortcut] is `Ctrl+Enter` or `⌘ Enter`. */
    fun notRunYet(shortcut: String): String
    val notRunTitle: String
    val running: String
    val runCancelled: String
    val runFailed: String
    val runDone: String
    val variablesMissing: String
    fun rowCount(count: Int, formatted: String): String
    fun milliseconds(formatted: String): String
    val variables: String
    val variableType: String
    fun variableValue(name: String): String
    val variableList: String
    val variableListHint: String
    val variableColumnHint: String
    val variableValueMissing: String
    fun variableValueInvalid(type: String, list: Boolean): String
    val notSet: String
    val resultView: String
    val tableView: String
    val chartView: String
    val chartType: String
    val chartSettings: String
    val lineChart: String
    val barChart: String
    val donutChart: String
    val sankeyChart: String
    val billboardChart: String
    val gaugeChart: String
    val eventsChart: String
    val valueColumns: String
    val tilesPerRow: String
    val firstRowOnly: String
    val tileCaptions: String
    fun tileCaptionOf(column: String): String
    val thresholds: String
    val warningAt: String
    val criticalAt: String
    val thresholdDirection: String
    val thresholdAbove: String
    val thresholdBelow: String
    val valueSize: String
    val valueSmall: String
    val valueMedium: String
    val valueLarge: String
    val gaugeShape: String
    val gaugeArc: String
    val gaugeCircle: String
    val gaugeBar: String
    val gaugeMin: String
    val gaugeMaxFrom: String
    val gaugeMaxNumber: String
    val gaugeMaxColumn: String
    val gaugeMax: String
    val gaugeColor: String
    val gaugeColorAutomatic: String
    val thresholdWarning: String
    val thresholdCritical: String
    fun tilesCut(shown: Int, total: Int): String
    fun billboardLabel(title: String): String
    fun gaugeLabel(title: String): String
    fun eventsLabel(title: String): String
    fun eventsSummary(lanes: List<String>, events: Int): String
    fun lanesCut(shown: Int, total: Int): String
    fun sankeyLabel(title: String): String
    fun sankeySummary(steps: List<String>): String
    fun nodesCut(shown: Int, total: Int): String
    /** Names a flow in its tooltip: the node it leaves and the one it reaches. */
    fun sankeyFlow(from: String, to: String): String
    /** A flow's [share] of what passes through the [node] it leaves. */
    fun sankeyShareOf(share: String, node: String): String
    /** In the card of an event whose mark stands for [count] events that a click cannot tell apart. */
    fun eventsHere(count: Int): String
    val clickToOpenEvent: String
    /** The row detail over an event of an `events` panel. */
    val eventDetails: String
    /** Names the list of the events one click landed on. */
    val chooseEvent: String
    fun moreEvents(count: Int): String
    val eventTimeColumn: String
    val eventLaneColumn: String
    val eventSource: String
    val eventSourceHint: String
    fun tileText(caption: String, value: String, level: String?): String
    fun gaugeText(caption: String, value: String, min: String, max: String?, level: String?): String
    val sliceColumn: String
    val sliceValueColumn: String
    val sankeySteps: String
    val sankeyStepsHint: String
    val sankeyValueColumn: String
    val xColumn: String
    val yColumns: String
    val seriesColumn: String
    val noSeries: String
    val stacked: String
    val smoothLines: String
    val legend: String
    val legendHidden: String
    /** What a click on a legend entry does (contract 07 §3), shown when it is hovered or focused. */
    val legendClickShowsAlone: String
    fun legendAltClickHidesAlone(apple: Boolean): String
    val legendClickShowsToo: String
    val legendClickHides: String
    val legendClickShowsAll: String
    fun legendPosition(position: String): String
    val result: String
    val chooseColumns: String
    val chooseColumnsText: String
    val runForColumns: String
    val savedQueries: String
    val noSavedQueries: String
    val noSavedQueriesText: String
    val queryHistory: String
    val noQueryHistory: String
    fun noQueryHistoryText(size: Int): String
    val saveAs: String
    val saveQueryTitle: String
    val queryName: String
    val queryNameTaken: String
    val querySaved: String
    fun renameQueryTitle(name: String): String
    val queryRenamed: String
    fun deleteQueryTitle(name: String): String
    val deleteQueryText: String
    val queryDeleted: String
    val savedQueryNotFound: String
    val moreActions: String
    val unsavedLeaveTitle: String
    val unsavedLeaveText: String
    val discardChanges: String
    val addToDashboard: String
    val addToDashboardTitle: String

    /** The menu of the Explore table: the result as CSV (contract 12 §1). */
    val resultMenu: String
    val copyAsCsv: String
    val downloadCsv: String
    val copiedAsCsv: String

    /** Beside a CSV entry when the result was cut by the row limit: the CSV holds only the rows there are. */
    fun csvFirstRows(label: String, rows: String): String

    /** Why the copy is refused: more rows than [rows]. */
    fun csvTooLargeToCopy(rows: String): String
    val panelTitle: String
    val tab: String
    val addPanel: String
    val noDashboardsToAddTo: String
    fun panelAdded(dashboard: String): String
    val openDashboard: String
    val backToDashboard: String
    fun missingFilters(names: String): String
    val missingFiltersText: String
    val dashboardChangedTwice: String
    val tabNoLongerExists: String

    // About
    val about: String
    val aboutTitle: String
    fun version(version: String): String
    val nameOrigin: String

    // Deleting a connection that dashboards use
    val connectionInUseText: String
    fun savedQueriesOf(count: Int, owner: String): String
    val deletedConnection: String
    val deletedConnectionText: String
    val inTrash: String
    val deleteAnyway: String

    // YAML editor
    val newDashboard: String
    /** The YAML a new dashboard starts from: valid, and needing no connection. */
    /** Title of the one tab a new dashboard starts with. */
    val starterTab: String
    val editDeletedTitle: String
    val yaml: String
    val yamlEditor: String
    /** CodeMirror's own words — its find panel and go-to-line prompt — keyed by its English text; empty keeps them. */
    val codeEditorPhrases: Map<String, String>
    val preview: String
    val problems: String
    val checking: String
    fun problemSummary(errors: Int, warnings: Int): String
    val warnings: String
    val changeMessage: String
    val changeMessageHint: String
    fun savedAsVersion(version: Int): String
    val descriptionSaved: String
    val saveDescription: String
    fun saveUndone(version: Int): String
    val undoConflict: String
    val editDescription: String
    fun versionDescriptionTitle(version: Int): String
    val fixProblemsFirst: String
    val saveConflictTitle: String
    fun saveConflictText(version: Int): String
    fun reloadVersion(version: Int): String
    fun saveOverVersion(version: Int): String
    val reloadDiscardsText: String
    val unsavedYamlText: String

    // Version history
    val versions: String
    val versionDetail: String
    fun versionName(version: Int): String
    val currentVersion: String
    fun versionSource(source: VersionSource): String
    fun restoredFrom(version: Int): String
    fun versionsKept(count: Int): String
    val showOlderVersions: String
    val versionShow: String
    val changesFromPrevious: String
    val changesToCurrent: String
    fun versionYaml(version: Int): String
    val noChanges: String
    val nothingBefore: String
    val previousVersionNotKept: String
    val openThisVersion: String
    val restoreVersion: String
    fun restoreVersionTitle(version: Int): String
    fun restoreVersionText(version: Int): String
    fun versionRestored(version: Int): String
    val restoreConflict: String
    fun oldVersionTitle(version: Int): String
    val oldVersionText: String
    val openCurrentVersion: String

    // AI settings and domain knowledge (ADR 0021)
    val ai: String
    val aiIntro: String
    val aiPrivacyTitle: String
    val aiPrivacyText: String
    val aiProviderPanel: String
    val aiProvider: String
    fun aiProviderName(provider: AiProvider): String
    val aiProviderHint: String
    val aiBaseUrl: String
    val aiBaseUrlHint: String
    val aiApiKey: String
    val aiApiKeyStored: String
    val aiApiKeyHint: String
    val aiModel: String
    val aiModelHint: String
    val aiFallbackModel: String
    val aiFallbackModelHint: String
    val aiLoadModels: String
    fun aiModelsLoaded(count: Int): String
    val aiModelsFailed: String
    val aiEnabled: String
    val aiEnabledHint: String
    val aiTest: String
    val aiTestOk: String
    val aiTestFailed: String
    val aiKnowledgePanel: String
    val aiKnowledgeIntro: String
    val aiKnowledge: String
    val connectionKnowledgePanel: String

    // Email settings and invitations (ADR 0023)
    val emailSettings: String
    val emailIntro: String
    val emailServerPanel: String
    val emailProvider: String
    val emailProviderHint: String
    fun mailProviderName(provider: MailProvider): String
    val emailSecurity: String
    fun mailSecurityName(security: MailSecurity): String
    val emailUsername: String
    val emailUsernameHint: String
    val emailPasswordHint: String
    val emailPasswordStored: String
    val emailFromAddress: String
    val emailFromAddressHint: String
    val emailFromName: String
    val emailFromNameHint: String
    val emailTestRecipient: String
    val emailTestHint: String
    val emailSendTest: String
    val emailTestOk: String
    val emailTestFailed: String
    val emailEnabled: String
    val emailEnabledHint: String
    val inviteUser: String
    val inviteUserText: String
    val sendInvitation: String
    val invitationLanguageHint: String
    val invitations: String
    val invitedBy: String
    val invitationEmail: String
    val invitationEmailSent: String
    val invitationEmailNotSent: String
    val newInvite: String
    fun newInviteTitle(email: String): String
    val newInviteText: String
    fun deleteInvitationTitle(email: String): String
    val deleteInvitationText: String
    val invitationDeleted: String
    val invitationCreatedTitle: String
    fun invitationSentTo(email: String): String
    val invitationEmailFailed: String
    val invitationEmailNotConfigured: String
    val invitationLink: String
    val invitationLinkNote: String
    val invitationTitle: String
    fun invitedAs(name: String, email: String): String
    fun invitedAsWithProvider(name: String, email: String, provider: String): String
    val repeatPassword: String
    val passwordsDoNotMatch: String
    val invitationSubmit: String
    val invitationUnusableTitle: String
    val invitationUnknown: String
    val invitationExpired: String

    /** [seconds] is how long the server asks to wait, when it said so. */
    fun invitationThrottled(seconds: Int?): String
    val invitationEmailTaken: String
    fun invitationActiveSession(name: String, email: String): String
    val invitationContinue: String
    val connectionKnowledgeIntro: String
    val connectionKnowledge: String
    val queryLimits: String
    fun queryLimitsIntro(maxSeconds: Int, maxRows: String, maxMcpRows: String): String
    fun queryKind(kind: QueryKind): String
    val queryKindColumn: String
    val timeoutSeconds: String
    val rowLimit: String
    val concurrentQueries: String
    fun concurrentQueriesIntro(default: Int, max: Int): String

    // Chat
    val askAi: String
    val editWithAi: String
    val chatIntroViewer: String
    val chatIntroEditor: String
    val chatIntroExplore: String
    val chatConversation: String
    val chatMessage: String
    val chatPlaceholder: String
    val chatSend: String
    val chatStop: String
    val chatNewConversation: String
    val chatYou: String
    val chatAssistant: String
    val chatThinking: String
    val chatToolActivity: String
    fun toolStatus(status: ToolStatus): String
    fun chatUsage(inputTokens: Int, outputTokens: Int): String
    val chatNotStored: String
    val chatContinue: String
    val chatContinueMessage: String
    val chatNewWithQuery: String
    val chatNewWithDraft: String
    val chatOpenAiSettings: String
    val chatUnknownConnection: String

    /** Text for a `ChatErrorKind`; null for a kind that is not one of the chat's own. */
    fun chatError(kind: String, retryAfterSeconds: Long?, isAdmin: Boolean): String?

    // Draft of the chat on the dashboard page
    val draftTitle: String
    val draftText: String
    val discardDraft: String
    val discardDraftTitle: String
    val discardDraftText: String
    val openInYamlEditor: String
    val unsavedDraftText: String
    val reloadDiscardsDraftText: String

    fun role(role: Role): String
    fun theme(theme: Theme): String
    val filtersPosition: String
    val filtersPositionHint: String
    val panelFilterChips: String
    val panelFilterChipsHint: String
    fun filterPosition(position: FilterPosition): String

    /** Text for an API error kind (`ErrorKind`); unknown kinds get the generic text. */
    fun error(kind: String): String

    /** Text for a `FieldErrorCode` with its params; null for a code this catalog does not know. */
    // Visual editor (M14)
    val editingTitle: String
    val editingText: String
    val draftEditsText: String
    val discardEditsText: String
    val unsavedEditsText: String
    val reloadDiscardsEditsText: String
    val editingTools: String
    val addTab: String
    val dashboardSettings: String
    val undo: String
    val redo: String
    fun movePanel(title: String): String
    fun resizePanel(title: String): String
    val positionAndSize: String
    val positionAndSizeTitle: String
    val layoutHint: String
    val layoutX: String
    val layoutY: String
    val layoutW: String
    val layoutH: String
    val wholeNumber: String
    val fieldTitle: String
    val duplicate: String
    val moveToTabChoice: String
    fun movePanelTitle(panel: String): String
    val movePanelTab: String
    val movePanel: String
    val deletePanelTitle: String
    fun deletePanelText(title: String): String
    val tabActions: String
    val editTab: String
    val editTabTitle: String
    val moveTabLeft: String
    val moveTabRight: String
    val deleteTab: String
    val onlyTab: String
    val deleteTabTitle: String
    fun deleteTabText(title: String, panels: Int): String
    val defaultTimeRange: String
    val timeKind: String
    val timeRelative: String
    val timeAbsolute: String
    val addFilter: String
    val editFilterTitle: String
    val noFilters: String
    val filterName: String
    val filterNameHint: String
    val filterLabel: String
    val filterInput: String
    val filterInputSelect: String
    val filterInputFree: String
    val filterMulti: String
    val filterMultiHint: String
    val filterOptional: String
    val filterOptionalHint: String
    val filterOptions: String
    val optionsStatic: String
    val optionsQuery: String
    fun optionValue(index: Int): String
    fun optionLabel(index: Int): String
    val addOption: String
    val removeOption: String
    val optionsSql: String
    val optionsSqlHint: String
    val filterDefault: String
    val noDefault: String
    val defaultPerLine: String
    val moveUp: String
    val moveDown: String
    fun filterSummary(name: String, type: String): String
    val addFilterGroup: String
    val editFilterGroupTitle: String
    val deleteFilterGroup: String
    val filterGroupLabel: String
    val filterGroupColor: String
    val filterGroup: String
    val noFilterGroup: String
    val emptyFilterGroup: String
    val dragToMove: String
    fun resetFilterGroup(group: String): String
    fun locationTab(tab: String): String
    fun locationPanel(tab: String, panel: String): String
    fun locationFilter(filter: String): String

    // Panel workbench and view settings (M14 part 2)
    val newPanel: String
    val panelChangesLostText: String
    val runFilters: String
    val markdownText: String
    val markdownHint: String
    val panelSettings: String
    val panelSection: String
    val titleOptional: String
    val panelId: String
    val panelIdHint: String
    val viewSection: String
    val viewType: String
    val textView: String
    val panelTimeRangeSection: String
    val panelTimeRange: String
    val panelTimeRangeHint: String
    val dashboardTimeRange: String
    val intervalSection: String
    val intervalMode: String
    val intervalHint: String
    val intervalAutomatic: String
    val intervalFixed: String
    val intervalLimits: String
    val intervalFixedSeconds: String
    val intervalMinSeconds: String
    val intervalMaxPoints: String
    fun intervalSecondsHint(max: Int): String
    fun intervalPointsHint(min: Int, max: Int): String
    val commaSeparatedColumns: String
    val seriesLabels: String
    fun seriesLabelOf(column: String): String
    /** With a series column over several y columns, the labels name the columns under each value (contract 02 §5.1). */
    val columnLabels: String
    fun columnLabelOf(column: String): String
    val seriesColors: String
    val runForSeries: String
    fun colorOf(series: String): String
    fun customColorOf(series: String): String
    val seriesColorsAutomatic: String
    val addSeriesColor: String
    fun removeSeriesColor(series: String): String
    val colorSeries: String
    fun seriesNotInResult(series: String): String
    val colorCustom: String
    fun paletteColor(name: String): String
    /** The groups of a chart's axes and the fields each of them has (contract 12 §1). */
    val horizontalAxis: String
    val verticalAxis: String
    val axisTitle: String
    val axisLabels: String
    fun labelRotation(degrees: Int): String
    val axisMin: String
    val axisMax: String
    /** The type and axis of each y column of a chart (contract 02 §5.1). */
    val seriesDrawing: String
    fun seriesTypeOf(column: String): String
    fun seriesAxisOf(column: String): String
    fun stackedOf(column: String): String
    val seriesTypeLine: String
    val seriesTypeBar: String
    val axisLeft: String
    val axisRight: String
    val rightAxis: String
    /** Heard after a series measured on the right axis, which the eye sees as an arrow. */
    val onRightAxis: String
    val notANumber: String
    val valueFormat: String
    val formatNone: String
    fun formatKind(kind: FormatKind): String
    val decimals: String
    val currencyCode: String
    val currencyCodeHint: String
    val thousandsSeparators: String
    val pageSize: String
    val treeLevel: String
    val treeLevelHint: String
    val noTree: String
    val treeExpanded: String
    val allColumns: String
    fun columnNumber(number: Int): String
    val tableColumn: String
    val columnLabel: String
    val columnAlign: String
    val alignDefault: String
    fun align(align: Align): String
    val addColumn: String
    val removeColumn: String


    // Sources (admin)
    val sources: String
    val sourcesIntro: String
    val sourceName: String
    val sourceSlug: String
    val sourceSlugHint: String
    val sourceLeastPrivilegeTitle: String
    val sourceLeastPrivilegeText: String
    val newSource: String
    val noSourcesTitle: String
    val noSourcesText: String
    val sourceTable: String
    val sourceTableIntro: String
    val schema: String
    val table: String
    val logColumns: String
    val logColumnsIntro: String
    val timestampColumn: String
    val timestampColumnHint: String
    val defaultSelect: String
    val defaultSelectHint: String
    val bodyColumn: String
    val bodyColumnHint: String
    val severityColumn: String
    val severityColumnHint: String
    val serviceColumn: String
    val facetColumns: String
    val facetColumnsAutomatic: String
    val facetColumnsHint: String
    val defaultSource: String
    val defaultSourceHint: String
    val noColumn: String
    /** A lower-case key role of a column: `primary_key`, `sorting_key`, `partition_key`… */
    fun keyHint(hint: String): String
    val sourceSaved: String
    val sourceDeleted: String
    val sourceNameTaken: String
    fun deleteSourceTitle(name: String): String
    val deleteSourceText: String
    fun connectionSourcesChanged(count: Int): String

    // Logs
    val logs: String
    val logsIntro: String
    val source: String
    val columns: String
    val filterColumns: String
    val noMatchingColumns: String

    /** The option of the `SELECT` picker that adds a key it does not list, typed as [name] (contract 12). */
    fun addTypedColumn(name: String): String
    fun columnsPicked(shown: String, more: Int): String
    val orderBy: String
    val newestFirst: String
    val oldestFirst: String
    val queryLanguage: String
    val searchLogs: String
    val searchLogsPlaceholder: String
    fun goToCharacter(position: Int): String
    val querySyntax: String
    /** What one writes in the query box, beside what it means: the first is the language's own text, never translated. */
    val querySyntaxExamples: List<Pair<String, String>>
    val querySyntaxNotes: String
    /** What a suggestion of the query box means, beside the term it writes. */
    fun logSuggestion(kind: LogSuggestionKind): String
    val whereClause: String
    val whereClauseHint: String
    val logHistogram: String
    val dragToNarrow: String
    /** The line at a change of the clocks inside a time axis: [minutes] the clocks moved (negative = back), and the zone's names. */
    fun clockChange(minutes: Int, from: String, to: String): String
    fun bucketLabel(time: String, count: String): String
    val logList: String
    fun resizeColumn(name: String): String
    val resizePanel: String
    val loadingMore: String
    val loadMoreCapped: String
    val noLogsTitle: String
    val noLogsText: String
    val facets: String
    fun facetsToggle(ticked: Int): String
    val emptyValue: String
    fun showMoreValues(count: Int): String
    val showFewerValues: String
    fun clearFacet(column: String): String
    val clearAllFacets: String
    fun facetValuesCut(shown: Int, distinct: String): String
    val noFacetValues: String
    val logDetails: String

    /** The same panel over a row of an Explore result, which is not a log line unless a source says it is. */
    val rowDetails: String

    /**
     * Why the whole line was not read: [columns] identify a row of [table] and the query did not select them
     * (contract 08 §3e).
     */
    fun rowNeedsKeyColumns(table: String, columns: String): String
    val noSourceTitle: String
    val noSourceText: String
    fun moreKeys(count: Int): String
    val nullValue: String
    val copyAsJson: String
    val copyLink: String
    val logRowGone: String
    val logRowGoneText: String
    val wrapValues: String
    val filterFields: String
    val noMatchingFields: String
    val copyValue: String
    fun addToSearch(field: String): String
    fun excludeFromSearch(field: String): String
    fun onlyThisValue(field: String): String
    fun addColumn(name: String): String

    fun fieldError(code: String, params: Map<String, String>): String?
}

private object English : Messages {
    override val languageTag = "en"
    override val alerts = EnglishAlertTexts

    override val setupTitle = "Welcome to Ikken"
    override val setupIntro = "Create the administrator account to get started."
    override val setupAlreadyCompleted = "Setup has already been completed."
    override val createAdmin = "Create administrator"
    override val loginTitle = "Log in to Ikken"
    override val logIn = "Log in"
    override fun logInWith(provider: String) = "Log in with $provider"
    override fun ssoError(code: String) = when (code) {
        "not_registered" -> "This account has no access to Ikken. Ask an administrator to add you."
        "invitation_other_account" -> "This invitation is for another account. Log in with the account of the invited email."
        "not_allowed" -> "This account does not belong to an organization allowed to use Ikken."
        "email_not_verified" -> "The provider has not verified the email of this account."
        "denied" -> "The login was cancelled."
        "expired" -> "The login took too long. Try again."
        else -> "The login did not work. Try again in a moment."
    }
    override val sessionExpiredTitle = "Your session has ended"
    override val sessionExpiredText = "Log in again to continue. This page stays as it is, unsaved changes included."
    override val sessionExpiredLogIn = "Log in again"
    override val sessionExpiredFailed = "The login did not work. Check that the browser allows the login window, then try again."
    override val passwordOptionalHint = "Optional: without one, this person logs in through the identity provider only. At least $MIN_PASSWORD_LENGTH characters."
    override val ssoLinked = "SSO"
    override val logOut = "Log out"
    override val email = "Email"
    override val displayName = "Name"
    override val password = "Password"
    override val passwordHint = "At least $MIN_PASSWORD_LENGTH characters"

    override val loading = "Loading…"
    override val cancel = "Cancel"
    override val close = "Close"
    override val done = "Done"
    override val retry = "Retry"
    override val copy = "Copy"
    override val copied = "Copied"
    override val never = "Never"
    override val notFoundTitle = "Page not found"
    override val notFoundText = "The page does not exist or you do not have access to it."
    override val backToDashboards = "Back to dashboards"

    override val mainNavigation = "Main navigation"
    override val openNavigation = "Open navigation"
    override val collapseSidebar = "Collapse sidebar"
    override val expandSidebar = "Expand sidebar"
    override val dashboards = "Dashboards"
    override val dashboardsIntro = "Everything your team is watching, in one place."
    override val noDashboardsTitle = "No dashboards yet"
    override val explore = "Explore"
    override val admin = "Admin"
    override val users = "Users"
    override val connections = "Connections"

    override val preferences = "Preferences"
    override val preferencesIntro = "Changes apply immediately and follow you on every device."
    override val preferencesSaved = "Preferences saved"
    override val appearance = "Appearance"
    override val appearanceIntro = "Choose how Ikken looks to you."
    override val theme = "Theme"
    override val languageAndRegion = "Language and region"
    override val languageAndRegionIntro = "Used for the interface, numbers, dates and times."
    override val language = "Language"
    override val timezone = "Time zone"
    override val timezoneHint = "Dates and time ranges are shown in this time zone."
    override fun browserDefault(value: String) = "Browser default ($value)"

    override val changePassword = "Change password"
    override val changePasswordIntro = "Changing your password logs you out on every device; API tokens keep working."
    override val currentPassword = "Current password"
    override val newPassword = "New password"
    override val passwordChanged = "Password changed. Log in with the new password."

    override val apiTokens = "API tokens"
    override val apiTokensIntro = "Tokens let scripts and MCP clients act with your account and your permissions."
    override val newToken = "New token"
    override val noTokensTitle = "No API tokens"
    override val noTokensText = "Create a token to connect an MCP client or to call the API from a script."
    override val tokenName = "Name"
    override val tokenNameHint = "Where the token will be used, e.g. \"Claude Desktop\"."
    override val tokenPrefix = "Token"
    override val created = "Created"
    override val lastUsed = "Last used"
    override val expires = "Expires"
    override val expired = "Expired"
    override val expiryDate = "Expiry date"
    override val expiryDateHint = "Optional. The token stops working at the end of this day."
    override val createToken = "Create token"
    override val tokenCreatedTitle = "Token created"
    override val tokenShownOnce = "Copy the token now. It is not stored in clear text and cannot be shown again."
    override val mcpConnectTitle = "Connect an MCP client"
    override val mcpConnectIntro =
        "An AI assistant that speaks MCP can explore your data and build dashboards with your permissions. It needs the endpoint below and a token, sent as a bearer header. Assistants that only support OAuth, such as claude.ai, connect with the endpoint alone when Ikken has an https public address."
    override val mcpEndpoint = "MCP endpoint (Streamable HTTP)"
    override val mcpClaudeCode = "Claude Code: run this command"
    override val mcpJsonConfig = "Other clients: JSON configuration (field names can differ between clients)"
    override val mcpTokenPlaceholder = "<your token>"
    override val revoke = "Revoke"
    override val tokenRevoked = "Token revoked"
    override fun revokeTokenTitle(name: String) = "Revoke \"$name\"?"
    override val revokeTokenText = "Anything that uses this token stops working immediately. This cannot be undone."

    override val usersIntro = "The people who can log in, and what each of them may do."
    override val newUser = "New user"
    override val createUser = "Create user"
    override val userCreated = "User created"
    override val role = "Role"
    override val roleHint = "Viewers see dashboards. Editors also build them, explore data and use API tokens. Administrators also manage users and connections."
    override val status = "Status"
    override val active = "Active"
    override val disabled = "Disabled"
    override val you = "You"
    override val actions = "Actions"
    override val edit = "Edit"
    override val save = "Save"
    override val changesSaved = "Changes saved"
    override fun editTitle(name: String) = "Edit $name"
    override val accountEnabled = "Account enabled"
    override val accountEnabledHint = "A disabled user is logged out and cannot log in; their API tokens stop working."
    override val emailTaken = "A user with this email already exists."
    override val lastAdmin = "This is the only active administrator: it cannot be disabled or given another role."
    override val resetPassword = "Reset password"
    override fun resetPasswordTitle(name: String) = "Reset the password of $name"
    override val resetPasswordText = "The user is logged out on every device and logs in with the new password. API tokens keep working."
    override val passwordReset = "Password reset"
    override fun userTokensTitle(name: String) = "API tokens of $name"
    override val noUserTokens = "This user has no API tokens."

    override fun oauthConsentTitle(client: String) = "Allow $client to use Ikken?"
    override fun oauthConsentIntro(user: String) =
        "It will read data and create and change dashboards through MCP as $user, with your role, until you revoke it under API tokens."
    override fun oauthClientHost(host: String) = "The app identifies itself at $host."
    override fun oauthRedirectHost(host: String) = "After your answer you are sent to $host."
    override val oauthLoopbackWarning =
        "The answer goes to a program on this computer. Allow it only if you started the connection yourself just now."
    override val oauthViewerCannotAllow = "Viewers cannot connect apps: MCP needs the editor role. Ask an administrator."
    override val oauthAllow = "Allow"
    override val oauthDeny = "Deny"
    override val oauthRequestGoneTitle = "This request is no longer valid"
    override val oauthRequestGoneText = "It expired or was already answered. Start the connection again from the app."
    override val connectedApps = "Connected apps"
    override val connectedAppsIntro = "Apps allowed to use MCP through OAuth. They act with the user's role."
    override val noConnectedApps = "No connected apps."
    override val connectedApp = "App"
    override val connectedAppHost = "Identified at"
    override val revokeAppText = "The app stops working immediately and has to ask again. This cannot be undone."
    override val appRevoked = "App revoked"
    override val logOutEverywhere = "Log out everywhere"
    override fun logOutEverywhereTitle(name: String) = "Log out $name everywhere?"
    override val logOutEverywhereText = "Every session of this user ends at once, and the apps connected through OAuth lose their access. API tokens keep working."
    override val loggedOutEverywhere = "All sessions ended"

    override val connectionsIntro = "The databases that dashboards and Explore query. Ikken only reads from them."
    override val newConnection = "New connection"
    override val noConnectionsTitle = "No connections yet"
    override val noConnectionsText = "Connect a ClickHouse or PostgreSQL database to start building dashboards."
    override val general = "General"
    override val connectionName = "Name"
    override val connectionNameHint = "How dashboard authors will refer to this database."
    override val connectionSlug = "Slug"
    override val connectionSlugHint = "How documents name this connection, in query.connection. Lowercase letters, digits and hyphens."
    override val connectionSlugKeptHint =
        "How documents name this connection, in query.connection. It does not follow the name: changing it breaks the documents that use it."
    override fun alertConditionsOf(names: List<String>) = "Alert conditions: ${names.joinToString(", ")}"
    override fun connectionSlugChanged(old: String, dashboards: Int, savedQueries: Int, sources: Int, conditions: Int): String {
        val used = listOfNotNull(
            when (dashboards) {
                0 -> null
                1 -> "1 dashboard"
                else -> "$dashboards dashboards"
            },
            when (conditions) {
                0 -> null
                1 -> "1 alert condition"
                else -> "$conditions alert conditions"
            },
            when (savedQueries) {
                0 -> null
                1 -> "1 saved query"
                else -> "$savedQueries saved queries"
            },
            when (sources) {
                0 -> null
                1 -> "1 log source"
                else -> "$sources log sources"
            },
        )
        val start = "Documents that name this connection \"$old\" will not find it any more"
        return if (used.isEmpty()) "$start. Nothing uses it today." else "$start: ${listed(used, "and")} use it. Change them too."
    }
    override val connectionType = "Type"
    override val server = "Server"
    override val host = "Host"
    override val port = "Port"
    override val database = "Database"
    override val databaseUser = "User"
    override val databaseUserHint = "A read-only database user is recommended. Ikken warns when this user can write."
    override val keepPasswordHint = "Leave empty to keep the current password. Type it again when you change the host, the port, the user or TLS."
    override val apiKey = "API key"
    override val apiKeyHint = "Created in the provider's account settings. Ikken only reads: it sends GET requests."
    override val serviceAccountKey = "Service account key (JSON)"
    override val serviceAccountKeyHint = "Paste the whole key file. Its project runs, and is billed for, the queries."
    override val encryption = "Encryption"
    override val encryptionIntro = "TLS protects the password and the data on the way to the database."
    override val useTls = "Connect with TLS"
    override val serverCertificate = "Server certificate"
    override fun tlsVerify(verify: TlsVerify) = when (verify) {
        TlsVerify.SYSTEM -> "Verify with the system certificates"
        TlsVerify.CUSTOM_CA -> "Verify with a custom CA certificate"
        TlsVerify.NONE -> "Do not verify (insecure)"
    }
    override val caCertificate = "CA certificate"
    override val caCertificateHint = "PEM text of the certificate authority that signed the server's certificate."
    override val tlsInsecure = "Insecure: the server's identity is not checked, so the password and the data can be intercepted. Use it only for testing."
    override val testConnection = "Test connection"
    override val connectionSuccessful = "Connection successful"
    override fun serverVersion(version: String) = "Server version $version"
    override val connectionSaved = "Connection saved"
    override val connectionSavedWithWarnings = "It works and can be used. Check the warnings below."
    override val canWrite = "Can write"
    override val writeCapableTitle = "This database user can write"
    override fun writeCapableTitle(connection: String) = "$connection: the database user can write"
    override val writeCapableText = "Ikken never writes: the database runs every query in read-only mode. The permissions of the database user remain the real boundary, because read-only mode does not stop every side effect a privileged user can cause. A read-only user is recommended. Create one with this SQL as a database administrator, then save the connection with it:"
    override val limitedGuards = "Limited guards"
    override val degradedGuardsTitle = "Query limits are not enforced by the server"
    override fun degradedGuardsTitle(connection: String) = "$connection: query limits are not enforced by the server"
    override val degradedGuardsText = "The profile of this database user is read-only without constraints, so ClickHouse refuses the timeout and the row limit of each query. Ikken still stops waiting and cuts the results on its side, but an abandoned query keeps running on the server. Run this SQL as a ClickHouse administrator, then save the connection again:"
    override val createConnection = "Create connection"
    override val connectionCreated = "Connection created"
    override val connectionNameTaken = "A connection with this name already exists."
    override val delete = "Delete"
    override fun deleteConnectionTitle(name: String) = "Delete \"$name\"?"
    override val deleteConnectionText = "Dashboards and saved queries that use this connection stop working. This cannot be undone."
    override val connectionDeleted = "Connection deleted"

    override val noDashboardsViewerText = "Dashboards will appear here as soon as an editor creates them."
    override val noDashboardsEditorText =
        "Dashboards are created by an AI assistant connected through MCP with one of your API tokens, or written as YAML."
    override val searchDashboards = "Search dashboards"
    override fun noDashboardOrTabMatches(query: String) = "No dashboard or tab title contains \"$query\"."
    override val recentlyViewed = "Recently viewed"
    override val favorites = "Favorites"
    override val addToFavorites = "Add to favorites"
    override val removeFromFavorites = "Remove from favorites"
    override val favorite = "Favorite"
    override val withoutFolder = "Without folder"
    override val noFolder = "No folder"
    override val emptyFolder = "No dashboards in this folder."
    override val newFolder = "New folder"
    override val folderName = "Name"
    override val createFolder = "Create folder"
    override val folderCreated = "Folder created"
    override val rename = "Rename"
    override fun renameFolderTitle(name: String) = "Rename \"$name\""
    override val folderRenamed = "Folder renamed"
    override val folderNameTaken = "Another folder already has this name."
    override fun deleteFolderTitle(name: String) = "Delete the folder \"$name\"?"
    override val deleteFolderText = "Only an empty folder can be deleted."
    override val folderDeleted = "Folder deleted"
    override val folderNotEmpty = "The folder still contains dashboards, possibly in the trash. Move them out first."
    override val trash = "Trash"
    override val trashIntro = "Deleted dashboards keep their history and can be restored."
    override val trashEmptyTitle = "The trash is empty"
    override val trashEmptyText = "Deleted dashboards are listed here."
    override val dashboard = "Dashboard"
    override val deleted = "Deleted"
    override val restore = "Restore"
    override val dashboardRestored = "Dashboard restored"

    override val breadcrumb = "Breadcrumb"
    override val description = "Description"
    override val tabs = "Tabs"
    override val dashboardActions = "Dashboard actions"
    override val editYaml = "Edit YAML"
    override val versionHistory = "Version history"
    override val moveToFolder = "Move to folder"
    override val dashboardName = "Name"
    override fun renameDashboardTitle(name: String) = "Rename \"$name\""
    override fun renamedTo(name: String) = "Renamed to \"$name\""
    override val dashboardRenamed = "Dashboard renamed"
    override val renameConflict = "Somebody saved a new version while this was open. Close this and try again."
    override fun moveDashboardTitle(name: String) = "Move \"$name\""
    override val folder = "Folder"
    override val move = "Move"
    override val dashboardMoved = "Dashboard moved"
    override fun deleteDashboardTitle(name: String) = "Delete \"$name\"?"
    override val deleteDashboardText = "The dashboard moves to the trash, where an editor can restore it."
    override val dashboardDeleted = "Dashboard moved to the trash"
    override val deletePermanently = "Delete permanently"
    override fun purgeDashboardTitle(name: String) = "Delete \"$name\" permanently?"
    override val purgeDashboardText = "The dashboard and its whole version history are removed for good. This cannot be undone."
    override val dashboardPurged = "Dashboard deleted permanently"
    override val dashboardInTrash = "This dashboard is in the trash. Viewers cannot open it."
    override val newerVersionTitle = "This dashboard has changed"
    override val newerVersionText = "You are looking at an earlier version. Reload to see the current one."
    override val reload = "Reload"
    override val appUpdated = "Ikken has been updated. Reload the page to use the new version."

    override val timeRange = "Time range"
    override val relativeRange = "Relative range"
    override val defaultRange = "Default"
    override fun duration(count: Int, unit: Char) = "$count ${unitName(unit, count)}"
    override fun lastDuration(count: Int, unit: Char) = if (count == 1) "Last ${unitName(unit, 1)}" else "Last ${duration(count, unit)}"
    override val setCustom = "Set custom"
    override val customRangeTitle = "Set custom time range"
    override val rangeStart = "Start"
    override val rangeEnd = "End"
    override val setEndToNow = "Set end time to now"
    override val apply = "Apply"
    override val rangeStartNotBeforeEnd = "The start must be before the end."
    override val recentlyUsed = "Recently used"
    override val noRecentRanges = "The custom ranges you apply are kept here."
    override val changeSettings = "Change settings"

    override val refreshNow = "Refresh"
    override val refreshPanel = "Refresh this panel"
    override val panelMenu = "Panel actions"
    override val viewQuery = "View query"
    override val exploreQuery = "Explore query"
    override val panelQuery = "Query of this panel"
    override val panelQueryText = "The query as it last ran, with the values of its variables written in. The database received them as parameters."
    override val sharePanel = "Share link"
    override val sharePanelTitle = "Share panel"
    override val shareCapturing = "Taking a picture of the panel…"
    override fun shareReady(expires: String) = "Anyone with this link sees this picture of the panel, as it is now — Slack shows it when the link is pasted. Opening the link leads to the dashboard, which asks for a login. The link works until $expires."
    override val shareWaitForPanel = "Loading"
    override val shareCaptureFailed = "The picture of the panel could not be taken."
    override val shareImageTooLarge = "The picture of the panel is too large to share."
    override val copyPanelImage = "Copy image"
    override val panelImageCopied = "Picture of the panel copied"
    override val panelImageCopyFailed = "The picture of the panel could not be copied."
    override val maximizePanel = "Maximize"
    override val restorePanel = "Restore size"
    override val autoRefresh = "Auto-refresh"
    override val refreshOff = "Off"
    override val fullWidth = "Full width"
    override fun refreshEvery(count: Int, unit: Char) = if (count == 1) "Every ${unitName(unit, 1)}" else "Every ${duration(count, unit)}"

    override val filters = "Filters"
    override val searchOptions = "Search"
    override val noOptions = "No options"
    override val noMatches = "No matches"
    override val optionsFailed = "The options could not be loaded."
    override val clearSelection = "Clear"
    override val only = "Only"
    override fun onlyOption(label: String) = "Only $label"
    override val noneSelected = "None"
    override val notSelected = "Select…"
    override val allValues = "All"

    private fun unitName(unit: Char, count: Int): String {
        val name = when (unit) {
            's' -> "second"
            'm' -> "minute"
            'h' -> "hour"
            'd' -> "day"
            'w' -> "week"
            else -> "month"
        }
        return if (count == 1) name else name + "s"
    }

    override val noData = "No data"
    override val noDataText = "The query returned no rows."
    override fun selectFilter(label: String) = "Select $label"
    override val selectFilterText = "This panel needs a value for that filter."
    override val connectionNotFoundTitle = "Connection not found"
    override val connectionNotFoundText = "The connection this panel queries has been deleted."
    override val askEditor = "Ask an editor of this dashboard for the details."
    override val truncated = "Truncated"
    override fun truncatedHint(rows: String) = "The query reached the row limit: only the first $rows rows are shown."
    override val ownTimeRangeHint = "This panel has its own time range: the dashboard's does not change it."
    override fun filteredBy(label: String, values: String) = "Filtered by $label: $values"
    override fun filterCount(count: Int) = "$count filters"
    override fun chartLabel(bars: Boolean, title: String) = "${if (bars) "Bar chart" else "Line chart"}: $title"
    override fun chartSummary(series: List<String>, from: String, to: String) = "Series: ${series.joinToString(", ")}. X axis from $from to $to."
    override fun donutLabel(title: String) = "Donut chart: $title"
    override fun donutSummary(slices: List<String>, total: String) = "Slices: ${slices.joinToString(", ")}. Total: $total."
    override val donutTotal = "Total"
    override val chartNotDrawable = "The chart cannot be drawn"
    override fun missingColumn(name: String) = "The query result has no column \"$name\"."
    override fun rowRange(first: String, last: String, total: String) = "$first–$last of $total"
    override val previousPage = "Previous page"
    override val nextPage = "Next page"

    override val newQuery = "New query"
    override val unsavedChanges = "Unsaved changes"
    override val schemaBrowser = "Schema"
    override val connection = "Connection"
    override val filterTables = "Filter tables"
    override val noTables = "No tables"
    override val noMatchingTables = "No table matches the filter."
    override val noColumns = "No columns"
    override fun expand(name: String) = "Expand $name"
    override val insertName = "Insert the name into the query"
    override val sqlEditor = "SQL query"
    override val timeRangeUnused = "Time range not fully applied"
    override val timeRangeUnusedHint = "The query does not use both {{from}} and {{to}}, so the selected time range does not fully apply."
    override val run = "Run"
    override val cancelRun = "Cancel"
    override val runOptions = "More with this search"
    override val exploreNeedsRun = "Run it first"
    override fun notRunYet(shortcut: String) = "Write a query and run it with $shortcut."
    override val notRunTitle = "Not run yet"
    override val running = "Running…"
    override val runCancelled = "Cancelled"
    override val runFailed = "Failed"
    override val runDone = "Done"
    override val variablesMissing = "Give every variable a value"
    override fun rowCount(count: Int, formatted: String) = if (count == 1) "1 row" else "$formatted rows"
    override fun milliseconds(formatted: String) = "$formatted ms"
    override val variables = "Variables"
    override val variableType = "Type"
    override fun variableValue(name: String) = "Value of $name"
    override val variableList = "List"
    override val variableColumnHint = "Written into the query as a quoted name, not as a value."
    override val variableListHint = "Separate the values with commas."
    override val variableValueMissing = "Enter a value"
    override fun variableValueInvalid(type: String, list: Boolean) = if (list) "Not valid $type values separated by commas" else "Not a valid $type value"
    override val notSet = "Not set"
    override val resultView = "Show the result as"
    override val tableView = "Table"
    override val chartView = "Chart"
    override val chartType = "Chart type"
    override val chartSettings = "Chart settings"
    override val lineChart = "Line"
    override val barChart = "Bar"
    override val donutChart = "Donut"
    override val sankeyChart = "Sankey"
    override val billboardChart = "Billboard"
    override val gaugeChart = "Gauge"
    override val eventsChart = "Events"
    override val valueColumns = "Values"
    override val tilesPerRow = "One per row, named by"
    override val firstRowOnly = "First row only"
    override val tileCaptions = "Captions"
    override fun tileCaptionOf(column: String) = "Caption of $column"
    override val thresholds = "Thresholds"
    override val warningAt = "Warning at"
    override val criticalAt = "Critical at"
    override val thresholdDirection = "Bad when the value is"
    override val thresholdAbove = "High"
    override val thresholdBelow = "Low"
    override val valueSize = "Number size"
    override val valueSmall = "Small"
    override val valueMedium = "Medium"
    override val valueLarge = "Large"
    override val gaugeShape = "Shape"
    override val gaugeArc = "Arc"
    override val gaugeCircle = "Circle"
    override val gaugeBar = "Bar"
    override val gaugeMin = "Minimum"
    override val gaugeMaxFrom = "Maximum from"
    override val gaugeMaxNumber = "A number"
    override val gaugeMaxColumn = "A column"
    override val gaugeMax = "Maximum"
    override val gaugeColor = "Colour"
    override val gaugeColorAutomatic = "Automatic"
    override val thresholdWarning = "Warning"
    override val thresholdCritical = "Critical"
    override fun tilesCut(shown: Int, total: Int) = "Showing $shown of $total"
    override fun billboardLabel(title: String) = "Billboard: $title"
    override fun gaugeLabel(title: String) = "Gauge: $title"
    override fun eventsLabel(title: String) = "Events timeline: $title"
    override fun eventsSummary(lanes: List<String>, events: Int) = "Lanes: ${lanes.joinToString(", ")}. Events: $events."
    override fun lanesCut(shown: Int, total: Int) = "Showing $shown of $total lanes"
    override fun sankeyLabel(title: String) = "Sankey diagram: $title"
    override fun sankeySummary(steps: List<String>) = "Flows through ${steps.joinToString(", then ")}."
    override fun nodesCut(shown: Int, total: Int) = "Showing $shown of $total nodes"
    override fun sankeyFlow(from: String, to: String) = "$from → $to"
    override fun sankeyShareOf(share: String, node: String) = "$share of $node"
    override fun eventsHere(count: Int) = "$count events here."
    override val clickToOpenEvent = "Click to open it."
    override val eventDetails = "Event"
    override val chooseEvent = "Events at this point"
    override fun moreEvents(count: Int) = "$count more: narrow the range to tell them apart."
    override val eventTimeColumn = "Time"
    override val eventLaneColumn = "Lanes"
    override val eventSource = "Log source"
    override val eventSourceHint = "Optional: the slug of a log source. With the columns that identify a row in the SELECT, opening an event reads its whole row."
    override fun tileText(caption: String, value: String, level: String?) = listOfNotNull("$caption: $value", level).joinToString(", ")
    override fun gaugeText(caption: String, value: String, min: String, max: String?, level: String?) =
        listOfNotNull("$caption: $value", max?.let { "on a scale from $min to $it" }, level).joinToString(", ")
    override val sliceColumn = "Slices"
    override val sliceValueColumn = "Slice size"
    override val sankeySteps = "Steps"
    override val sankeyStepsHint = "At least two, left to right in the order of the result's columns."
    override val sankeyValueColumn = "Flow size"
    override val xColumn = "X axis"
    override val yColumns = "Y axis"
    override val seriesColumn = "Series"
    override val noSeries = "None"
    override val stacked = "Stacked"
    override val smoothLines = "Smooth lines"
    override val legend = "Legend"
    override val legendHidden = "Hidden"
    override val legendClickShowsAlone = "Click: show only this"
    override fun legendAltClickHidesAlone(apple: Boolean) = "${if (apple) "Option" else "Alt"}-click: hide only this"
    override val legendClickShowsToo = "Click: show this too"
    override val legendClickHides = "Click: hide this"
    override val legendClickShowsAll = "Click: show all again"
    override fun legendPosition(position: String) = when (position) {
        "top" -> "Top"
        "bottom" -> "Bottom"
        "left" -> "Left"
        else -> "Right"
    }
    override val result = "Result"
    override val chooseColumns = "Choose the columns of the chart"
    override val chooseColumnsText = "Pick the column of the x axis and at least one numeric column for the y axis."
    override val runForColumns = "Run the query to pick columns."
    override val savedQueries = "Saved queries"
    override val noSavedQueries = "No saved queries yet"
    override val noSavedQueriesText = "Queries you save are kept here. Only you can see them."
    override val queryHistory = "History"
    override val noQueryHistory = "No queries run yet"
    override fun noQueryHistoryText(size: Int) = "The last $size queries you run are kept here until you reload or close this tab. Pick one to put it back in the editor."
    override val saveAs = "Save as…"
    override val saveQueryTitle = "Save query"
    override val queryName = "Name"
    override val queryNameTaken = "You already have a saved query with this name."
    override val querySaved = "Query saved"
    override fun renameQueryTitle(name: String) = "Rename \"$name\""
    override val queryRenamed = "Query renamed"
    override fun deleteQueryTitle(name: String) = "Delete \"$name\"?"
    override val deleteQueryText = "The saved query is deleted for good. Dashboard panels made from it are not affected."
    override val queryDeleted = "Query deleted"
    override val savedQueryNotFound = "This saved query no longer exists."
    override val moreActions = "More actions"
    override val unsavedLeaveTitle = "Discard unsaved changes?"
    override val unsavedLeaveText = "The query has changes that were not saved. They are lost if you leave."
    override val discardChanges = "Discard changes"
    override val addToDashboard = "Add to dashboard"
    override val addToDashboardTitle = "Add to a dashboard"
    override val resultMenu = "Result actions"
    override val copyAsCsv = "Copy as CSV"
    override val downloadCsv = "Download as CSV"
    override val copiedAsCsv = "Copied as CSV"
    override fun csvFirstRows(label: String, rows: String) = "$label (first $rows rows)"
    override fun csvTooLargeToCopy(rows: String) = "Over $rows rows"
    override val panelTitle = "Panel title"
    override val tab = "Tab"
    override val addPanel = "Add panel"
    override val noDashboardsToAddTo = "There is no dashboard yet. Dashboards are created through MCP or the API."
    override fun panelAdded(dashboard: String) = "The panel was added to \"$dashboard\"."
    override val openDashboard = "Open the dashboard"
    override val backToDashboard = "Back to the dashboard"
    override fun missingFilters(names: String) = "The dashboard has no filter for $names"
    override val missingFiltersText = "A panel can only use variables that are filters of its dashboard. Add the filter to the dashboard (YAML or MCP), or remove the variable from the query."
    override val dashboardChangedTwice = "The dashboard keeps being changed by someone else. Try again."
    override val tabNoLongerExists = "The dashboard was changed and no longer has this tab. Pick another one."

    override val about = "About"
    override val aboutTitle = "About Ikken"
    override fun version(version: String) = "Version $version"
    override val nameOrigin =
        "Ikken (一見, \"one look\") comes from the Japanese proverb hyakubun wa ikken ni shikazu (百聞は一見に如かず): " +
            "\"hearing it a hundred times doesn't beat seeing it once\" — Japan's version of \"a picture is worth a thousand words\"."

    override val connectionInUseText =
        "These dashboards and saved queries use the connection. Without it the panels show \"Connection not found\" until they are edited, " +
            "and the queries run only after another connection is chosen for them."
    override fun savedQueriesOf(count: Int, owner: String) = if (count == 1) "1 saved query of $owner" else "$count saved queries of $owner"
    override val deletedConnection = "Deleted connection"
    override val deletedConnectionText = "The connection of this query was deleted. Choose another connection to run it."
    override val inTrash = "In trash"
    override val deleteAnyway = "Delete anyway"

    override val newDashboard = "New dashboard"
    override val starterTab = "Main"
    override val editDeletedTitle = "A dashboard in the trash cannot be edited"
    override val yaml = "YAML"
    override val yamlEditor = "Dashboard YAML"
    override val codeEditorPhrases = emptyMap<String, String>()
    override val preview = "Preview"
    override val problems = "Problems"
    override val checking = "Checking…"
    override fun problemSummary(errors: Int, warnings: Int) = when {
        errors == 0 && warnings == 0 -> "No problems"
        errors == 0 -> "No errors"
        else -> if (errors == 1) "1 error" else "$errors errors"
    } + when (warnings) {
        0 -> ""
        1 -> " · 1 warning"
        else -> " · $warnings warnings"
    }
    override val warnings = "Warnings — they do not prevent saving"
    override val changeMessage = "What changed (optional)"
    override val changeMessageHint = "Shown in the version history."
    override fun savedAsVersion(version: Int) = "Saved as version $version"
    override val descriptionSaved = "Description saved"
    override val saveDescription = "Save description"
    override fun saveUndone(version: Int) = "Back to version $version. The changes are unsaved again."
    override val undoConflict = "Not undone: the dashboard has changed since."
    override val editDescription = "Edit description"
    override fun versionDescriptionTitle(version: Int) = "Description of version $version"
    override val fixProblemsFirst = "The document has errors: fix them before saving."
    override val saveConflictTitle = "A newer version exists"
    override fun saveConflictText(version: Int) =
        "Version $version was saved while you were editing, so your save was refused. Reload it and lose your edits, or save your text on top of it."
    override fun reloadVersion(version: Int) = "Reload version $version"
    override fun saveOverVersion(version: Int) = "Save over version $version"
    override val reloadDiscardsText = "Reloading replaces your text with the newer version. Your edits are lost."
    override val unsavedYamlText = "The dashboard has changes that were not saved. They are lost if you leave."

    override val versions = "Versions"
    override val versionDetail = "Version"
    override fun versionName(version: Int) = "Version $version"
    override val currentVersion = "Current"
    override fun versionSource(source: VersionSource) = when (source) {
        VersionSource.MCP -> "MCP"
        VersionSource.YAML_EDITOR -> "YAML editor"
        VersionSource.EXPLORE -> "Explore"
        VersionSource.RESTORE -> "Restore"
        VersionSource.API -> "API"
    }
    override fun restoredFrom(version: Int) = "Restored from version $version"
    override fun versionsKept(count: Int) = "The latest $count versions of a dashboard are kept; older ones are removed."
    override val showOlderVersions = "Show older versions"
    override val versionShow = "What to show"
    override val changesFromPrevious = "Changes"
    override val changesToCurrent = "Compared with current"
    override fun versionYaml(version: Int) = "YAML of version $version"
    override val noChanges = "No differences."
    override val nothingBefore = "Nothing (first version)"
    override val previousVersionNotKept = "The version before this one is no longer kept, so there is nothing to compare with."
    override val openThisVersion = "Open this version"
    override val restoreVersion = "Restore"
    override fun restoreVersionTitle(version: Int) = "Restore version $version?"
    override fun restoreVersionText(version: Int) =
        "A new version is saved with the content of version $version and becomes the current one. Nothing is removed from the history."
    override fun versionRestored(version: Int) = "Version $version restored"
    override val restoreConflict = "The dashboard has changed in the meantime. Reload the page and try again."
    override fun oldVersionTitle(version: Int) = "You are looking at version $version"
    override val oldVersionText = "This is not the current version of the dashboard. It is read-only."
    override val openCurrentVersion = "Open the current version"

    override val ai = "AI"
    override val aiIntro = "The assistant that answers questions about dashboards and edits them in a chat. It is off until a provider is configured and turned on here."
    override val aiPrivacyTitle = "What is sent to the provider"
    override val aiPrivacyText = "The chat sends the conversation, database schemas, the SQL of dashboards and query results — rows of your databases — to the provider selected here, together with the domain knowledge below."
    override val aiProviderPanel = "Provider"
    override val aiProvider = "Provider"
    override fun aiProviderName(provider: AiProvider) = when (provider) {
        AiProvider.ANTHROPIC -> "Anthropic"
        AiProvider.OPENAI -> "OpenAI"
        AiProvider.OPENROUTER -> "OpenRouter"
        AiProvider.CUSTOM -> "Custom (OpenAI-compatible)"
    }
    override val aiProviderHint = "Changing the provider or the base URL removes the stored API key: enter the key of the new one."
    override val aiBaseUrl = "Base URL"
    override val aiBaseUrlHint = "Up to and including the version, e.g. http://localhost:11434/v1"
    override val aiApiKey = "API key"
    override val aiApiKeyStored = "A key is stored"
    override val aiApiKeyHint = "Never shown again. Leave empty to keep the stored key."
    override val aiModel = "Model"
    override val aiModelHint = "Type a model id, or load the list of the provider."
    override val aiFallbackModel = "Fallback model"
    override val aiFallbackModelHint = "Optional. An answer the main model refuses because it is rate limited is asked of this one instead."
    override val aiLoadModels = "Load models"
    override fun aiModelsLoaded(count: Int) = if (count == 1) "1 model is offered in the field." else "$count models are offered in the field."
    override val aiModelsFailed = "The provider did not list its models. Type the model id."
    override val aiEnabled = "Chat turned on"
    override val aiEnabledHint = "Everyone who can log in can use the chat, on this key."
    override val aiTest = "Test"
    override val aiTestOk = "The provider answered."
    override val aiTestFailed = "The provider refused the test"
    override val aiKnowledgePanel = "Domain knowledge"
    override val aiKnowledgeIntro = "What the assistant should know about your business and data: terms, rules, what to avoid. Given to the chat and to MCP clients. Each connection has a field of its own for its database."
    override val aiKnowledge = "Knowledge (markdown)"
    override val connectionKnowledgePanel = "Knowledge"

    override val emailSettings = "Email"
    override val emailIntro = "The mail server Ikken sends email with. Invitations are emailed when it is set up and turned on."
    override val emailServerPanel = "Mail server"
    override val emailProvider = "Provider"
    override val emailProviderHint = "How email is sent. SMTP works with every mail service."
    override fun mailProviderName(provider: MailProvider) = when (provider) {
        MailProvider.SMTP -> "SMTP"
    }
    override val emailSecurity = "Connection security"
    override fun mailSecurityName(security: MailSecurity) = when (security) {
        MailSecurity.NONE -> "None"
        MailSecurity.STARTTLS -> "STARTTLS"
        MailSecurity.TLS -> "TLS"
    }
    override val emailUsername = "Username"
    override val emailUsernameHint = "Empty for a server that does not ask for authentication."
    override val emailPasswordHint = "Never shown again. Empty keeps the stored one; changing the host or the username drops it."
    override val emailPasswordStored = "A password is stored"
    override val emailFromAddress = "From address"
    override val emailFromAddressHint = "The sender of every email; the mail server must accept it."
    override val emailFromName = "From name"
    override val emailFromNameHint = "Shown next to the address, e.g. the name of your company. Optional."
    override val emailTestRecipient = "Send a test email to"
    override val emailTestHint = "Sent with the values above, saved or not."
    override val emailSendTest = "Send test email"
    override val emailTestOk = "The mail server accepted the test email."
    override val emailTestFailed = "The test email could not be sent"
    override val emailEnabled = "Send email"
    override val emailEnabledHint = "When off, nothing is sent: invitations are given as a link to copy only."
    override val inviteUser = "Invite user"
    override val inviteUserText = "The person gets a link, valid 48 hours, to sign in."
    override val sendInvitation = "Invite"
    override val invitationLanguageHint = "The language of the email and of the account."
    override val invitations = "Invitations"
    override val invitedBy = "Invited by"
    override val invitationEmail = "Email"
    override val invitationEmailSent = "Sent"
    override val invitationEmailNotSent = "Not sent"
    override val newInvite = "New invite"
    override fun newInviteTitle(email: String) = "Send a new invite to $email?"
    override val newInviteText = "A new link is made, valid 48 hours. The previous link stops working."
    override fun deleteInvitationTitle(email: String) = "Delete the invitation of $email?"
    override val deleteInvitationText = "Its link stops working."
    override val invitationDeleted = "Invitation deleted"
    override val invitationCreatedTitle = "Invitation created"
    override fun invitationSentTo(email: String) = "Invitation email sent to $email."
    override val invitationEmailFailed = "The invitation email could not be sent"
    override val invitationEmailNotConfigured = "No email was sent: email is not set up or is turned off (Admin → Email). Give the link to the person yourself."
    override val invitationLink = "Invitation link"
    override val invitationLinkNote = "The link is shown only this once and is valid 48 hours."
    override val invitationTitle = "Join Ikken"
    override fun invitedAs(name: String, email: String) = "You were invited as $name ($email). Choose a password to sign in."
    override fun invitedAsWithProvider(name: String, email: String, provider: String) =
        "You were invited as $name ($email). Log in with $provider using this email, or choose a password."
    override val repeatPassword = "Repeat password"
    override val passwordsDoNotMatch = "The two passwords are not the same"
    override val invitationSubmit = "Set password and sign in"
    override val invitationUnusableTitle = "This invitation cannot be used"
    override val invitationUnknown = "The link is not valid or was already used. If you have already joined, log in; otherwise ask the administrator for a new invitation."
    override val invitationExpired = "The invitation has expired. Ask the administrator for a new invitation."
    override fun invitationThrottled(seconds: Int?) = when {
        seconds == null -> "Too many attempts. Try again later."
        seconds < 120 -> "Too many attempts. Try again in $seconds seconds."
        else -> "Too many attempts. Try again in ${(seconds + 59) / 60} minutes."
    }
    override val invitationEmailTaken = "A user with this email already exists. Log in, or ask the administrator."
    override fun invitationActiveSession(name: String, email: String) =
        "$name ($email) is logged in in this browser. Continuing logs that account out, then opens the invitation."
    override val invitationContinue = "Log out and continue"
    override val connectionKnowledgeIntro = "What an AI should know about this database: what the tables mean, how they join, pitfalls. Given to the chat and to MCP clients."
    override val connectionKnowledge = "Knowledge (markdown)"
    override val queryLimits = "Query limits"
    override fun queryLimitsIntro(maxSeconds: Int, maxRows: String, maxMcpRows: String) =
        "How long a query on this connection may run and how many rows it returns. An empty field keeps the built-in value, shown in grey. At most $maxSeconds s and $maxRows rows ($maxMcpRows for MCP and the chat, whose rows go to a model)."
    override fun queryKind(kind: QueryKind) = when (kind) {
        QueryKind.PANELS -> "Panels"
        QueryKind.FILTER_OPTIONS -> "Filter options"
        QueryKind.EXPLORE -> "Explore"
        QueryKind.MCP -> "MCP and chat"
        QueryKind.ALERTS -> "Alerts"
    }
    override val queryKindColumn = "Queries"
    override val timeoutSeconds = "Timeout (s)"
    override val rowLimit = "Row limit"
    override val concurrentQueries = "Queries at once"
    override fun concurrentQueriesIntro(default: Int, max: Int) =
        "How many queries run at once on this connection. The others wait in a queue (the options of a filter first) and fail as busy once they have waited as long as their own timeout. Raise it only if the database can take it. An empty field keeps $default; at most $max."

    override val askAi = "Ask AI"
    override val editWithAi = "Edit with AI"
    override val chatIntroViewer = "Ask about this dashboard: what its panels show and how the numbers are computed."
    override val chatIntroEditor = "Ask about this dashboard or say what to change. Changes go to a draft that you save or discard."
    override val chatIntroExplore = "Say what you want to know. The assistant writes the query in the editor and runs it."
    override val chatConversation = "Conversation"
    override val chatMessage = "Message"
    override val chatPlaceholder = "Enter sends, Shift+Enter starts a new line"
    override val chatSend = "Send"
    override val chatStop = "Stop"
    override val chatNewConversation = "New conversation"
    override val chatYou = "You: "
    override val chatAssistant = "AI: "
    override val chatThinking = "Working…"
    override val chatToolActivity = "Tools used"
    override fun toolStatus(status: ToolStatus) = when (status) {
        ToolStatus.RUNNING -> "running"
        ToolStatus.OK -> "ok"
        ToolStatus.FAILED -> "failed"
    }
    override fun chatUsage(inputTokens: Int, outputTokens: Int) = "Last answer: $inputTokens tokens in, $outputTokens out"
    override val chatNotStored = "This conversation cannot be kept in this browser any more (it is too long, or storage is unavailable): it is lost when the page is reloaded."
    override val chatContinue = "Continue"
    override val chatContinueMessage = "Continue."
    override val chatNewWithQuery = "Start a new conversation with the current query"
    override val chatNewWithDraft = "Start a new conversation with the current draft"
    override val chatOpenAiSettings = "Open the AI settings"
    override val chatUnknownConnection = "The assistant chose a connection that does not exist any more."
    override fun chatError(kind: String, retryAfterSeconds: Long?, isAdmin: Boolean) = when (kind) {
        ChatErrorKind.NOT_CONFIGURED ->
            if (isAdmin) "The chat is not configured or is turned off. Set it up in Admin → AI." else "The chat is not available. Ask an administrator to set it up."
        ChatErrorKind.SUPERSEDED -> "This answer was stopped because you sent another message, maybe in another tab. What was changed so far stays."
        CHAT_CONNECTION_LOST -> "The connection to Ikken was interrupted while the answer was being written. What arrived stays."
        ChatErrorKind.CONVERSATION_TOO_LARGE ->
            "The conversation is too large to be sent. Make the query or the dashboard smaller, or start a new conversation: what you see stays as it is."
        ChatErrorKind.CONTEXT_WINDOW_EXCEEDED ->
            "The conversation no longer fits the model. Ask for fewer rows or a smaller query, or start a new conversation: what you see stays as it is."
        ChatErrorKind.TOOL_ROUNDS_EXCEEDED -> "The assistant used all the steps one message allows. What it did so far stays."
        ChatErrorKind.MAX_OUTPUT_TOKENS -> "The answer reached the length limit and was cut. Ask for a smaller step."
        ChatErrorKind.REFUSAL -> "The model declined to answer this request."
        ChatErrorKind.CONTENT_FILTER -> "The provider's content filter blocked the answer."
        ChatErrorKind.RATE_LIMITED ->
            if (retryAfterSeconds != null) "The provider is limiting requests. Try again in $retryAfterSeconds seconds." else "The provider is limiting requests. Try again in a moment."
        ChatErrorKind.NO_CREDITS -> "The provider account has no credit left. An administrator has to top it up."
        ChatErrorKind.AUTHENTICATION -> "The provider refused the API key of this installation. An administrator has to check it in the AI settings."
        ChatErrorKind.PROVIDER_UNAVAILABLE -> "The provider is overloaded or cannot be reached. Try again in a moment."
        ChatErrorKind.PROVIDER_ERROR -> "The provider refused the request or sent an answer that cannot be read. An administrator can check the model in the AI settings."
        ChatErrorKind.INTERNAL -> "The chat failed inside the Ikken server. What was changed so far stays; the server log has the details."
        else -> null
    }

    override val draftTitle = "Draft — not saved"
    override val draftText = "You are looking at changes made by the AI. Nobody else sees them until you save."
    override val discardDraft = "Discard"
    override val discardDraftTitle = "Discard the draft?"
    override val discardDraftText = "The changes made by the AI are lost. The conversation stays."
    override val openInYamlEditor = "Open in the YAML editor"
    override val unsavedDraftText = "The draft made by the AI was not saved. It is lost if you leave."
    override val reloadDiscardsDraftText = "Loading the newer version discards the draft made by the AI."

    override fun role(role: Role) = when (role) {
        Role.ADMIN -> "Administrator"
        Role.EDITOR -> "Editor"
        Role.VIEWER -> "Viewer"
    }

    override fun theme(theme: Theme) = when (theme) {
        Theme.SYSTEM -> "System"
        Theme.LIGHT -> "Light"
        Theme.DARK -> "Dark"
    }

    override val filtersPosition = "Filter bar"
    override val filtersPositionHint = "For everyone who reads this dashboard. In a column from 1024 px only; narrower, they stay above the panels."
    override val panelFilterChips = "Filters on panels"
    override val panelFilterChipsHint = "Each panel shows the filters it follows, with their value, next to its name. Turn off when the filters apply to the whole dashboard."
    override fun filterPosition(position: FilterPosition) = when (position) {
        FilterPosition.TOP -> "Above the panels"
        FilterPosition.LEFT -> "In a column on the left"
        FilterPosition.RIGHT -> "In a column on the right"
    }

    override fun error(kind: String) = when (kind) {
        ErrorKind.VALIDATION -> "Some values are not valid. Check them and try again."
        ErrorKind.UNAUTHORIZED -> "Your session has ended. Log in again."
        ErrorKind.INVALID_CREDENTIALS -> "Wrong email or password."
        ErrorKind.FORBIDDEN -> "You are not allowed to do this."
        ErrorKind.NOT_FOUND -> "It no longer exists. Reload the page."
        ErrorKind.CONFLICT -> "This conflicts with existing data."
        ErrorKind.THROTTLED -> "Too many failed attempts. Try again later."
        ErrorKind.PAYLOAD_TOO_LARGE -> "This is too large to be sent to the server."
        ErrorKind.SETUP_REQUIRED -> "The initial setup has not been completed yet."
        ErrorKind.INVALID_TEMPLATE -> "The query has a malformed {{variable}} placeholder."
        ErrorKind.UNSET_VARIABLE -> "A variable used by the query has no value."
        ErrorKind.STATEMENT_NOT_ALLOWED -> "Only a single read-only statement is allowed."
        ErrorKind.CONNECTION_NOT_FOUND -> "The connection no longer exists."
        ErrorKind.CONNECTION_FAILED -> "Could not connect to the database."
        ErrorKind.CONNECTION_BUSY -> "The database is busy: its queries were all taken for too long."
        ErrorKind.TIMEOUT -> "The query took too long and was stopped."
        ErrorKind.CANCELLED -> "The query was cancelled."
        ErrorKind.READ_ONLY_VIOLATION -> "The query tried to modify data."
        ErrorKind.DATABASE_ERROR -> "The database reported an error."
        ErrorKind.AI_PROVIDER_ERROR -> "The AI provider refused the request or cannot be reached."
        ErrorKind.MAIL_ERROR -> "The mail server refused the message or cannot be reached."
        ErrorKind.SLACK_ERROR -> "Slack refused the message or cannot be reached."
        ErrorKind.EXPIRED -> "The invitation has expired."
        else -> "Something went wrong. Try again."
    }

    override val editingTitle = "Editing — no changes"
    override val editingText = "Drag panels by their handle, resize them from the corner, or use the tools. Nothing is saved until you press Save."
    override val draftEditsText = "You are looking at unsaved changes. Nobody else sees them until you save."
    override val discardEditsText = "The unsaved changes are lost."
    override val unsavedEditsText = "The changes were not saved. They are lost if you leave."
    override val reloadDiscardsEditsText = "Loading the newer version discards the unsaved changes."
    override val editingTools = "Editing tools"
    override val addTab = "Add tab"
    override val dashboardSettings = "Dashboard settings"
    override val undo = "Undo"
    override val redo = "Redo"
    override fun movePanel(title: String) = "Move panel $title"
    override fun resizePanel(title: String) = "Resize panel $title"
    override val positionAndSize = "Position and size…"
    override val positionAndSizeTitle = "Position and size"
    override val layoutHint = "The grid has 12 columns; rows and columns count from 0. Panels that end up underneath are pushed down."
    override val layoutX = "Column (x)"
    override val layoutY = "Row (y)"
    override val layoutW = "Width (w)"
    override val layoutH = "Height (h)"
    override val wholeNumber = "Must be a whole number"
    override val fieldTitle = "Title"
    override val duplicate = "Duplicate"
    override val moveToTabChoice = "Move to tab…"
    override fun movePanelTitle(panel: String) = "Move \"$panel\" to another tab"
    override val movePanelTab = "Tab"
    override val movePanel = "Move"
    override val deletePanelTitle = "Delete the panel?"
    override fun deletePanelText(title: String) = "“$title” is removed from the draft. Undo brings it back."
    override val tabActions = "Tab actions"
    override val editTab = "Rename and describe…"
    override val editTabTitle = "Edit tab"
    override val moveTabLeft = "Move left"
    override val moveTabRight = "Move right"
    override val deleteTab = "Delete tab"
    override val onlyTab = "Only tab"
    override val deleteTabTitle = "Delete the tab?"
    override fun deleteTabText(title: String, panels: Int) =
        if (panels == 1) "“$title” and its panel are removed from the draft." else "“$title” and its $panels panels are removed from the draft."
    override val defaultTimeRange = "Default time range"
    override val timeKind = "Kind of range"
    override val timeRelative = "Relative: the last…"
    override val timeAbsolute = "Absolute: from – to"
    override val addFilter = "Add filter"
    override val editFilterTitle = "Edit filter"
    override val noFilters = "This dashboard has no filters."
    override val filterName = "Name"
    override val filterNameHint = "The variable {{name}} in SQL: lower-case letters, digits and _, starting with a letter."
    override val filterLabel = "Label"
    override val filterInput = "Input"
    override val filterInputSelect = "Select from options"
    override val filterInputFree = "Free input"
    override val filterMulti = "Several values"
    override val filterMultiHint = "The variable becomes a list. Nothing selected matches no rows."
    override val filterOptional = "Optional"
    override val filterOptionalHint = "Without a value the variable is NULL and the panels still run."
    override val filterOptions = "Options"
    override val optionsStatic = "Fixed list"
    override val optionsQuery = "From a query"
    override fun optionValue(index: Int) = "Value $index"
    override fun optionLabel(index: Int) = "Label $index (optional)"
    override val addOption = "Add option"
    override val removeOption = "Remove option"
    override val optionsSql = "SQL"
    override val optionsSqlHint = "Returns a column named value and, optionally, one named label."
    override val filterDefault = "Default"
    override val noDefault = "No default"
    override val defaultPerLine = "One value per line."
    override val moveUp = "Move up"
    override val moveDown = "Move down"
    override fun filterSummary(name: String, type: String) = "{{$name}} · $type"
    override val addFilterGroup = "Add group"
    override val editFilterGroupTitle = "Edit group"
    override val deleteFilterGroup = "Delete group"
    override val filterGroupLabel = "Header"
    override val filterGroupColor = "Color"
    override val filterGroup = "Group"
    override val noFilterGroup = "No group"
    override val emptyFilterGroup = "Drag filters here. A group without filters is not shown."
    override val dragToMove = "Drag to move"
    override fun resetFilterGroup(group: String) = "Reset $group to the defaults"
    override fun locationTab(tab: String) = "Tab “$tab”"
    override fun locationPanel(tab: String, panel: String) = "Tab “$tab” › panel “$panel”"
    override fun locationFilter(filter: String) = "Filter “$filter”"

    override val newPanel = "New panel"
    override val panelChangesLostText = "The changes to this panel have not been applied to the draft and will be lost."
    override val runFilters = "Filter values for the runs here (not saved)"
    override val markdownText = "Text (markdown)"
    override val markdownHint = "Links are allowed; raw HTML and images are not shown."
    override val panelSettings = "Panel settings"
    override val panelSection = "Panel"
    override val titleOptional = "Optional for a text panel."
    override val panelId = "Id"
    override val panelIdHint = "Names the panel for the API and the AI: lower-case letters, digits and _, unique in the dashboard."
    override val viewSection = "View"
    override val viewType = "View type"
    override val textView = "Text"
    override val panelTimeRangeSection = "Time range"
    override val panelTimeRange = "Range of {{from}} and {{to}}"
    override val panelTimeRangeHint = "A range of its own: the dashboard's time range picker does not change it."
    override val dashboardTimeRange = "The dashboard's"
    override val intervalSection = "Time buckets"
    override val intervalMode = "Size of {{interval_seconds}}"
    override val intervalHint = "Automatic: as many buckets as the panel can show at its width."
    override val intervalAutomatic = "Automatic"
    override val intervalFixed = "Fixed"
    override val intervalLimits = "Automatic within limits"
    override val intervalFixedSeconds = "Bucket size (seconds)"
    override val intervalMinSeconds = "Never finer than (seconds)"
    override val intervalMaxPoints = "At most (buckets)"
    override fun intervalSecondsHint(max: Int) = "1 to $max"
    override fun intervalPointsHint(min: Int, max: Int) = "$min to $max"
    override val commaSeparatedColumns = "Column names separated by commas."
    override val seriesLabels = "Series names"
    override fun seriesLabelOf(column: String) = "Name of the series $column"
    override val columnLabels = "Column names in the tooltip"
    override fun columnLabelOf(column: String) = "Name of the column $column"
    override val seriesColors = "Series colours"
    override val runForSeries = "Run the query to list the series."
    override fun colorOf(series: String) = "Colour of $series"
    override fun customColorOf(series: String) = "Custom colour of $series"
    override val seriesColorsAutomatic = "Every series gets a colour of the palette. Add one to choose it yourself."
    override val addSeriesColor = "Add a series colour"
    override fun removeSeriesColor(series: String) = "Remove the colour of $series"
    override val colorSeries = "Series"
    override fun seriesNotInResult(series: String) = "$series (not in this result)"
    override val colorCustom = "Custom…"
    override fun paletteColor(name: String) = when (name) {
        "blue" -> "Blue"
        "orange" -> "Orange"
        "green" -> "Green"
        "pink" -> "Pink"
        "purple" -> "Purple"
        "yellow" -> "Yellow"
        "red" -> "Red"
        "teal" -> "Teal"
        else -> name
    }
    override val horizontalAxis = "Horizontal axis"
    override val verticalAxis = "Vertical axis"
    override val axisTitle = "Axis title"
    override val axisLabels = "Labels"
    override fun labelRotation(degrees: Int) = if (degrees == 0) "Level, overlapping ones left out" else "Turned $degrees°, all shown"
    override val axisMin = "Minimum"
    override val axisMax = "Maximum"
    override val seriesDrawing = "Chart and axis per column"
    override fun seriesTypeOf(column: String) = "Chart of $column"
    override fun seriesAxisOf(column: String) = "Axis of $column"
    override fun stackedOf(column: String) = "$column stacked"
    override val seriesTypeLine = "Line"
    override val seriesTypeBar = "Bars"
    override val axisLeft = "Left axis"
    override val axisRight = "Right axis"
    override val rightAxis = "Right axis"
    override val onRightAxis = "on the right axis"
    override val notANumber = "Must be a number"
    override val valueFormat = "Value format"
    override val formatNone = "As it comes"
    override fun formatKind(kind: FormatKind) = when (kind) {
        FormatKind.NUMBER -> "Number"
        FormatKind.PERCENT -> "Percent"
        FormatKind.CURRENCY -> "Currency"
    }
    override val decimals = "Decimals"
    override val currencyCode = "Currency code"
    override val currencyCodeHint = "ISO 4217, such as USD or EUR."
    override val thousandsSeparators = "Thousands separators"
    override val pageSize = "Rows per page"
    override val treeLevel = "Tree level"
    override val treeLevelHint = "An integer column, 0 at the top. The query returns every row just before the rows under it."
    override val noTree = "None: a flat table"
    override val treeExpanded = "Levels open on load"
    override val allColumns = "All columns of the result"
    override fun columnNumber(number: Int) = "Column $number"
    override val tableColumn = "Column"
    override val columnLabel = "Header"
    override val columnAlign = "Alignment"
    override val alignDefault = "By type"
    override fun align(align: Align) = when (align) {
        Align.LEFT -> "Left"
        Align.CENTER -> "Center"
        Align.RIGHT -> "Right"
    }
    override val addColumn = "Add column"
    override val removeColumn = "Remove column"


    override val sources = "Sources"
    override val sourcesIntro = "The log tables the Logs page reads."
    override val sourceName = "Name"
    override val sourceSlug = "Slug"
    override val sourceSlugHint = "How a shared address names this source. Made from the name, and it does not follow it afterwards."
    override val sourceLeastPrivilegeTitle = "Everyone who can log in may search this table"
    override val sourceLeastPrivilegeText =
        "The Logs page is open to every role, and its SQL condition runs as this connection's database user. Give that user read-only access to only what everyone may see."
    override val newSource = "New source"
    override val noSourcesTitle = "No sources yet"
    override val noSourcesText = "Add a source to explore the logs of a table."
    override val sourceTable = "Table"
    override val sourceTableIntro = "Which table this source reads."
    override val schema = "Schema"
    override val table = "Table"
    override val logColumns = "Columns"
    override val logColumnsIntro = "What each column means to the Logs page."
    override val timestampColumn = "Timestamp column"
    override val timestampColumnHint = "Orders the rows and buckets the histogram."
    override val defaultSelect = "Default columns"
    override val defaultSelectHint = "Shown when nobody picks columns. An expression needs an alias, as in attrs['host'] AS host."
    override val bodyColumn = "Message column"
    override val bodyColumnHint = "What a search term with no field looks in."
    override val severityColumn = "Severity column"
    override val severityColumnHint = "Optional. Stacks the histogram."
    override val serviceColumn = "Service column"
    override val facetColumns = "Columns to filter by"
    override val facetColumnsAutomatic = "Chosen automatically"
    override val facetColumnsHint =
        "The logs page lists their values to tick. Automatic: the LowCardinality text columns of a ClickHouse table; none on PostgreSQL."
    override val defaultSource = "Default"
    override val defaultSourceHint = "The logs page opens on this source."
    override val noColumn = "None"
    override fun keyHint(hint: String) = when (hint) {
        "primary_key" -> "primary key"
        "sorting_key" -> "sorting key"
        "partition_key" -> "partition key"
        "sampling_key" -> "sampling key"
        else -> hint
    }
    override val sourceSaved = "Source saved"
    override val sourceDeleted = "Source deleted"
    override val sourceNameTaken = "A source with this name already exists."
    override fun deleteSourceTitle(name: String) = "Delete $name?"
    override val deleteSourceText = "The table itself is not touched."
    override fun connectionSourcesChanged(count: Int) =
        "$count log ${if (count == 1) "source names" else "sources name"} this connection and would stop finding it."

    override val logs = "Logs"
    override val logsIntro = "Search the log tables an administrator exposed."
    override val source = "Source"
    override val columns = "Columns"
    override val filterColumns = "Filter columns"
    override val noMatchingColumns = "No matching column"
    override fun addTypedColumn(name: String) = "Add $name"
    override fun columnsPicked(shown: String, more: Int) = if (more == 0) shown else "$shown +$more"
    override val orderBy = "Order"
    override val newestFirst = "Newest first"
    override val oldestFirst = "Oldest first"
    override val queryLanguage = "Query language"
    override val searchLogs = "Search"
    override val searchLogsPlaceholder = "level:error AND service:search*"
    override fun goToCharacter(position: Int) = "Go to character $position"
    override fun logSuggestion(kind: LogSuggestionKind) = when (kind) {
        LogSuggestionKind.FIELD -> "Column"
        LogSuggestionKind.KEY -> "Key"
        LogSuggestionKind.VALUE -> "Value"
        LogSuggestionKind.EQUALS -> "Equals"
        LogSuggestionKind.NOT_EQUALS -> "Is not"
        LogSuggestionKind.STARTS_WITH -> "Starts with"
        LogSuggestionKind.ENDS_WITH -> "Ends with"
        LogSuggestionKind.CONTAINS -> "Contains"
        LogSuggestionKind.MORE -> "More than"
        LogSuggestionKind.AT_LEAST -> "At least"
        LogSuggestionKind.LESS -> "Less than"
        LogSuggestionKind.AT_MOST -> "At most"
        LogSuggestionKind.EXISTS -> "Has a value"
        LogSuggestionKind.ABSENT -> "Has no value"
    }
    override val querySyntax = "Query syntax"
    override val querySyntaxExamples = listOf(
        "timeout" to "The word appears in the message",
        "\"timed out\"" to "The phrase appears in the message",
        "level:error" to "The field is exactly error",
        "attrs.host:web-1" to "The key host of the attributes column is web-1",
        "service:search*" to "Starts with search (? is one character)",
        "attrs.latency:>250" to "More than 250; also >=, <, <=",
        "status:[400 TO 499]" to "Between the two, ends included; {400 TO 499} excludes them",
        "attrs.user_id:*" to "The key is there at all",
        "level:error AND service:search" to "Both; OR and NOT as well, and AND is implied between two terms",
        "+level:error -service:cron" to "The same as AND and NOT",
        "(a OR b) AND c" to "Grouped; NOT binds tighter than AND, AND tighter than OR",
    )
    override val querySyntaxNotes =
        "AND, OR, NOT and TO are operators only in upper case. A value with a space, a colon or a bracket goes in " +
            "quotes, and \\ escapes the next character. A field's value matches case-sensitively, a word with no " +
            "field does not. Fuzzy (~), boost (^) and regular expressions are refused."
    override val whereClause = "SQL condition"
    override val whereClauseHint = "Added to the WHERE of the search, beside its time range."
    override val logHistogram = "Logs over time"
    override val dragToNarrow = "Drag across the chart to narrow the range."
    override fun clockChange(minutes: Int, from: String, to: String): String {
        val amount = kotlin.math.abs(minutes)
        val span = when {
            amount % 60 != 0 -> "$amount minutes"
            amount == 60 -> "1 hour"
            else -> "${amount / 60} hours"
        }
        return "Clocks went ${if (minutes < 0) "back" else "forward"} $span ($from → $to)"
    }
    override fun bucketLabel(time: String, count: String) = "$time: $count"
    override val logList = "Log lines"
    override fun resizeColumn(name: String) = "Resize $name"
    override val resizePanel = "Resize the panel"
    override val loadingMore = "Loading more lines"
    override val loadMoreCapped = "Narrow the range or add a filter to reach older lines."
    override val noLogsTitle = "No logs"
    override val noLogsText = "Nothing matched in this range."
    override val facets = "Filters"
    override fun facetsToggle(ticked: Int) = if (ticked == 0) "Filters" else "Filters ($ticked)"
    override val emptyValue = "(empty)"
    override fun showMoreValues(count: Int) = "Show $count more"
    override val showFewerValues = "Show fewer"
    override fun clearFacet(column: String) = "Clear $column"
    override val clearAllFacets = "Clear all"
    override fun facetValuesCut(shown: Int, distinct: String) = "The $shown most frequent of $distinct"
    override val noFacetValues = "No values in this range."
    override val logDetails = "Log line"
    override val rowDetails = "Row"
    override fun rowNeedsKeyColumns(table: String, columns: String) =
        "Only the values this result holds. Add $columns to the SELECT to read the whole line: they are what tells one row of $table from another."
    override val noSourceTitle = "No sources"
    override val noSourceText = "An administrator adds them in Admin → Sources."
    override fun moreKeys(count: Int) = "$count more"
    override val nullValue = "null"
    override val copyAsJson = "Copy the line as JSON"
    override val copyLink = "Copy a link to this line"
    override val logRowGone = "This line is no longer there"
    override val logRowGoneText = "The link names a line the table no longer holds. It may have been merged away or dropped."
    override val wrapValues = "Wrap long values"
    override val filterFields = "Filter fields"
    override val noMatchingFields = "No matching field"
    override val copyValue = "Copy the value"
    override fun addToSearch(field: String) = "Add $field to the search"
    override fun excludeFromSearch(field: String) = "Exclude this $field from the search"
    override fun onlyThisValue(field: String) = "Search only this $field"
    override fun addColumn(name: String) = "Show $name as a column"



    override fun fieldError(code: String, params: Map<String, String>) = when (code) {
        FieldErrorCode.BLANK -> "Must not be blank"
        FieldErrorCode.REQUIRED -> "Required"
        FieldErrorCode.REQUIRED_WHEN -> "Required when ${params["field"]} is ${params["value"]}"
        FieldErrorCode.TOO_SHORT -> "Must be at least ${params["min"]} characters"
        FieldErrorCode.TOO_LONG -> "Must be at most ${params["max"]} characters"
        FieldErrorCode.INVALID_EMAIL -> "Must be an email address"
        FieldErrorCode.OUT_OF_RANGE -> "Must be between ${params["min"]} and ${params["max"]}"
        FieldErrorCode.NOT_IN_FUTURE -> "Must be in the future"
        FieldErrorCode.INCORRECT_PASSWORD -> "The password is not correct"
        FieldErrorCode.UNSUPPORTED_TYPE -> "This type is not supported"
        FieldErrorCode.IMMUTABLE -> "Cannot be changed"
        FieldErrorCode.INVALID_URL -> "Must be an http or https URL"
        FieldErrorCode.TAKEN -> "Already in use"
        FieldErrorCode.INVALID_TIMEZONE -> "Must be an IANA time zone name, e.g. Europe/Rome"
        FieldErrorCode.NOT_BEFORE -> "Must be before ${params["field"]}"
        FieldErrorCode.INVALID_DURATION -> "Must be a count followed by m, h, d, w or M, e.g. 7d"
        FieldErrorCode.INVALID_VARIABLE_NAME -> "Must match ${params["pattern"]}"
        FieldErrorCode.BUILT_IN_VARIABLE -> "This name is a built-in variable"
        FieldErrorCode.DUPLICATE_VARIABLE -> "Declared twice"
        FieldErrorCode.WRONG_VARIABLE_TYPE ->
            if (params["list"] == "true") "Must be a list of ${params["type"]} values" else "Must be a ${params["type"]} value"
        FieldErrorCode.UNKNOWN_FIELD -> "Unknown field; allowed here: ${params["allowed"]}"
        FieldErrorCode.WRONG_TYPE -> when (params["expected"]) {
            "object" -> "Must be an object"
            "list" -> "Must be a list"
            "string" -> "Must be a text"
            "integer" -> "Must be a whole number"
            "number" -> "Must be a number"
            "boolean" -> "Must be true or false"
            else -> "Must be a date and time such as 2026-09-01T00:00:00Z"
        }
        FieldErrorCode.INVALID_VALUE -> "Must be one of: ${params["allowed"]}"
        FieldErrorCode.UNSUPPORTED_SCHEMA -> "Must be ${params["supported"]}, the only supported document schema"
        FieldErrorCode.INVALID_ID -> "Must match ${params["pattern"]}"
        FieldErrorCode.DUPLICATE_ID -> "Already used by ${params["first"]}"
        FieldErrorCode.EXACTLY_ONE_OF -> "Must have exactly one of: ${params["fields"]}"
        FieldErrorCode.NOT_ALLOWED_WHEN -> "Not allowed when ${params["field"]} is ${params["value"]}"
        FieldErrorCode.EMPTY -> "Must contain at least one item"
        FieldErrorCode.TOO_SMALL -> "Must be at least ${params["min"]}"
        FieldErrorCode.GRID_OVERFLOW -> "x + w must be at most ${params["columns"]}"
        FieldErrorCode.OVERLAP -> "Overlaps panel ${params["panel"]}"
        FieldErrorCode.THRESHOLD_ORDER ->
            if (params["direction"] == "below") "Must be at most the warning threshold when low values are bad"
            else "Must be at least the warning threshold when high values are bad"
        FieldErrorCode.NOT_GREATER -> "Must be greater than ${params["field"]}"
        FieldErrorCode.INVALID_COLOR -> "Must be a palette color (${params["palette"]}) or a hex color such as #4C6FFF"
        FieldErrorCode.INVALID_CURRENCY -> "Must be a 3-letter ISO 4217 code such as USD"
        FieldErrorCode.COLUMN_NOT_IN_RESULT -> missingColumn(params["column"].orEmpty())
        FieldErrorCode.COLUMN_NOT_NUMERIC -> "The column \"${params["column"]}\" is ${params["type"]}, not a number."
        FieldErrorCode.COLUMN_NOT_TIME -> "The column \"${params["column"]}\" is ${params["type"]}, not a date or a time."
        FieldErrorCode.UNKNOWN_VARIABLE -> "{{${params["name"]}}} is neither a built-in variable nor a declared filter"
        FieldErrorCode.VARIABLE_DECLARED_LATER ->
            "{{${params["name"]}}}: an options query may only use built-in variables and filters declared before its own"
        FieldErrorCode.INVALID_TEMPLATE -> "The SQL has a placeholder that cannot be bound or an unterminated literal or comment"
        FieldErrorCode.STATEMENT_NOT_ALLOWED -> "Only one SELECT or WITH statement is allowed"
        FieldErrorCode.CONNECTION_NOT_FOUND -> "This connection does not exist"
        FieldErrorCode.CONNECTION_UNAVAILABLE -> "This connection cannot be opened, so its SQL was not checked"
        FieldErrorCode.INVALID_YAML ->
            (if ("line" in params) "Invalid YAML at line ${params["line"]}, column ${params["column"]}" else "Invalid YAML") + params["problem"]?.let { ": $it" }.orEmpty()
        FieldErrorCode.UNKNOWN_FOLDER -> "This folder does not exist"
        FieldErrorCode.NOT_MULTIPLE_OF -> "Must be a whole multiple of ${params["field"]}"
        FieldErrorCode.UNKNOWN_DESTINATION -> "This alert destination does not exist"
        FieldErrorCode.UNKNOWN_POLICY -> "This alert policy does not exist"
        FieldErrorCode.NOT_A_POLICY_DESTINATION -> "This destination is not one the policy sends to"
        FieldErrorCode.UNKNOWN_OPTION -> "This option is not one of the destination's"
        FieldErrorCode.RANGE_TOO_LONG -> "Must span at most ${params["max_days"]} days"
        FieldErrorCode.TOO_MANY -> "At most ${params["max"]}"
        FieldErrorCode.TOO_FEW -> "At least ${params["min"]}"
        FieldErrorCode.ALERT_RESULT_SHAPE -> null
        FieldErrorCode.UNKNOWN_GROUP -> "Not a filter group of the dashboard"
        FieldErrorCode.GROUP_NOT_CONTIGUOUS -> "The filters of the group ${params["group"]} must follow one another"
        FieldErrorCode.UNKNOWN_FILTER -> "Not a filter of the dashboard"
        FieldErrorCode.UNKNOWN_PANEL -> "Not a panel of the dashboard"
        FieldErrorCode.UNKNOWN_TAB -> "Not a tab of the dashboard"
        FieldErrorCode.NO_QUERY -> "Has no query to run"
        FieldErrorCode.UNKNOWN_TABLE -> "This table is not in ${params["schema"]}, or the database user cannot see it"
        FieldErrorCode.UNKNOWN_COLUMN -> "Not a column of ${params["table"]}"
        FieldErrorCode.WRONG_COLUMN_TYPE -> "${params["column"]} holds ${params["actual"]}, and ${params["expected"]} is needed"
        FieldErrorCode.INVALID_EXPRESSION -> "The database does not accept this: ${params["problem"]}"
        FieldErrorCode.INVALID_QUERY -> "${params["problem"]} (at character ${(params["offset"]?.toIntOrNull() ?: 0) + 1})"
        FieldErrorCode.RESERVED_VARIABLE -> "{{${params["name"]}}} is a name the server keeps for its own values"
        FieldErrorCode.TOO_MANY_EQUAL_INSTANTS ->
            "Too many rows share one instant (${params["max"]}); this table has no key to tell them apart"
        FieldErrorCode.INVALID_FACET_VALUE -> "Not a value of this column: ${params["problem"]}"
        else -> null
    }
}

private object Italian : Messages {
    override val languageTag = "it"
    override val alerts = ItalianAlertTexts

    override val setupTitle = "Benvenuto in Ikken"
    override val setupIntro = "Crea l'account amministratore per iniziare."
    override val setupAlreadyCompleted = "La configurazione iniziale è già stata completata."
    override val createAdmin = "Crea amministratore"
    override val loginTitle = "Accedi a Ikken"
    override val logIn = "Accedi"
    override fun logInWith(provider: String) = "Accedi con $provider"
    override fun ssoError(code: String) = when (code) {
        "not_registered" -> "Questo account non ha accesso a Ikken. Chiedi a un amministratore di aggiungerti."
        "invitation_other_account" -> "Questo invito è per un altro account. Accedi con l'account dell'email invitata."
        "not_allowed" -> "Questo account non appartiene a un'organizzazione autorizzata a usare Ikken."
        "email_not_verified" -> "Il provider non ha verificato l'email di questo account."
        "denied" -> "L'accesso è stato annullato."
        "expired" -> "L'accesso ha richiesto troppo tempo. Riprova."
        else -> "L'accesso non è riuscito. Riprova tra poco."
    }
    override val sessionExpiredTitle = "La sessione è terminata"
    override val sessionExpiredText = "Accedi di nuovo per continuare. La pagina resta com'è, comprese le modifiche non salvate."
    override val sessionExpiredLogIn = "Accedi di nuovo"
    override val sessionExpiredFailed = "L'accesso non è riuscito. Controlla che il browser consenta la finestra di accesso e riprova."
    override val passwordOptionalHint = "Facoltativa: senza password, questa persona accede solo tramite il provider di identità. Almeno $MIN_PASSWORD_LENGTH caratteri."
    override val ssoLinked = "SSO"
    override val logOut = "Esci"
    override val email = "Email"
    override val displayName = "Nome"
    override val password = "Password"
    override val passwordHint = "Almeno $MIN_PASSWORD_LENGTH caratteri"

    override val loading = "Caricamento…"
    override val cancel = "Annulla"
    override val close = "Chiudi"
    override val done = "Fatto"
    override val retry = "Riprova"
    override val copy = "Copia"
    override val copied = "Copiato"
    override val never = "Mai"
    override val notFoundTitle = "Pagina non trovata"
    override val notFoundText = "La pagina non esiste oppure non hai i permessi per vederla."
    override val backToDashboards = "Torna alle dashboard"

    override val mainNavigation = "Navigazione principale"
    override val openNavigation = "Apri la navigazione"
    override val collapseSidebar = "Comprimi la barra laterale"
    override val expandSidebar = "Espandi la barra laterale"
    override val dashboards = "Dashboard"
    override val dashboardsIntro = "Tutto ciò che il tuo team tiene d'occhio, in un unico posto."
    override val noDashboardsTitle = "Ancora nessuna dashboard"
    override val explore = "Esplora"
    override val admin = "Amministrazione"
    override val users = "Utenti"
    override val connections = "Connessioni"

    override val preferences = "Preferenze"
    override val preferencesIntro = "Le modifiche si applicano subito e ti seguono su ogni dispositivo."
    override val preferencesSaved = "Preferenze salvate"
    override val appearance = "Aspetto"
    override val appearanceIntro = "Scegli l'aspetto di Ikken."
    override val theme = "Tema"
    override val languageAndRegion = "Lingua e area geografica"
    override val languageAndRegionIntro = "Usate per l'interfaccia, i numeri, le date e gli orari."
    override val language = "Lingua"
    override val timezone = "Fuso orario"
    override val timezoneHint = "Date e intervalli di tempo sono mostrati in questo fuso orario."
    override fun browserDefault(value: String) = "Predefinito del browser ($value)"

    override val changePassword = "Cambia password"
    override val changePasswordIntro =
        "Cambiando la password verrai disconnesso da tutti i dispositivi; i token API continuano a funzionare."
    override val currentPassword = "Password attuale"
    override val newPassword = "Nuova password"
    override val passwordChanged = "Password cambiata. Accedi con la nuova password."

    override val apiTokens = "Token API"
    override val apiTokensIntro = "I token permettono a script e client MCP di agire con il tuo account e i tuoi permessi."
    override val newToken = "Nuovo token"
    override val noTokensTitle = "Nessun token API"
    override val noTokensText = "Crea un token per collegare un client MCP o per chiamare l'API da uno script."
    override val tokenName = "Nome"
    override val tokenNameHint = "Dove verrà usato il token, ad es. \"Claude Desktop\"."
    override val tokenPrefix = "Token"
    override val created = "Creato"
    override val lastUsed = "Ultimo utilizzo"
    override val expires = "Scadenza"
    override val expired = "Scaduto"
    override val expiryDate = "Data di scadenza"
    override val expiryDateHint = "Facoltativa. Il token smette di funzionare alla fine di questo giorno."
    override val createToken = "Crea token"
    override val tokenCreatedTitle = "Token creato"
    override val tokenShownOnce = "Copia il token adesso. Non viene salvato in chiaro e non potrà più essere mostrato."
    override val mcpConnectTitle = "Collega un client MCP"
    override val mcpConnectIntro =
        "Un assistente AI che supporta MCP può esplorare i tuoi dati e creare dashboard con i tuoi permessi. Gli servono l'endpoint qui sotto e un token, inviato come intestazione bearer. Gli assistenti che supportano solo OAuth, come claude.ai, si collegano con il solo endpoint quando Ikken ha un indirizzo pubblico https."
    override val mcpEndpoint = "Endpoint MCP (Streamable HTTP)"
    override val mcpClaudeCode = "Claude Code: esegui questo comando"
    override val mcpJsonConfig = "Altri client: configurazione JSON (i nomi dei campi possono variare da un client all'altro)"
    override val mcpTokenPlaceholder = "<il tuo token>"
    override val revoke = "Revoca"
    override val tokenRevoked = "Token revocato"
    override fun revokeTokenTitle(name: String) = "Revocare \"$name\"?"
    override val revokeTokenText = "Tutto ciò che usa questo token smetterà subito di funzionare. L'operazione è irreversibile."

    override val usersIntro = "Le persone che possono accedere e ciò che ciascuna può fare."
    override val newUser = "Nuovo utente"
    override val createUser = "Crea utente"
    override val userCreated = "Utente creato"
    override val role = "Ruolo"
    override val roleHint = "I visualizzatori vedono le dashboard. Gli editor possono anche crearle, esplorare i dati e usare i token API. Gli amministratori gestiscono anche utenti e connessioni."
    override val status = "Stato"
    override val active = "Attivo"
    override val disabled = "Disabilitato"
    override val you = "Tu"
    override val actions = "Azioni"
    override val edit = "Modifica"
    override val save = "Salva"
    override val changesSaved = "Modifiche salvate"
    override fun editTitle(name: String) = "Modifica $name"
    override val accountEnabled = "Account abilitato"
    override val accountEnabledHint = "Un utente disabilitato viene disconnesso e non può accedere; i suoi token API smettono di funzionare."
    override val emailTaken = "Esiste già un utente con questa email."
    override val lastAdmin = "È l'unico amministratore attivo: non può essere disabilitato né cambiare ruolo."
    override val resetPassword = "Reimposta password"
    override fun resetPasswordTitle(name: String) = "Reimposta la password di $name"
    override val resetPasswordText = "L'utente viene disconnesso da tutti i dispositivi e accede con la nuova password. I token API continuano a funzionare."
    override val passwordReset = "Password reimpostata"
    override fun userTokensTitle(name: String) = "Token API di $name"
    override val noUserTokens = "Questo utente non ha token API."

    override fun oauthConsentTitle(client: String) = "Consentire a $client di usare Ikken?"
    override fun oauthConsentIntro(user: String) =
        "Leggerà i dati e creerà e modificherà dashboard tramite MCP come $user, con il tuo ruolo, finché non lo revochi in Token API."
    override fun oauthClientHost(host: String) = "L'app si identifica presso $host."
    override fun oauthRedirectHost(host: String) = "Dopo la risposta verrai inviato a $host."
    override val oauthLoopbackWarning =
        "La risposta va a un programma su questo computer. Consenti solo se hai appena avviato tu la connessione."
    override val oauthViewerCannotAllow = "I visualizzatori non possono collegare app: MCP richiede il ruolo editor. Chiedi a un amministratore."
    override val oauthAllow = "Consenti"
    override val oauthDeny = "Nega"
    override val oauthRequestGoneTitle = "Questa richiesta non è più valida"
    override val oauthRequestGoneText = "È scaduta o ha già ricevuto risposta. Riavvia la connessione dall'app."
    override val connectedApps = "App collegate"
    override val connectedAppsIntro = "App autorizzate a usare MCP tramite OAuth. Agiscono con il ruolo dell'utente."
    override val noConnectedApps = "Nessuna app collegata."
    override val connectedApp = "App"
    override val connectedAppHost = "Identificata presso"
    override val revokeAppText = "L'app smette subito di funzionare e dovrà chiedere di nuovo. L'operazione è irreversibile."
    override val appRevoked = "App revocata"
    override val logOutEverywhere = "Disconnetti ovunque"
    override fun logOutEverywhereTitle(name: String) = "Disconnettere $name ovunque?"
    override val logOutEverywhereText = "Tutte le sessioni di questo utente terminano subito, e le app collegate tramite OAuth perdono l'accesso. I token API continuano a funzionare."
    override val loggedOutEverywhere = "Tutte le sessioni sono terminate"

    override val connectionsIntro = "I database interrogati dalle dashboard e da Esplora. Ikken li usa solo in lettura."
    override val newConnection = "Nuova connessione"
    override val noConnectionsTitle = "Ancora nessuna connessione"
    override val noConnectionsText = "Collega un database ClickHouse o PostgreSQL per iniziare a creare dashboard."
    override val general = "Generale"
    override val connectionName = "Nome"
    override val connectionNameHint = "Il nome con cui gli autori delle dashboard indicheranno questo database."
    override val connectionSlug = "Slug"
    override val connectionSlugHint = "Il nome con cui i documenti indicano questa connessione, in query.connection. Lettere minuscole, cifre e trattini."
    override val connectionSlugKeptHint =
        "Il nome con cui i documenti indicano questa connessione, in query.connection. Non segue il nome: cambiarlo rompe i documenti che lo usano."
    override fun alertConditionsOf(names: List<String>) = "Condizioni di avviso: ${names.joinToString(", ")}"
    override fun connectionSlugChanged(old: String, dashboards: Int, savedQueries: Int, sources: Int, conditions: Int): String {
        val used = listOfNotNull(
            when (dashboards) {
                0 -> null
                1 -> "1 dashboard"
                else -> "$dashboards dashboard"
            },
            when (conditions) {
                0 -> null
                1 -> "1 condizione di avviso"
                else -> "$conditions condizioni di avviso"
            },
            when (savedQueries) {
                0 -> null
                1 -> "1 query salvata"
                else -> "$savedQueries query salvate"
            },
            when (sources) {
                0 -> null
                1 -> "1 sorgente di log"
                else -> "$sources sorgenti di log"
            },
        )
        val start = "I documenti che indicano questa connessione con \"$old\" non la troveranno più"
        return if (used.isEmpty()) "$start. Oggi non la usa nessuno." else "$start: la usano ${listed(used, "e")}. Aggiornali."
    }
    override val connectionType = "Tipo"
    override val server = "Server"
    override val host = "Host"
    override val port = "Porta"
    override val database = "Database"
    override val databaseUser = "Utente"
    override val databaseUserHint = "Si consiglia un utente del database di sola lettura. Ikken avvisa quando questo utente può scrivere."
    override val keepPasswordHint = "Lascia vuoto per mantenere la password attuale. Reinseriscila quando cambi host, porta, utente o TLS."
    override val apiKey = "Chiave API"
    override val apiKeyHint = "Creata nelle impostazioni dell'account del servizio. Ikken legge soltanto: invia richieste GET."
    override val serviceAccountKey = "Chiave del service account (JSON)"
    override val serviceAccountKeyHint = "Incolla l'intero file della chiave. Le query girano nel suo progetto, a cui vengono addebitate."
    override val encryption = "Cifratura"
    override val encryptionIntro = "TLS protegge la password e i dati nel tragitto verso il database."
    override val useTls = "Connetti con TLS"
    override val serverCertificate = "Certificato del server"
    override fun tlsVerify(verify: TlsVerify) = when (verify) {
        TlsVerify.SYSTEM -> "Verifica con i certificati di sistema"
        TlsVerify.CUSTOM_CA -> "Verifica con un certificato CA personalizzato"
        TlsVerify.NONE -> "Non verificare (non sicuro)"
    }
    override val caCertificate = "Certificato CA"
    override val caCertificateHint = "Testo PEM dell'autorità di certificazione che ha firmato il certificato del server."
    override val tlsInsecure = "Non sicuro: l'identità del server non viene controllata, quindi la password e i dati possono essere intercettati. Da usare solo per le prove."
    override val testConnection = "Prova la connessione"
    override val connectionSuccessful = "Connessione riuscita"
    override fun serverVersion(version: String) = "Versione del server $version"
    override val connectionSaved = "Connessione salvata"
    override val connectionSavedWithWarnings = "Funziona e può essere usata. Controlla gli avvisi qui sotto."
    override val canWrite = "Può scrivere"
    override val writeCapableTitle = "Questo utente del database può scrivere"
    override fun writeCapableTitle(connection: String) = "$connection: l'utente del database può scrivere"
    override val writeCapableText = "Ikken non scrive mai: il database esegue ogni query in modalità di sola lettura. Il vero confine restano i permessi dell'utente del database, perché la sola lettura non ferma ogni effetto collaterale che un utente privilegiato può causare. Si consiglia un utente di sola lettura. Creane uno con questo SQL come amministratore del database, poi salva la connessione con quell'utente:"
    override val limitedGuards = "Protezioni limitate"
    override val degradedGuardsTitle = "I limiti delle query non sono applicati dal server"
    override fun degradedGuardsTitle(connection: String) = "$connection: i limiti delle query non sono applicati dal server"
    override val degradedGuardsText = "Il profilo di questo utente del database è di sola lettura senza vincoli, quindi ClickHouse rifiuta il timeout e il limite di righe di ogni query. Ikken smette comunque di attendere e tronca i risultati dal proprio lato, ma una query abbandonata continua a girare sul server. Esegui questo SQL come amministratore di ClickHouse, poi salva di nuovo la connessione:"
    override val createConnection = "Crea connessione"
    override val connectionCreated = "Connessione creata"
    override val connectionNameTaken = "Esiste già una connessione con questo nome."
    override val delete = "Elimina"
    override fun deleteConnectionTitle(name: String) = "Eliminare \"$name\"?"
    override val deleteConnectionText = "Le dashboard e le query salvate che usano questa connessione smetteranno di funzionare. L'operazione è irreversibile."
    override val connectionDeleted = "Connessione eliminata"

    override val noDashboardsViewerText = "Le dashboard compariranno qui non appena un editor le avrà create."
    override val noDashboardsEditorText =
        "Le dashboard vengono create da un assistente AI collegato via MCP con uno dei tuoi token API, oppure scritte in YAML."
    override val searchDashboards = "Cerca dashboard"
    override fun noDashboardOrTabMatches(query: String) = "Nessun titolo di dashboard o di tab contiene \"$query\"."
    override val recentlyViewed = "Viste di recente"
    override val favorites = "Preferite"
    override val addToFavorites = "Aggiungi alle preferite"
    override val removeFromFavorites = "Togli dalle preferite"
    override val favorite = "Preferita"
    override val withoutFolder = "Senza cartella"
    override val noFolder = "Nessuna cartella"
    override val emptyFolder = "Nessuna dashboard in questa cartella."
    override val newFolder = "Nuova cartella"
    override val folderName = "Nome"
    override val createFolder = "Crea cartella"
    override val folderCreated = "Cartella creata"
    override val rename = "Rinomina"
    override fun renameFolderTitle(name: String) = "Rinomina \"$name\""
    override val folderRenamed = "Cartella rinominata"
    override val folderNameTaken = "Un'altra cartella ha già questo nome."
    override fun deleteFolderTitle(name: String) = "Eliminare la cartella \"$name\"?"
    override val deleteFolderText = "Solo una cartella vuota può essere eliminata."
    override val folderDeleted = "Cartella eliminata"
    override val folderNotEmpty = "La cartella contiene ancora dashboard, magari nel cestino. Spostale prima altrove."
    override val trash = "Cestino"
    override val trashIntro = "Le dashboard eliminate conservano la loro cronologia e possono essere ripristinate."
    override val trashEmptyTitle = "Il cestino è vuoto"
    override val trashEmptyText = "Le dashboard eliminate sono elencate qui."
    override val dashboard = "Dashboard"
    override val deleted = "Eliminata"
    override val restore = "Ripristina"
    override val dashboardRestored = "Dashboard ripristinata"

    override val breadcrumb = "Percorso"
    override val description = "Descrizione"
    override val tabs = "Schede"
    override val dashboardActions = "Azioni della dashboard"
    override val editYaml = "Modifica YAML"
    override val versionHistory = "Cronologia delle versioni"
    override val moveToFolder = "Sposta in una cartella"
    override val dashboardName = "Nome"
    override fun renameDashboardTitle(name: String) = "Rinomina \"$name\""
    override fun renamedTo(name: String) = "Rinominata in \"$name\""
    override val dashboardRenamed = "Dashboard rinominata"
    override val renameConflict = "Qualcuno ha salvato una nuova versione mentre questa era aperta. Chiudi e riprova."
    override fun moveDashboardTitle(name: String) = "Sposta \"$name\""
    override val folder = "Cartella"
    override val move = "Sposta"
    override val dashboardMoved = "Dashboard spostata"
    override fun deleteDashboardTitle(name: String) = "Eliminare \"$name\"?"
    override val deleteDashboardText = "La dashboard finisce nel cestino, da cui un editor può ripristinarla."
    override val dashboardDeleted = "Dashboard spostata nel cestino"
    override val deletePermanently = "Elimina definitivamente"
    override fun purgeDashboardTitle(name: String) = "Eliminare definitivamente \"$name\"?"
    override val purgeDashboardText = "La dashboard e tutta la cronologia delle sue versioni vengono rimosse per sempre. L'operazione non può essere annullata."
    override val dashboardPurged = "Dashboard eliminata definitivamente"
    override val dashboardInTrash = "Questa dashboard è nel cestino. I viewer non possono aprirla."
    override val newerVersionTitle = "Questa dashboard è cambiata"
    override val newerVersionText = "Stai guardando una versione precedente. Ricarica per vedere quella attuale."
    override val reload = "Ricarica"
    override val appUpdated = "Ikken è stato aggiornato. Ricarica la pagina per usare la nuova versione."

    override val timeRange = "Intervallo di tempo"
    override val relativeRange = "Intervallo relativo"
    override val defaultRange = "Predefinito"
    override fun duration(count: Int, unit: Char) = "$count ${unitName(unit, count)}"
    override fun lastDuration(count: Int, unit: Char): String {
        val feminine = unit == 'h' || unit == 'w'
        return if (count == 1) "${if (feminine) "Ultima" else "Ultimo"} ${unitName(unit, 1)}" else "${if (feminine) "Ultime" else "Ultimi"} ${duration(count, unit)}"
    }
    override val setCustom = "Personalizzato"
    override val customRangeTitle = "Intervallo personalizzato"
    override val rangeStart = "Inizio"
    override val rangeEnd = "Fine"
    override val setEndToNow = "Imposta la fine ad adesso"
    override val apply = "Applica"
    override val rangeStartNotBeforeEnd = "L'inizio deve precedere la fine."
    override val recentlyUsed = "Usati di recente"
    override val noRecentRanges = "Gli intervalli personalizzati che applichi restano qui."
    override val changeSettings = "Cambia impostazioni"

    override val refreshNow = "Aggiorna"
    override val refreshPanel = "Aggiorna questo pannello"
    override val panelMenu = "Azioni del pannello"
    override val viewQuery = "Vedi la query"
    override val exploreQuery = "Apri in Esplora"
    override val panelQuery = "Query di questo pannello"
    override val panelQueryText = "La query come è stata eseguita l'ultima volta, con i valori delle variabili scritti al loro posto. Il database li ha ricevuti come parametri."
    override val sharePanel = "Condividi link"
    override val sharePanelTitle = "Condividi il pannello"
    override val shareCapturing = "Sto fotografando il pannello…"
    override fun shareReady(expires: String) = "Chi ha questo link vede questa immagine del pannello, com'è adesso: Slack la mostra quando il link viene incollato. Aprendo il link si arriva alla dashboard, che chiede il login. Il link vale fino al $expires."
    override val shareWaitForPanel = "In caricamento"
    override val shareCaptureFailed = "Non è stato possibile fotografare il pannello."
    override val shareImageTooLarge = "L'immagine del pannello è troppo grande per essere condivisa."
    override val copyPanelImage = "Copia immagine"
    override val panelImageCopied = "Immagine del pannello copiata"
    override val panelImageCopyFailed = "Non è stato possibile copiare l'immagine del pannello."
    override val maximizePanel = "Ingrandisci"
    override val restorePanel = "Riduci"
    override val autoRefresh = "Aggiornamento automatico"
    override val refreshOff = "Disattivato"
    override val fullWidth = "Tutta la larghezza"
    override fun refreshEvery(count: Int, unit: Char) = if (count == 1) "Ogni ${unitName(unit, 1)}" else "Ogni ${duration(count, unit)}"

    override val filters = "Filtri"
    override val searchOptions = "Cerca"
    override val noOptions = "Nessuna opzione"
    override val noMatches = "Nessun risultato"
    override val optionsFailed = "Impossibile caricare le opzioni."
    override val clearSelection = "Azzera"
    override val only = "Solo"
    override fun onlyOption(label: String) = "Solo $label"
    override val noneSelected = "Nessuno"
    override val notSelected = "Seleziona…"
    override val allValues = "Tutti"

    private fun unitName(unit: Char, count: Int): String = when (unit) {
        's' -> if (count == 1) "secondo" else "secondi"
        'm' -> if (count == 1) "minuto" else "minuti"
        'h' -> if (count == 1) "ora" else "ore"
        'd' -> if (count == 1) "giorno" else "giorni"
        'w' -> if (count == 1) "settimana" else "settimane"
        else -> if (count == 1) "mese" else "mesi"
    }

    override val noData = "Nessun dato"
    override val noDataText = "La query non ha restituito righe."
    override fun selectFilter(label: String) = "Seleziona $label"
    override val selectFilterText = "Questo pannello ha bisogno di un valore per quel filtro."
    override val connectionNotFoundTitle = "Connessione non trovata"
    override val connectionNotFoundText = "La connessione interrogata da questo pannello è stata eliminata."
    override val askEditor = "Chiedi i dettagli a un editor di questa dashboard."
    override val truncated = "Troncato"
    override fun truncatedHint(rows: String) = "La query ha raggiunto il limite di righe: sono mostrate solo le prime $rows."
    override val ownTimeRangeHint = "Questo pannello ha un periodo proprio: quello della dashboard non lo cambia."
    override fun filteredBy(label: String, values: String) = "Filtrato per $label: $values"
    override fun filterCount(count: Int) = "$count filtri"
    override fun chartLabel(bars: Boolean, title: String) = "${if (bars) "Grafico a barre" else "Grafico a linee"}: $title"
    override fun chartSummary(series: List<String>, from: String, to: String) = "Serie: ${series.joinToString(", ")}. Asse X da $from a $to."
    override fun donutLabel(title: String) = "Grafico ad anello: $title"
    override fun donutSummary(slices: List<String>, total: String) = "Settori: ${slices.joinToString(", ")}. Totale: $total."
    override val donutTotal = "Totale"
    override val chartNotDrawable = "Impossibile disegnare il grafico"
    override fun missingColumn(name: String) = "Il risultato della query non ha la colonna \"$name\"."
    override fun rowRange(first: String, last: String, total: String) = "$first–$last di $total"
    override val previousPage = "Pagina precedente"
    override val nextPage = "Pagina successiva"

    override val newQuery = "Nuova query"
    override val unsavedChanges = "Modifiche non salvate"
    override val schemaBrowser = "Schema"
    override val connection = "Connessione"
    override val filterTables = "Filtra tabelle"
    override val noTables = "Nessuna tabella"
    override val noMatchingTables = "Nessuna tabella corrisponde al filtro."
    override val noColumns = "Nessuna colonna"
    override fun expand(name: String) = "Espandi $name"
    override val insertName = "Inserisci il nome nella query"
    override val sqlEditor = "Query SQL"
    override val timeRangeUnused = "Intervallo non applicato del tutto"
    override val timeRangeUnusedHint = "La query non usa sia {{from}} sia {{to}}, quindi l'intervallo di tempo selezionato non viene applicato del tutto."
    override val run = "Esegui"
    override val cancelRun = "Annulla"
    override val runOptions = "Altro con questa ricerca"
    override val exploreNeedsRun = "Eseguila prima"
    override fun notRunYet(shortcut: String) = "Scrivi una query ed eseguila con $shortcut."
    override val notRunTitle = "Non ancora eseguita"
    override val running = "In esecuzione…"
    override val runCancelled = "Annullata"
    override val runFailed = "Non riuscita"
    override val runDone = "Completata"
    override val variablesMissing = "Assegna un valore a ogni variabile"
    override fun rowCount(count: Int, formatted: String) = if (count == 1) "1 riga" else "$formatted righe"
    override fun milliseconds(formatted: String) = "$formatted ms"
    override val variables = "Variabili"
    override val variableType = "Tipo"
    override fun variableValue(name: String) = "Valore di $name"
    override val variableList = "Lista"
    override val variableColumnHint = "Scritto nella query come nome fra virgolette, non come valore."
    override val variableListHint = "Separa i valori con virgole."
    override val variableValueMissing = "Inserisci un valore"
    override fun variableValueInvalid(type: String, list: Boolean) = if (list) "Non sono valori $type validi separati da virgole" else "Non è un valore $type valido"
    override val notSet = "Non impostato"
    override val resultView = "Mostra il risultato come"
    override val tableView = "Tabella"
    override val chartView = "Grafico"
    override val chartType = "Tipo di grafico"
    override val chartSettings = "Impostazioni del grafico"
    override val lineChart = "Linee"
    override val barChart = "Barre"
    override val donutChart = "Anello"
    override val sankeyChart = "Sankey"
    override val billboardChart = "Numero"
    override val gaugeChart = "Indicatore"
    override val eventsChart = "Eventi"
    override val valueColumns = "Valori"
    override val tilesPerRow = "Uno per riga, con il nome da"
    override val firstRowOnly = "Solo la prima riga"
    override val tileCaptions = "Didascalie"
    override fun tileCaptionOf(column: String) = "Didascalia di $column"
    override val thresholds = "Soglie"
    override val warningAt = "Attenzione da"
    override val criticalAt = "Critico da"
    override val thresholdDirection = "Male quando il valore è"
    override val thresholdAbove = "Alto"
    override val thresholdBelow = "Basso"
    override val valueSize = "Dimensione del numero"
    override val valueSmall = "Piccola"
    override val valueMedium = "Media"
    override val valueLarge = "Grande"
    override val gaugeShape = "Forma"
    override val gaugeArc = "Arco"
    override val gaugeCircle = "Cerchio"
    override val gaugeBar = "Barra"
    override val gaugeMin = "Minimo"
    override val gaugeMaxFrom = "Massimo da"
    override val gaugeMaxNumber = "Un numero"
    override val gaugeMaxColumn = "Una colonna"
    override val gaugeMax = "Massimo"
    override val gaugeColor = "Colore"
    override val gaugeColorAutomatic = "Automatico"
    override val thresholdWarning = "Attenzione"
    override val thresholdCritical = "Critico"
    override fun tilesCut(shown: Int, total: Int) = "Mostrati $shown di $total"
    override fun billboardLabel(title: String) = "Numero: $title"
    override fun gaugeLabel(title: String) = "Indicatore: $title"
    override fun eventsLabel(title: String) = "Linea temporale di eventi: $title"
    override fun eventsSummary(lanes: List<String>, events: Int) = "Corsie: ${lanes.joinToString(", ")}. Eventi: $events."
    override fun lanesCut(shown: Int, total: Int) = "Mostrate $shown corsie di $total"
    override fun sankeyLabel(title: String) = "Diagramma di Sankey: $title"
    override fun sankeySummary(steps: List<String>) = "Flussi attraverso ${steps.joinToString(", poi ")}."
    override fun nodesCut(shown: Int, total: Int) = "Mostrati $shown nodi di $total"
    override fun sankeyFlow(from: String, to: String) = "$from → $to"
    override fun sankeyShareOf(share: String, node: String) = "$share di $node"
    override fun eventsHere(count: Int) = "$count eventi qui."
    override val clickToOpenEvent = "Clicca per aprirlo."
    override val eventDetails = "Evento"
    override val chooseEvent = "Eventi in questo punto"
    override fun moreEvents(count: Int) = "Altri $count: restringi l'intervallo per distinguerli."
    override val eventTimeColumn = "Momento"
    override val eventLaneColumn = "Corsie"
    override val eventSource = "Sorgente log"
    override val eventSourceHint = "Facoltativa: lo slug di una sorgente log. Con le colonne che identificano una riga nella SELECT, aprire un evento ne legge la riga intera."
    override fun tileText(caption: String, value: String, level: String?) = listOfNotNull("$caption: $value", level).joinToString(", ")
    override fun gaugeText(caption: String, value: String, min: String, max: String?, level: String?) =
        listOfNotNull("$caption: $value", max?.let { "su una scala da $min a $it" }, level).joinToString(", ")
    override val sliceColumn = "Settori"
    override val sliceValueColumn = "Dimensione dei settori"
    override val sankeySteps = "Passi"
    override val sankeyStepsHint = "Almeno due, da sinistra a destra nell'ordine delle colonne del risultato."
    override val sankeyValueColumn = "Dimensione dei flussi"
    override val xColumn = "Asse X"
    override val yColumns = "Asse Y"
    override val seriesColumn = "Serie"
    override val noSeries = "Nessuna"
    override val stacked = "In pila"
    override val smoothLines = "Linee smussate"
    override val legend = "Legenda"
    override val legendHidden = "Nascosta"
    override val legendClickShowsAlone = "Clic: mostra solo questa"
    override fun legendAltClickHidesAlone(apple: Boolean) = "${if (apple) "Opzione" else "Alt"}-clic: nascondi solo questa"
    override val legendClickShowsToo = "Clic: mostra anche questa"
    override val legendClickHides = "Clic: nascondi questa"
    override val legendClickShowsAll = "Clic: mostra di nuovo tutte"
    override fun legendPosition(position: String) = when (position) {
        "top" -> "In alto"
        "bottom" -> "In basso"
        "left" -> "A sinistra"
        else -> "A destra"
    }
    override val result = "Risultato"
    override val chooseColumns = "Scegli le colonne del grafico"
    override val chooseColumnsText = "Scegli la colonna dell'asse X e almeno una colonna numerica per l'asse Y."
    override val runForColumns = "Esegui la query per scegliere le colonne."
    override val savedQueries = "Query salvate"
    override val noSavedQueries = "Ancora nessuna query salvata"
    override val noSavedQueriesText = "Le query che salvi restano qui. Puoi vederle solo tu."
    override val queryHistory = "Cronologia"
    override val noQueryHistory = "Ancora nessuna query eseguita"
    override fun noQueryHistoryText(size: Int) = "Le ultime $size query che esegui restano qui finché non ricarichi o chiudi questa scheda. Scegline una per rimetterla nell'editor."
    override val saveAs = "Salva con nome…"
    override val saveQueryTitle = "Salva la query"
    override val queryName = "Nome"
    override val queryNameTaken = "Hai già una query salvata con questo nome."
    override val querySaved = "Query salvata"
    override fun renameQueryTitle(name: String) = "Rinomina \"$name\""
    override val queryRenamed = "Query rinominata"
    override fun deleteQueryTitle(name: String) = "Eliminare \"$name\"?"
    override val deleteQueryText = "La query salvata viene eliminata definitivamente. I pannelli delle dashboard creati da essa non cambiano."
    override val queryDeleted = "Query eliminata"
    override val savedQueryNotFound = "Questa query salvata non esiste più."
    override val moreActions = "Altre azioni"
    override val unsavedLeaveTitle = "Scartare le modifiche non salvate?"
    override val unsavedLeaveText = "La query ha modifiche non salvate. Se esci vanno perse."
    override val discardChanges = "Scarta le modifiche"
    override val addToDashboard = "Aggiungi a dashboard"
    override val addToDashboardTitle = "Aggiungi a una dashboard"
    override val resultMenu = "Azioni sul risultato"
    override val copyAsCsv = "Copia come CSV"
    override val downloadCsv = "Scarica come CSV"
    override val copiedAsCsv = "Copiato come CSV"
    override fun csvFirstRows(label: String, rows: String) = "$label (prime $rows righe)"
    override fun csvTooLargeToCopy(rows: String) = "Oltre $rows righe"
    override val panelTitle = "Titolo del pannello"
    override val tab = "Scheda"
    override val addPanel = "Aggiungi pannello"
    override val noDashboardsToAddTo = "Non c'è ancora nessuna dashboard. Le dashboard si creano tramite MCP o API."
    override fun panelAdded(dashboard: String) = "Il pannello è stato aggiunto a \"$dashboard\"."
    override val openDashboard = "Apri la dashboard"
    override val backToDashboard = "Torna alla dashboard"
    override fun missingFilters(names: String) = "La dashboard non ha un filtro per $names"
    override val missingFiltersText = "Un pannello può usare solo variabili che sono filtri della sua dashboard. Aggiungi il filtro alla dashboard (YAML o MCP) oppure togli la variabile dalla query."
    override val dashboardChangedTwice = "La dashboard continua a essere modificata da qualcun altro. Riprova."
    override val tabNoLongerExists = "La dashboard è stata modificata e non ha più questa scheda. Scegline un'altra."

    override val about = "Informazioni"
    override val aboutTitle = "Informazioni su Ikken"
    override fun version(version: String) = "Versione $version"
    override val nameOrigin =
        "Ikken (一見, \"uno sguardo\") viene dal proverbio giapponese hyakubun wa ikken ni shikazu (百聞は一見に如かず): " +
            "\"sentirlo cento volte non vale vederlo una volta\" — la versione giapponese di \"un'immagine vale più di mille parole\"."

    override val connectionInUseText =
        "Queste dashboard e query salvate usano la connessione. Senza di essa i pannelli mostrano \"Connessione non trovata\" finché non vengono modificati, " +
            "e le query si possono eseguire solo dopo aver scelto un'altra connessione."
    override fun savedQueriesOf(count: Int, owner: String) = if (count == 1) "1 query salvata di $owner" else "$count query salvate di $owner"
    override val deletedConnection = "Connessione eliminata"
    override val deletedConnectionText = "La connessione di questa query è stata eliminata. Scegli un'altra connessione per eseguirla."
    override val inTrash = "Nel cestino"
    override val deleteAnyway = "Elimina comunque"

    override val newDashboard = "Nuova dashboard"
    override val starterTab = "Principale"
    override val editDeletedTitle = "Una dashboard nel cestino non può essere modificata"
    override val yaml = "YAML"
    override val yamlEditor = "YAML della dashboard"
    override val codeEditorPhrases = mapOf(
        "Find" to "Trova",
        "Replace" to "Sostituisci",
        "next" to "successivo",
        "previous" to "precedente",
        "all" to "tutti",
        "match case" to "maiuscole/minuscole",
        "regexp" to "espressione regolare",
        "by word" to "parola intera",
        "replace" to "sostituisci",
        "replace all" to "sostituisci tutti",
        "close" to "chiudi",
        "current match" to "occorrenza corrente",
        "on line" to "alla riga",
        "replaced \$ matches" to "\$ occorrenze sostituite",
        "replaced match on line \$" to "occorrenza sostituita alla riga \$",
        "Go to line" to "Vai alla riga",
        "go" to "vai",
    )
    override val preview = "Anteprima"
    override val problems = "Problemi"
    override val checking = "Controllo in corso…"
    override fun problemSummary(errors: Int, warnings: Int) = when {
        errors == 0 && warnings == 0 -> "Nessun problema"
        errors == 0 -> "Nessun errore"
        else -> if (errors == 1) "1 errore" else "$errors errori"
    } + when (warnings) {
        0 -> ""
        1 -> " · 1 avviso"
        else -> " · $warnings avvisi"
    }
    override val warnings = "Avvisi — non impediscono il salvataggio"
    override val changeMessage = "Che cosa è cambiato (facoltativo)"
    override val changeMessageHint = "Compare nella cronologia delle versioni."
    override fun savedAsVersion(version: Int) = "Salvata come versione $version"
    override val descriptionSaved = "Descrizione salvata"
    override val saveDescription = "Salva descrizione"
    override fun saveUndone(version: Int) = "Di nuovo la versione $version. Le modifiche sono di nuovo da salvare."
    override val undoConflict = "Non annullato: nel frattempo la dashboard è cambiata."
    override val editDescription = "Modifica descrizione"
    override fun versionDescriptionTitle(version: Int) = "Descrizione della versione $version"
    override val fixProblemsFirst = "Il documento contiene errori: correggili prima di salvare."
    override val saveConflictTitle = "Esiste una versione più recente"
    override fun saveConflictText(version: Int) =
        "La versione $version è stata salvata mentre stavi modificando, quindi il salvataggio è stato rifiutato. Ricaricala e perdi le tue modifiche, oppure salva il tuo testo sopra di essa."
    override fun reloadVersion(version: Int) = "Ricarica la versione $version"
    override fun saveOverVersion(version: Int) = "Salva sopra la versione $version"
    override val reloadDiscardsText = "Ricaricando, il tuo testo viene sostituito dalla versione più recente. Le tue modifiche vanno perse."
    override val unsavedYamlText = "La dashboard ha modifiche non salvate. Se esci vanno perse."

    override val versions = "Versioni"
    override val versionDetail = "Versione"
    override fun versionName(version: Int) = "Versione $version"
    override val currentVersion = "Attuale"
    override fun versionSource(source: VersionSource) = when (source) {
        VersionSource.MCP -> "MCP"
        VersionSource.YAML_EDITOR -> "Editor YAML"
        VersionSource.EXPLORE -> "Esplora"
        VersionSource.RESTORE -> "Ripristino"
        VersionSource.API -> "API"
    }
    override fun restoredFrom(version: Int) = "Ripristinata dalla versione $version"
    override fun versionsKept(count: Int) = "Si conservano le ultime $count versioni di una dashboard; quelle più vecchie vengono rimosse."
    override val showOlderVersions = "Mostra versioni più vecchie"
    override val versionShow = "Che cosa mostrare"
    override val changesFromPrevious = "Modifiche"
    override val changesToCurrent = "Confronto con l'attuale"
    override fun versionYaml(version: Int) = "YAML della versione $version"
    override val noChanges = "Nessuna differenza."
    override val nothingBefore = "Niente (prima versione)"
    override val previousVersionNotKept = "La versione precedente a questa non è più conservata, quindi non c'è nulla con cui confrontarla."
    override val openThisVersion = "Apri questa versione"
    override val restoreVersion = "Ripristina"
    override fun restoreVersionTitle(version: Int) = "Ripristinare la versione $version?"
    override fun restoreVersionText(version: Int) =
        "Viene salvata una nuova versione con il contenuto della versione $version, che diventa quella attuale. Nulla viene rimosso dalla cronologia."
    override fun versionRestored(version: Int) = "Versione $version ripristinata"
    override val restoreConflict = "Nel frattempo la dashboard è cambiata. Ricarica la pagina e riprova."
    override fun oldVersionTitle(version: Int) = "Stai guardando la versione $version"
    override val oldVersionText = "Non è la versione attuale della dashboard. È in sola lettura."
    override val openCurrentVersion = "Apri la versione attuale"

    override val ai = "AI"
    override val aiIntro = "L'assistente che risponde a domande sulle dashboard e le modifica in una chat. È spento finché un provider non viene configurato e attivato qui."
    override val aiPrivacyTitle = "Cosa viene inviato al provider"
    override val aiPrivacyText = "La chat invia al provider scelto qui la conversazione, gli schemi dei database, l'SQL delle dashboard e i risultati delle query — righe dei tuoi database — insieme alla conoscenza di dominio qui sotto."
    override val aiProviderPanel = "Provider"
    override val aiProvider = "Provider"
    override fun aiProviderName(provider: AiProvider) = when (provider) {
        AiProvider.ANTHROPIC -> "Anthropic"
        AiProvider.OPENAI -> "OpenAI"
        AiProvider.OPENROUTER -> "OpenRouter"
        AiProvider.CUSTOM -> "Personalizzato (compatibile con OpenAI)"
    }
    override val aiProviderHint = "Cambiando il provider o l'URL di base la chiave API salvata viene rimossa: inserisci quella del nuovo."
    override val aiBaseUrl = "URL di base"
    override val aiBaseUrlHint = "Fino alla versione compresa, ad es. http://localhost:11434/v1"
    override val aiApiKey = "Chiave API"
    override val aiApiKeyStored = "Una chiave è salvata"
    override val aiApiKeyHint = "Non viene più mostrata. Lascia vuoto per mantenere la chiave salvata."
    override val aiModel = "Modello"
    override val aiModelHint = "Scrivi l'id di un modello, o carica l'elenco del provider."
    override val aiFallbackModel = "Modello di riserva"
    override val aiFallbackModelHint = "Facoltativo. Una risposta che il modello principale rifiuta per superamento dei limiti viene chiesta a questo."
    override val aiLoadModels = "Carica modelli"
    override fun aiModelsLoaded(count: Int) = if (count == 1) "1 modello è proposto nel campo." else "$count modelli sono proposti nel campo."
    override val aiModelsFailed = "Il provider non ha elencato i suoi modelli. Scrivi l'id del modello."
    override val aiEnabled = "Chat attiva"
    override val aiEnabledHint = "Chiunque possa accedere può usare la chat, con questa chiave."
    override val aiTest = "Prova"
    override val aiTestOk = "Il provider ha risposto."
    override val aiTestFailed = "Il provider ha rifiutato la prova"
    override val aiKnowledgePanel = "Conoscenza di dominio"
    override val aiKnowledgeIntro = "Ciò che l'assistente deve sapere della tua attività e dei tuoi dati: termini, regole, cosa evitare. Viene data alla chat e ai client MCP. Ogni connessione ha un campo proprio per il suo database."
    override val aiKnowledge = "Conoscenza (markdown)"
    override val connectionKnowledgePanel = "Conoscenza"

    override val emailSettings = "Email"
    override val emailIntro = "Il server di posta con cui Ikken invia le email. Gli inviti vengono inviati per email quando è configurato e attivo."
    override val emailServerPanel = "Server di posta"
    override val emailProvider = "Provider"
    override val emailProviderHint = "Come vengono inviate le email. SMTP funziona con ogni servizio di posta."
    override fun mailProviderName(provider: MailProvider) = when (provider) {
        MailProvider.SMTP -> "SMTP"
    }
    override val emailSecurity = "Sicurezza della connessione"
    override fun mailSecurityName(security: MailSecurity) = when (security) {
        MailSecurity.NONE -> "Nessuna"
        MailSecurity.STARTTLS -> "STARTTLS"
        MailSecurity.TLS -> "TLS"
    }
    override val emailUsername = "Nome utente"
    override val emailUsernameHint = "Vuoto per un server che non richiede autenticazione."
    override val emailPasswordHint = "Non viene più mostrata. Vuota mantiene quella salvata; cambiando host o nome utente viene eliminata."
    override val emailPasswordStored = "Una password è salvata"
    override val emailFromAddress = "Indirizzo mittente"
    override val emailFromAddressHint = "Il mittente di ogni email; il server di posta deve accettarlo."
    override val emailFromName = "Nome mittente"
    override val emailFromNameHint = "Mostrato accanto all'indirizzo, ad esempio il nome della tua azienda. Facoltativo."
    override val emailTestRecipient = "Invia un'email di prova a"
    override val emailTestHint = "Inviata con i valori qui sopra, salvati o no."
    override val emailSendTest = "Invia email di prova"
    override val emailTestOk = "Il server di posta ha accettato l'email di prova."
    override val emailTestFailed = "Impossibile inviare l'email di prova"
    override val emailEnabled = "Invia email"
    override val emailEnabledHint = "Se disattivato non viene inviato nulla: gli inviti sono solo un link da copiare."
    override val inviteUser = "Invita utente"
    override val inviteUserText = "La persona riceve un link, valido 48 ore, per accedere."
    override val sendInvitation = "Invita"
    override val invitationLanguageHint = "La lingua dell'email e dell'account."
    override val invitations = "Inviti"
    override val invitedBy = "Invitato da"
    override val invitationEmail = "Email"
    override val invitationEmailSent = "Inviata"
    override val invitationEmailNotSent = "Non inviata"
    override val newInvite = "Nuovo invito"
    override fun newInviteTitle(email: String) = "Inviare un nuovo invito a $email?"
    override val newInviteText = "Viene creato un nuovo link, valido 48 ore. Il link precedente smette di funzionare."
    override fun deleteInvitationTitle(email: String) = "Eliminare l'invito di $email?"
    override val deleteInvitationText = "Il suo link smette di funzionare."
    override val invitationDeleted = "Invito eliminato"
    override val invitationCreatedTitle = "Invito creato"
    override fun invitationSentTo(email: String) = "Email di invito inviata a $email."
    override val invitationEmailFailed = "Impossibile inviare l'email di invito"
    override val invitationEmailNotConfigured = "Nessuna email inviata: l'email non è configurata o è disattivata (Amministrazione → Email). Consegna tu il link alla persona."
    override val invitationLink = "Link di invito"
    override val invitationLinkNote = "Il link viene mostrato solo questa volta ed è valido 48 ore."
    override val invitationTitle = "Entra in Ikken"
    override fun invitedAs(name: String, email: String) = "Sei stato invitato come $name ($email). Scegli una password per accedere."
    override fun invitedAsWithProvider(name: String, email: String, provider: String) =
        "Sei stato invitato come $name ($email). Accedi con $provider usando questa email, oppure scegli una password."
    override val repeatPassword = "Ripeti la password"
    override val passwordsDoNotMatch = "Le due password non coincidono"
    override val invitationSubmit = "Imposta la password e accedi"
    override val invitationUnusableTitle = "Questo invito non può essere usato"
    override val invitationUnknown = "Il link non è valido o è già stato usato. Se sei già entrato, accedi; altrimenti chiedi un nuovo invito all'amministratore."
    override val invitationExpired = "L'invito è scaduto. Chiedi un nuovo invito all'amministratore."
    override fun invitationThrottled(seconds: Int?) = when {
        seconds == null -> "Troppi tentativi. Riprova più tardi."
        seconds < 120 -> "Troppi tentativi. Riprova tra $seconds secondi."
        else -> "Troppi tentativi. Riprova tra ${(seconds + 59) / 60} minuti."
    }
    override val invitationEmailTaken = "Esiste già un utente con questa email. Accedi, oppure chiedi all'amministratore."
    override fun invitationActiveSession(name: String, email: String) =
        "$name ($email) è connesso in questo browser. Continuando, quell'account viene disconnesso e poi si apre l'invito."
    override val invitationContinue = "Esci e continua"
    override val connectionKnowledgeIntro = "Ciò che un'AI deve sapere di questo database: cosa significano le tabelle, come si collegano, le insidie. Viene data alla chat e ai client MCP."
    override val connectionKnowledge = "Conoscenza (markdown)"
    override val queryLimits = "Limiti delle query"
    override fun queryLimitsIntro(maxSeconds: Int, maxRows: String, maxMcpRows: String) =
        "Quanto a lungo può durare una query su questa connessione e quante righe restituisce. Un campo vuoto mantiene il valore predefinito, mostrato in grigio. Al massimo $maxSeconds s e $maxRows righe ($maxMcpRows per MCP e la chat, le cui righe vanno a un modello)."
    override fun queryKind(kind: QueryKind) = when (kind) {
        QueryKind.PANELS -> "Pannelli"
        QueryKind.FILTER_OPTIONS -> "Opzioni dei filtri"
        QueryKind.EXPLORE -> "Esplora"
        QueryKind.MCP -> "MCP e chat"
        QueryKind.ALERTS -> "Avvisi"
    }
    override val queryKindColumn = "Query"
    override val timeoutSeconds = "Timeout (s)"
    override val rowLimit = "Limite righe"
    override val concurrentQueries = "Query in contemporanea"
    override fun concurrentQueriesIntro(default: Int, max: Int) =
        "Quante query girano insieme su questa connessione. Le altre aspettano in coda (prima le opzioni dei filtri) e falliscono come \"occupato\" dopo aver aspettato quanto il loro timeout. Alzalo solo se il database lo regge. Un campo vuoto mantiene $default; al massimo $max."

    override val askAi = "Chiedi all'AI"
    override val editWithAi = "Modifica con l'AI"
    override val chatIntroViewer = "Fai domande su questa dashboard: cosa mostrano i pannelli e come sono calcolati i numeri."
    override val chatIntroEditor = "Fai domande su questa dashboard o di' cosa cambiare. Le modifiche vanno in una bozza che salvi o scarti."
    override val chatIntroExplore = "Di' cosa vuoi sapere. L'assistente scrive la query nell'editor e la esegue."
    override val chatConversation = "Conversazione"
    override val chatMessage = "Messaggio"
    override val chatPlaceholder = "Invio manda, Maiusc+Invio va a capo"
    override val chatSend = "Invia"
    override val chatStop = "Ferma"
    override val chatNewConversation = "Nuova conversazione"
    override val chatYou = "Tu: "
    override val chatAssistant = "AI: "
    override val chatThinking = "Al lavoro…"
    override val chatToolActivity = "Strumenti usati"
    override fun toolStatus(status: ToolStatus) = when (status) {
        ToolStatus.RUNNING -> "in corso"
        ToolStatus.OK -> "ok"
        ToolStatus.FAILED -> "fallito"
    }
    override fun chatUsage(inputTokens: Int, outputTokens: Int) = "Ultima risposta: $inputTokens token in ingresso, $outputTokens in uscita"
    override val chatNotStored = "Questa conversazione non può più essere conservata in questo browser (è troppo lunga, o lo spazio non è disponibile): ricaricando la pagina va persa."
    override val chatContinue = "Continua"
    override val chatContinueMessage = "Continua."
    override val chatNewWithQuery = "Inizia una nuova conversazione con la query attuale"
    override val chatNewWithDraft = "Inizia una nuova conversazione con la bozza attuale"
    override val chatOpenAiSettings = "Apri le impostazioni AI"
    override val chatUnknownConnection = "L'assistente ha scelto una connessione che non esiste più."
    override fun chatError(kind: String, retryAfterSeconds: Long?, isAdmin: Boolean) = when (kind) {
        ChatErrorKind.NOT_CONFIGURED ->
            if (isAdmin) "La chat non è configurata o è spenta. Impostala in Amministrazione → AI." else "La chat non è disponibile. Chiedi a un amministratore di configurarla."
        ChatErrorKind.SUPERSEDED -> "Questa risposta è stata interrotta perché hai inviato un altro messaggio, forse in un'altra scheda. Ciò che è stato cambiato finora resta."
        CHAT_CONNECTION_LOST -> "La connessione a Ikken si è interrotta mentre la risposta veniva scritta. Ciò che è arrivato resta."
        ChatErrorKind.CONVERSATION_TOO_LARGE ->
            "La conversazione è troppo grande per essere inviata. Riduci la query o la dashboard, o inizia una nuova conversazione: ciò che vedi resta com'è."
        ChatErrorKind.CONTEXT_WINDOW_EXCEEDED ->
            "La conversazione non entra più nel modello. Chiedi meno righe o una query più piccola, o inizia una nuova conversazione: ciò che vedi resta com'è."
        ChatErrorKind.TOOL_ROUNDS_EXCEEDED -> "L'assistente ha usato tutti i passi che un messaggio consente. Ciò che ha fatto finora resta."
        ChatErrorKind.MAX_OUTPUT_TOKENS -> "La risposta ha raggiunto il limite di lunghezza ed è stata troncata. Chiedi un passo più piccolo."
        ChatErrorKind.REFUSAL -> "Il modello ha rifiutato di rispondere a questa richiesta."
        ChatErrorKind.CONTENT_FILTER -> "Il filtro dei contenuti del provider ha bloccato la risposta."
        ChatErrorKind.RATE_LIMITED ->
            if (retryAfterSeconds != null) "Il provider sta limitando le richieste. Riprova tra $retryAfterSeconds secondi." else "Il provider sta limitando le richieste. Riprova tra poco."
        ChatErrorKind.NO_CREDITS -> "L'account del provider ha esaurito il credito. Un amministratore deve ricaricarlo."
        ChatErrorKind.AUTHENTICATION -> "Il provider ha rifiutato la chiave API di questa installazione. Un amministratore deve controllarla nelle impostazioni AI."
        ChatErrorKind.PROVIDER_UNAVAILABLE -> "Il provider è sovraccarico o non raggiungibile. Riprova tra poco."
        ChatErrorKind.PROVIDER_ERROR -> "Il provider ha rifiutato la richiesta o ha risposto in modo illeggibile. Un amministratore può controllare il modello nelle impostazioni AI."
        ChatErrorKind.INTERNAL -> "La chat ha avuto un errore nel server Ikken. Ciò che è stato cambiato finora resta; i dettagli sono nel log del server."
        else -> null
    }

    override val draftTitle = "Bozza — non salvata"
    override val draftText = "Stai guardando le modifiche fatte dall'AI. Nessun altro le vede finché non salvi."
    override val discardDraft = "Scarta"
    override val discardDraftTitle = "Scartare la bozza?"
    override val discardDraftText = "Le modifiche fatte dall'AI vanno perse. La conversazione resta."
    override val openInYamlEditor = "Apri nell'editor YAML"
    override val unsavedDraftText = "La bozza fatta dall'AI non è stata salvata. Se esci va persa."
    override val reloadDiscardsDraftText = "Caricando la versione più recente la bozza fatta dall'AI viene scartata."

    override fun role(role: Role) = when (role) {
        Role.ADMIN -> "Amministratore"
        Role.EDITOR -> "Editor"
        Role.VIEWER -> "Visualizzatore"
    }

    override fun theme(theme: Theme) = when (theme) {
        Theme.SYSTEM -> "Sistema"
        Theme.LIGHT -> "Chiaro"
        Theme.DARK -> "Scuro"
    }

    override val filtersPosition = "Barra dei filtri"
    override val filtersPositionHint = "Per chiunque legga questa dashboard. In colonna solo da 1024 px; sotto restano sopra i pannelli."
    override val panelFilterChips = "Filtri sui pannelli"
    override val panelFilterChipsHint = "Ogni pannello mostra, dopo il titolo, i filtri che segue e il loro valore. Disattiva se i filtri valgono per tutta la dashboard."
    override fun filterPosition(position: FilterPosition) = when (position) {
        FilterPosition.TOP -> "Sopra i pannelli"
        FilterPosition.LEFT -> "In colonna a sinistra"
        FilterPosition.RIGHT -> "In colonna a destra"
    }

    override fun error(kind: String) = when (kind) {
        ErrorKind.VALIDATION -> "Alcuni valori non sono validi. Controllali e riprova."
        ErrorKind.UNAUTHORIZED -> "La sessione è terminata. Accedi di nuovo."
        ErrorKind.INVALID_CREDENTIALS -> "Email o password errati."
        ErrorKind.FORBIDDEN -> "Non hai i permessi per questa operazione."
        ErrorKind.NOT_FOUND -> "Non esiste più. Ricarica la pagina."
        ErrorKind.CONFLICT -> "In conflitto con dati esistenti."
        ErrorKind.THROTTLED -> "Troppi tentativi falliti. Riprova più tardi."
        ErrorKind.PAYLOAD_TOO_LARGE -> "È troppo grande per essere inviato al server."
        ErrorKind.SETUP_REQUIRED -> "La configurazione iniziale non è ancora stata completata."
        ErrorKind.INVALID_TEMPLATE -> "La query contiene un segnaposto {{variabile}} non valido."
        ErrorKind.UNSET_VARIABLE -> "Una variabile usata dalla query non ha un valore."
        ErrorKind.STATEMENT_NOT_ALLOWED -> "È consentita una sola istruzione di sola lettura."
        ErrorKind.CONNECTION_NOT_FOUND -> "La connessione non esiste più."
        ErrorKind.CONNECTION_FAILED -> "Impossibile connettersi al database."
        ErrorKind.CONNECTION_BUSY -> "Il database è occupato: le sue query sono state tutte in uso troppo a lungo."
        ErrorKind.TIMEOUT -> "La query ha impiegato troppo tempo ed è stata interrotta."
        ErrorKind.CANCELLED -> "La query è stata annullata."
        ErrorKind.READ_ONLY_VIOLATION -> "La query ha tentato di modificare dei dati."
        ErrorKind.DATABASE_ERROR -> "Il database ha segnalato un errore."
        ErrorKind.AI_PROVIDER_ERROR -> "Il provider AI ha rifiutato la richiesta o non è raggiungibile."
        ErrorKind.MAIL_ERROR -> "Il server di posta ha rifiutato il messaggio o non è raggiungibile."
        ErrorKind.SLACK_ERROR -> "Slack ha rifiutato il messaggio o non è raggiungibile."
        ErrorKind.EXPIRED -> "L'invito è scaduto."
        else -> "Qualcosa è andato storto. Riprova."
    }

    override val editingTitle = "Modifica — nessun cambiamento"
    override val editingText = "Trascina i pannelli dalla maniglia, ridimensionali dall'angolo o usa gli strumenti. Niente viene salvato finché non premi Salva."
    override val draftEditsText = "Stai guardando modifiche non salvate. Nessun altro le vede finché non salvi."
    override val discardEditsText = "Le modifiche non salvate vanno perse."
    override val unsavedEditsText = "Le modifiche non sono state salvate. Se esci vanno perse."
    override val reloadDiscardsEditsText = "Caricando la versione più recente le modifiche non salvate vanno perse."
    override val editingTools = "Strumenti di modifica"
    override val addTab = "Aggiungi scheda"
    override val dashboardSettings = "Impostazioni della dashboard"
    override val undo = "Annulla"
    override val redo = "Ripeti"
    override fun movePanel(title: String) = "Sposta il pannello $title"
    override fun resizePanel(title: String) = "Ridimensiona il pannello $title"
    override val positionAndSize = "Posizione e dimensioni…"
    override val positionAndSizeTitle = "Posizione e dimensioni"
    override val layoutHint = "La griglia ha 12 colonne; righe e colonne si contano da 0. I pannelli che finiscono sotto vengono spinti in basso."
    override val layoutX = "Colonna (x)"
    override val layoutY = "Riga (y)"
    override val layoutW = "Larghezza (w)"
    override val layoutH = "Altezza (h)"
    override val wholeNumber = "Deve essere un numero intero"
    override val fieldTitle = "Titolo"
    override val duplicate = "Duplica"
    override val moveToTabChoice = "Sposta in una scheda…"
    override fun movePanelTitle(panel: String) = "Sposta \"$panel\" in un'altra scheda"
    override val movePanelTab = "Scheda"
    override val movePanel = "Sposta"
    override val deletePanelTitle = "Eliminare il pannello?"
    override fun deletePanelText(title: String) = "«$title» viene tolto dalla bozza. Con Annulla torna."
    override val tabActions = "Azioni della scheda"
    override val editTab = "Rinomina e descrivi…"
    override val editTabTitle = "Modifica scheda"
    override val moveTabLeft = "Sposta a sinistra"
    override val moveTabRight = "Sposta a destra"
    override val deleteTab = "Elimina scheda"
    override val onlyTab = "Unica scheda"
    override val deleteTabTitle = "Eliminare la scheda?"
    override fun deleteTabText(title: String, panels: Int) =
        if (panels == 1) "«$title» e il suo pannello vengono tolti dalla bozza." else "«$title» e i suoi $panels pannelli vengono tolti dalla bozza."
    override val defaultTimeRange = "Intervallo di tempo predefinito"
    override val timeKind = "Tipo di intervallo"
    override val timeRelative = "Relativo: gli ultimi…"
    override val timeAbsolute = "Assoluto: da – a"
    override val addFilter = "Aggiungi filtro"
    override val editFilterTitle = "Modifica filtro"
    override val noFilters = "Questa dashboard non ha filtri."
    override val filterName = "Nome"
    override val filterNameHint = "La variabile {{nome}} nell'SQL: lettere minuscole, cifre e _, iniziando con una lettera."
    override val filterLabel = "Etichetta"
    override val filterInput = "Inserimento"
    override val filterInputSelect = "Scelta tra opzioni"
    override val filterInputFree = "Valore libero"
    override val filterMulti = "Più valori"
    override val filterMultiHint = "La variabile diventa una lista. Senza selezione non corrisponde nessuna riga."
    override val filterOptional = "Facoltativo"
    override val filterOptionalHint = "Senza valore la variabile è NULL e i pannelli vengono eseguiti comunque."
    override val filterOptions = "Opzioni"
    override val optionsStatic = "Elenco fisso"
    override val optionsQuery = "Da una query"
    override fun optionValue(index: Int) = "Valore $index"
    override fun optionLabel(index: Int) = "Etichetta $index (facoltativa)"
    override val addOption = "Aggiungi opzione"
    override val removeOption = "Togli opzione"
    override val optionsSql = "SQL"
    override val optionsSqlHint = "Restituisce una colonna di nome value e, se vuoi, una di nome label."
    override val filterDefault = "Valore predefinito"
    override val noDefault = "Nessun valore predefinito"
    override val defaultPerLine = "Un valore per riga."
    override val moveUp = "Sposta su"
    override val moveDown = "Sposta giù"
    override fun filterSummary(name: String, type: String) = "{{$name}} · $type"
    override val addFilterGroup = "Aggiungi gruppo"
    override val editFilterGroupTitle = "Modifica gruppo"
    override val deleteFilterGroup = "Elimina gruppo"
    override val filterGroupLabel = "Intestazione"
    override val filterGroupColor = "Colore"
    override val filterGroup = "Gruppo"
    override val noFilterGroup = "Nessun gruppo"
    override val emptyFilterGroup = "Trascina qui i filtri. Un gruppo senza filtri non viene mostrato."
    override val dragToMove = "Trascina per spostare"
    override fun resetFilterGroup(group: String) = "Riporta $group ai valori predefiniti"
    override fun locationTab(tab: String) = "Scheda «$tab»"
    override fun locationPanel(tab: String, panel: String) = "Scheda «$tab» › pannello «$panel»"
    override fun locationFilter(filter: String) = "Filtro «$filter»"

    override val newPanel = "Nuovo pannello"
    override val panelChangesLostText = "Le modifiche a questo pannello non sono state applicate alla bozza e andranno perse."
    override val runFilters = "Valori dei filtri per le esecuzioni qui (non salvati)"
    override val markdownText = "Testo (markdown)"
    override val markdownHint = "I link sono ammessi; HTML e immagini non vengono mostrati."
    override val panelSettings = "Impostazioni del pannello"
    override val panelSection = "Pannello"
    override val titleOptional = "Facoltativo per un pannello di testo."
    override val panelId = "Id"
    override val panelIdHint = "Identifica il pannello per l'API e l'IA: lettere minuscole, cifre e _, unico nella dashboard."
    override val viewSection = "Vista"
    override val viewType = "Tipo di vista"
    override val textView = "Testo"
    override val panelTimeRangeSection = "Periodo"
    override val panelTimeRange = "Periodo di {{from}} e {{to}}"
    override val panelTimeRangeHint = "Un periodo proprio: il selettore del periodo della dashboard non lo cambia."
    override val dashboardTimeRange = "Quello della dashboard"
    override val intervalSection = "Intervalli di tempo"
    override val intervalMode = "Ampiezza di {{interval_seconds}}"
    override val intervalHint = "Automatica: tanti intervalli quanti il pannello ne può mostrare alla sua larghezza."
    override val intervalAutomatic = "Automatica"
    override val intervalFixed = "Fissa"
    override val intervalLimits = "Automatica entro limiti"
    override val intervalFixedSeconds = "Ampiezza dell'intervallo (secondi)"
    override val intervalMinSeconds = "Mai più fine di (secondi)"
    override val intervalMaxPoints = "Al massimo (intervalli)"
    override fun intervalSecondsHint(max: Int) = "Da 1 a $max"
    override fun intervalPointsHint(min: Int, max: Int) = "Da $min a $max"
    override val commaSeparatedColumns = "Nomi di colonna separati da virgole."
    override val seriesLabels = "Nomi delle serie"
    override fun seriesLabelOf(column: String) = "Nome della serie $column"
    override val columnLabels = "Nomi delle colonne nel tooltip"
    override fun columnLabelOf(column: String) = "Nome della colonna $column"
    override val seriesColors = "Colori delle serie"
    override val runForSeries = "Esegui la query per elencare le serie."
    override fun colorOf(series: String) = "Colore di $series"
    override fun customColorOf(series: String) = "Colore personalizzato di $series"
    override val seriesColorsAutomatic = "Ogni serie riceve un colore della tavolozza. Aggiungine uno per sceglierlo tu."
    override val addSeriesColor = "Aggiungi un colore di serie"
    override fun removeSeriesColor(series: String) = "Rimuovi il colore di $series"
    override val colorSeries = "Serie"
    override fun seriesNotInResult(series: String) = "$series (non in questo risultato)"
    override val colorCustom = "Personalizzato…"
    override fun paletteColor(name: String) = when (name) {
        "blue" -> "Blu"
        "orange" -> "Arancione"
        "green" -> "Verde"
        "pink" -> "Rosa"
        "purple" -> "Viola"
        "yellow" -> "Giallo"
        "red" -> "Rosso"
        "teal" -> "Verde acqua"
        else -> name
    }
    override val horizontalAxis = "Asse orizzontale"
    override val verticalAxis = "Asse verticale"
    override val axisTitle = "Titolo dell'asse"
    override val axisLabels = "Etichette"
    override fun labelRotation(degrees: Int) = if (degrees == 0) "Orizzontali, senza quelle sovrapposte" else "Ruotate di $degrees°, tutte"
    override val axisMin = "Minimo"
    override val axisMax = "Massimo"
    override val seriesDrawing = "Grafico e asse per colonna"
    override fun seriesTypeOf(column: String) = "Grafico di $column"
    override fun seriesAxisOf(column: String) = "Asse di $column"
    override fun stackedOf(column: String) = "$column in pila"
    override val seriesTypeLine = "Linea"
    override val seriesTypeBar = "Barre"
    override val axisLeft = "Asse sinistro"
    override val axisRight = "Asse destro"
    override val rightAxis = "Asse destro"
    override val onRightAxis = "sull'asse destro"
    override val notANumber = "Deve essere un numero"
    override val valueFormat = "Formato dei valori"
    override val formatNone = "Come arriva"
    override fun formatKind(kind: FormatKind) = when (kind) {
        FormatKind.NUMBER -> "Numero"
        FormatKind.PERCENT -> "Percentuale"
        FormatKind.CURRENCY -> "Valuta"
    }
    override val decimals = "Decimali"
    override val currencyCode = "Codice della valuta"
    override val currencyCodeHint = "ISO 4217, ad esempio USD o EUR."
    override val thousandsSeparators = "Separatori delle migliaia"
    override val pageSize = "Righe per pagina"
    override val treeLevel = "Livello dell'albero"
    override val treeLevelHint = "Una colonna intera, 0 in cima. La query restituisce ogni riga subito prima delle righe sotto di essa."
    override val noTree = "Nessuno: una tabella piatta"
    override val treeExpanded = "Livelli aperti all'apertura"
    override val allColumns = "Tutte le colonne del risultato"
    override fun columnNumber(number: Int) = "Colonna $number"
    override val tableColumn = "Colonna"
    override val columnLabel = "Intestazione"
    override val columnAlign = "Allineamento"
    override val alignDefault = "Secondo il tipo"
    override fun align(align: Align) = when (align) {
        Align.LEFT -> "Sinistra"
        Align.CENTER -> "Centro"
        Align.RIGHT -> "Destra"
    }
    override val addColumn = "Aggiungi colonna"
    override val removeColumn = "Rimuovi colonna"

    override val sources = "Sorgenti"
    override val sourcesIntro = "Le tabelle di log che la pagina Log legge."
    override val sourceName = "Nome"
    override val sourceSlug = "Slug"
    override val sourceSlugHint = "Come un indirizzo condiviso nomina questa sorgente. Deriva dal nome e poi non lo segue più."
    override val sourceLeastPrivilegeTitle = "Chiunque possa accedere può cercare in questa tabella"
    override val sourceLeastPrivilegeText =
        "La pagina Log è aperta a ogni ruolo e la sua condizione SQL viene eseguita come l'utente del database di questa connessione. Concedi a quell'utente la sola lettura e solo di ciò che tutti possono vedere."
    override val newSource = "Nuova sorgente"
    override val noSourcesTitle = "Nessuna sorgente"
    override val noSourcesText = "Aggiungi una sorgente per esplorare i log di una tabella."
    override val sourceTable = "Tabella"
    override val sourceTableIntro = "Quale tabella legge questa sorgente."
    override val schema = "Schema"
    override val table = "Tabella"
    override val logColumns = "Colonne"
    override val logColumnsIntro = "Che cosa significa ogni colonna per la pagina Log."
    override val timestampColumn = "Colonna dell'istante"
    override val timestampColumnHint = "Ordina le righe e raggruppa l'istogramma."
    override val defaultSelect = "Colonne predefinite"
    override val defaultSelectHint = "Mostrate quando nessuno sceglie le colonne. Un'espressione richiede un alias, come attrs['host'] AS host."
    override val bodyColumn = "Colonna del messaggio"
    override val bodyColumnHint = "Dove cerca un termine senza campo."
    override val severityColumn = "Colonna della gravità"
    override val severityColumnHint = "Facoltativa. Impila l'istogramma."
    override val serviceColumn = "Colonna del servizio"
    override val facetColumns = "Colonne per filtrare"
    override val facetColumnsAutomatic = "Scelte automaticamente"
    override val facetColumnsHint =
        "La pagina dei log ne elenca i valori da spuntare. Automatiche: le colonne di testo LowCardinality di una tabella ClickHouse; nessuna su PostgreSQL."
    override val defaultSource = "Predefinita"
    override val defaultSourceHint = "La pagina dei log si apre su questa sorgente."
    override val noColumn = "Nessuna"
    override fun keyHint(hint: String) = when (hint) {
        "primary_key" -> "chiave primaria"
        "sorting_key" -> "chiave di ordinamento"
        "partition_key" -> "chiave di partizione"
        "sampling_key" -> "chiave di campionamento"
        else -> hint
    }
    override val sourceSaved = "Sorgente salvata"
    override val sourceDeleted = "Sorgente eliminata"
    override val sourceNameTaken = "Esiste già una sorgente con questo nome."
    override fun deleteSourceTitle(name: String) = "Eliminare $name?"
    override val deleteSourceText = "La tabella non viene toccata."
    override fun connectionSourcesChanged(count: Int) =
        if (count == 1) "1 sorgente di log nomina questa connessione e non la troverebbe più."
        else "$count sorgenti di log nominano questa connessione e non la troverebbero più."

    override val logs = "Log"
    override val logsIntro = "Cerca nelle tabelle di log che un amministratore ha reso disponibili."
    override val source = "Sorgente"
    override val columns = "Colonne"
    override val filterColumns = "Filtra le colonne"
    override val noMatchingColumns = "Nessuna colonna corrispondente"
    override fun addTypedColumn(name: String) = "Aggiungi $name"
    override fun columnsPicked(shown: String, more: Int) = if (more == 0) shown else "$shown +$more"
    override val orderBy = "Ordine"
    override val newestFirst = "Prima i più recenti"
    override val oldestFirst = "Prima i più vecchi"
    override val queryLanguage = "Lingua della query"
    override val searchLogs = "Cerca"
    override val searchLogsPlaceholder = "level:error AND service:search*"
    override fun goToCharacter(position: Int) = "Vai al carattere $position"
    override fun logSuggestion(kind: LogSuggestionKind) = when (kind) {
        LogSuggestionKind.FIELD -> "Colonna"
        LogSuggestionKind.KEY -> "Chiave"
        LogSuggestionKind.VALUE -> "Valore"
        LogSuggestionKind.EQUALS -> "Uguale a"
        LogSuggestionKind.NOT_EQUALS -> "Diverso da"
        LogSuggestionKind.STARTS_WITH -> "Inizia con"
        LogSuggestionKind.ENDS_WITH -> "Finisce con"
        LogSuggestionKind.CONTAINS -> "Contiene"
        LogSuggestionKind.MORE -> "Più di"
        LogSuggestionKind.AT_LEAST -> "Almeno"
        LogSuggestionKind.LESS -> "Meno di"
        LogSuggestionKind.AT_MOST -> "Al massimo"
        LogSuggestionKind.EXISTS -> "Ha un valore"
        LogSuggestionKind.ABSENT -> "Non ha valore"
    }
    override val querySyntax = "Sintassi della query"
    override val querySyntaxExamples = listOf(
        "timeout" to "La parola compare nel messaggio",
        "\"timed out\"" to "La frase compare nel messaggio",
        "level:error" to "Il campo è esattamente error",
        "attrs.host:web-1" to "La chiave host della colonna degli attributi è web-1",
        "service:search*" to "Inizia con search (? è un carattere)",
        "attrs.latency:>250" to "Più di 250; anche >=, <, <=",
        "status:[400 TO 499]" to "Tra i due, estremi inclusi; {400 TO 499} li esclude",
        "attrs.user_id:*" to "La chiave è presente",
        "level:error AND service:search" to "Entrambi; anche OR e NOT, e AND è sottinteso tra due termini",
        "+level:error -service:cron" to "Come AND e NOT",
        "(a OR b) AND c" to "Raggruppati; NOT lega più di AND, AND più di OR",
    )
    override val querySyntaxNotes =
        "AND, OR, NOT e TO sono operatori solo in maiuscolo. Un valore con uno spazio, i due punti o una parentesi va " +
            "tra virgolette, e \\ rende letterale il carattere che segue. Il valore di un campo distingue maiuscole e " +
            "minuscole, una parola senza campo no. Fuzzy (~), boost (^) ed espressioni regolari sono rifiutati."
    override val whereClause = "Condizione SQL"
    override val whereClauseHint = "Aggiunta alla WHERE della ricerca, insieme al suo intervallo di tempo."
    override val logHistogram = "Log nel tempo"
    override val dragToNarrow = "Trascina sul grafico per restringere l'intervallo."
    override fun clockChange(minutes: Int, from: String, to: String): String {
        val amount = kotlin.math.abs(minutes)
        val span = when {
            amount % 60 != 0 -> "$amount minuti"
            amount == 60 -> "1 ora"
            else -> "${amount / 60} ore"
        }
        return "Orologi ${if (minutes < 0) "indietro" else "avanti"} di $span ($from → $to)"
    }
    override fun bucketLabel(time: String, count: String) = "$time: $count"
    override val logList = "Righe di log"
    override fun resizeColumn(name: String) = "Ridimensiona $name"
    override val resizePanel = "Ridimensiona il pannello"
    override val loadingMore = "Carico altre righe"
    override val loadMoreCapped = "Restringi l'intervallo o aggiungi un filtro per vedere righe più vecchie."
    override val noLogsTitle = "Nessun log"
    override val noLogsText = "Nessun risultato in questo intervallo."
    override val facets = "Filtri"
    override fun facetsToggle(ticked: Int) = if (ticked == 0) "Filtri" else "Filtri ($ticked)"
    override val emptyValue = "(vuoto)"
    override fun showMoreValues(count: Int) = "Mostra altri $count"
    override val showFewerValues = "Mostra meno"
    override fun clearFacet(column: String) = "Azzera $column"
    override val clearAllFacets = "Azzera tutti"
    override fun facetValuesCut(shown: Int, distinct: String) = "I $shown più frequenti su $distinct"
    override val noFacetValues = "Nessun valore in questo intervallo."
    override val logDetails = "Riga di log"
    override val rowDetails = "Riga"
    override fun rowNeedsKeyColumns(table: String, columns: String) =
        "Solo i valori di questo risultato. Aggiungi $columns alla SELECT per leggere la riga intera: sono ciò che distingue una riga di $table dalle altre."
    override val noSourceTitle = "Nessuna sorgente"
    override val noSourceText = "Un amministratore le aggiunge in Amministrazione → Sorgenti."
    override fun moreKeys(count: Int) = "altre $count"
    override val nullValue = "null"
    override val copyAsJson = "Copia la riga come JSON"
    override val copyLink = "Copia un link a questa riga"
    override val logRowGone = "Questa riga non c'è più"
    override val logRowGoneText = "Il link indica una riga che la tabella non contiene più. Può essere stata unita ad altre o eliminata."
    override val wrapValues = "Manda a capo i valori lunghi"
    override val filterFields = "Filtra i campi"
    override val noMatchingFields = "Nessun campo corrispondente"
    override val copyValue = "Copia il valore"
    override fun addToSearch(field: String) = "Aggiungi $field alla ricerca"
    override fun excludeFromSearch(field: String) = "Escludi questo $field dalla ricerca"
    override fun onlyThisValue(field: String) = "Cerca solo questo $field"
    override fun addColumn(name: String) = "Mostra $name come colonna"

    override fun fieldError(code: String, params: Map<String, String>) = when (code) {
        FieldErrorCode.BLANK -> "Non può essere vuoto"
        FieldErrorCode.REQUIRED -> "Obbligatorio"
        FieldErrorCode.REQUIRED_WHEN -> "Obbligatorio quando ${params["field"]} è ${params["value"]}"
        FieldErrorCode.TOO_SHORT -> "Deve contenere almeno ${params["min"]} caratteri"
        FieldErrorCode.TOO_LONG -> "Può contenere al massimo ${params["max"]} caratteri"
        FieldErrorCode.INVALID_EMAIL -> "Deve essere un indirizzo email"
        FieldErrorCode.OUT_OF_RANGE -> "Deve essere compreso tra ${params["min"]} e ${params["max"]}"
        FieldErrorCode.NOT_IN_FUTURE -> "Deve essere nel futuro"
        FieldErrorCode.INCORRECT_PASSWORD -> "La password non è corretta"
        FieldErrorCode.UNSUPPORTED_TYPE -> "Questo tipo non è supportato"
        FieldErrorCode.IMMUTABLE -> "Non può essere modificato"
        FieldErrorCode.INVALID_URL -> "Deve essere un URL http o https"
        FieldErrorCode.TAKEN -> "Già in uso"
        FieldErrorCode.INVALID_TIMEZONE -> "Deve essere un nome di fuso orario IANA, ad es. Europe/Rome"
        FieldErrorCode.NOT_BEFORE -> "Deve precedere ${params["field"]}"
        FieldErrorCode.INVALID_DURATION -> "Deve essere un numero seguito da m, h, d, w o M, ad es. 7d"
        FieldErrorCode.INVALID_VARIABLE_NAME -> "Deve rispettare ${params["pattern"]}"
        FieldErrorCode.BUILT_IN_VARIABLE -> "Questo nome è una variabile predefinita"
        FieldErrorCode.DUPLICATE_VARIABLE -> "Dichiarata due volte"
        FieldErrorCode.WRONG_VARIABLE_TYPE ->
            if (params["list"] == "true") "Deve essere una lista di valori ${params["type"]}" else "Deve essere un valore ${params["type"]}"
        FieldErrorCode.UNKNOWN_FIELD -> "Campo sconosciuto; campi ammessi qui: ${params["allowed"]}"
        FieldErrorCode.WRONG_TYPE -> when (params["expected"]) {
            "object" -> "Deve essere un oggetto"
            "list" -> "Deve essere una lista"
            "string" -> "Deve essere un testo"
            "integer" -> "Deve essere un numero intero"
            "number" -> "Deve essere un numero"
            "boolean" -> "Deve essere true o false"
            else -> "Deve essere una data e ora come 2026-09-01T00:00:00Z"
        }
        FieldErrorCode.INVALID_VALUE -> "Deve essere uno tra: ${params["allowed"]}"
        FieldErrorCode.UNSUPPORTED_SCHEMA -> "Deve essere ${params["supported"]}, l'unico schema di documento supportato"
        FieldErrorCode.INVALID_ID -> "Deve rispettare ${params["pattern"]}"
        FieldErrorCode.DUPLICATE_ID -> "Già usato da ${params["first"]}"
        FieldErrorCode.EXACTLY_ONE_OF -> "Deve avere esattamente uno tra: ${params["fields"]}"
        FieldErrorCode.NOT_ALLOWED_WHEN -> "Non ammesso quando ${params["field"]} è ${params["value"]}"
        FieldErrorCode.EMPTY -> "Deve contenere almeno un elemento"
        FieldErrorCode.TOO_SMALL -> "Deve essere almeno ${params["min"]}"
        FieldErrorCode.GRID_OVERFLOW -> "x + w deve essere al massimo ${params["columns"]}"
        FieldErrorCode.OVERLAP -> "Si sovrappone al pannello ${params["panel"]}"
        FieldErrorCode.THRESHOLD_ORDER ->
            if (params["direction"] == "below") "Deve essere al massimo la soglia di attenzione quando i valori bassi sono un male"
            else "Deve essere almeno la soglia di attenzione quando i valori alti sono un male"
        FieldErrorCode.NOT_GREATER -> "Deve essere maggiore di ${params["field"]}"
        FieldErrorCode.INVALID_COLOR -> "Deve essere un colore della palette (${params["palette"]}) o un colore esadecimale come #4C6FFF"
        FieldErrorCode.INVALID_CURRENCY -> "Deve essere un codice ISO 4217 di 3 lettere, ad es. USD"
        FieldErrorCode.COLUMN_NOT_IN_RESULT -> missingColumn(params["column"].orEmpty())
        FieldErrorCode.COLUMN_NOT_NUMERIC -> "La colonna \"${params["column"]}\" è di tipo ${params["type"]}, non un numero."
        FieldErrorCode.COLUMN_NOT_TIME -> "La colonna \"${params["column"]}\" è di tipo ${params["type"]}, non una data né un orario."
        FieldErrorCode.UNKNOWN_VARIABLE -> "{{${params["name"]}}} non è una variabile predefinita né un filtro dichiarato"
        FieldErrorCode.VARIABLE_DECLARED_LATER ->
            "{{${params["name"]}}}: la query delle opzioni può usare solo le variabili predefinite e i filtri dichiarati prima del proprio"
        FieldErrorCode.INVALID_TEMPLATE -> "L'SQL contiene un segnaposto che non può essere associato, oppure un letterale o un commento non chiuso"
        FieldErrorCode.STATEMENT_NOT_ALLOWED -> "È ammessa una sola istruzione SELECT o WITH"
        FieldErrorCode.CONNECTION_NOT_FOUND -> "Questa connessione non esiste"
        FieldErrorCode.CONNECTION_UNAVAILABLE -> "Questa connessione non può essere aperta, quindi il suo SQL non è stato controllato"
        FieldErrorCode.INVALID_YAML ->
            (if ("line" in params) "YAML non valido alla riga ${params["line"]}, colonna ${params["column"]}" else "YAML non valido") + params["problem"]?.let { ": $it" }.orEmpty()
        FieldErrorCode.UNKNOWN_FOLDER -> "Questa cartella non esiste"
        FieldErrorCode.NOT_MULTIPLE_OF -> "Deve essere un multiplo intero di ${params["field"]}"
        FieldErrorCode.UNKNOWN_DESTINATION -> "Questa destinazione di avviso non esiste"
        FieldErrorCode.UNKNOWN_POLICY -> "Questa regola di avviso non esiste"
        FieldErrorCode.NOT_A_POLICY_DESTINATION -> "Questa destinazione non è tra quelle della regola"
        FieldErrorCode.UNKNOWN_OPTION -> "Questa opzione non è della destinazione"
        FieldErrorCode.RANGE_TOO_LONG -> "Può coprire al massimo ${params["max_days"]} giorni"
        FieldErrorCode.TOO_MANY -> "Al massimo ${params["max"]}"
        FieldErrorCode.TOO_FEW -> "Almeno ${params["min"]}"
        FieldErrorCode.ALERT_RESULT_SHAPE -> null
        FieldErrorCode.UNKNOWN_GROUP -> "Non è un gruppo di filtri della dashboard"
        FieldErrorCode.GROUP_NOT_CONTIGUOUS -> "I filtri del gruppo ${params["group"]} devono essere uno dopo l'altro"
        FieldErrorCode.UNKNOWN_FILTER -> "Non è un filtro della dashboard"
        FieldErrorCode.UNKNOWN_PANEL -> "Non è un pannello della dashboard"
        FieldErrorCode.UNKNOWN_TAB -> "Non è una scheda della dashboard"
        FieldErrorCode.NO_QUERY -> "Non ha una query da eseguire"
        FieldErrorCode.UNKNOWN_TABLE -> "Questa tabella non è in ${params["schema"]}, oppure l'utente del database non la vede"
        FieldErrorCode.UNKNOWN_COLUMN -> "Non è una colonna di ${params["table"]}"
        FieldErrorCode.WRONG_COLUMN_TYPE -> "${params["column"]} contiene ${params["actual"]}, serve ${params["expected"]}"
        FieldErrorCode.INVALID_EXPRESSION -> "Il database non la accetta: ${params["problem"]}"
        FieldErrorCode.INVALID_QUERY -> "${params["problem"]} (al carattere ${(params["offset"]?.toIntOrNull() ?: 0) + 1})"
        FieldErrorCode.RESERVED_VARIABLE -> "{{${params["name"]}}} è un nome che il server riserva ai propri valori"
        FieldErrorCode.TOO_MANY_EQUAL_INSTANTS ->
            "Troppe righe condividono lo stesso istante (${params["max"]}); questa tabella non ha una chiave per distinguerle"
        FieldErrorCode.INVALID_FACET_VALUE -> "Non è un valore di questa colonna: ${params["problem"]}"
        else -> null
    }
}

/** Languages are listed under their own name, whatever the current language. */
fun languageName(language: Language) = when (language) {
    Language.EN -> "English"
    Language.IT -> "Italiano"
}

/** Datasource types are product names, the same in every language; an unknown type shows as it is. */
fun connectionTypeName(type: String) = when (type) {
    "clickhouse" -> "ClickHouse"
    "postgres" -> "PostgreSQL"
    "render" -> "Render"
    "bigquery" -> "BigQuery"
    else -> type
}

/**
 * What a document writes for a connection the browser holds by id: its slug (ADR 0024). A [reference] no connection
 * in [connections] has is left as it is — it is already a slug, or names a connection that is gone.
 */
fun documentConnection(connections: List<ConnectionDto>, reference: String): String =
    connections.find { it.id == reference }?.slug ?: reference

/** Language = user preference, else browser, else English. */
fun messagesFor(preference: Language?): Messages = when (preference ?: browserLanguage()) {
    Language.EN -> English
    Language.IT -> Italian
}

fun browserLanguage(): Language =
    Language.entries.find { window.navigator.language.startsWith(it.name, ignoreCase = true) } ?: Language.EN

val LocalMessages = staticCompositionLocalOf<Messages> { error("No Messages provided") }

/** "a", "a and b", "a, b and c". */
private fun listed(items: List<String>, and: String): String =
    if (items.size < 2) items.joinToString() else "${items.dropLast(1).joinToString(", ")} $and ${items.last()}"
