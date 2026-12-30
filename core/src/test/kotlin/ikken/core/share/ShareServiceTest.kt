package ikken.core.share

import ikken.core.auth.CoreError
import ikken.core.auth.CoreError.Conflict.Reason
import ikken.core.auth.FakeSecrets
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.dashboard.DashboardFixture
import ikken.core.dashboard.DocumentInput
import ikken.core.dashboard.EXAMPLE_YAML
import ikken.core.auth.Authorizer
import ikken.shared.FieldErrors
import ikken.shared.MAX_SHARE_IMAGE_BYTES
import ikken.shared.MAX_SHARE_IMAGE_SIDE
import ikken.shared.Role
import ikken.shared.TimeRange
import ikken.shared.VersionSource
import ikken.shared.VariableType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class ShareServiceTest {
    private val fixture = DashboardFixture()
    private val base = fixture.base
    private val store = FakeShareStore()
    private val ttl = 365.days

    private fun service(publicUrl: String? = "https://ikken.example.com") =
        ShareService(store, base.store.dashboards, FakeSecrets(), base.clock, Authorizer(), base.audit, ttl, publicUrl)

    private val service = service()

    private suspend fun dashboard(): Pair<String, User> {
        base.admin()
        fixture.connection()
        val editor = base.user(Role.EDITOR)
        val id = fixture.dashboards.create(editor, DocumentInput.Yaml(EXAMPLE_YAML), null, null, VersionSource.API).orFail().dashboard.id
        return id to editor
    }

    private fun request(
        image: ByteArray = png(1200, 630),
        version: Int = 1,
        timeRange: TimeRange = TimeRange.Last("7d"),
        filters: Map<String, kotlinx.serialization.json.JsonElement> = mapOf("plan" to JsonArray(listOf(JsonPrimitive("pro")))),
        timezone: String = "Europe/Rome",
    ) = ShareRequest(version, image, timeRange, filters, timezone)

    @Test
    fun aViewerSharesAPanelAndTheLinkFindsItUntilItExpires() = test {
        val (id, _) = dashboard()
        val viewer = base.user(Role.VIEWER)
        val created = service.create(viewer, id, "signups_by_channel", request()).orFail()

        val token = created.url.removePrefix("https://ikken.example.com/s/")
        assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(token), created.url)
        assertEquals(base.clock.now() + ttl, created.expiresAt)

        // Only the token's hash is stored; the row is the whole snapshot.
        val stored = store.rows.values.single()
        assertEquals(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).toHexString(), stored.tokenHash)
        assertEquals(
            listOf(id, "signups_by_channel", 1, "Revenue overview", "New signups by channel", viewer.id, 1200, 630),
            stored.run { listOf(dashboardId, panelId, dashboardVersion, dashboardTitle, panelTitle, createdBy, image.width, image.height) },
        )
        assertEquals(ShareState("overview", TimeRange.Last("7d"), request().filterValues, "Europe/Rome"), stored.state)
        assertTrue("panel_shared" in base.audit.events)

        assertEquals(stored, service.find(token).orFail())
        service.find("not-a-token").assertError(CoreError.NotFound)
        service.find("B".repeat(43)).assertError(CoreError.NotFound)

        base.clock.advance(ttl - 1.seconds)
        service.find(token).orFail()
        assertEquals(0, service.deleteExpired())
        base.clock.advance(1.seconds)
        service.find(token).assertError(CoreError.NotFound)
        assertEquals(1, service.deleteExpired())
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun eachShareHasATokenOfItsOwn() = test {
        val (id, editor) = dashboard()
        val first = service.create(editor, id, "signups_by_channel", request()).orFail().url
        val second = service.create(editor, id, "signups_by_channel", request()).orFail().url
        assertTrue(first != second)
        assertEquals(2, store.rows.size)
    }

    @Test
    fun aMissingDashboardPanelOrVersionIsNotFoundAndADeletedDashboardIsAConflict() = test {
        val (id, editor) = dashboard()
        val viewer = base.user(Role.VIEWER)
        service.create(viewer, "missing", "signups_by_channel", request()).assertError(CoreError.NotFound)
        service.create(viewer, id, "missing", request()).assertError(CoreError.NotFound)
        // An older version than the current one is for editors; one that does not exist is not found.
        service.create(viewer, id, "signups_by_channel", request(version = 7)).assertError(CoreError.Forbidden)
        service.create(editor, id, "signups_by_channel", request(version = 7)).assertError(CoreError.NotFound)

        fixture.dashboards.delete(editor, id).orFail()
        service.create(editor, id, "signups_by_channel", request()).assertError(CoreError.Conflict(Reason.DASHBOARD_DELETED))
        // A viewer does not see a deleted dashboard at all.
        service.create(viewer, id, "signups_by_channel", request()).assertError(CoreError.NotFound)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun aDisabledUserCannotShare() = test {
        val (id, _) = dashboard()
        val viewer = base.user(Role.VIEWER)
        service.create(viewer.copy(disabled = true), id, "signups_by_channel", request()).assertError(CoreError.Forbidden)
    }

    @Test
    fun withoutAnHttpsPublicUrlNothingIsShared() = test {
        val (id, editor) = dashboard()
        val unavailable = service(publicUrl = null)
        assertEquals(false, unavailable.available)
        unavailable.create(editor, id, "signups_by_channel", request()).assertError(CoreError.Conflict(Reason.SHARING_NOT_CONFIGURED))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun theImageMustBeAPngWithinTheLimits() = test {
        val (id, editor) = dashboard()
        fun invalid(vararg errors: ikken.shared.FieldError) = CoreError.Invalid(errors.toList())
        suspend fun share(image: ByteArray) = service.create(editor, id, "signups_by_channel", request(image))

        share("not a png at all, but long enough to have a header".toByteArray()).assertError(invalid(FieldErrors.invalidImage("image")))
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        share(jpeg).assertError(invalid(FieldErrors.invalidImage("image")))
        share(png(10, 10).copyOf(20)).assertError(invalid(FieldErrors.invalidImage("image")))
        share(ByteArray(MAX_SHARE_IMAGE_BYTES + 1)).assertError(invalid(FieldErrors.imageTooLarge("image", MAX_SHARE_IMAGE_BYTES)))
        share(png(MAX_SHARE_IMAGE_SIDE + 1, 1)).assertError(invalid(FieldErrors.outOfRange("image.width", 1, MAX_SHARE_IMAGE_SIDE)))
        share(png(1, MAX_SHARE_IMAGE_SIDE + 1)).assertError(invalid(FieldErrors.outOfRange("image.height", 1, MAX_SHARE_IMAGE_SIDE)))
        assertTrue(store.rows.isEmpty())

        share(png(MAX_SHARE_IMAGE_SIDE, 1)).orFail()
    }

    @Test
    fun theViewIsCheckedAsForAPanelQuery() = test {
        val (id, editor) = dashboard()
        suspend fun share(request: ShareRequest) = service.create(editor, id, "signups_by_channel", request)

        share(request(timezone = "Mars/Olympus")).assertError(CoreError.Invalid(listOf(FieldErrors.invalidTimezone("timezone"))))
        share(request(timeRange = TimeRange.Last("forever"))).assertError(CoreError.Invalid(listOf(FieldErrors.invalidDuration("time_range.last"))))
        val now = base.clock.now()
        share(request(timeRange = TimeRange.Absolute(now, now)))
            .assertError(CoreError.Invalid(listOf(FieldErrors.notBefore("time_range.from", "time_range.to"))))
        share(request(filters = mapOf("nope" to JsonPrimitive(1))))
            .assertError(CoreError.Invalid(listOf(FieldErrors.unknownVariable("filter_values.nope", "nope"))))
        // A value of another shape than the filter's would be written into the link's query string as it cannot be read.
        val wrongType = CoreError.Invalid(listOf(FieldErrors.wrongVariableType("filter_values.plan", VariableType.STRING, list = true)))
        share(request(filters = mapOf("plan" to JsonArray(listOf(JsonObject(mapOf("x" to JsonPrimitive(1)))))))).assertError(wrongType)
        share(request(filters = mapOf("plan" to JsonObject(emptyMap())))).assertError(wrongType)
        assertTrue(store.rows.isEmpty())

        share(request(timeRange = TimeRange.Absolute(now - 1.days, now), filters = emptyMap())).orFail()
        assertNull(store.rows.values.single().state.filterValues["plan"])
    }

    @Test
    fun aPngHeaderIsRead() {
        val image = PngImage.read(png(321, 123))!!
        assertEquals(321 to 123, image.width to image.height)
        assertNull(PngImage.read(ByteArray(0)))
    }

    companion object {
        fun png(width: Int, height: Int): ByteArray =
            ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()
    }
}
