const cas = require("../../cas.js");
const assert = require("assert");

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
