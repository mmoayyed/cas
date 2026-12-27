const assert = require("assert");
const cas = require("../../cas.js");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const jwkToPem = require("jwk-to-pem");

const tokenEndpoint = "https://localhost:8443/cas/oidc/token";
const revocationEndpoint = "https://localhost:8443/cas/oidc/revoke";
const profileEndpoint = "https://localhost:8443/cas/oidc/profile";
const issuer = "https://localhost:8443/cas/oidc";
const assertionType = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

/*
 * In the trust-all variation, host name verification of the CAS HTTP client is off, which makes the client trust every
 * certificate and ignore its truststore. Keys of applications published at an https URL are then requested with the
 * trust of the JVM instead (OidcJsonWebKeyStoreUtils), which does not trust the certificate httpbin generates when it
 * starts, so a client that publishes its keys there cannot authenticate, while keys in a file still work.
 */
const TRUST_ALL = process.env.SCENARIO_VARIATION === "trust-all";

async function createClientAssertion(clientId, signingKey, claims = {}, options = {}) {
    const now = Math.floor(Date.now() / 1000);
    return cas.createJwt({
        "jti": crypto.randomUUID(),
        "iss": clientId,
        "sub": clientId,
        "client_id": clientId,
        "aud": issuer,
        "iat": now,
        "nbf": now - 60,
        "exp": now + 300,
        ...claims
    }, signingKey, "RS256", options);
}

async function requestClientCredentials(clientId, assertion, successHandler, failureHandler) {
    let params = `client_assertion_type=${assertionType}&`;
    params += `client_assertion=${assertion}&client_id=${clientId}&`;
    params += "grant_type=client_credentials&scope=openid";
    return cas.doPost(`${tokenEndpoint}?${params}`, "", {
        "Content-Type": "application/json"
    }, successHandler, failureHandler);
}

async function verifyAssertionAccepted(clientId, assertion) {
    await requestClientCredentials(clientId, assertion, (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token !== undefined);
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function verifyAssertionRefused(clientId, assertion, reason) {
    await cas.log(`Client authentication must fail: ${reason}`);
    await requestClientCredentials(clientId, assertion, (res) => {
        throw `Client assertion should have been refused (${reason}) but produced: ${JSON.stringify(res.data)}`;
    }, (error) => {
        assert(error.response !== undefined, `No response: ${error}`);
        cas.log(`Status: ${error.response.status}`);
        assert(error.response.status === 401);
    });
}

async function verifyBasicAuthentication(clientId, expectedStatus) {
    const authorization = `Basic ${Buffer.from(`${clientId}:secret`).toString("base64")}`;
    await cas.doPost(`${tokenEndpoint}?grant_type=client_credentials&scope=openid`, "", {
        "Content-Type": "application/json",
        "Authorization": authorization
    }, (res) => {
        assert(expectedStatus === 200, `Basic authentication for ${clientId} should be refused but produced: ${JSON.stringify(res.data)}`);
        assert(res.data.access_token !== undefined);
    }, (error) => {
        assert(error.response !== undefined, `No response: ${error}`);
        cas.log(`Status: ${error.response.status}`);
        assert(error.response.status === expectedStatus);
    });
}

async function revoke(params) {
    return cas.doPost(revocationEndpoint, new URLSearchParams(params), {},
        (res) => ({status: res.status, data: res.data, headers: res.headers}),
        (error) => {
            assert(error.response !== undefined, `No response from the revocation endpoint: ${error}`);
            return {status: error.response.status, data: error.response.data, headers: error.response.headers};
        });
}

async function requestProfile(accessToken) {
    return cas.doGet(profileEndpoint,
        (res) => ({status: res.status, data: res.data}),
        (error) => {
            assert(error.response !== undefined, `No response from the profile endpoint: ${error}`);
            return {status: error.response.status, data: error.response.data};
        }, {"Authorization": `Bearer ${accessToken}`});
}

/**
 * A private_key_jwt client has no secret and is still confidential (RFC 7009, section 2.1): it must authenticate to
 * revoke its tokens. With only client_id and token, client authentication refuses the request with 401 and a Basic
 * challenge, and the token stays usable; with its client assertion, the token is revoked.
 */
async function verifyRevocationRequiresClientAssertion(privateKey) {
    const accessToken = await requestClientCredentials("client", await createClientAssertion("client", privateKey),
        (res) => {
            assert(res.data.access_token !== undefined);
            return res.data.access_token;
        }, (error) => {
            throw `Operation failed: ${error}`;
        });

    await cas.log("A private_key_jwt client that does not authenticate cannot revoke its token");
    let result = await revoke({"client_id": "client", "token": accessToken});
    assert.equal(result.status, 401);
    assert.equal(result.headers["www-authenticate"], "Basic realm=\"authentication required\"");
    let profile = await requestProfile(accessToken);
    assert.equal(profile.status, 200);
    assert.equal(profile.data.sub, "client");

    await cas.log("A private_key_jwt client that authenticates with its client assertion revokes its token");
    result = await revoke({
        "client_id": "client",
        "token": accessToken,
        "client_assertion_type": assertionType,
        "client_assertion": await createClientAssertion("client", privateKey)
    });
    assert.equal(result.status, 200);
    profile = await requestProfile(accessToken);
    assert.equal(profile.status, 401);
    assert.equal(profile.data.error, "expired_accessToken");
}

async function verifyAuthorizationCodeWithPrivateKeyJwt(privateKey) {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const redirectUri = "https://localhost:9859/anything/codeclient";
    const url = "https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=codeclient"
        + `&scope=openid%20profile&redirect_uri=${redirectUri}&state=Ah6Rb2Q9&nonce=Fq81mZ3u`;
    await cas.goto(page, url);
    await cas.sleep(1000);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page);
        await cas.sleep(1000);
    }
    if (await cas.isVisible(page, "#allow")) {
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
    }
    await cas.assertPageUrlStartsWith(page, redirectUri);
    const code = await cas.assertParameter(page, "code");

    const assertion = await createClientAssertion("codeclient", privateKey);
    let params = `client_assertion_type=${assertionType}&client_assertion=${assertion}&client_id=codeclient&`;
    params += `grant_type=authorization_code&redirect_uri=${redirectUri}&code=${code}`;
    await cas.doPost(`${tokenEndpoint}?${params}`, "", {
        "Content-Type": "application/json"
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.id_token !== undefined);
        const idToken = await cas.decodeJwt(res.data.id_token);
        assert(idToken.aud === "codeclient");
        assert(idToken.sub === "casuser");
    }, (error) => {
        throw `Authorization code grant with private_key_jwt failed: ${error}`;
    });
    await cas.closeBrowser(browser);
}

(async () => {
    const configFilePath = path.join(__dirname, "/keystore.json");
    const key = JSON.parse(fs.readFileSync(configFilePath)).keys[0];
    await cas.log(`Using JWK:\n${JSON.stringify(key)}\n`);

    const privateKey = jwkToPem(key, {private: true});
    await cas.log(`Using private key (PEM):\n${privateKey}`);

    const jwt = await cas.createJwt({
        "jti": crypto.randomUUID(),
        "iss": "client",
        "aud": issuer,
        "exp": 185542587100,
        "iat": 1653737633,
        "nbf": 1653737573,
        "sub": "client",
        "client_id": "client"
    }, privateKey);
    await verifyAssertionAccepted("client", jwt);
    await verifyAssertionRefused("client", jwt, "the assertion identifier (jti) was already used");

    const foreignKey = crypto.generateKeyPairSync("rsa", {modulusLength: 2048})
        .privateKey.export({type: "pkcs8", format: "pem"});
    await verifyAssertionRefused("client", await createClientAssertion("client", foreignKey),
        "signed by a key that is not in the client's key set");
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey,
        {"aud": "https://localhost:8443/cas/oidc/authorize"}), "audience is not the issuer");
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey,
        {"aud": tokenEndpoint}), "audience is the token endpoint, not the issuer");
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey,
        {"aud": [issuer, tokenEndpoint]}), "issuer is not the sole audience");
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey, {},
        {header: {typ: "dpop+jwt"}}), "explicitly typed for another purpose");
    await verifyAssertionAccepted("client", await createClientAssertion("client", privateKey, {},
        {header: {typ: "client-authentication+jwt"}}));
    const now = Math.floor(Date.now() / 1000);
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey,
        {"iat": now - 7200, "nbf": now - 7200, "exp": now - 3600}), "assertion has expired");
    await verifyAssertionRefused("client", await createClientAssertion("client", privateKey,
        {"sub": "basicclient"}), "subject is not the client");

    await cas.log("The registered token endpoint authentication method is enforced");
    await verifyBasicAuthentication("client", 401);
    await verifyBasicAuthentication("basicclient", 200);
    await verifyAssertionRefused("basicclient", await createClientAssertion("basicclient", privateKey),
        "client registered for client_secret_basic presents a client assertion");

    if (TRUST_ALL) {
        await cas.log("Keys published at an https URL are fetched with the trust of the JVM when the CAS HTTP client trusts every certificate");
        await verifyAssertionRefused("httpsjwksclient", await createClientAssertion("httpsjwksclient", privateKey),
            "the https key set URL presents a certificate the JVM does not trust");
    } else {
        await cas.log("Keys published at an https URL are fetched over TLS from the validated addresses of its host");
        await verifyAssertionAccepted("httpsjwksclient", await createClientAssertion("httpsjwksclient", privateKey));
        await verifyAssertionRefused("httpsjwksclient", await createClientAssertion("httpsjwksclient", foreignKey),
            "signed by a key that is not published at the client's https key set URL");
    }

    await cas.log("private_key_jwt authenticates token revocation");
    await verifyRevocationRequiresClientAssertion(privateKey);

    await cas.log("private_key_jwt authenticates the authorization code grant");
    await verifyAuthorizationCodeWithPrivateKeyJwt(privateKey);
})();
