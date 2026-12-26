
const assert = require("assert");
const cas = require("../../cas.js");
const crypto = require("crypto");

const redirectUri = "https://localhost:9859/anything/cas";
const apiResource = "https://localhost:9859/anything/api";
const reportsResource = "https://localhost:9859/anything/reports";
const clientCredentials = `Basic ${Buffer.from("client:secret").toString("base64")}`;

async function requestTokens(params, successHandler, failureHandler) {
    await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${params}`, "", {
        "Content-Type": "application/json"
    }, successHandler, failureHandler ?? ((error) => {
        throw `Token request failed: ${error}`;
    }));
}

async function verifyAudience(token, expectedAudience) {
    await cas.doGet(`https://localhost:8443/cas/oauth2.0/introspect?token=${token}`,
        (res) => {
            cas.log(res.data);
            assert(res.data.active === true);
            const audience = Array.isArray(res.data.aud) ? res.data.aud : [res.data.aud];
            assert.deepStrictEqual([...audience].sort(), [...expectedAudience].sort());
        }, (error) => {
            throw `Introspection failed: ${error}`;
        }, {
            "Authorization": clientCredentials,
            "Content-Type": "application/json"
        });
}

async function verifyRefreshWithResource(refreshToken, resource, expectedAudience) {
    let params = `client_id=client&client_secret=secret&grant_type=refresh_token&refresh_token=${refreshToken}`;
    if (resource !== undefined) {
        params += `&resource=${encodeURIComponent(resource)}`;
    }
    let accessToken = null;
    await requestTokens(params, (res) => {
        accessToken = res.data.access_token;
    });
    assert(accessToken !== null);
    await verifyAudience(accessToken, expectedAudience);
}

const revocationUrl = "https://localhost:8443/cas/oauth2.0/revoke";

async function revoke(params, headers = {}) {
    return cas.doPost(revocationUrl, params, headers,
        (res) => ({status: res.status, data: res.data}),
        (error) => {
            assert(error.response !== undefined, `No response from the revocation endpoint: ${error}`);
            return {status: error.response.status, data: error.response.data};
        });
}

async function isTokenActive(token) {
    return cas.doGet(`https://localhost:8443/cas/oauth2.0/introspect?token=${token}`,
        (res) => {
            assert.equal(res.status, 200);
            return res.data.active;
        }, (error) => {
            throw `Introspection failed: ${error}`;
        }, {
            "Authorization": clientCredentials,
            "Content-Type": "application/json"
        });
}

async function requestProfile(accessToken) {
    return cas.doPost("https://localhost:8443/cas/oauth2.0/profile", new URLSearchParams({"access_token": accessToken}), {},
        (res) => ({status: res.status, data: res.data}),
        (error) => {
            assert(error.response !== undefined, `No response from the profile endpoint: ${error}`);
            return {status: error.response.status, data: error.response.data};
        });
}

async function assertRevoked(accessToken) {
    assert.equal(await isTokenActive(accessToken), false);
    const profile = await requestProfile(accessToken);
    assert.equal(profile.status, 401);
    assert.equal(profile.data.error, "expired_accessToken");
}

async function assertNotRevoked(accessToken) {
    assert.equal(await isTokenActive(accessToken), true);
    const profile = await requestProfile(accessToken);
    assert.equal(profile.status, 200);
    assert.equal(profile.data.id, "casuser");
}

async function refreshAccessToken(refreshToken) {
    let accessToken = null;
    await requestTokens(`client_id=client&client_secret=secret&grant_type=refresh_token&refresh_token=${refreshToken}`, (res) => {
        accessToken = res.data.access_token;
    });
    assert(accessToken !== null);
    return accessToken;
}

/**
 * RFC 7009 token revocation at /oauth2.0/revoke for a confidential OAuth client: client authentication is required,
 * a client never revokes the token of another client (the answer is still 200, as for an unknown token, so that it
 * learns nothing about the token), token_type_hint is only a hint, and revoking a refresh token revokes the access
 * tokens issued with it.
 */
async function verifyTokenRevocation(accessToken, refreshToken) {
    await cas.log("A confidential client that does not authenticate cannot revoke its tokens");
    let result = await revoke({"client_id": "client", "client_secret": "wrong", "token": accessToken});
    assert.equal(result.status, 401);
    result = await revoke({"client_id": "client", "token": accessToken});
    assert.equal(result.status, 401);
    await cas.log("An unknown client cannot revoke a token");
    result = await revoke({"client_id": "unknown", "client_secret": "secret", "token": accessToken});
    assert.equal(result.status, 401);
    await assertNotRevoked(accessToken);

    await cas.log("A revocation request without a token is refused");
    result = await revoke({"client_id": "client", "client_secret": "secret"});
    assert.equal(result.status, 400);
    assert.equal(result.data.error, "invalid_request");

    await cas.log("Another confidential client, authenticated, does not revoke a token of this client");
    result = await revoke({"token": accessToken, "token_type_hint": "access_token"},
        {"Authorization": `Basic ${Buffer.from("otherclient:othersecret").toString("base64")}`});
    assert.equal(result.status, 200);
    await assertNotRevoked(accessToken);
    await cas.log("A public client, which needs no authentication, does not revoke a token of this client");
    result = await revoke({"client_id": "pkceclient", "token": refreshToken, "token_type_hint": "refresh_token"});
    assert.equal(result.status, 200);
    assert.equal(await isTokenActive(refreshToken), true);
    await assertNotRevoked(accessToken);

    await cas.log("An unknown token, or an unknown token type hint, is not an error");
    result = await revoke({"client_id": "client", "client_secret": "secret", "token": "AT-1-unknown", "token_type_hint": "unknown_type"});
    assert.equal(result.status, 200);

    await cas.log("The token type hint is only a hint: an access token sent as a refresh token is revoked");
    result = await revoke({"token": accessToken, "token_type_hint": "refresh_token"}, {"Authorization": clientCredentials});
    assert.equal(result.status, 200);
    await assertRevoked(accessToken);
    await cas.log("Revoking an access token leaves the refresh token it was issued with");
    assert.equal(await isTokenActive(refreshToken), true);
    const refreshedAccessToken = await refreshAccessToken(refreshToken);
    await assertNotRevoked(refreshedAccessToken);
    await cas.log("Revoking the same token again answers 200");
    result = await revoke({"client_id": "client", "client_secret": "secret", "token": accessToken});
    assert.equal(result.status, 200);

    await cas.log("Revoking the refresh token revokes the access tokens issued with it");
    result = await revoke({"client_id": "client", "client_secret": "secret", "token": refreshToken, "token_type_hint": "refresh_token"});
    assert.equal(result.status, 200);
    assert.equal(await isTokenActive(refreshToken), false);
    await assertRevoked(refreshedAccessToken);
    await requestTokens(`client_id=client&client_secret=secret&grant_type=refresh_token&refresh_token=${refreshToken}`,
        (res) => {
            throw `A revoked refresh token should not be redeemed: ${JSON.stringify(res.data)}`;
        }, (error) => {
            assert.equal(error.response.status, 400);
            assert.equal(error.response.data.error, "invalid_grant");
        });
}

async function requestPkceCode(page, codeChallenge, codeChallengeMethod) {
    const pkceRedirectUri = "https://localhost:9859/anything/pkce";
    const url = "https://localhost:8443/cas/oauth2.0/authorize?client_id=pkceclient&scope=read&state=P4kc3"
        + `&response_type=code&redirect_uri=${pkceRedirectUri}`
        + `&code_challenge=${codeChallenge}&code_challenge_method=${codeChallengeMethod}`;
    await cas.goto(page, url);
    await cas.sleep(1000);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page);
        await cas.sleep(1000);
    }
    await cas.assertPageUrlStartsWith(page, pkceRedirectUri);
    return cas.assertParameter(page, "code");
}

async function redeemPkceCode(code, codeVerifier, expectedStatus) {
    let params = `client_id=pkceclient&grant_type=authorization_code&redirect_uri=https://localhost:9859/anything/pkce&code=${code}`;
    if (codeVerifier !== undefined) {
        params += `&code_verifier=${codeVerifier}`;
    }
    await requestTokens(params, (res) => {
        assert(expectedStatus === 200, `PKCE token request should have failed but produced: ${JSON.stringify(res.data)}`);
        assert(res.data.access_token !== undefined);
    }, (error) => {
        assert(error.response !== undefined, `No response: ${error}`);
        cas.log(`Status: ${error.response.status}`);
        assert(error.response.status === expectedStatus);
    });
}

async function verifyProofKeyCodeExchange(page) {
    await cas.log("A public client asking for a code with the plain method, or without PKCE, is refused with invalid_request");
    const pkceRedirectUri = "https://localhost:9859/anything/pkce";
    const plainVerifier = crypto.randomBytes(32).toString("base64url");
    for (const pkce of [`&code_challenge=${plainVerifier}&code_challenge_method=plain`, ""]) {
        await cas.goto(page, "https://localhost:8443/cas/oauth2.0/authorize?client_id=pkceclient&scope=read&state=P4kc3"
            + `&response_type=code&redirect_uri=${pkceRedirectUri}${pkce}`);
        await cas.sleep(1000);
        await cas.assertPageUrlStartsWith(page, pkceRedirectUri);
        assert(await cas.assertParameter(page, "error") === "invalid_request");
    }
    await cas.separator();

    await cas.log("PKCE with the S256 method on the OAuth endpoints, for a public client");
    const s256Verifier = crypto.randomBytes(32).toString("base64url");
    const s256Challenge = crypto.createHash("sha256").update(s256Verifier).digest("base64url");
    const s256Code = await requestPkceCode(page, s256Challenge, "S256");
    await cas.log("A code issued with a challenge is not redeemed without a verifier");
    await redeemPkceCode(s256Code, undefined, 401);
    await cas.log("A code issued with a challenge is not redeemed with a verifier that does not match it");
    await redeemPkceCode(s256Code, crypto.randomBytes(32).toString("base64url"), 400);
    await cas.log("The challenge itself is not accepted as the verifier of an S256 challenge");
    await redeemPkceCode(s256Code, s256Challenge, 400);
    await redeemPkceCode(s256Code, s256Verifier, 200);
    await cas.log("A redeemed code is not redeemed again, even with its verifier");
    await redeemPkceCode(s256Code, s256Verifier, 401);
}

/**
 * Asks the confidential client for a code in the browser, giving consent when it is asked for, and redeems it: the
 * access token is issued for the person the code was issued to, whose id the profile endpoint answers.
 *
 * @param page the page
 * @param username who signs in when the login form shows
 * @returns the id the profile endpoint answers for the access token
 */
async function authorizeAndRedeem(page, username = "casuser") {
    const authorizeUrl = `https://localhost:8443/cas/oauth2.0/authorize?client_id=client&scope=read&state=b0und&response_type=code&redirect_uri=${redirectUri}`;
    await cas.goto(page, authorizeUrl);
    await cas.sleep(1000);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page, username);
        await cas.sleep(1000);
    }
    if (await cas.isVisible(page, "#allow")) {
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
        await cas.sleep(1000);
    }
    await cas.logPage(page);
    await cas.assertPageUrlStartsWith(page, redirectUri);
    const code = await cas.assertParameter(page, "code");
    let accessToken = null;
    await requestTokens(`client_id=client&client_secret=secret&grant_type=authorization_code&redirect_uri=${redirectUri}&code=${code}`, (res) => {
        accessToken = res.data.access_token;
    });
    assert(accessToken !== null);
    const profile = await requestProfile(accessToken);
    assert.equal(profile.status, 200);
    await cas.log(`Profile of the access token: ${JSON.stringify(profile.data)}`);
    return profile.data.id;
}

/**
 * The profile the login handshake keeps in the session is used only with the single sign-on session it was established
 * with: once the ticket-granting cookie is gone and another person signs in, the same HTTP session gets a code for that
 * person, never for the one who signed in before.
 *
 * @param page the page
 */
async function verifyProfileIsBoundToItsSession(page) {
    await cas.gotoLogout(page);
    assert.equal(await authorizeAndRedeem(page, "casuser"), "casuser");
    const sessionCookie = (await page.cookies("https://localhost:8443/cas/")).find((cookie) => cookie.name === "JSESSIONID");
    assert(sessionCookie !== undefined, "The login handshake must keep its profile in the HTTP session");

    await cas.log("Removing only the ticket-granting cookie, keeping the HTTP session, and signing in as someone else");
    await page.deleteCookie({name: "TGC", url: "https://localhost:8443/cas/"});
    await cas.gotoLogin(page);
    await cas.loginWith(page, "jdoe");
    await cas.assertCookie(page);
    const keptSession = (await page.cookies("https://localhost:8443/cas/")).find((cookie) => cookie.name === "JSESSIONID");
    assert(keptSession !== undefined && keptSession.value === sessionCookie.value, "The HTTP session must be the same");

    await cas.log("The profile kept for casuser is not used with the session of jdoe");
    assert.equal(await authorizeAndRedeem(page, "jdoe"), "jdoe");
    await cas.gotoLogout(page);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const scopes = encodeURIComponent("read write profile email");
    const parameters = `client_id=client&scope=${scopes}&state=9qa3&response_type=code&redirect_uri=${redirectUri}`;

    await cas.log("A resource the client is not allowed to request is refused");
    await cas.goto(page, `https://localhost:8443/cas/oauth2.0/authorize?${parameters}&resource=${encodeURIComponent("https://unknown.example.org/")}`);
    await cas.sleep(1000);
    assert(await cas.assertParameter(page, "error") === "invalid_target");
    await cas.separator();

    await cas.log("Every client may request the CAS MCP server endpoint, allowed by default for all clients");
    await cas.goto(page, `https://localhost:8443/cas/oauth2.0/authorize?${parameters}&resource=${encodeURIComponent("https://localhost:8443/cas/mcp")}`);
    await cas.sleep(1000);
    assert(new URL(await page.url()).searchParams.get("error") === null);
    await cas.separator();

    const resources = `&resource=${encodeURIComponent(apiResource)}&resource=${encodeURIComponent(reportsResource)}`;
    const url = `https://localhost:8443/cas/oauth2.0/authorize?${parameters}${resources}`;

    await cas.goto(page, url);
    await cas.logPage(page);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(1000);
    await cas.assertVisibility(page, "#resources");

    await cas.log("Denying consent answers the client with access_denied and the state of the request, without a code");
    await cas.click(page, "#cancel");
    await cas.sleep(2000);
    await cas.assertPageUrlStartsWith(page, redirectUri);
    assert(await cas.assertParameter(page, "error") === "access_denied");
    assert(await cas.assertParameter(page, "state") === "9qa3");
    assert(new URL(page.url()).searchParams.get("code") === null);
    await cas.separator();

    await cas.log("A denied request asks for consent again");
    await cas.goto(page, url);
    await cas.sleep(1000);
    await cas.assertVisibility(page, "#resources");
    await cas.assertInnerTextContains(page, "#resources", apiResource);
    await cas.assertInnerTextContains(page, "#resources", reportsResource);
    await cas.click(page, "#allow");
    await cas.waitForNavigation(page);
    await cas.sleep(2000);
    const code = await cas.assertParameter(page, "code");
    await cas.log(`OAuth code ${code}`);

    let accessTokenParams = "client_id=client&";
    accessTokenParams += "client_secret=secret&";
    accessTokenParams += "grant_type=authorization_code&";
    accessTokenParams += `redirect_uri=${redirectUri}`;

    await cas.log("A code issued without a challenge is not redeemed with a code verifier");
    await requestTokens(`${accessTokenParams}&code=${code}&code_verifier=${crypto.randomBytes(32).toString("base64url")}`,
        (res) => {
            throw `Token request should have failed: ${res.data}`;
        }, (error) => {
            assert(error.response.status === 400);
            assert(error.response.data.error === "invalid_grant");
        });

    await cas.log("The token request may not name a resource the code was not granted for");
    await requestTokens(`${accessTokenParams}&code=${code}&resource=${encodeURIComponent("https://localhost:9859/anything/other")}`,
        (res) => {
            throw `Token request should have failed: ${res.data}`;
        }, (error) => {
            assert(error.response.status === 400);
            assert(error.response.data.error === "invalid_target");
        });

    await cas.log("The access token is narrowed to the resource named by the token request");
    let accessToken = null;
    let refreshToken = null;
    await requestTokens(`${accessTokenParams}&code=${code}&resource=${encodeURIComponent(apiResource)}`, (res) => {
        cas.log(res.data);
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token !== undefined);
        assert(res.data.scope !== undefined);

        assert(res.data.scope.includes("read"));
        assert(res.data.scope.includes("write"));
        assert(res.data.scope.includes("profile"));
        assert(res.data.scope.includes("email"));

        accessToken = res.data.access_token;
        refreshToken = res.data.refresh_token;
    });

    assert(accessToken !== null);
    await verifyAudience(accessToken, ["client", apiResource]);

    await cas.log("The refresh token keeps every resource of the grant");
    await verifyRefreshWithResource(refreshToken, reportsResource, ["client", reportsResource]);
    await verifyRefreshWithResource(refreshToken, undefined, ["client", apiResource, reportsResource]);
    await requestTokens(`client_id=client&client_secret=secret&grant_type=refresh_token&refresh_token=${refreshToken}&resource=${encodeURIComponent("https://unknown.example.org/")}`,
        (res) => {
            throw `Refresh request should have failed: ${res.data}`;
        }, (error) => {
            assert(error.response.status === 400);
            assert(error.response.data.error === "invalid_target");
        });

    const params = new URLSearchParams();
    params.append("access_token", accessToken);
    
    await cas.doPost("https://localhost:8443/cas/oauth2.0/profile", params, {},
        (res) => {
            const result = res.data;
            assert(result.id === "casuser");
            assert(result.client_id === "client");
            assert(result.service === redirectUri);
            assert(result.attributes.oauthClientId === "client");
            assert(result.attributes.organization === "apereo");
            assert(result.attributes.email === "casuser@apereo.org");
            assert(result.attributes.username === "casuser");
        }, (error) => {
            throw error;
        });

    await cas.separator();
    await verifyTokenRevocation(accessToken, refreshToken);
    await cas.separator();
    await verifyProofKeyCodeExchange(page);
    await cas.separator();
    await verifyProfileIsBoundToItsSession(page);

    await cas.closeBrowser(browser);
})();
