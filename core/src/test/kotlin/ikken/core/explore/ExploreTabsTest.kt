package ikken.core.explore

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.FakeClock
import ikken.core.auth.User
import ikken.core.auth.test
import ikken.shared.ExploreOutcome
import ikken.shared.LiveError
import ikken.shared.LiveRunStatus
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrThrow
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ExploreTabsTest {
    private val clock = FakeClock()
    private val tabs = ExploreTabs(clock, Authorizer(), deliveryTimeout = 200.milliseconds, maxWait = 600.milliseconds)
    private val editor = user("editor", Role.EDITOR)

    private fun user(id: String, role: Role) = User(
        id = id, email = "$id@example.com", displayName = id, passwordHash = "", role = role,
        disabled = false, preferences = Preferences(), createdAt = Instant.DISTANT_PAST, updatedAt = Instant.DISTANT_PAST,
    )

    /** A tab whose socket hands every query to [sent]. */
    private class Socket(tabs: ExploreTabs, user: User, requestedId: String? = null) {
        val sent = Channel<ServerFrame.Query>(Channel.UNLIMITED)
        val tab = tabs.open(user, requestedId) { sent.send(it as ServerFrame.Query) }
    }

    private suspend fun show(tabId: String? = null, runTimeout: Duration = 1.minutes) =
        tabs.show(editor, tabId, runTimeout) { ServerFrame.Query(it, "pg", "SELECT 1") }.getOrThrow()

    @Test
    fun aViewerHasNoLiveTabs() {
        assertEquals(CoreError.Forbidden, tabs.admit(user("viewer", Role.VIEWER)).getErrorOrNull())
    }

    @Test
    fun aTabKeepsItsIdUnlessAnotherOpenTabHoldsIt() {
        val first = Socket(tabs, editor)
        assertEquals(first.tab.id, Socket(tabs, user("other", Role.EDITOR), first.tab.id).tab.id)
        // A duplicated browser tab copies the id of its original.
        assertNotEquals(first.tab.id, Socket(tabs, editor, first.tab.id).tab.id)
        tabs.close(first.tab)
        assertEquals(first.tab.id, Socket(tabs, editor, first.tab.id).tab.id)
        // Only ids this server hands out.
        assertNotEquals("mine", Socket(tabs, editor, "mine").tab.id)
    }

    @Test
    fun theTabsOfAUserAreListedMostRecentlyActiveFirst() {
        val older = Socket(tabs, editor).tab
        clock.advance(1.seconds)
        val newer = Socket(tabs, editor).tab
        Socket(tabs, user("other", Role.EDITOR))
        assertEquals(listOf(newer, older), tabs.list(editor).getOrThrow())
        clock.advance(1.seconds)
        tabs.receive(older, TabFrame.Active)
        assertEquals(listOf(older, newer), tabs.list(editor).getOrThrow())
    }

    @Test
    fun aTabsStateIsCutToItsHead() {
        val tab = Socket(tabs, editor).tab
        tabs.receive(tab, TabFrame.State("pg", null, "x".repeat(500)))
        assertEquals(200, tab.state.sqlHead?.length)
    }

    @Test
    fun withoutATabIdTheOnlyTabIsUsedAndOtherwiseTheModelMustChoose() = test {
        assertEquals(ExploreOutcome.NO_TAB, show().report.outcome)
        val first = Socket(tabs, editor).tab
        Socket(tabs, editor)
        val required = show()
        assertEquals(ExploreOutcome.TAB_REQUIRED, required.report.outcome)
        assertEquals(2, required.tabs.size)
        tabs.close(first)
        assertEquals(ExploreOutcome.TAB_NOT_FOUND, show(first.id).report.outcome)
    }

    @Test
    fun aQueryTheTabRanReportsItsRows() = test {
        val socket = Socket(tabs, editor)
        coroutineScope {
            val shown = async { show() }
            val query = socket.sent.receive()
            tabs.receive(socket.tab, TabFrame.Received(query.eventId))
            tabs.receive(socket.tab, TabFrame.Finished(query.eventId, LiveRunStatus.OK, rowCount = 25, truncated = false))
            assertEquals(RunReport(ExploreOutcome.SHOWN, 25, false), shown.await().report)
            assertEquals(RunReport(ExploreOutcome.SHOWN, 25, false), socket.tab.lastQuery?.report)
        }
    }

    @Test
    fun aQueryNeverReceivedIsNotDelivered() = test {
        val socket = Socket(tabs, editor)
        assertEquals(ExploreOutcome.NOT_DELIVERED, show().report.outcome)
        // Its late answer changes nothing.
        val late = socket.sent.receive()
        tabs.receive(socket.tab, TabFrame.Finished(late.eventId, LiveRunStatus.OK))
        assertEquals(ExploreOutcome.NOT_DELIVERED, socket.tab.lastQuery?.report?.outcome)
    }

    @Test
    fun aRefusedQueryCarriesTheTabsError() = test {
        val socket = Socket(tabs, editor)
        coroutineScope {
            val shown = async { show() }
            tabs.receive(socket.tab, TabFrame.Refused(socket.sent.receive().eventId, LiveError("connection_not_found")))
            assertEquals(RunReport(ExploreOutcome.REFUSED, error = LiveError("connection_not_found")), shown.await().report)
        }
    }

    @Test
    fun aRunLongerThanTheWaitIsRunningAndTheTabSaysLaterHowItEnded() = test {
        val socket = Socket(tabs, editor)
        coroutineScope {
            val shown = async { show() }
            val query = socket.sent.receive()
            tabs.receive(socket.tab, TabFrame.Received(query.eventId))
            assertEquals(ExploreOutcome.RUNNING, shown.await().report.outcome)
            assertEquals(ExploreOutcome.RUNNING, socket.tab.lastQuery?.report?.outcome)
            tabs.receive(socket.tab, TabFrame.Finished(query.eventId, LiveRunStatus.QUERY_ERROR, error = LiveError("database_error", "boom")))
            assertEquals(RunReport(ExploreOutcome.QUERY_ERROR, error = LiveError("database_error", "boom")), socket.tab.lastQuery?.report)
        }
    }

    @Test
    fun theWaitForTheRunIsTheConnectionsTimeoutAndAMargin() = test {
        val socket = Socket(tabs, editor)
        coroutineScope {
            // RUN_MARGIN alone is 5 s: past the test's maxWait, so the wait ends at maxWait whatever the timeout.
            val started = kotlin.time.TimeSource.Monotonic.markNow()
            val shown = async { show(runTimeout = Duration.ZERO) }
            tabs.receive(socket.tab, TabFrame.Received(socket.sent.receive().eventId))
            assertEquals(ExploreOutcome.RUNNING, shown.await().report.outcome)
            val waited = started.elapsedNow()
            assert(waited >= 550.milliseconds && waited < 2.seconds) { "waited $waited" }
        }
    }

    @Test
    fun aTabClosedDuringTheRunSaysSo() = test {
        val socket = Socket(tabs, editor)
        coroutineScope {
            val shown = async { show() }
            tabs.receive(socket.tab, TabFrame.Received(socket.sent.receive().eventId))
            tabs.close(socket.tab)
            assertEquals(ExploreOutcome.TAB_CLOSED, shown.await().report.outcome)
        }
    }

    @Test
    fun aQueryForAClosedSocketIsNotDelivered() = test {
        tabs.open(editor, null) { error("closed") }
        assertEquals(ExploreOutcome.NOT_DELIVERED, show().report.outcome)
    }
}
