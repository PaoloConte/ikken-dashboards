package ikken.core.oidc

import ikken.core.auth.Authorizer
import ikken.core.auth.AuthService
import ikken.core.auth.CoreError
import ikken.core.auth.FakeAudit
import ikken.core.auth.FakeClock
import ikken.core.auth.FakeHasher
import ikken.core.auth.FakeSecrets
import ikken.core.auth.FakeStore
import ikken.core.auth.SetupService
import ikken.core.auth.User
import ikken.core.auth.UserService
import ikken.core.auth.AccountService
import ikken.core.invitation.Invitation
import ikken.core.invitation.InvitationService
import ikken.core.mail.FakeMailSender
import ikken.core.mail.MailService
import ikken.shared.Language
import ikken.shared.Role
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isError
import io.paoloconte.itsok.isOk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private const val ISSUER = "https://id.example.com"
private const val PASSWORD = "correct horse"

class OidcServiceTest {
    private val store = FakeStore()
    private val clock = FakeClock()
    private val audit = FakeAudit()
    private val hasher = FakeHasher()
    private val secrets = FakeSecrets()
    private val authorizer = Authorizer()
    private val provider = FakeOidcProvider()
    private val cipher = FakeCipher()
    private val check = OidcIdentityCheck(store.oidc, store.sessions, provider, cipher, clock, audit, ISSUER)
    private val auth = AuthService(store, hasher, secrets, clock, authorizer, audit, identityCheck = check)
    private val users = UserService(store, hasher, clock, authorizer, audit, ISSUER)
    private val account = AccountService(store, hasher, secrets, clock, authorizer, audit)
    private val setup = SetupService(store.users, hasher, clock, audit)
    private val invitations = InvitationService(
        store, MailService(store.mailSettings, cipher, FakeMailSender(), clock, authorizer, audit), auth, hasher, secrets, clock, authorizer, audit,
    )

    private fun service(requiredClaim: RequiredClaim? = RequiredClaim("hd", "example.com"), expectsRefreshToken: Boolean = true) = OidcService(
        store.oidc, store.users, invitations, provider, auth, cipher, secrets, clock, audit,
        OidcSettings(ISSUER, "Example", requiredClaim, expectsRefreshToken),
    )

    private val oidc = service()

    private fun person(subject: String = "sub-1", email: String? = "ann@example.com", verified: Boolean = true, domain: String = "example.com") =
        OidcPerson(subject, email, verified, mapOf("hd" to domain))

    private fun tokens(person: OidcPerson = person(), refreshToken: String? = "refresh-1") { provider.tokens = OidcTokens(person, refreshToken) }

    private suspend fun admin(): User = setup.createFirstAdmin("admin@example.com", "Admin", PASSWORD).getOrElse { error("no admin: $it") }

    private suspend fun registered(password: String? = null, role: Role = Role.EDITOR, email: String = "ann@example.com"): User =
        users.create(admin2(), email, "Ann", password, role).getOrElse { error("no user: $it") }

    private suspend fun admin2(): User = store.users.findByEmail("admin@example.com") ?: admin()

    private suspend fun login(service: OidcService = oidc, returnPath: String? = "/d/1"): OidcOutcome {
        val start = service.begin(returnPath, popup = false).getOrElse { error("no start: $it") }
        return service.complete(start.state, "code", null)
    }

    private suspend fun loggedIn(): OidcOutcome.LoggedIn = assertIs<OidcOutcome.LoggedIn>(login())

    @Test
    fun aRegisteredPersonIsLinkedByVerifiedEmailAndKeepsTheirRole() = runBlocking {
        val user = registered()
        tokens()

        val outcome = loggedIn()

        assertEquals(user.id, outcome.session.user.id)
        assertEquals(Role.EDITOR, outcome.session.user.role)
        assertEquals("/d/1", outcome.returnPath)
        assertEquals(user.id, store.oidc.findIdentity(ISSUER, "sub-1")?.userId)
        assertEquals("encrypted:refresh-1", store.oidc.findIdentity(ISSUER, "sub-1")?.encryptedRefreshToken)
        assertTrue(auth.resolveSession(outcome.session.sessionId).isOk())
    }

    @Test
    fun anAddressNobodyRegisteredIsRefusedAndNoUserIsCreated() = runBlocking {
        admin()
        tokens()

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertEquals(1, store.users.list().size)
    }

    @Test
    fun theRequiredClaimMustMatch() = runBlocking {
        registered()
        tokens(person(domain = "other.com"))

        assertEquals(OidcRefusal.NOT_ALLOWED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertTrue(store.oidc.identities.isEmpty())
    }

    @Test
    fun anEmailTheProviderDidNotVerifyLinksNobody() = runBlocking {
        registered()
        tokens(person(verified = false))

        assertEquals(OidcRefusal.EMAIL_NOT_VERIFIED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertTrue(store.oidc.identities.isEmpty())
    }

    @Test
    fun aLinkedPersonIsFoundBySubjectWhenTheirEmailChanges() = runBlocking {
        val user = registered()
        tokens()
        loggedIn()

        tokens(person(email = "ann.new@example.com", verified = false), refreshToken = null)

        assertEquals(user.id, loggedIn().session.user.id)
        assertEquals("encrypted:refresh-1", store.oidc.findIdentity(ISSUER, "sub-1")?.encryptedRefreshToken)
    }

    @Test
    fun anotherSubjectWithTheSameEmailDoesNotTakeTheAccountOver() = runBlocking {
        registered()
        tokens()
        loggedIn()

        tokens(person(subject = "sub-2"))

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertNull(store.oidc.findIdentity(ISSUER, "sub-2"))
    }

    @Test
    fun aDisabledUserIsRefused() = runBlocking {
        val user = registered()
        users.update(admin2(), user.id, "Ann", Role.EDITOR, true)
        tokens()

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
    }

    @Test
    fun aRequestCanBeUsedOnceAndExpires() = runBlocking {
        registered()
        tokens()
        val start = oidc.begin(null, popup = false).getOrElse { error("no start") }
        assertIs<OidcOutcome.LoggedIn>(oidc.complete(start.state, "code", null))
        assertEquals(OidcRefusal.EXPIRED, assertIs<OidcOutcome.Refused>(oidc.complete(start.state, "code", null)).reason)

        val late = oidc.begin(null, popup = false).getOrElse { error("no start") }
        clock.advance(11.minutes)
        assertEquals(OidcRefusal.EXPIRED, assertIs<OidcOutcome.Refused>(oidc.complete(late.state, "code", null)).reason)
    }

    @Test
    fun aReturnPathNeverLeavesTheApplication() = runBlocking {
        registered()
        tokens()
        for (path in listOf("https://evil.example", "//evil.example", "/\\evil.example", "/api/me", "/a\nb")) {
            assertNull(assertIs<OidcOutcome.LoggedIn>(login(returnPath = path)).returnPath, path)
        }
    }

    @Test
    fun aLoginWithoutARefreshTokenAsksForConsentOnce() = runBlocking {
        registered()
        tokens(refreshToken = null)

        val again = assertIs<OidcOutcome.Again>(login())
        assertEquals(listOf(false, true), provider.forcedConsents)

        // The provider still gives none: the person comes in all the same.
        assertIs<OidcOutcome.LoggedIn>(oidc.complete(again.start.state, "code", null))
        assertEquals(2, provider.forcedConsents.size)
    }

    @Test
    fun aProviderThatIsNotAskedForOfflineAccessIsNotAskedForConsent() = runBlocking {
        registered()
        tokens(refreshToken = null)

        assertIs<OidcOutcome.LoggedIn>(login(service(expectsRefreshToken = false)))
        assertEquals(listOf(false), provider.forcedConsents)
    }

    @Test
    fun theProviderIsAskedAtMostEveryFiveMinutesAndARotatedTokenIsKept() = runBlocking {
        registered()
        tokens()
        val session = loggedIn().session
        provider.renewal = OidcRenewal("refresh-2")

        clock.advance(4.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        assertEquals(0, provider.renewals)

        clock.advance(2.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        assertEquals(1, provider.renewals)
        assertEquals("encrypted:refresh-2", store.oidc.findIdentity(ISSUER, "sub-1")?.encryptedRefreshToken)
    }

    @Test
    fun aRefusalEndsTheProvidersSessionsAndNotThePasswordOnes() = runBlocking {
        val user = registered(PASSWORD)
        tokens()
        val viaProvider = loggedIn().session
        val viaPassword = auth.login(user.email, PASSWORD, "127.0.0.1").getOrElse { error("no login: $it") }
        provider.renewal = OidcFailure.Rejected("invalid_grant")

        clock.advance(6.minutes)

        assertEquals(CoreError.Unauthenticated, auth.resolveSession(viaProvider.sessionId))
        assertTrue(auth.resolveSession(viaPassword.sessionId).isOk())
        assertNull(store.oidc.findIdentity(ISSUER, "sub-1")?.encryptedRefreshToken)
        assertEquals(1, provider.renewals)
    }

    @Test
    fun aTokenOfSomeoneWithoutAPasswordStopsWhenTheProviderRefusesAndComesBackWithALogin() = runBlocking {
        val user = registered()
        tokens()
        val session = loggedIn().session
        val token = account.createToken(user, "script", null).getOrElse { error("no token: $it") }
        provider.renewal = OidcFailure.Rejected("invalid_grant")

        clock.advance(6.minutes)
        assertEquals(CoreError.Unauthenticated, auth.resolveToken(token.clearToken))
        assertEquals(CoreError.Unauthenticated, auth.resolveSession(session.sessionId))

        tokens(refreshToken = "refresh-3")
        loggedIn()
        assertTrue(auth.resolveToken(token.clearToken).isOk())
    }

    @Test
    fun aTokenOfSomeoneWithAPasswordDoesNotDependOnTheProvider() = runBlocking {
        val user = registered(PASSWORD)
        tokens()
        loggedIn()
        val token = account.createToken(user, "script", null).getOrElse { error("no token: $it") }
        provider.renewal = OidcFailure.Rejected("invalid_grant")

        clock.advance(6.minutes)

        assertTrue(auth.resolveToken(token.clearToken).isOk())
        assertEquals(0, provider.renewals)
    }

    @Test
    fun anUnreachableProviderKeepsAccessForFifteenMinutes() = runBlocking {
        registered()
        tokens()
        val session = loggedIn().session
        provider.renewal = OidcFailure.Unavailable("timeout")

        clock.advance(6.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        clock.advance(14.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        clock.advance(2.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isError())
    }

    @Test
    fun aProviderThatAnswersAgainEndsTheFailure() = runBlocking {
        registered()
        tokens()
        val session = loggedIn().session
        provider.renewal = OidcFailure.Unavailable("timeout")
        clock.advance(6.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())

        provider.renewal = OidcRenewal(null)
        clock.advance(1.minutes)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        assertNull(store.oidc.findIdentity(ISSUER, "sub-1")?.failingSince)
    }

    @Test
    fun withoutARefreshTokenAccessLastsOneDayFromTheLogin() = runBlocking {
        registered()
        tokens(refreshToken = null)
        val session = assertIs<OidcOutcome.LoggedIn>(login(service(expectsRefreshToken = false))).session

        clock.advance(23.hours)
        assertTrue(auth.resolveSession(session.sessionId).isOk())
        assertEquals(0, provider.renewals)
        clock.advance(2.hours)
        assertEquals(CoreError.Unauthenticated, auth.resolveSession(session.sessionId))
    }

    @Test
    fun aLinkedUserKeepsTheirPassword() = runBlocking {
        val user = registered(PASSWORD)
        tokens()
        loggedIn()

        assertTrue(auth.login(user.email, PASSWORD, "127.0.0.1").isOk())
    }

    @Test
    fun someoneWithoutAPasswordCannotLogInWithOneNorChangeIt() = runBlocking {
        val user = registered()

        assertEquals(CoreError.InvalidCredentials, auth.login(user.email, "anything at all", "127.0.0.1"))
        assertEquals(CoreError.Forbidden, account.changePassword(user, "anything at all", "a new password"))
    }

    @Test
    fun anAdministratorCanSetAPasswordForSomeoneWithoutOne() = runBlocking {
        val user = registered()

        assertTrue(users.resetPassword(admin2(), user.id, PASSWORD).isOk())
        assertTrue(auth.login(user.email, PASSWORD, "127.0.0.1").isOk())
    }

    @Test
    fun withoutAProviderAPasswordIsRequired() = runBlocking {
        val plain = UserService(store, hasher, clock, authorizer, audit)

        assertIs<CoreError.Invalid>(plain.create(admin(), "bob@example.com", "Bob", null, Role.VIEWER))
        assertFalse(store.users.findByEmail("bob@example.com") != null)
    }

    private suspend fun invited(email: String = "ann@example.com"): Invitation =
        invitations.invite(admin2(), email, "Ann", Role.EDITOR, Language.IT, "https://ikken.example.com")
            .getOrElse { error("no invitation: $it") }.details.invitation

    @Test
    fun anInvitedPersonJoinsThroughTheProviderWithTheInvitationsRoleAndNoPassword() = runBlocking {
        invited()
        tokens()

        val user = loggedIn().session.user

        assertEquals("ann@example.com", user.email)
        assertEquals("Ann", user.displayName)
        assertEquals(Role.EDITOR, user.role)
        assertEquals(Language.IT, user.preferences.language)
        assertNull(user.passwordHash)
        assertEquals(user.id, store.oidc.findIdentity(ISSUER, "sub-1")?.userId)
        assertNull(store.invitations.findByEmail("ann@example.com"))
    }

    @Test
    fun anotherAccountDoesNotUseSomeoneElsesInvitation() = runBlocking {
        invited()
        tokens(person(subject = "sub-2", email = "bob@example.com"))

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertNull(store.users.findByEmail("bob@example.com"))
        assertTrue(store.invitations.findByEmail("ann@example.com") != null)
    }

    @Test
    fun anEmailTheProviderDidNotVerifyDoesNotAcceptAnInvitation() = runBlocking {
        invited()
        tokens(person(verified = false))

        assertEquals(OidcRefusal.EMAIL_NOT_VERIFIED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertNull(store.users.findByEmail("ann@example.com"))
    }

    @Test
    fun anExpiredInvitationLetsNobodyIn() = runBlocking {
        invited()
        clock.advance(48.hours)
        tokens()

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
        assertNull(store.users.findByEmail("ann@example.com"))
    }

    @Test
    fun aDeletedInvitationLetsNobodyIn() = runBlocking {
        val invitation = invited()
        assertTrue(invitations.delete(admin2(), invitation.id).isOk())
        tokens()

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(login()).reason)
    }

    @Test
    fun aLoginSentBackForConsentLeavesTheInvitationUntilItIsThrough() = runBlocking {
        invited()
        tokens(refreshToken = null)
        val start = oidc.begin(null, popup = false).getOrElse { error("no start: $it") }

        val again = assertIs<OidcOutcome.Again>(oidc.complete(start.state, "code", null))

        assertNull(store.users.findByEmail("ann@example.com"))
        assertTrue(store.invitations.findByEmail("ann@example.com") != null)

        tokens()
        assertIs<OidcOutcome.LoggedIn>(oidc.complete(again.start.state, "code", null))
        assertNull(store.invitations.findByEmail("ann@example.com"))
    }

    private suspend fun invitationLink(email: String = "ann@example.com"): String =
        invitations.invite(admin2(), email, "Ann", Role.EDITOR, Language.IT, "https://ikken.example.com")
            .getOrElse { error("no invitation: $it") }.link.substringAfterLast('/')

    private suspend fun loginFromInvitation(token: String): OidcOutcome {
        val start = oidc.begin(null, popup = false, chooseAccount = true).getOrElse { error("no start: $it") }
        return oidc.complete(start.state, "code", null, token, "203.0.113.9")
    }

    @Test
    fun theInvitationsPageAsksWhichAccountAndRecordsWhereTheAcceptanceCameFrom() = runBlocking {
        val token = invitationLink()
        tokens()

        assertEquals("ann@example.com", assertIs<OidcOutcome.LoggedIn>(loginFromInvitation(token)).session.user.email)

        assertEquals(setOf(OidcPrompt.SELECT_ACCOUNT), provider.lastPrompts)
        assertEquals("203.0.113.9", audit.fields.getValue("invitation_accepted")["client"])
        assertEquals("oidc", audit.fields.getValue("invitation_accepted")["method"])
    }

    @Test
    fun anAccountAlreadyLinkedOpensNoSessionFromSomeoneElsesInvitation() = runBlocking {
        registered()
        tokens()
        loggedIn()
        val token = invitationLink("bob@example.com")

        // The same account, whichever email the provider gives it now.
        for (email in listOf("ann@example.com", "bob@example.com")) {
            tokens(person(email = email))
            assertEquals(OidcRefusal.INVITATION_OTHER_ACCOUNT, assertIs<OidcOutcome.Refused>(loginFromInvitation(token)).reason)
        }
        assertNull(store.users.findByEmail("bob@example.com"))
        assertTrue(store.invitations.findByEmail("bob@example.com") != null)
    }

    @Test
    fun anotherAccountIsToldTheInvitationIsNotTheirsAndItStaysUsable() = runBlocking {
        val token = invitationLink()
        tokens(person(subject = "sub-2", email = "bob@example.com"))
        assertEquals(OidcRefusal.INVITATION_OTHER_ACCOUNT, assertIs<OidcOutcome.Refused>(loginFromInvitation(token)).reason)

        tokens()
        assertIs<OidcOutcome.LoggedIn>(loginFromInvitation(token))
    }

    @Test
    fun aLinkThatWasRenewedOrExpiredIsNoLongerUsable() = runBlocking {
        val old = invitationLink()
        invitationLink()
        tokens()
        assertEquals(OidcRefusal.INVITATION_UNUSABLE, assertIs<OidcOutcome.Refused>(loginFromInvitation(old)).reason)

        val current = invitationLink()
        clock.advance(48.hours)
        assertEquals(OidcRefusal.INVITATION_UNUSABLE, assertIs<OidcOutcome.Refused>(loginFromInvitation(current)).reason)
        assertNull(store.users.findByEmail("ann@example.com"))
    }

    @Test
    fun theWindowOfAPageWhoseSessionEndedDoesNotAcceptAnInvitation() = runBlocking {
        invited()
        tokens()
        val start = oidc.begin(null, popup = true).getOrElse { error("no start: $it") }

        assertEquals(OidcRefusal.NOT_REGISTERED, assertIs<OidcOutcome.Refused>(oidc.complete(start.state, "code", null)).reason)

        assertNull(store.users.findByEmail("ann@example.com"))
        assertTrue(store.invitations.findByEmail("ann@example.com") != null)
    }

    @Test
    fun aSecondLoginAtTheSameMomentFindsTheUserTheFirstOneMade() = runBlocking {
        val invitation = invited()

        val first = invitations.acceptThroughProvider(invitation, null)
        val second = invitations.acceptThroughProvider(invitation, null)

        assertEquals(first?.id, second?.id)
        assertEquals("ann@example.com", second?.email)
    }
}
