package ikken.web.pages

import androidx.compose.runtime.Composable
import ikken.shared.DashboardDto
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.IconButton
import ikken.web.ui.MenuItem
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.viewer.DashboardCatalog
import ikken.web.viewer.LocalDashboardCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Span

/**
 * Stars [dashboard] for the signed-in user or takes the star away: in a home page card's corner and the dashboard's
 * header. The request runs in the page's [scope]: a card of the Favorites section leaves with its star.
 */
@Composable
internal fun FavoriteButton(dashboard: DashboardDto, variant: ButtonVariant, scope: CoroutineScope) {
    val messages = LocalMessages.current
    val catalog = LocalDashboardCatalog.current
    val favorite = catalog.isFavorite(dashboard)
    IconButton(
        if (favorite) Glyph.STAR_FILLED else Glyph.STAR,
        if (favorite) messages.removeFromFavorites else messages.addToFavorites,
        variant = variant,
    ) { scope.toggleFavorite(catalog, dashboard, !favorite, messages) }
}

/** The home page row menu's way to star a dashboard (owner); the request runs in the page's [scope], the menu closing. */
@Composable
internal fun FavoriteMenuItem(dashboard: DashboardDto, scope: CoroutineScope) {
    val messages = LocalMessages.current
    val catalog = LocalDashboardCatalog.current
    val favorite = catalog.isFavorite(dashboard)
    MenuItem(if (favorite) messages.removeFromFavorites else messages.addToFavorites, if (favorite) Glyph.STAR_FILLED else Glyph.STAR) {
        scope.toggleFavorite(catalog, dashboard, !favorite, messages)
    }
}

/** Beside the title of a starred dashboard's row. */
@Composable
internal fun FavoriteMark() {
    val messages = LocalMessages.current
    Span({
        classes("flex", "shrink-0")
        attr("role", "img")
        attr("aria-label", messages.favorite)
        title(messages.favorite)
    }) { Icon(Glyph.STAR_FILLED, size = 14) }
}

private fun DashboardCatalog.isFavorite(dashboard: DashboardDto) =
    (content as? ApiResult.Success)?.value?.isFavorite(dashboard) == true

private fun CoroutineScope.toggleFavorite(catalog: DashboardCatalog, dashboard: DashboardDto, favorite: Boolean, messages: Messages) = launch {
    val result = catalog.setFavorite(dashboard, favorite)
    if (result is ApiResult.Failure) Toasts.show(messages.error(result.kind), Tone.DANGER)
}
