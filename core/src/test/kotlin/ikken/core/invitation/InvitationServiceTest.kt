package ikken.core.invitation

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.FakeHasher
import ikken.core.auth.FakeSecrets
import ikken.core.auth.Fixture
import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.FakeCipher
import ikken.core.mail.FakeMailSender
import ikken.core.mail.MailService
import ikken.core.mail.mailForm
import ikken.shared.FieldErrors
import ikken.shared.Language
import ikken.shared.Preferences
import ikken.shared.Role
import io.paoloconte.itsok.isError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class FakeInvitationStore(private val users: () -> UserStore) : InvitationStore {
    private val rows = LinkedHashMap<String, Invitation>()

    override suspend fun list() = rows.values.toList()
    override suspend fun findById(id: String) = rows[id]
    override suspend fun findByEmail(email: String) = rows.values.find { it.email == email }
    override suspend fun findByTokenHash(tokenHash: String) = rows.values.find { it.tokenHash == tokenHash }
    override suspend fun save(invitation: Invitation) {
        rows[invitation.id] = invitation
    }
    override suspend fun markSent(id: String, tokenHash: String) {
        rows.computeIfPresent(id) { _, row -> if (row.tokenHash == tokenHash) row.copy(sent = true) else row }
    }
    override suspend fun delete(id: String) = rows.remove(id) != null
    override suspend fun accept(invitation: Invitation, user: User): AcceptOutcome = when {
        rows[invitation.id]?.tokenHash != invitation.tokenHash -> AcceptOutcome.INVITATION_GONE
        !users().insert(user) -> AcceptOutcome.EMAIL_TAKEN
        else -> AcceptOutcome.ACCEPTED.also { rows.remove(invitation.id) }
    }
}

class InvitationServiceTest {
    private val fixture = Fixture()
    private val sender = FakeMailSender()
    private val mail = MailService(fixture.store.mailSettings, FakeCipher(), sender, fixture.clock, Authorizer(), fixture.audit)
    private val service =
        InvitationService(fixture.store, mail, fixture.auth, FakeHasher(), FakeSecrets(), fixture.clock, Authorizer(), fixture.audit)

    private val base = "https://ikken.example.com"
    private fun IssuedInvitation.token() = link.removePrefix("$base/invite/")

    @Test
    fun onlyAdminsManageInvitations() = test {
        val admin = fixture.admin()
        val id = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail().details.invitation.id
        for (other in listOf(fixture.user(Role.EDITOR), fixture.user(Role.VIEWER))) {
            service.list(other).assertError(CoreError.Forbidden)
            service.invite(other, "x@example.com", "X", Role.VIEWER, Language.EN, base).assertError(CoreError.Forbidden)
            service.renew(other, id, base).assertError(CoreError.Forbidden)
            service.delete(other, id).assertError(CoreError.Forbidden)
        }
        assertEquals(1, service.list(admin).orFail().size)
    }

    @Test
    fun anInvitationHasALinkFor48HoursAndWorksWithoutEmail() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "  New@Example.com ", " New Person ", Role.EDITOR, Language.IT, base).orFail()
        val invitation = issued.details.invitation
        assertEquals(listOf("new@example.com", "New Person", Role.EDITOR, Language.IT, admin.id), invitation.let { listOf(it.email, it.displayName, it.role, it.language, it.invitedBy) })
        assertEquals(fixture.clock.now() + 48.hours, invitation.expiresAt)
        assertEquals("Admin", issued.details.invitedByName)
        assertTrue(issued.link.startsWith("$base/invite/"))
        // Only the hash of the token is stored.
        assertFalse(issued.token() in invitation.toString())
        assertFalse(invitation.sent)
        assertNull(issued.emailError)
        assertTrue(sender.sent.isEmpty())
        assertEquals(listOf(issued.details), service.list(admin).orFail())
        assertEquals(listOf("setup_completed", "user_invited"), fixture.audit.events)
    }

    @Test
    fun theLinkIsEmailedInTheInvitationsLanguageWhenEmailIsOn() = test {
        val admin = fixture.admin()
        mail.save(admin, mailForm(), enabled = true).orFail()
        val english = service.invite(admin, "en@example.com", "En", Role.VIEWER, Language.EN, base).orFail()
        assertTrue(english.details.invitation.sent)
        assertTrue(service.list(admin).orFail().single().invitation.sent)
        sender.sent.single().message.let {
            assertEquals(listOf("en@example.com"), it.to)
            assertEquals("Admin invited you to Ikken", it.subject)
            for (body in listOf(it.text, it.html)) {
                assertTrue("Admin invited you to Ikken as viewer." in body, body)
                assertTrue(english.link in body, body)
                assertTrue("valid for 48 hours" in body, body)
            }
        }

        service.invite(admin, "it@example.com", "It", Role.ADMIN, Language.IT, base).orFail()
        sender.sent.last().message.let {
            assertEquals("Admin ti ha invitato su Ikken", it.subject)
            assertTrue("come amministratore" in it.text && "valido per 48 ore" in it.text, it.text)
            assertTrue("come amministratore" in it.html && "valido per 48 ore" in it.html, it.html)
        }
    }

    @Test
    fun aFailedEmailIsReportedAndTheInvitationExistsAllTheSame() = test {
        val admin = fixture.admin()
        mail.save(admin, mailForm(), enabled = true).orFail()
        sender.result = CoreError.MailFailed("Connection refused")
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        assertEquals("Connection refused", issued.emailError)
        assertFalse(issued.details.invitation.sent)
        assertFalse(service.list(admin).orFail().single().invitation.sent)
        service.find(issued.token(), "1.1.1.1").orFail()
    }

    @Test
    fun everyValueOfTheEmailIsEscapedInTheHtml() {
        val message = invitationEmail(Language.EN, "to@example.com", "<b>Mallory</b> & \"co\"", Role.VIEWER, "https://x.example/invite/a?b=1&c='2'")
        assertTrue("&lt;b&gt;Mallory&lt;/b&gt; &amp; &quot;co&quot;" in message.html, message.html)
        assertTrue("href=\"https://x.example/invite/a?b=1&amp;c=&#39;2&#39;\"" in message.html, message.html)
        assertFalse("<b>" in message.html)
        assertTrue("<b>Mallory</b>" in message.text)
    }

    @Test
    fun invalidInputAndTheEmailOfAUserAreRefused() = test {
        val admin = fixture.admin()
        service.invite(admin, "nobody", " ", Role.VIEWER, Language.EN, base)
            .assertError(CoreError.Invalid(listOf(FieldErrors.invalidEmail("email"), FieldErrors.blank("display_name"))))
        val editor = fixture.user(Role.EDITOR)
        service.invite(admin, " EDITOR@example.com", "Again", Role.VIEWER, Language.EN, base).assertError(CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN))
        fixture.users.update(admin, editor.id, editor.displayName, editor.role, disabled = true).orFail()
        service.invite(admin, editor.email, "Again", Role.VIEWER, Language.EN, base).assertError(CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN))
        assertTrue(service.list(admin).orFail().isEmpty())
    }

    @Test
    fun invitingAgainAndRenewingGiveANewTokenAndNew48Hours() = test {
        val admin = fixture.admin()
        val first = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        fixture.clock.advance(47.hours)

        val again = service.invite(admin, "NEW@example.com", "Newer", Role.EDITOR, Language.IT, base).orFail()
        val invitation = service.list(admin).orFail().single().invitation
        assertEquals(again.details.invitation, invitation)
        assertEquals(first.details.invitation.id, invitation.id)
        assertEquals(first.details.invitation.createdAt, invitation.createdAt)
        assertEquals(listOf("Newer", Role.EDITOR, Language.IT), invitation.let { listOf(it.displayName, it.role, it.language) })
        assertEquals(fixture.clock.now() + 48.hours, invitation.expiresAt)
        assertNotEquals(first.token(), again.token())
        service.find(first.token(), "1.1.1.1").assertError(CoreError.NotFound)
        service.find(again.token(), "1.1.1.1").orFail()

        fixture.clock.advance(49.hours)
        assertTrue(service.list(admin).orFail().single().expired)
        service.find(again.token(), "1.1.1.1").assertError(CoreError.InvitationExpired)
        val renewed = service.renew(admin, invitation.id, base).orFail()
        assertFalse(renewed.details.expired)
        assertEquals(fixture.clock.now() + 48.hours, renewed.details.invitation.expiresAt)
        service.find(again.token(), "1.1.1.1").assertError(CoreError.NotFound)
        assertEquals("new@example.com", service.find(renewed.token(), "1.1.1.1").orFail().email)
        service.renew(admin, "unknown", base).assertError(CoreError.NotFound)
        assertEquals(listOf("setup_completed", "user_invited", "invitation_renewed", "invitation_renewed"), fixture.audit.events)
    }

    @Test
    fun deletingEndsTheLink() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        service.delete(admin, issued.details.invitation.id).orFail()
        service.delete(admin, issued.details.invitation.id).assertError(CoreError.NotFound)
        service.find(issued.token(), "1.1.1.1").assertError(CoreError.NotFound)
        service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").assertError(CoreError.NotFound)
        assertEquals("invitation_deleted", fixture.audit.events.last())
    }

    @Test
    fun acceptingCreatesTheUserOnceAndStartsASession() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New Person", Role.EDITOR, Language.IT, base).orFail()

        // A weak password changes nothing.
        service.accept(issued.token(), "short", "1.1.1.1").assertError(CoreError.Invalid(listOf(FieldErrors.tooShort("password", 10))))
        assertEquals(1, service.list(admin).orFail().size)

        val session = service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").orFail()
        val user = fixture.store.users.findByEmail("new@example.com")!!
        assertEquals(user, session.user)
        assertEquals(listOf("New Person", Role.EDITOR, false, Preferences(language = Language.IT)), user.let { listOf(it.displayName, it.role, it.disabled, it.preferences) })
        assertEquals(user, fixture.auth.resolveSession(session.sessionId).orFail())
        assertEquals(user, fixture.auth.login("new@example.com", Fixture.PASSWORD, "1.1.1.1").orFail().user)
        assertTrue(service.list(admin).orFail().isEmpty())
        assertEquals("invitation_accepted", fixture.audit.events.filter { it.startsWith("invitation") }.last())

        service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").assertError(CoreError.NotFound)
        service.find(issued.token(), "1.1.1.1").assertError(CoreError.NotFound)
    }

    @Test
    fun anExpiredInvitationCannotBeAcceptedAndStays() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        fixture.clock.advance(48.hours - 1.seconds)
        service.find(issued.token(), "1.1.1.1").orFail()
        fixture.clock.advance(1.seconds)
        service.find(issued.token(), "1.1.1.1").assertError(CoreError.InvitationExpired)
        service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").assertError(CoreError.InvitationExpired)
        assertNull(fixture.store.users.findByEmail("new@example.com"))
        assertTrue(service.list(admin).orFail().single().expired)
    }

    @Test
    fun anEmailTakenSinceTheInvitationIsAConflict() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        // Straight into the store, as a race would: creating the user through the service ends the invitation (below).
        fixture.store.users.insert(fixture.user(Role.EDITOR, email = "other@example.com").copy(id = "raced", email = "new@example.com"))
        service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").assertError(CoreError.Conflict(CoreError.Conflict.Reason.EMAIL_TAKEN))
    }

    @Test
    fun creatingTheUserWithAPasswordEndsTheirPendingInvitation() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        fixture.user(Role.EDITOR, email = "new@example.com")
        assertTrue(service.list(admin).orFail().isEmpty())
        service.accept(issued.token(), Fixture.PASSWORD, "1.1.1.1").assertError(CoreError.NotFound)
    }

    @Test
    fun guessingTokensIsThrottledPerClientAddress() = test {
        val admin = fixture.admin()
        val issued = service.invite(admin, "new@example.com", "New", Role.VIEWER, Language.EN, base).orFail()
        repeat(5) { service.find("guess-$it", "6.6.6.6").assertError(CoreError.NotFound) }
        // Refused now, even with the right token; other addresses are not concerned.
        assertTrue(service.find(issued.token(), "6.6.6.6") is CoreError.Throttled)
        assertTrue(service.accept(issued.token(), Fixture.PASSWORD, "6.6.6.6") is CoreError.Throttled)
        service.find(issued.token(), "1.1.1.1").orFail()
        fixture.clock.advance(1.minutes)
        assertFalse(service.find(issued.token(), "6.6.6.6").isError())
    }
}
