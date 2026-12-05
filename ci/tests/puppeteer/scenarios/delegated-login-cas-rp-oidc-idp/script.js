const assert = require("assert");
const crypto = require("crypto");
const jose = require("jose");
const cas = require("../../cas.js");

const CLIENT_ID = "kc_client";
const CLIENT_SECRET = "Tz6b8e11IcUR4bFubPfjzfYmbouqk3rb";
const BACKCHANNEL_LOGOUT_EVENT = "http://schemas.openid.net/event/backchannel-logout";
const LOGOUT_CALLBACK_URL = "https://localhost:8443/cas/login?client_name=Keycloak";

/**
 * pac4j accepts a back-channel logout request on the client callback URL: the delegated
 * authentication action extracts SessionKeyCredentials from the logout_token parameter and
 * DelegatedClientOidcLogoutAction ends the SSO session whose authentication carries the token's sid.
 */
async function postLogoutToken(logoutToken) {
    const body = `logout_token=${encodeURIComponent(logoutToken)}`;
    let status = 0;
    const response = await cas.doRequest(LOGOUT_CALLBACK_URL, "POST", {
        "Content-Type": "application/x-www-form-urlencoded",
        "Content-Length": Buffer.byteLength(body)
    }, 0, body, (res) => {
        status = res.statusCode;
    });
    await cas.log(`Back-channel logout request answered with status ${status}`);
    return {status, response};
}

function logoutTokenClaims(issuer, sid, overrides = {}) {
    const now = Math.floor(Date.now() / 1000);
    const claims = {
        iss: issuer,
        aud: CLIENT_ID,
        iat: now,
        exp: now + 120,
        jti: crypto.randomUUID(),
        sub: "caskeycloak",
        sid: sid,
        events: {
            [BACKCHANNEL_LOGOUT_EVENT]: {}
        },
        ...overrides
    };
    Object.keys(claims).filter((key) => claims[key] === undefined).forEach((key) => delete claims[key]);
    return claims;
}

/**
 * Without a preferred JWS algorithm, pac4j builds a logout token validator for every algorithm the
 * provider advertises; for the HMAC ones the key is the client secret (OpenID Connect Core section 10.1),
 * which is what lets the scenario sign a logout token the client must accept.
 */
async function signWithClientSecret(claims, secret = CLIENT_SECRET) {
    return new jose.SignJWT(claims)
        .setProtectedHeader({alg: "HS256"})
        .sign(new TextEncoder().encode(secret));
}

function unsignedToken(claims) {
    const encode = (value) => Buffer.from(JSON.stringify(value)).toString("base64url");
    return `${encode({alg: "none"})}.${encode(claims)}.`;
}

async function assertLogoutTokenRefused(page, description, logoutToken) {
    await cas.log(`Sending a back-channel logout token that must be refused: ${description}`);
    const {status, response} = await postLogoutToken(logoutToken);
    /**
     * OpenID Connect Back-Channel Logout 1.0 section 2.8 asks for 400 on a refused logout token.
     * CAS swallows pac4j's BadRequestAction while extracting credentials and renders the delegation
     * failure view, so the status is checked loosely here; what must hold is that the session survives.
     */
    assert([200, 400].includes(status), `Unexpected status ${status} for ${description}`);
    assert(!response.includes("id=\"logoutMessage\""), `Logout was completed for ${description}`);
    await cas.gotoLogin(page);
    await cas.assertCookie(page);
}

async function verifyLogoutTokenValidation(page, sid) {
    const discovery = JSON.parse(await cas.doRequest("http://localhost:8988/realms/cas/.well-known/openid-configuration"));
    const issuer = discovery.issuer;
    assert(discovery.backchannel_logout_supported === true);
    assert(discovery.id_token_signing_alg_values_supported.includes("HS256"));

    await assertLogoutTokenRefused(page, "unsigned token", unsignedToken(logoutTokenClaims(issuer, sid)));
    await assertLogoutTokenRefused(page, "token signed with another secret",
        await signWithClientSecret(logoutTokenClaims(issuer, sid), crypto.randomBytes(48).toString("hex")));

    const {privateKey} = await jose.generateKeyPair("RS256");
    const foreignToken = await new jose.SignJWT(logoutTokenClaims(issuer, sid))
        .setProtectedHeader({alg: "RS256", kid: crypto.randomUUID()})
        .sign(privateKey);
    await assertLogoutTokenRefused(page, "token signed with a key the provider does not publish", foreignToken);

    await assertLogoutTokenRefused(page, "token for another audience",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {aud: "another_client"})));
    await assertLogoutTokenRefused(page, "token from another issuer",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {iss: "https://evil.example.org/realms/cas"})));
    await assertLogoutTokenRefused(page, "token without events",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {events: undefined})));
    await assertLogoutTokenRefused(page, "token without the back-channel logout event",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {events: {"http://schemas.openid.net/event/other": {}}})));
    await assertLogoutTokenRefused(page, "token with a nonce",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {nonce: crypto.randomUUID()})));
    const past = Math.floor(Date.now() / 1000) - 600;
    await assertLogoutTokenRefused(page, "expired token",
        await signWithClientSecret(logoutTokenClaims(issuer, sid, {iat: past, exp: past + 60})));

    await cas.log("Sending a valid back-channel logout token");
    const {status} = await postLogoutToken(await signWithClientSecret(logoutTokenClaims(issuer, sid)));
    assert(status === 200);
    await cas.gotoLogin(page);
    await cas.assertCookie(page, false);
}

async function exerciseFlow(page, service) {
    await cas.log(`Running the flow with service ${service}`);

    await cas.keycloakLogout(page);
    await cas.gotoLogout(page);

    await cas.gotoLogin(page, service);
    await cas.assertVisibility(page, "li #Keycloak");
    await cas.click(page, "li #Keycloak");
    await cas.waitForNavigation(page);
    await cas.sleep(2000);
    await cas.screenshot(page);
    await cas.loginWith(page, "caskeycloak", "r2RlZXz6f2h5");
    await cas.sleep(2000);

    await cas.logPage(page);
    if (service !== undefined) {
        const ticket = await cas.assertTicketParameter(page);
        const json = await cas.validateTicket(service, ticket);
        const authenticationSuccess = json.serviceResponse.authenticationSuccess;
        assert(authenticationSuccess.user === "caskeycloak@example.org");
        assert(authenticationSuccess.attributes.name !== undefined);
        assert(authenticationSuccess.attributes.email !== undefined);
        assert(authenticationSuccess.attributes.department !== undefined);
        assert(authenticationSuccess.attributes.cas_role !== undefined);
        assert(authenticationSuccess.attributes.sid !== undefined);
        assert(authenticationSuccess.attributes.access_token !== undefined);
        assert(authenticationSuccess.attributes.refresh_token !== undefined);
    }

    await cas.gotoLogin(page);
    await cas.assertCookie(page);
    await cas.separator();

    await cas.log("Logging out of CAS...");
    await cas.sleep(2000);
    await cas.gotoLogout(page, service);
    await cas.sleep(2000);
    await cas.logPage(page);

    if (service !== undefined) {
        await cas.assertPageUrlStartsWith(page, service);
    }
    await cas.gotoLogin(page);
    await cas.assertCookie(page, false);

    await cas.log("Navigate back to keycloak to confirm keycloak session is destroyed");
    await cas.gotoLogin(page, service);
    await cas.click(page, "li #Keycloak");
    await cas.waitForNavigation(page);
    await cas.sleep(2000);
    await cas.loginWith(page, "caskeycloak", "r2RlZXz6f2h5");
    await cas.sleep(2000);
    if (service !== undefined) {
        const ticket = await cas.assertTicketParameter(page);
        const json = await cas.validateTicket(service, ticket);
        const authenticationSuccess = json.serviceResponse.authenticationSuccess;
        const sid = authenticationSuccess.attributes.sid[0];
        if (process.env.SCENARIO_VARIATION === "validated") {
            await verifyLogoutTokenValidation(page, sid);
            return;
        }
        /**
         * This logout token is not signed with a private key from the identity provider
         * but we have turned off the logout token validation here to demonstrate the change.
         */
        const privateKey = "enTHR15K28p0N6f404HaC9Vp1cfIBgQiHhmbgBiO7UHEnSiNJudxtDhPQNFjFQtOVSjEYu0pr5yxEeBAiO6IlA";
        const jwt = await cas.createJwt({
            "jti": "THJZGsQDP26OuwQn",
            "iss": "https://localhost:8989/realms/cas",
            "sid": sid,
            "exp": 185542587100,
            "aud": "kc_client",
            "sub": "casuser",
            "client_id": "caskeycloak",
            "events": {
                "http://schemas.openid.net/event/backchannel-logout": {}
            }
        }, privateKey, "HS512");
        const logoutUrl = `https://localhost:8443/cas/login?logout_token=${jwt}&client_name=Keycloak`;

        await cas.doPost(logoutUrl, "",
            {
                "Content-Type": "application/json"
            }, (res) => assert(res.status === 200),
            (error) => {
                throw `Operation failed: ${error}`;
            });

        await cas.gotoLogin(page);
        await cas.assertCookie(page, false);
    }
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    const har = await cas.startHar(page);
    await cas.log("Running the flow with a service...");
    await exerciseFlow(page, "https://localhost:9859/anything/cas");
    await cas.separator(3);
    await cas.log("Running the flow without a service...");
    await exerciseFlow(page);

    await cas.stopHar(har);
    await cas.closeBrowser(browser);
})();
