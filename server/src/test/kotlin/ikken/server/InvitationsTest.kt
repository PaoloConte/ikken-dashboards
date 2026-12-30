package ikken.server

import ikken.core.auth.CoreError
import ikken.shared.AcceptInvitationRequest
import ikken.shared.CreateInvitationRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedInvitationResponse
import ikken.shared.ErrorKind
import ikken.shared.InvitationDto
import ikken.shared.InvitationInfoDto
import ikken.shared.Language
import ikken.shared.LoginRequest
import ikken.shared.MailSettingsDto
import ikken.shared.MeResponse
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.UserDto
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class InvitationsTest {
    private val invite = CreateInvitationRequest("New@Example.com", "New Person", Role.EDITOR, Language.IT)

    private suspend fun World.invite(request: CreateInvitationRequest = invite) =
        admin.send(HttpMethod.Post, "/api/invitations", request).body<CreatedInvitationResponse>(HttpStatusCode.Created)

    private fun CreatedInvitationResponse.token() = link.substringAfter("/invite/")

    @Test
    fun anInvitationWorksWithoutEmailTheLinkIsReturnedOnceAndOnlyAdminsManageInvitations() = testApplication {
        val mailSender = RecordingMailSender()
        val world = world(mailSender = mailSender)
        val created = world.invite()
        assertEquals(
            InvitationDto(created.invitation.id, "new@example.com", "New Person", Role.EDITOR, Language.IT, "Admin", created.invitation.createdAt, created.invitation.createdAt + 48.hours, expired = false, emailSent = false),
            created.invitation,
        )
        // The test client sends no Origin: the address of the request as the server sees it.
        assertTrue(created.link.startsWith("http://localhost/invite/"), created.link)
        assertTrue(created.token().length >= 43, created.link)
        assertEquals(listOf(false, null), listOf(created.emailSent, created.emailError))
        assertTrue(mailSender.sent.isEmpty())

        val listed = world.admin.get("/api/invitations")
        assertEquals(listOf(created.invitation), listed.body<List<InvitationDto>>())
        assertFalse(created.token() in listed.bodyAsText())

        for (browser in listOf(world.editor, world.viewer)) {
            browser.get("/api/invitations").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Post, "/api/invitations", invite.copy(email = "x@example.com")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Post, "/api/invitations/${created.invitation.id}/renew", Unit).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send<Unit?>(HttpMethod.Delete, "/api/invitations/${created.invitation.id}", null).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        }
        browser().get("/api/invitations").assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertEquals(1, world.admin.get("/api/invitations").body<List<InvitationDto>>().size)

        world.admin.send(HttpMethod.Post, "/api/invitations", invite.copy(email = "nobody", displayName = "")).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        // The email of a user, whatever its case.
        world.admin.send(HttpMethod.Post, "/api/invitations", invite.copy(email = "Editor@example.com")).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
    }

    @Test
    fun theLinkStartsWithThePublicUrlOrElseWithTheOriginTheAdminUses() = testApplication {
        val world = world()
        val created = world.admin.send(HttpMethod.Post, "/api/invitations", invite) { header(HttpHeaders.Origin, "https://dash.example.com:8443") }
            .body<CreatedInvitationResponse>(HttpStatusCode.Created)
        assertTrue(created.link.startsWith("https://dash.example.com:8443/invite/"), created.link)
        val renewed = world.admin.send(HttpMethod.Post, "/api/invitations/${created.invitation.id}/renew", Unit) { header(HttpHeaders.Origin, "null") }
            .body<CreatedInvitationResponse>()
        assertTrue(renewed.link.startsWith("http://localhost/invite/"), renewed.link)
    }

    @Test
    fun thePublicUrlWinsOverTheOrigin() = testApplication {
        val world = world(publicUrl = Url("http://ikken.example.com:8080/"))
        val created = world.admin.send(HttpMethod.Post, "/api/invitations", invite) { header(HttpHeaders.Origin, "http://ikken.example.com:8080") }
            .body<CreatedInvitationResponse>(HttpStatusCode.Created)
        assertTrue(created.link.startsWith("http://ikken.example.com:8080/invite/"), created.link)
    }

    @Test
    fun theLinkIsEmailedInTheInvitationsLanguageAndAFailureIsToldWithTheLink() = testApplication {
        val mailSender = RecordingMailSender()
        val world = world(mailSender = mailSender)
        world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS).body<MailSettingsDto>()

        val italian = world.invite()
        assertEquals(listOf(true, true, null), listOf(italian.emailSent, italian.invitation.emailSent, italian.emailError))
        assertTrue(world.admin.get("/api/invitations").body<List<InvitationDto>>().single().emailSent)
        mailSender.sent.single().let {
            assertEquals(listOf("smtp.example.com", 587, "mailer", "pw-very-secret", "ikken@example.com", "Ikken"), it.server.fields().filterIndexed { index, _ -> index != 2 })
            assertEquals(listOf("new@example.com"), it.message.to)
            assertEquals("Admin ti ha invitato su Ikken", it.message.subject)
            for (body in listOf(it.message.text, it.message.html)) {
                assertTrue("Admin ti ha invitato su Ikken come editor." in body, body)
                assertTrue(italian.link in body, body)
                assertTrue("valido per 48 ore" in body, body)
            }
        }

        val english = world.invite(CreateInvitationRequest("en@example.com", "En", Role.VIEWER, Language.EN))
        mailSender.sent.last().message.let {
            assertEquals("Admin invited you to Ikken", it.subject)
            assertTrue("Admin invited you to Ikken as viewer." in it.text && english.link in it.text && "valid for 48 hours" in it.text, it.text)
            assertTrue("Admin invited you to Ikken as viewer." in it.html && english.link in it.html && "valid for 48 hours" in it.html, it.html)
        }

        // The mail server refuses: the invitation exists, the link is there, the reason is told.
        mailSender.result = CoreError.MailFailed("550 5.7.1 Relaying denied")
        val failed = world.invite(CreateInvitationRequest("failed@example.com", "Failed", Role.VIEWER, Language.EN))
        assertEquals(listOf(false, false, "550 5.7.1 Relaying denied"), listOf(failed.emailSent, failed.invitation.emailSent, failed.emailError))
        assertEquals("failed@example.com", browser().get("/api/invitations/accept/${failed.token()}").body<InvitationInfoDto>().email)

        // Email turned off: nothing is tried, nothing is an error.
        world.admin.send(HttpMethod.Put, "/api/admin/email", MAIL_SETTINGS.copy(enabled = false)).body<MailSettingsDto>()
        val attempts = mailSender.sent.size
        val off = world.invite(CreateInvitationRequest("off@example.com", "Off", Role.VIEWER, Language.EN))
        assertEquals(listOf(false, null), listOf(off.emailSent, off.emailError))
        assertEquals(attempts, mailSender.sent.size)
    }

    @Test
    fun invitingAgainRenewsExpiredInvitationsStayListedAndRenewingEndsTheOldLink() = testApplication {
        val clock = TestClock()
        val world = world(clock = clock)
        val first = world.invite()
        clock.advance(1.hours)

        // The same email again: the same invitation with the new values, a new token and new 48 hours.
        val again = world.invite(invite.copy(displayName = "Newer", role = Role.VIEWER, language = Language.EN))
        assertEquals(first.invitation.copy(displayName = "Newer", role = Role.VIEWER, language = Language.EN, expiresAt = clock.now() + 48.hours), again.invitation)
        assertNotEquals(first.token(), again.token())
        assertEquals(listOf(again.invitation), world.admin.get("/api/invitations").body<List<InvitationDto>>())
        val guest = browser()
        guest.get("/api/invitations/accept/${first.token()}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        assertEquals(InvitationInfoDto("new@example.com", "Newer", Language.EN), guest.get("/api/invitations/accept/${again.token()}").body<InvitationInfoDto>())

        clock.advance(48.hours - 1.seconds)
        guest.get("/api/invitations/accept/${again.token()}").body<InvitationInfoDto>()
        clock.advance(1.seconds)
        guest.get("/api/invitations/accept/${again.token()}").assertError(HttpStatusCode.Gone, ErrorKind.EXPIRED)
        guest.send(HttpMethod.Post, "/api/invitations/accept/${again.token()}", AcceptInvitationRequest(WORLD_PASSWORD)).assertError(HttpStatusCode.Gone, ErrorKind.EXPIRED)
        // Never deleted by itself: listed with the flag.
        clock.advance(100.hours)
        assertEquals(listOf(again.invitation.copy(expired = true)), world.admin.get("/api/invitations").body<List<InvitationDto>>())

        val renewed = world.admin.send(HttpMethod.Post, "/api/invitations/${again.invitation.id}/renew", Unit).body<CreatedInvitationResponse>()
        assertEquals(again.invitation.copy(expiresAt = clock.now() + 48.hours), renewed.invitation)
        guest.get("/api/invitations/accept/${again.token()}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        guest.get("/api/invitations/accept/${renewed.token()}").body<InvitationInfoDto>()
        world.admin.send(HttpMethod.Post, "/api/invitations/unknown/renew", Unit).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)

        // Deleted: the link is dead.
        assertEquals(HttpStatusCode.NoContent, world.admin.send<Unit?>(HttpMethod.Delete, "/api/invitations/${renewed.invitation.id}", null).status)
        world.admin.send<Unit?>(HttpMethod.Delete, "/api/invitations/${renewed.invitation.id}", null).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        guest.get("/api/invitations/accept/${renewed.token()}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        assertTrue(world.admin.get("/api/invitations").body<List<InvitationDto>>().isEmpty())
    }

    @Test
    fun acceptingCreatesTheUserLogsInAndWorksOnce() = testApplication {
        val world = world()
        val created = world.invite()
        val guest = browser()
        assertEquals(InvitationInfoDto("new@example.com", "New Person", Language.IT), guest.get("/api/invitations/accept/${created.token()}").body<InvitationInfoDto>())

        // A weak password: a validation error, and the invitation is still there.
        guest.send(HttpMethod.Post, "/api/invitations/accept/${created.token()}", AcceptInvitationRequest("short")).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
        guest.get("/api/me").assertError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED)
        assertEquals(1, world.admin.get("/api/invitations").body<List<InvitationDto>>().size)
        // Like every state-changing request, it needs the CSRF header.
        guest.send(HttpMethod.Post, "/api/invitations/accept/${created.token()}", AcceptInvitationRequest("a good password"), csrfHeader = false)
            .assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)

        val me = guest.send(HttpMethod.Post, "/api/invitations/accept/${created.token()}", AcceptInvitationRequest("a good password")).body<MeResponse>()
        assertEquals(listOf("new@example.com", "New Person", Role.EDITOR, false), me.user.let { listOf(it.email, it.displayName, it.role, it.disabled) })
        assertEquals(Preferences(language = Language.IT), me.preferences)
        // The session cookie of the answer works.
        assertEquals(me, guest.get("/api/me").body<MeResponse>())
        assertNotNull(world.admin.get("/api/users").body<List<UserDto>>().find { it.id == me.user.id })
        assertTrue(world.admin.get("/api/invitations").body<List<InvitationDto>>().isEmpty())

        // Single use.
        val other = browser()
        other.send(HttpMethod.Post, "/api/invitations/accept/${created.token()}", AcceptInvitationRequest("another password")).assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        other.get("/api/invitations/accept/${created.token()}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
        assertEquals(me.user, other.send(HttpMethod.Post, "/api/auth/login", LoginRequest("new@example.com", "a good password")).body<MeResponse>().user)
        // Now the email is a user's.
        world.admin.send(HttpMethod.Post, "/api/invitations", invite).assertError(HttpStatusCode.Conflict, ErrorKind.CONFLICT)
    }

    @Test
    fun creatingTheUserWithAPasswordEndsTheirPendingInvitation() = testApplication {
        val world = world()
        val created = world.invite()
        world.admin.send(HttpMethod.Post, "/api/users", CreateUserRequest("new@example.com", "New Person", "a good password", Role.EDITOR))
        assertEquals(emptyList(), world.admin.get("/api/invitations").body<List<InvitationDto>>())
        browser().get("/api/invitations/accept/${created.token()}").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND)
    }

    @Test
    fun guessingTokensIsThrottledLikeLogins() = testApplication {
        val world = world()
        val created = world.invite()
        val guest = browser()
        repeat(5) { guest.get("/api/invitations/accept/guess-$it").assertError(HttpStatusCode.NotFound, ErrorKind.NOT_FOUND) }
        val refused = guest.get("/api/invitations/accept/${created.token()}")
        refused.assertError(HttpStatusCode.TooManyRequests, ErrorKind.THROTTLED)
        assertNotNull(refused.headers[HttpHeaders.RetryAfter])
        guest.send(HttpMethod.Post, "/api/invitations/accept/${created.token()}", AcceptInvitationRequest("a good password"))
            .assertError(HttpStatusCode.TooManyRequests, ErrorKind.THROTTLED)
        assertNull(world.admin.get("/api/users").body<List<UserDto>>().find { it.email == "new@example.com" })
    }

    @Test
    fun beforeSetupTheAcceptEndpointsAnswerLikeTheOtherAnonymousOnes() = testApplication {
        startWithoutSetup()
        val guest = browser()
        guest.get("/api/invitations/accept/some-token").assertError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED)
        guest.send(HttpMethod.Post, "/api/invitations/accept/some-token", AcceptInvitationRequest("a good password"))
            .assertError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED)
    }

    private fun ApplicationTestBuilder.startWithoutSetup() =
        start(Config(Files.createTempDirectory("ikken-invitations-test"), port = 0, publicUrl = null))
}
