const cas = require("../../cas.js");
const assert = require("assert");

function sortedScopes(scope) {
    return `${scope ?? ""}`.split(" ").filter((value) => value.length > 0).sort().join(" ");
}

async function registerClient(initialAccessToken, metadata, status = 201) {
    const body = JSON.stringify({
        "application_type": "web",
        "token_endpoint_auth_method": "client_secret_basic",
        "grant_types": ["client_credentials"],
        ...metadata
    }, undefined, 2);
    await cas.log(`Sending ${body}`);
    const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Authorization": `Bearer ${initialAccessToken}`,
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, status, body);
    const entity = JSON.parse(result.toString());
    await cas.log(entity);
    return entity;
}

async function requestClientCredentialsToken(client, scope) {
    const url = `https://localhost:8443/cas/oidc/token?grant_type=client_credentials&scope=${encodeURIComponent(scope)}`;
    return cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(`${client.client_id}:${client.client_secret}`)}`
    }, (res) => {
        assert(res.data.access_token !== undefined);
        return res.data;
    }, (error) => {
        throw `Client ${client.client_id} must obtain an access token: ${error}`;
    });
}

async function verifyRegisteredScopes(initialAccessToken) {
    await cas.separator();
    await cas.log("A client that asks for scopes is registered with those scopes only, never the scopes of the token that registered it");
    const scoped = await registerClient(initialAccessToken, {
        "client_name": "Scoped Client",
        "redirect_uris": ["https://apereo.github.io/scoped"],
        "scope": "openid profile"
    });
    assert.equal(sortedScopes(scoped.scope), "openid profile");
    await cas.doGet(scoped.registration_client_uri, (res) => {
        assert.equal(res.status, 200);
        assert.equal(sortedScopes(res.data.scope), "openid profile");
    }, (error) => {
        throw `Client configuration must be readable with the registration access token: ${error}`;
    }, {
        "Authorization": `Bearer ${scoped.registration_access_token}`
    });

    await cas.log("A token request for scopes the client did not register is narrowed to the registered ones");
    const token = await requestClientCredentialsToken(scoped, "openid profile email client_registration_scope client_configuration_scope");
    assert.equal(sortedScopes(token.scope), "openid profile");

    await cas.log("Such a token cannot register further clients");
    const body = JSON.stringify({
        "application_type": "web",
        "redirect_uris": ["https://apereo.github.io/escalated"],
        "client_name": "Escalated Client"
    }, undefined, 2);
    await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Authorization": `Bearer ${token.access_token}`,
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 403, body, async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge for an access token of a registered client: ${challenge}`);
            assert(challenge.startsWith("Bearer error=\"insufficient_scope\""), challenge);
        });

    await cas.log("A client that asks for no scope gets every scope discovery advertises, except the registration and UMA scopes");
    const unscoped = await registerClient(initialAccessToken, {
        "client_name": "Unscoped Client",
        "redirect_uris": ["https://apereo.github.io/unscoped"]
    });
    assert.equal(sortedScopes(unscoped.scope), "address device_sso email openid phone profile");
    const unscopedToken = await requestClientCredentialsToken(unscoped, "openid client_registration_scope client_configuration_scope");
    assert.equal(sortedScopes(unscopedToken.scope), "openid");

    await cas.log("Such a client is refused a UMA protection or authorization token: the UMA scopes are dropped from its token");
    const umaToken = await requestClientCredentialsToken(unscoped, "openid uma_protection uma_authorization");
    assert.equal(sortedScopes(umaToken.scope), "openid");

    await cas.log("A client that asks for the UMA protection scope, as a UMA resource server does, is registered with it");
    const resourceServer = await registerClient(initialAccessToken, {
        "client_name": "UMA Resource Server",
        "redirect_uris": ["https://apereo.github.io/uma"],
        "scope": "openid uma_protection"
    });
    assert.equal(sortedScopes(resourceServer.scope), "openid uma_protection");
    const protectionToken = await requestClientCredentialsToken(resourceServer, "uma_protection uma_authorization");
    assert.equal(sortedScopes(protectionToken.scope), "uma_protection");

    await cas.log("A client that asks only for the registration scopes is refused");
    const refused = await registerClient(initialAccessToken, {
        "client_name": "Registration Scope Client",
        "redirect_uris": ["https://apereo.github.io/registration"],
        "scope": "client_registration_scope client_configuration_scope"
    }, 400);
    assert.equal(refused.error, "invalid_client_metadata");
}

(async () => {
    const value = "casuser:Mellon";
    const buff = Buffer.alloc(value.length, value);
    const authzHeader = `Basic ${buff.toString("base64")}`;
    await cas.log(`Authorization header: ${authzHeader}`);
    let body = await cas.doRequest("https://localhost:8443/cas/oidc/initToken", "GET",
        {
            "Authorization": authzHeader,
            "Content-Type": "application/json"
        }, 200);
    await cas.log(body);
    const tokenResponse = JSON.parse(body);

    const service = {
        "application_type": "web",
        "default_acr_values": ["mfa-duo", "mfa-gauth"],
        "redirect_uris": ["https://apereo.github.io", "https://apereo.github.io/cas"],
        "client_name": "My Example",
        "client_name#ja-Japan-JP": "Japanese",
        "logo_uri": "https://apereo.github.io/logo.png",
        "policy_uri": "https://github.com/apereo/cas",
        "tos_uri": "https://client.example.org/tos",
        "subject_type": "pairwise",
        "token_endpoint_auth_method": "client_secret_basic",
        "jwks_uri": "https://client.example.org/my_public_keys.jwks",
        "id_token_signed_response_alg": "RS256",
        "id_token_encrypted_response_alg": "RSA-OAEP-256",
        "id_token_encrypted_response_enc": "A128CBC-HS256",
        "userinfo_encrypted_response_alg": "RSA-OAEP-256",
        "userinfo_encrypted_response_enc": "A128CBC-HS256",
        "contacts": ["sample@example.org", "user@example.org"],
        "grant_types": ["authorization_code"],
        "response_types": ["code"]
    };

    body = JSON.stringify(service, undefined, 2);
    await cas.log(`Sending ${body}`);
    const result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Authorization": `Bearer ${tokenResponse.access_token}`,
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
    
    body = JSON.stringify(service, undefined, 2);
    await cas.log(`Sending ${body}`);
    await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 401, body, async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge without an access token: ${challenge}`);
            assert.equal(challenge, "Bearer");
        });

    await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Authorization": "Bearer AT-1-unknown",
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 401, body, async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge for an unknown access token: ${challenge}`);
            assert(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
        });

    await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Authorization": `Bearer ${entity.registration_access_token}`,
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 403, body, async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge for a registration access token: ${challenge}`);
            assert(challenge.startsWith("Bearer error=\"insufficient_scope\""), challenge);
        });

    await verifyRegisteredScopes(tokenResponse.access_token);
})();
