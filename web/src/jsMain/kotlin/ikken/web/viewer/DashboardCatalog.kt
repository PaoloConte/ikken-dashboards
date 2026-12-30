package ikken.web.viewer

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDto
import ikken.shared.FolderDto
import ikken.shared.RECENTLY_VIEWED_DASHBOARDS
import ikken.web.Api
import ikken.web.ApiResult
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Folders and live dashboards, ordered by name / title, and the signed-in user's favorites and recently viewed ones:
 * what the home page lists, loaded at sign-in so the page is drawn whole at once rather than in pieces.
 */
class DashboardCatalog {
    class Content(
        val folders: List<FolderDto>,
        val dashboards: List<DashboardDto>,
        /** Ids of the starred dashboards. */
        val favoriteIds: Set<String>,
        /** Ids, latest view first. */
        val recentIds: List<String>,
    ) {
        fun dashboardsIn(folderId: String?) = dashboards.filter { it.folderId == folderId }
        fun folderName(dashboard: DashboardDto): String? = folders.find { it.id == dashboard.folderId }?.name
        fun isFavorite(dashboard: DashboardDto) = dashboard.id in favoriteIds
        fun favorites(): List<DashboardDto> = dashboards.filter { it.id in favoriteIds }
        fun recent(): List<DashboardDto> = recentIds.mapNotNull { id -> dashboards.find { it.id == id } }

        internal fun with(favoriteIds: Set<String> = this.favoriteIds, recentIds: List<String> = this.recentIds) =
            Content(folders, dashboards, favoriteIds, recentIds)
    }

    /** Null until the first load ends. A reload keeps the previous content on screen until the new one arrives. */
    var content by mutableStateOf<ApiResult<Content>?>(null)
        private set

    /** To be called after every change of folders or dashboards. The four lists are asked for at once. */
    suspend fun reload() {
        content = coroutineScope<ApiResult<Content>> {
            val folders = async { Api.folders() }
            val dashboards = async { Api.dashboards() }
            val favorites = async { Api.favoriteDashboards() }
            val recent = async { Api.recentDashboards() }
            ApiResult.Success(
                Content(
                    folders.await().orElse { return@coroutineScope it },
                    dashboards.await().orElse { return@coroutineScope it },
                    favorites.await().orElse { return@coroutineScope it }.mapTo(LinkedHashSet()) { it.id },
                    recent.await().orElse { return@coroutineScope it }.map { it.id },
                ),
            )
        }
    }

    /**
     * The view the server recorded when the dashboard page loaded [dashboardId], told to the home page's list at once, so
     * coming back shows it first without waiting for a reload.
     */
    fun viewed(dashboardId: String) = update { it.with(recentIds = (listOf(dashboardId) + (it.recentIds - dashboardId)).take(RECENTLY_VIEWED_DASHBOARDS)) }

    /** Stars [dashboard] or takes the star away: shown at once, put back as it was if the server refuses. */
    suspend fun setFavorite(dashboard: DashboardDto, favorite: Boolean): ApiResult<Unit> {
        fun mark(on: Boolean) = update { it.with(favoriteIds = if (on) it.favoriteIds + dashboard.id else it.favoriteIds - dashboard.id) }
        mark(favorite)
        val result = Api.setFavoriteDashboard(dashboard.id, favorite)
        if (result is ApiResult.Failure) mark(!favorite)
        return result
    }

    private fun update(change: (Content) -> Content) {
        (content as? ApiResult.Success)?.let { content = ApiResult.Success(change(it.value)) }
    }
}

private inline fun <T> ApiResult<T>.orElse(failed: (ApiResult.Failure) -> Nothing): T = when (this) {
    is ApiResult.Success -> value
    is ApiResult.Failure -> failed(this)
}

val LocalDashboardCatalog = compositionLocalOf<DashboardCatalog> { error("No DashboardCatalog provided") }
