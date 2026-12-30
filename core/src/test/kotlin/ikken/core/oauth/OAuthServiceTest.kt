package ikken.core.oauth

import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.FakeSecrets
import ikken.core.auth.Fixture
import ikken.core.auth.User
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.shared.Role
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val ISSUER = "https://ikken.example.com"
private const val RESOURCE = "$ISSUER/mcp"
private const val CLIENT_ID = "https://client.example/oauth/metadata.json"
private const val REDIRECT_URI = "https://client.example/callback"
private const val LOOPBACK_CLIENT_ID = "https://native.example/client.json"

class FakeClientMetadataFetcher : ClientMetadataFetcher {
    override suspend fun fetch(clientId: String): Result<ClientMetadata, ClientMetadataError> = when (clientId) {
        CLIENT_ID -> ClientMetadata(CLIENT_ID, "Example client", listOf(REDIRECT_URI))
        LOOPBACK_CLIENT_ID -> ClientMetadata(LOOPBACK_CLIENT_ID, null, listOf("http://localhost/callback", "http://127.0.0.1:7777/cb?x=1"))
        else -> ClientMetadataError("The client metadata document cannot be fetched")
    }
}

class OAuthServiceTest {
    private val fixture = Fixture()
    private val clock = fixture.clock
    private val oauth = OAuthService(
        fixture.store.oauth, fixture.store.users, FakeClientMetadataFetcher(), FakeSecrets(), clock, Authorizer(), fixture.audit, ISSUER, RESOURCE,
    )

    private val verifier = "v".repeat(43)
    private val params = AuthorizeParams(
        responseType = "code", clientId = CLIENT_ID, redirectUri = REDIRECT_URI, state = "st ate", codeChallenge = s256(verifier),
        codeChallengeMethod = "S256", resource = RESOURCE, scope = "mcp offline_access other",
    )

    private fun <T> Result<T, *>.ok(): T = fold({ it }, { fail("expected Ok but was $it") })

    private fun Result<*, TokenError>.assertTokenError(code: TokenError.Code) =
        assertEquals(code, fold({ fail("expected $code but was Ok($it)") }, { it.code }))

    private fun query(url: String): Map<String, String> = url.substringAfter('?').split('&').associate {
        it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    /** The code the client receives after [user] allowed the request. */
    private suspend fun code(user: User, params: AuthorizeParams = this.params): String {
        val redirect = oauth.approve(user, oauth.authorize(params).ok().id).orFail()
        return query(redirect).getValue("code")
    }

    private suspend fun tokens(user: User): IssuedTokens = oauth.exchangeCode(CLIENT_ID, code(user), verifier, REDIRECT_URI, RESOURCE).ok()

    @Test
    fun wholeFlowIssuesTokensThatActAsTheUser() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)

        val request = oauth.authorize(params).ok()
        assertEquals("Example client", request.clientName)
        assertEquals("mcp offline_access", request.scope)
        assertEquals(PendingAuthorization(request, mayAllow = true), oauth.pendingRequest(editor, request.id).orFail())

        val redirect = oauth.approve(editor, request.id).orFail()
        assertTrue(redirect.startsWith("$REDIRECT_URI?code="))
        assertEquals("st ate", query(redirect)["state"])
        assertEquals(ISSUER, query(redirect)["iss"])
        // Answered once.
        oauth.approve(editor, request.id).assertError(CoreError.NotFound)
        oauth.pendingRequest(editor, request.id).assertError(CoreError.NotFound)

        val tokens = oauth.exchangeCode(CLIENT_ID, query(redirect).getValue("code"), verifier, REDIRECT_URI, RESOURCE).ok()
        assertEquals(60.minutes, tokens.expiresIn)
        assertEquals("mcp offline_access", tokens.scope)
        val caller = oauth.resolveAccessToken(tokens.accessToken).orFail()
        assertEquals(editor.id, caller.user.id)

        val grant = oauth.listGrants(editor).orFail().single()
        assertEquals(grant.id, caller.tokenId)
        assertEquals(CLIENT_ID, grant.clientId)
        assertEquals(clock.now(), grant.lastUsedAt)
        assertTrue("oauth_grant_created" in fixture.audit.events)

        // `/mcp` takes it through the same entry as API tokens, when OAuth is on; a refresh token is not an access token.
        oauth.resolveAccessToken(tokens.refreshToken).assertError(CoreError.Unauthenticated)
        oauth.refresh(CLIENT_ID, tokens.accessToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
    }

    @Test
    fun authorizeRefusesABadClientOrRedirectUriWithoutRedirecting() = test {
        fun Result<*, AuthorizeError>.assertRefused() = assertTrue(fold({ false }, { it is AuthorizeError.Refused }))
        oauth.authorize(params.copy(clientId = null)).assertRefused()
        oauth.authorize(params.copy(redirectUri = null)).assertRefused()
        oauth.authorize(params.copy(clientId = "https://unknown.example/client.json")).assertRefused()
        oauth.authorize(params.copy(redirectUri = "https://evil.example/callback")).assertRefused()
        oauth.authorize(params.copy(redirectUri = "$REDIRECT_URI#fragment")).assertRefused()
    }

    @Test
    fun authorizeReportsOtherErrorsToTheRedirectUri() = test {
        suspend fun error(params: AuthorizeParams): Map<String, String> =
            oauth.authorize(params).fold({ fail("expected an error") }, { query((it as AuthorizeError.Redirect).url) })

        val wrongType = error(params.copy(responseType = "token"))
        assertEquals("unsupported_response_type", wrongType["error"])
        assertEquals("st ate", wrongType["state"])
        assertEquals(ISSUER, wrongType["iss"])
        assertEquals("invalid_request", error(params.copy(codeChallengeMethod = "plain"))["error"])
        assertEquals("invalid_request", error(params.copy(codeChallengeMethod = null))["error"])
        assertEquals("invalid_request", error(params.copy(codeChallenge = null))["error"])
        assertEquals("invalid_request", error(params.copy(codeChallenge = "short"))["error"])
        assertEquals("invalid_target", error(params.copy(resource = "$ISSUER/api"))["error"])
        assertEquals("invalid_target", error(params.copy(resource = null))["error"])
        assertFalse("state" in error(params.copy(responseType = null, state = null)))
    }

    @Test
    fun loopbackRedirectsMatchIgnoringThePort() = test {
        val loopback = params.copy(clientId = LOOPBACK_CLIENT_ID)
        val request = oauth.authorize(loopback.copy(redirectUri = "http://localhost:51234/callback")).ok()
        assertEquals("native.example", request.clientName)
        oauth.authorize(loopback.copy(redirectUri = "http://127.0.0.1:1/cb?x=1")).ok()

        for (refused in listOf(
            "http://localhost:51234/other", "http://127.0.0.1:51234/callback", "https://localhost:51234/callback",
            "http://127.0.0.1:1/cb", "http://user@localhost:51234/callback", "http://localhost.evil.example/callback",
        )) {
            assertTrue(oauth.authorize(loopback.copy(redirectUri = refused)).fold({ false }, { it is AuthorizeError.Refused }), refused)
        }
        assertTrue(isLoopbackRedirect("http://localhost:51234/callback"))
        assertFalse(isLoopbackRedirect(REDIRECT_URI))
    }

    @Test
    fun requestExpiresAfterTenMinutes() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val request = oauth.authorize(params).ok()
        clock.advance(10.minutes)
        oauth.pendingRequest(editor, request.id).assertError(CoreError.NotFound)
        oauth.approve(editor, request.id).assertError(CoreError.NotFound)
    }

    @Test
    fun viewerCannotAllowAndDenyIsAccessDenied() = test {
        fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        val editor = fixture.user(Role.EDITOR)

        val request = oauth.authorize(params).ok()
        assertFalse(oauth.pendingRequest(viewer, request.id).orFail().mayAllow)
        val refused = query(oauth.approve(viewer, request.id).orFail())
        assertEquals("access_denied", refused["error"])
        assertEquals("st ate", refused["state"])
        assertEquals(ISSUER, refused["iss"])
        assertFalse("code" in refused)

        val denied = query(oauth.deny(editor, oauth.authorize(params).ok().id).orFail())
        assertEquals("access_denied", denied["error"])
        oauth.listGrants(viewer).assertError(CoreError.Forbidden)
    }

    @Test
    fun codeIsBoundToClientRedirectUriResourceAndVerifier() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val grant = TokenError.Code.INVALID_GRANT

        oauth.exchangeCode(CLIENT_ID, "unknown", verifier, REDIRECT_URI, RESOURCE).assertTokenError(grant)
        oauth.exchangeCode(LOOPBACK_CLIENT_ID, code(editor), verifier, REDIRECT_URI, RESOURCE).assertTokenError(grant)
        oauth.exchangeCode(CLIENT_ID, code(editor), verifier, "$REDIRECT_URI/", RESOURCE).assertTokenError(grant)
        oauth.exchangeCode(CLIENT_ID, code(editor), verifier, REDIRECT_URI, "$ISSUER/api").assertTokenError(TokenError.Code.INVALID_TARGET)
        oauth.exchangeCode(CLIENT_ID, code(editor), "w".repeat(43), REDIRECT_URI, RESOURCE).assertTokenError(grant)
        oauth.exchangeCode(CLIENT_ID, code(editor), "short", REDIRECT_URI, RESOURCE).assertTokenError(grant)

        // A failed attempt uses the code up.
        val code = code(editor)
        oauth.exchangeCode(CLIENT_ID, code, "w".repeat(43), REDIRECT_URI, RESOURCE).assertTokenError(grant)
        oauth.exchangeCode(CLIENT_ID, code, verifier, REDIRECT_URI, RESOURCE).assertTokenError(grant)
        assertTrue(oauth.listGrants(editor).orFail().isEmpty())

        // The resource may be left out of the token request: the code already carries it.
        oauth.exchangeCode(CLIENT_ID, code(editor), verifier, REDIRECT_URI, resource = null).ok()
    }

    @Test
    fun codeExpiresAfterSixtySeconds() = test {
        fixture.admin()
        val code = code(fixture.user(Role.EDITOR))
        clock.advance(60.seconds)
        oauth.exchangeCode(CLIENT_ID, code, verifier, REDIRECT_URI, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
    }

    @Test
    fun replayedCodeRevokesTheGrantItCreated() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val code = code(editor)
        val tokens = oauth.exchangeCode(CLIENT_ID, code, verifier, REDIRECT_URI, RESOURCE).ok()

        oauth.exchangeCode(CLIENT_ID, code, verifier, REDIRECT_URI, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
        oauth.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)
        assertTrue("oauth_grant_revoked" in fixture.audit.events)
    }

    @Test
    fun accessTokenExpiresAfterOneHour() = test {
        fixture.admin()
        val tokens = tokens(fixture.user(Role.EDITOR))
        clock.advance(59.minutes)
        oauth.resolveAccessToken(tokens.accessToken).orFail()
        clock.advance(1.minutes)
        oauth.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)
    }

    @Test
    fun refreshRotatesAndHasNoAbsoluteLimit() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        var tokens = tokens(editor)

        // 29 idle days at a time, well beyond 30 days in total.
        repeat(4) {
            clock.advance(29.days)
            val refreshed = oauth.refresh(CLIENT_ID, tokens.refreshToken, RESOURCE).ok()
            assertNotEquals(tokens.refreshToken, refreshed.refreshToken)
            assertNotEquals(tokens.accessToken, refreshed.accessToken)
            oauth.resolveAccessToken(refreshed.accessToken).orFail()
            tokens = refreshed
        }
        assertEquals(1, oauth.listGrants(editor).orFail().size)

        clock.advance(30.days)
        oauth.refresh(CLIENT_ID, tokens.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
    }

    @Test
    fun refreshChecksClientAndResource() = test {
        fixture.admin()
        val tokens = tokens(fixture.user(Role.EDITOR))
        oauth.refresh(CLIENT_ID, "ikkr_unknown", RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
        oauth.refresh(LOOPBACK_CLIENT_ID, tokens.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
        oauth.refresh(CLIENT_ID, tokens.refreshToken, "$ISSUER/api").assertTokenError(TokenError.Code.INVALID_TARGET)
        // Refused requests did not use the refresh token up.
        oauth.refresh(CLIENT_ID, tokens.refreshToken, resource = null).ok()
    }

    @Test
    fun reusedRefreshTokenRevokesTheWholeGrant() = test {
        fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val first = tokens(editor)
        val second = oauth.refresh(CLIENT_ID, first.refreshToken, RESOURCE).ok()

        oauth.refresh(CLIENT_ID, first.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)

        assertTrue(fixture.audit.events.containsAll(listOf("oauth_refresh_token_reused", "oauth_grant_revoked")))
        oauth.resolveAccessToken(second.accessToken).assertError(CoreError.Unauthenticated)
        oauth.refresh(CLIENT_ID, second.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
        assertTrue(oauth.listGrants(editor).orFail().isEmpty())
    }

    @Test
    fun revokedGrantStopsItsTokens() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val other = fixture.user(Role.EDITOR, "other@example.com")
        val tokens = tokens(editor)
        val grantId = oauth.listGrants(editor).orFail().single().id

        oauth.revokeGrant(other, grantId).assertError(CoreError.NotFound)
        oauth.listGrants(editor, editor.id).assertError(CoreError.Forbidden)
        oauth.revokeGrant(editor, editor.id, grantId).assertError(CoreError.Forbidden)
        oauth.listGrants(admin, "missing").assertError(CoreError.NotFound)
        assertEquals(listOf(grantId), oauth.listGrants(admin, editor.id).orFail().map { it.id })

        oauth.revokeGrant(editor, grantId).orFail()
        oauth.revokeGrant(editor, grantId).assertError(CoreError.NotFound)
        oauth.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)
        oauth.refresh(CLIENT_ID, tokens.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)

        // An admin revokes someone's grant; "log out everywhere" revokes them all.
        tokens(editor)
        oauth.revokeGrant(admin, editor.id, oauth.listGrants(editor).orFail().single().id).orFail()
        val last = tokens(editor)
        fixture.users.logoutEverywhere(admin, editor.id).orFail()
        oauth.resolveAccessToken(last.accessToken).assertError(CoreError.Unauthenticated)
        assertTrue(oauth.listGrants(admin, editor.id).orFail().isEmpty())
    }

    @Test
    fun demotedOrDisabledUserTokensStopWorkingAndComeBack() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val tokens = tokens(editor)
        val code = code(editor)

        fixture.users.update(admin, editor.id, "Editor", Role.VIEWER, disabled = false).orFail()
        oauth.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)
        oauth.refresh(CLIENT_ID, tokens.refreshToken, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)
        oauth.exchangeCode(CLIENT_ID, code, verifier, REDIRECT_URI, RESOURCE).assertTokenError(TokenError.Code.INVALID_GRANT)

        fixture.users.update(admin, editor.id, "Editor", Role.EDITOR, disabled = true).orFail()
        oauth.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)

        fixture.users.update(admin, editor.id, "Editor", Role.EDITOR, disabled = false).orFail()
        oauth.resolveAccessToken(tokens.accessToken).orFail()
        oauth.refresh(CLIENT_ID, tokens.refreshToken, RESOURCE).ok()
    }

    @Test
    fun tokenOfAnotherResourceIsNotAccepted() = test {
        fixture.admin()
        val tokens = tokens(fixture.user(Role.EDITOR))
        val moved = OAuthService(
            fixture.store.oauth, fixture.store.users, FakeClientMetadataFetcher(), FakeSecrets(), clock, Authorizer(), fixture.audit,
            "https://other.example.com", "https://other.example.com/mcp",
        )
        moved.resolveAccessToken(tokens.accessToken).assertError(CoreError.Unauthenticated)
    }
}
