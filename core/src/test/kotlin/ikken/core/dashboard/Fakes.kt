package ikken.core.dashboard

import ikken.core.auth.Authorizer
import ikken.core.auth.Fixture
import ikken.core.connection.Connection
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.FakeCipher
import ikken.core.connection.FakeDataSourceFactory
import ikken.core.datasource.Secret
import ikken.core.query.QueryService
import ikken.core.savedquery.SavedQueryService
import ikken.shared.ConnectionSettings
import ikken.shared.TabRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.time.Instant

class FakeFolderStore : FolderStore {
    private val rows = LinkedHashMap<String, Folder>()
    lateinit var dashboards: FakeDashboardStore

    override suspend fun insert(folder: Folder): Boolean {
        if (rows.values.any { it.name == folder.name }) return false
        rows[folder.id] = folder
        return true
    }
    override suspend fun findById(id: String) = rows[id]
    override suspend fun list() = rows.values.sortedBy { it.name }
    override suspend fun rename(id: String, name: String): Boolean {
        if (rows.values.any { it.name == name && it.id != id }) return false
        rows.computeIfPresent(id) { _, folder -> folder.copy(name = name) }
        return true
    }
    override suspend fun deleteIfEmpty(id: String): Boolean {
        if (dashboards.listCurrentVersions().any { it.dashboard.folderId == id }) return false
        rows.remove(id)
        return true
    }
}

class FakeDashboardStore : DashboardStore {
    private val rows = LinkedHashMap<String, Dashboard>()
    private val versions = LinkedHashMap<Pair<String, Int>, DashboardVersion>()
    private val views = LinkedHashMap<Pair<String, String>, Instant>()
    private val favorites = LinkedHashSet<Pair<String, String>>()

    override suspend fun insert(dashboard: Dashboard, first: DashboardVersion) {
        rows[dashboard.id] = dashboard
        versions[dashboard.id to first.info.version] = first
    }
    override suspend fun findById(id: String) = rows[id]
    /** The fake knows no users: the author's id stands for their name. */
    override suspend fun list(deleted: Boolean) = rows.values.filter { (it.deletedAt != null) == deleted }.sortedBy { it.title }.map {
        val current = versions.getValue(it.id to it.currentVersion).info
        DashboardEntry(it, current.createdAt, current.authorId)
    }
    override suspend fun appendVersion(version: DashboardVersion, title: String, tabs: List<TabRef>, retention: Int): Boolean {
        val info = version.info
        val dashboard = rows[info.dashboardId]?.takeIf { it.deletedAt == null && it.currentVersion == info.version - 1 } ?: return false
        rows[dashboard.id] = dashboard.copy(title = title, tabs = tabs, currentVersion = info.version)
        versions[dashboard.id to info.version] = version
        versions.keys.removeIf { (id, number) -> id == dashboard.id && number <= info.version - retention }
        return true
    }
    override suspend fun findVersion(dashboardId: String, version: Int) = versions[dashboardId to version]
    override suspend fun listVersions(dashboardId: String, before: Int?, limit: Int) = versions.values.map { it.info }
        .filter { it.dashboardId == dashboardId && (before == null || it.version < before) }
        .sortedByDescending { it.version }.take(limit)
    override suspend fun setVersionMessage(dashboardId: String, version: Int, message: String?): Boolean {
        val found = versions[dashboardId to version] ?: return false
        versions[dashboardId to version] = found.copy(info = found.info.copy(message = message))
        return true
    }
    override suspend fun move(id: String, folderId: String?) {
        rows.computeIfPresent(id) { _, row -> row.copy(folderId = folderId) }
    }
    override suspend fun setDeleted(id: String, deletedAt: Instant?, deletedBy: String?) {
        rows.computeIfPresent(id) { _, row -> row.copy(deletedAt = deletedAt, deletedBy = deletedBy) }
    }
    override suspend fun purge(id: String) {
        rows.remove(id)
        versions.keys.removeIf { it.first == id }
        favorites.removeIf { it.second == id }
    }
    override suspend fun recordView(userId: String, dashboardId: String, viewedAt: Instant) {
        views[userId to dashboardId] = viewedAt
    }
    override suspend fun listRecentlyViewed(userId: String, limit: Int) = views.entries
        .filter { it.key.first == userId }
        .sortedByDescending { it.value }
        .mapNotNull { rows[it.key.second]?.takeIf { row -> row.deletedAt == null } }
        .take(limit)
    override suspend fun setFavorite(userId: String, dashboardId: String, favorite: Boolean) {
        if (favorite) favorites += userId to dashboardId else favorites -= userId to dashboardId
    }
    override suspend fun listFavorites(userId: String) = favorites
        .filter { it.first == userId }
        .mapNotNull { rows[it.second]?.takeIf { row -> row.deletedAt == null } }
        .sortedBy { it.title }
    override suspend fun listCurrentVersions() =
        rows.values.map { VersionedDashboard(it, versions.getValue(it.id to it.currentVersion)) }
}

/** The dashboard services over fakes, with one saved connection `c1` of the fake datasource type. */
class DashboardFixture(retention: Int = 200) {
    val base = Fixture()
    val factory = FakeDataSourceFactory()
    val cipher = FakeCipher()
    private val authorizer = Authorizer()
    val registry = DataSourceRegistry(base.store.connections, listOf(factory), cipher)
    val validator = DocumentValidator(registry)
    val folders = FolderService(base.store.folders, base.clock, authorizer)
    val dashboards =
        DashboardService(base.store.folders, base.store.dashboards, base.store.users, validator, base.clock, authorizer, base.audit, retention)
    val queries = QueryService(registry, base.clock, authorizer, base.audit, CoroutineScope(Dispatchers.Default))
    val panels = PanelQueryService(base.store.dashboards, validator, queries, authorizer)
    val savedQueries = SavedQueryService(base.store.savedQueries, registry, base.clock, authorizer, base.audit)

    init {
        base.store.folders.dashboards = base.store.dashboards
    }

    /** A connection with [id], and [slug] when a document is to name it by one. */
    suspend fun connection(id: String = "c1", slug: String = "connection-$id") {
        val now = base.clock.now()
        val settings = ConnectionSettings("db.example.com", 5432, "analytics", "reader")
        base.store.connections.insert(Connection(id, "Connection $id", slug, "fake", settings, cipher.encrypt(Secret("pw")), readOnlyUserSql = null, guardLimitsSql = null, now, now))
    }
}

/** The example of contract 02 (§1, §3, §4, §5) as one document; `c1` stands for the connection id. */
val EXAMPLE_YAML = """
    schema: 1
    title: Revenue overview
    description: Optional notes (durable replacement for YAML comments)
    time:
      default: { last: 7d }
    refresh: off
    filters:
      - name: plan
        label: Plan
        type: string
        input: select
        multi: true
        options:
          static:
            - { value: pro, label: Pro }
            - { value: ent, label: Enterprise }
        default: [pro, ent]
      - name: country
        label: Country
        type: string
        input: select
        options:
          query:
            connection: c1
            sql: SELECT code AS value, name AS label FROM countries ORDER BY name
      - name: min_seats
        label: Min seats
        type: int
        input: input
        default: 0
    tabs:
      - id: overview
        title: Overview
        description: The numbers everybody asks about
        panels:
          - id: signups_by_channel
            title: New signups by channel
            description: Verified signups
            layout: { x: 4, y: 0, w: 8, h: 8 }
            query:
              connection: c1
              sql: |
                SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, channel, count() AS signups
                FROM signups
                WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}}
                GROUP BY t, channel ORDER BY t
            view:
              type: bar
              x: t
              y: [signups]
              series: channel
              stacked: true
              legend: { show: true, position: top }
              colors:
                Organic: orange
                Paid search: "#4C6FFF"
              x_axis: { label: "" }
              y_axis: { label: Signups, min: 0, max: null, format: { kind: number, decimals: 0 } }
          - id: accounts
            title: Accounts
            layout: { x: 0, y: 8, w: 12, h: 6 }
            query:
              connection: c1
              sql: SELECT account, mrr, delta FROM accounts WHERE seats >= {{min_seats}} AND country = {{country}}
            view:
              type: table
              columns:
                - { column: account, label: Account }
                - { column: mrr, label: MRR, align: right, format: { kind: currency, currency: USD, decimals: 0 } }
                - { column: delta, label: "Δ 30d", format: { kind: percent, decimals: 0 } }
              page_size: 25
          - id: notes
            layout: { x: 0, y: 14, w: 12, h: 2 }
            view:
              type: text
              markdown: |
                ## Acquisition
                Signups are counted at email verification.
""".trimIndent()
