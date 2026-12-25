const cas = require("../../cas.js");
const assert = require("assert");
const crypto = require("crypto");
const http = require("http");

function sortedScopes(scope) {
    return `${scope ?? ""}`.split(" ").filter((value) => value.length > 0).sort().join(" ");
}

async function saveService(definition) {
    const body = JSON.stringify(definition, undefined, 2);
    const result = await cas.doRequest("https://localhost:8443/cas/actuator/registeredServices", "POST",
        {
            "Accept": "application/json",
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 200, body);
    const saved = JSON.parse(result.toString());
    await cas.log(saved);
    return saved;
}

function serviceProperty(value) {
    return {
        "@class": "org.apereo.cas.services.DefaultRegisteredServiceProperty",
        "values": ["java.util.HashSet", [value]]
    };
}

(async () => {
    await cas.doDelete("https://localhost:8443/cas/actuator/registeredServices", 200);
    const jwkPayload = await cas.createJwk();
    try {
        const service = {
            "application_type": "web",
            "default_acr_values": ["mfa-duo", "mfa-gauth"],
            "grant_types": ["authorization_code", "client_credentials"],
            "redirect_uris": ["https://apereo.github.io", "https://github.com/apereo/cas", "https://localhost:9859/anything/cas"],
            "client_name": "My Example",
            "client_name#ja-Japan-JP": "Japanese",
            "logo_uri": "https://apereo.github.io/logo.png",
            "policy_uri": "https://github.com/apereo/cas",
            "tos_uri": "https://client.example.org/tos",
            "subject_type": "public",
            "token_endpoint_auth_method": "client_secret_basic",
            "jwks": jwkPayload.jwks,
            "id_token_signed_response_alg": "RS256",
            "id_token_encrypted_response_alg": "RSA-OAEP-256",
            "id_token_encrypted_response_enc": "A128CBC-HS256",
            "userinfo_encrypted_response_alg": "RSA-OAEP-256",
            "userinfo_encrypted_response_enc": "A128CBC-HS256",
            "contacts": ["sample@example.org", "user@example.org"]
        };

        await cas.log("Pairwise subjects for redirect URIs on several hosts need a sector identifier URI");
        const pairwise = JSON.stringify({...service, "subject_type": "pairwise"}, undefined, 2);
        await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
            {
                "Content-Length": pairwise.length,
                "Content-Type": "application/json"
            }, 400, pairwise);

        const body = JSON.stringify(service, undefined, 2);
        await cas.log(`Sending ${body}`);
        const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
            {
                "Content-Length": body.length,
                "Content-Type": "application/json"
            }, 201, body);
        assert(result !== null);
        const entity = JSON.parse(result.toString());
        await cas.log(entity);
        assert(entity.client_id !== undefined);
        assert(entity.client_secret !== undefined);
        assert(entity.registration_access_token !== undefined);
        assert(entity.registration_client_uri !== undefined);
        assert(entity.contacts.length === 2);

        await cas.log("Fetching client configuration...");
        await cas.separator();

        await cas.doGet(entity.registration_client_uri,
            (res) => {
                cas.log(`Registered entity: ${JSON.stringify(res.data)}`);
                assert(res.data.client_secret_expires_at > 0);
                assert(res.data.client_name === "My Example");
                assert(res.data.client_id === entity.client_id);
                assert(res.data.client_secret === entity.client_secret);
                assert(res.status === 200);
            }, (error) => {
                throw error;
            },
            {
                "Authorization": `Bearer ${entity.registration_access_token}`
            });

        await cas.sleep(4000);
        await cas.log("Using expired client secret...");
        const params = "grant_type=client_credentials&scope=openid";
        const urlOidc = `https://localhost:8443/cas/oidc/token?${params}`;
        await cas.log(`Calling ${urlOidc}`);

        await cas.doPost(urlOidc, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa(`${entity.client_id}:${entity.client_secret}`)}`
        }, async () => {
            throw "Operation must fail; client secret must be expired by now";
        }, (error) => {
            assert(error.status === 401);
        });

        await cas.sleep(2000);
        await cas.log("Request client configuration again to renew client secret...");
        await cas.doGet(entity.registration_client_uri,
            (res) => {
                cas.log(`Registered entity: ${JSON.stringify(res.data)}`);
                assert(res.data.client_secret_expires_at > 0);
                assert(res.status === 200);

                cas.log("Using new client secret to perform operations...");
                cas.doPost(urlOidc, "", {
                    "Content-Type": "application/json",
                    "Authorization": `Basic ${btoa(`${res.data.client_id}:${res.data.client_secret}`)}`
                }, async (result) => {
                    await cas.log(result.data);
                    assert(result.data.access_token !== null);
                }, (error) => {
                    throw error;
                });
            }, (error) => {
                throw error;
            },
            {
                "Authorization": `Bearer ${entity.registration_access_token}`
            });

        await verifyPublicClient();
        await verifyClientChosenValuesShownAsText();
        await verifyLoopbackRedirectOnAnyPort();
        await verifyGlobalApprovalPromptBypass();
    } finally {
        await cas.doDelete("https://localhost:8443/cas/actuator/registeredServices", 200);
    }
})();

async function verifyPublicClient() {
    await cas.separator();
    await cas.log("A public client registers without a client secret, exchanges its code with PKCE alone and rotates its refresh token");
    const redirectUrl = "https://localhost:9859/anything/public";
    const body = JSON.stringify({
        "application_type": "web",
        "client_name": "Public Client",
        "redirect_uris": [redirectUrl],
        "grant_types": ["authorization_code", "refresh_token"],
        "response_types": ["code"],
        "scope": "openid profile offline_access client_registration_scope",
        "token_endpoint_auth_method": "none"
    }, undefined, 2);
    const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 201, body);
    const client = JSON.parse(result.toString());
    await cas.log(client);
    assert(client.client_secret === undefined, "A public client must not receive a client secret");
    assert(client.token_endpoint_auth_method === "none");
    assert(client.scope === "offline_access openid profile", `Unexpected registered scopes ${client.scope}`);

    const codeChallenge = "cwr1RXW4wcqyi0Eq9h1tD2tliFRYf36HMqG0lumwCtE";
    const codeVerifier = "zkuyfY0CcG1yuVojREYwtbnpjOsOleD.OWkBpNVTHKyABMJ0ly_ZKTeOi."
        + "STPvshXsHyShcyAzm6z4ThKr2Y91RKFLvmOkJEiBhaSzIp~YHH3wkrzlB6m~y8h~td_pPg";
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        const url = `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${client.client_id}&scope=openid%20offline_access%20client_registration_scope`
            + `&redirect_uri=${redirectUrl}&code_challenge=${codeChallenge}&code_challenge_method=S256&state=1735fd6c43c14`;
        await cas.goto(page, url);
        await cas.loginWith(page);
        await cas.sleep(1000);
        await cas.assertVisibility(page, "#dynamic");
        await cas.assertVisibility(page, "#dynamicName");
        await cas.assertInnerText(page, "#dynamicRedirectHost", "localhost");
        await cas.assertVisibility(page, "#dynamicLoopbackRedirect");
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
        const code = await cas.assertParameter(page, "code");
        const tokenUrl = `https://localhost:8443/cas/oidc/token?grant_type=authorization_code&client_id=${client.client_id}`
            + `&redirect_uri=${redirectUrl}&code=${code}&code_verifier=${codeVerifier}`;
        const headers = {"Content-Type": "application/x-www-form-urlencoded"};
        let refreshToken = undefined;
        await cas.doPost(tokenUrl, "", headers, async (res) => {
            await cas.log(res.data);
            assert(res.data.access_token !== undefined);
            assert(res.data.refresh_token !== undefined, "A public client that registers the refresh_token grant must receive a refresh token");
            assert(res.data.id_token !== undefined);
            assert(!`${res.data.scope}`.includes("client_registration_scope"), "A registered client must not obtain the client registration scope");
            refreshToken = res.data.refresh_token;
        }, (error) => {
            throw `A public client must obtain an access token with PKCE alone: ${error}`;
        });

        const refreshUrl = `https://localhost:8443/cas/oidc/token?grant_type=refresh_token&client_id=${client.client_id}`;
        await cas.doPost(`${refreshUrl}&refresh_token=${refreshToken}`, "", headers, async (res) => {
            await cas.log(res.data);
            assert(res.data.access_token !== undefined);
            assert(res.data.refresh_token !== undefined && res.data.refresh_token !== refreshToken,
                "A public client must receive a new refresh token on every refresh");
        }, (error) => {
            throw `A public client must refresh its tokens without a client secret: ${error}`;
        });
        const reusedStatus = await cas.doPost(`${refreshUrl}&refresh_token=${refreshToken}`, "", headers,
            (res) => res.status, (error) => error.response?.status);
        assert(reusedStatus >= 400, `A rotated refresh token must not be accepted again, but got ${reusedStatus}`);
    } finally {
        await cas.closeBrowser(browser);
    }
}

/**
 * A dynamically registered client chooses its own name and links: the consent page shows the name as text, and links
 * that are not web URLs are refused at registration.
 */
async function verifyClientChosenValuesShownAsText() {
    await cas.separator();
    await cas.log("A client name with markup is shown as text on the consent page");
    const redirectUrl = "https://localhost:9859/anything/markup";
    const registration = {
        "application_type": "web",
        "client_name": "Markup <img id=\"injected\" src=\"x\" onerror=\"window.injected=true\">",
        "redirect_uris": [redirectUrl],
        "policy_uri": "https://localhost:9859/anything/policy",
        "tos_uri": "https://localhost:9859/anything/tos",
        "grant_types": ["authorization_code"],
        "response_types": ["code"],
        "scope": "openid profile"
    };
    for (const link of ["policy_uri", "tos_uri"]) {
        const refused = JSON.stringify({...registration, [link]: "javascript://localhost/%0Awindow.injected=true"});
        await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
            {
                "Content-Length": refused.length,
                "Content-Type": "application/json"
            }, 400, refused);
    }
    const body = JSON.stringify(registration);
    const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 201, body);
    const client = JSON.parse(result.toString());
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.goto(page, `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${client.client_id}`
            + `&scope=openid%20profile&redirect_uri=${redirectUrl}&state=8a3e1b`);
        await cas.loginWith(page);
        await cas.sleep(1000);
        await cas.assertVisibility(page, "#informationUrl");
        await cas.assertVisibility(page, "#privacyUrl");
        assert(await page.$("#injected") === null, "The client name must not be rendered as markup");
        assert(await page.evaluate(() => window.injected) === undefined, "No script of the client may run");
        const linkText = await page.$eval("#informationUrl", (element) => element.textContent);
        assert(linkText.includes("<img"), `The client name must be shown as text, but was ${linkText}`);
    } finally {
        await cas.closeBrowser(browser);
    }
}

/**
 * A local HTTP server on a port the operating system picks, as a native application listens for its redirect
 * (RFC 8252, section 7.3); it records every request it receives.
 */
async function startLoopbackServer() {
    const requests = [];
    const server = http.createServer((req, res) => {
        const url = new URL(req.url, `http://${req.headers.host}`);
        if (url.pathname !== "/favicon.ico") {
            requests.push(url);
        }
        res.writeHead(200, {"Content-Type": "text/plain", "Connection": "close"});
        res.end("Loopback redirect received");
    });
    await new Promise((resolve, reject) => {
        server.once("error", reject);
        server.listen(0, "127.0.0.1", resolve);
    });
    const port = server.address().port;
    await cas.log(`Loopback redirect server listens on port ${port}`);
    return {server, requests, port};
}

async function stopLoopbackServer(loopback) {
    loopback.server.closeAllConnections();
    await new Promise((resolve) => loopback.server.close(() => resolve()));
}

async function waitForLoopbackRequest(loopback, count) {
    for (let attempt = 0; attempt < 20 && loopback.requests.length < count; attempt++) {
        await cas.sleep(500);
    }
    assert(loopback.requests.length >= count, `The loopback server received ${loopback.requests.length} request(s), expected ${count}`);
    const received = loopback.requests[count - 1];
    await cas.log(`Loopback server received ${received}`);
    assert.equal(received.pathname, "/callback");
    return received;
}

async function registerLoopbackClient(registeredRedirectUri) {
    const body = JSON.stringify({
        "application_type": "native",
        "client_name": "Loopback Client",
        "redirect_uris": [registeredRedirectUri],
        "grant_types": ["authorization_code"],
        "response_types": ["code"],
        "scope": "openid profile",
        "token_endpoint_auth_method": "none"
    }, undefined, 2);
    const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 201, body);
    const client = JSON.parse(result.toString());
    await cas.log(client);
    assert(client.client_secret === undefined, "A public client must not receive a client secret");
    assert.deepStrictEqual(client.redirect_uris, [registeredRedirectUri]);
    return client;
}

function newProofKey() {
    const verifier = crypto.randomBytes(48).toString("base64url");
    return {
        verifier,
        challenge: crypto.createHash("sha256").update(verifier).digest("base64url")
    };
}

function loopbackAuthorizeUrl(client, redirectUri, state, proofKey, extraParameters = "") {
    return `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${client.client_id}`
        + `&scope=openid%20profile&redirect_uri=${encodeURIComponent(redirectUri)}&state=${state}`
        + `&code_challenge=${proofKey.challenge}&code_challenge_method=S256${extraParameters}`;
}

async function exchangeLoopbackCode(clientId, redirectUri, code, codeVerifier) {
    const parameters = new URLSearchParams({
        grant_type: "authorization_code",
        client_id: clientId,
        redirect_uri: redirectUri,
        code,
        code_verifier: codeVerifier
    });
    return cas.doPost("https://localhost:8443/cas/oidc/token", parameters,
        {"Content-Type": "application/x-www-form-urlencoded"}, (res) => res, (error) => {
            if (error.response === undefined) {
                throw error;
            }
            return error.response;
        });
}

/**
 * A redirect URI that only shares the loopback host and port with the registered one is not the client's: the port is
 * the only part of a loopback redirect URI that may differ. CAS refuses the request with its 401 error page, before any
 * login, and nothing reaches the loopback server.
 */
async function verifyLoopbackRedirectOnAnotherPathIsRefused(page, loopback, client) {
    const received = loopback.requests.length;
    const redirectUri = `http://127.0.0.1:${loopback.port}/other`;
    const response = await cas.goto(page, loopbackAuthorizeUrl(client, redirectUri, await cas.randomWord(12, false), newProofKey()));
    await cas.sleep(1000);
    assert(response !== null, "The authorization request was not answered");
    assert.equal(response.status(), 401);
    await cas.assertPageUrlStartsWith(page, "https://localhost:8443/cas/oidc/authorize");
    assert.equal(loopback.requests.length, received, "Nothing may reach the loopback server for a redirect URI on another path");
}

/**
 * Without a single sign-on session, prompt=none is answered with login_required at the redirect URI of the request,
 * which for a loopback redirect URI is on the port the application listens on, not on the registered one.
 */
async function verifyLoopbackPromptNoneWithoutSession(page, loopback, client, redirectUri) {
    const received = loopback.requests.length;
    const state = await cas.randomWord(12, false);
    await cas.goto(page, loopbackAuthorizeUrl(client, redirectUri, state, newProofKey(), "&prompt=none"));
    const answer = await waitForLoopbackRequest(loopback, received + 1);
    assert.equal(answer.searchParams.get("error"), "login_required");
    assert.equal(answer.searchParams.get("state"), state);
    assert.equal(answer.searchParams.get("code"), null);
    await cas.assertPageUrlStartsWith(page, `${redirectUri}?`);
}

/**
 * A native client registers http://127.0.0.1/callback and receives its code on whatever port it listens on
 * (RFC 8252, section 7.3; OAuth 2.1, section 8.4.2). The code is bound to the redirect URI of the authorization request,
 * port included: the token request must name that same URI (RFC 6749, section 4.1.3), so the registered URI or the same
 * URI on another port is invalid_grant, and the code is still good for the right one.
 */
async function verifyLoopbackRedirectOnAnyPort() {
    await cas.separator();
    await cas.log("A native client registers a loopback redirect URI without a port and receives its code on any port");
    const registeredRedirectUri = "http://127.0.0.1/callback";
    const client = await registerLoopbackClient(registeredRedirectUri);
    const loopback = await startLoopbackServer();
    const redirectUri = `http://127.0.0.1:${loopback.port}/callback`;
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.gotoLogout(page);

        await verifyLoopbackRedirectOnAnotherPathIsRefused(page, loopback, client);
        await verifyLoopbackPromptNoneWithoutSession(page, loopback, client, redirectUri);

        const proofKey = newProofKey();
        const state = await cas.randomWord(12, false);
        const received = loopback.requests.length;
        await cas.goto(page, loopbackAuthorizeUrl(client, redirectUri, state, proofKey));
        await cas.loginWith(page);
        await cas.sleep(1000);
        await cas.assertVisibility(page, "#dynamic");
        await cas.assertInnerText(page, "#dynamicRedirectHost", "127.0.0.1");
        await cas.assertVisibility(page, "#dynamicLoopbackRedirect");
        await cas.click(page, "#allow");
        const callback = await waitForLoopbackRequest(loopback, received + 1);
        assert.equal(callback.searchParams.get("state"), state);
        const code = callback.searchParams.get("code");
        assert(code !== null && code.length > 0, "The authorization code did not reach the loopback server");

        const otherPort = loopback.port === 65535 ? loopback.port - 1 : loopback.port + 1;
        for (const refusedRedirectUri of [`http://127.0.0.1:${otherPort}/callback`, registeredRedirectUri]) {
            await cas.log(`Exchanging the code with redirect URI ${refusedRedirectUri} is refused`);
            const refused = await exchangeLoopbackCode(client.client_id, refusedRedirectUri, code, proofKey.verifier);
            assert.equal(refused.status, 400);
            assert.equal(refused.data.error, "invalid_grant");
        }

        await cas.log(`Exchanging the code with redirect URI ${redirectUri} succeeds`);
        const accepted = await exchangeLoopbackCode(client.client_id, redirectUri, code, proofKey.verifier);
        assert.equal(accepted.status, 200);
        assert(accepted.data.access_token !== undefined);
        assert(accepted.data.id_token !== undefined);
        const idToken = await cas.decodeJwt(accepted.data.id_token);
        assert.equal(idToken.aud, client.client_id);
    } finally {
        await cas.closeBrowser(browser);
        await stopLoopbackServer(loopback);
    }
}

/**
 * Applications defined by an administrator skip consent when it is bypassed for all applications, while clients that
 * registered themselves, including one registered by an earlier version, still ask for it. Without a service registry
 * of its own, CAS keeps applications in memory and does not reload them on a schedule, so the earlier registration is
 * loaded again by listing the applications, as a scheduled reload of a persistent registry would.
 */
async function verifyGlobalApprovalPromptBypass() {
    await cas.separator();
    await cas.log("The approval prompt is bypassed for all applications, which covers applications defined by an administrator only");
    await saveService({
        "@class": "org.apereo.cas.services.OidcRegisteredService",
        "clientId": "static-client",
        "clientSecret": "secret",
        "serviceId": "^https://localhost:9859/anything/static",
        "name": "Static Client",
        "scopes": ["java.util.HashSet", ["openid", "profile"]],
        "supportedGrantTypes": ["java.util.HashSet", ["authorization_code"]],
        "supportedResponseTypes": ["java.util.HashSet", ["code"]]
    });

    await cas.log("A client registered dynamically by an earlier version, with settings CAS no longer gives such clients");
    const legacyClientId = "legacy-registered-client";
    await saveService({
        "@class": "org.apereo.cas.services.OidcRegisteredService",
        "clientId": legacyClientId,
        "clientSecret": "secret",
        "serviceId": "^https://localhost:9859/anything/legacy",
        "name": "Legacy Registered Client",
        "scopes": ["java.util.HashSet", ["openid", "profile", "offline_access", "client_registration_scope", "client_configuration_scope"]],
        "supportedGrantTypes": ["java.util.HashSet", ["authorization_code", "client_credentials"]],
        "supportedResponseTypes": ["java.util.HashSet", ["code"]],
        "generateRefreshToken": true,
        "properties": {
            "@class": "java.util.HashMap",
            "oidcDynamicClientRegistration": serviceProperty("true"),
            "oidcDynamicClientRegistrationDate": serviceProperty("2025-01-15T10:00:00")
        }
    });

    await cas.log("Once CAS loads it again, it loses the registration scopes, offline_access and refresh tokens it has no refresh_token grant for");
    const scope = "openid profile offline_access client_registration_scope client_configuration_scope";
    const tokenUrl = `https://localhost:8443/cas/oidc/token?grant_type=client_credentials&scope=${encodeURIComponent(scope)}`;
    let reconciled = undefined;
    for (let attempt = 1; attempt <= 30 && reconciled === undefined; attempt++) {
        await cas.doRequest("https://localhost:8443/cas/actuator/registeredServices", "GET", {"Accept": "application/json"}, 200);
        const data = await cas.doPost(tokenUrl, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa(`${legacyClientId}:secret`)}`
        }, (res) => res.data, (error) => {
            throw `The earlier registered client must obtain an access token: ${error}`;
        });
        if (sortedScopes(data.scope) === "openid profile") {
            reconciled = data;
        } else {
            await cas.log(`Attempt ${attempt}: the client is not loaded again yet and was given ${data.scope}`);
            await cas.sleep(2000);
        }
    }
    assert(reconciled !== undefined, "An earlier registered client must lose the registration scopes and offline_access once loaded again");
    assert(reconciled.refresh_token === undefined, "An earlier registered client without the refresh_token grant must not receive a refresh token");

    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.log("An application defined by an administrator skips consent");
        await cas.goto(page, "https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=static-client&scope=openid%20profile"
            + "&redirect_uri=https://localhost:9859/anything/static&state=8ff2b3a1c2d34");
        await cas.loginWith(page);
        await cas.sleep(2000);
        await cas.assertPageUrlStartsWith(page, "https://localhost:9859/anything/static");
        await cas.assertParameter(page, "code");

        await cas.log("A dynamically registered client, here one registered by an earlier version, still asks for consent");
        await cas.goto(page, `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${legacyClientId}&scope=openid%20profile`
            + "&redirect_uri=https://localhost:9859/anything/legacy&state=5ae0d6f7b8c94");
        await cas.sleep(2000);
        await cas.assertVisibility(page, "#dynamic");
        await cas.assertInnerText(page, "#dynamicRedirectHost", "localhost");
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
        await cas.assertPageUrlStartsWith(page, "https://localhost:9859/anything/legacy");
        await cas.assertParameter(page, "code");
    } finally {
        await cas.closeBrowser(browser);
    }
}
