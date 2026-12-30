
const cas = require("../../cas.js");
const assert = require("assert");
const jose = require("jose");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");

const ISSUER = "https://localhost:8443/cas/oidc";
const REDIRECT_URI = "https://localhost:9859/anything/cas";

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    const request = await signRequestObject();
    const url = `https://localhost:8443/cas/oidc/authorize?request=${request}&client_id=client&redirect_uri=https://unknown.net`;

    await cas.log(`Browsing to ${url}`);
    await cas.goto(page, url);
    await cas.loginWith(page);

    if (await cas.isVisible(page, "#allow")) {
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
    }

    const code = await cas.assertParameter(page, "code");
    await cas.log(`OAuth code ${code}`);

    const redirectUrl = "https://localhost:9859/anything/cas";
    let accessTokenParams = "client_id=client&";
    accessTokenParams += "client_secret=secret&";
    accessTokenParams += "grant_type=authorization_code&";
    accessTokenParams += `redirect_uri=${redirectUrl}`;

    const accessTokenUrl = `https://localhost:8443/cas/oidc/token?${accessTokenParams}&code=${code}`;
    await cas.log(`Calling ${accessTokenUrl}`);

    let accessToken = null;
    await cas.doPost(accessTokenUrl, "", {
        "Content-Type": "application/json"
    }, async (res) => {
        await cas.log(res.data);
        assert(res.data.access_token !== undefined);

        accessToken = res.data.access_token;
        await cas.log(`Received access token ${accessToken}`);

        await cas.log("Decoding ID token...");
        const decoded = await cas.decodeJwt(res.data.id_token);
        assert(decoded.sub === "casuser");
        assert(!decoded.jti.startsWith("TGT-"));
        assert(decoded.aud === "client");
        assert(decoded.jti !== undefined);
        assert(decoded.iat !== undefined);
        assert(decoded.sid !== undefined);
        assert(decoded.iss === "https://localhost:8443/cas/oidc");
        assert(decoded.client_id === "client");
        assert(decoded.auth_time !== undefined);
        assert(decoded.preferred_username === "casuser");
        assert(decoded.amr[0] === "Static Credentials");
    }, (error) => {
        throw `Operation failed to obtain access token: ${error}`;
    });
    
    await verifyReusedRequestObject(page, request);
    await verifyEncryptedRequestObject(page, await signRequestObject());
    await verifyTamperedRequestObject(page, request);
    await verifyForeignRequestObjects(page, request);
    await verifyRequestObjectClaims(page);
    await cas.closeBrowser(browser);
})();

/**
 * A request object of client, signed with the key of its registered key set, issued by the client and addressed to
 * CAS as RFC 9101 asks, valid for five minutes and usable once. A claim given replaces the default one, and a claim given
 * as undefined is left out.
 *
 * @param claims the claims to change
 * @returns {Promise<string>} the request object
 */
async function signRequestObject(claims = {}) {
    const key = JSON.parse(fs.readFileSync(path.join(__dirname, "client-signing-key.json"), "utf8"));
    const now = Math.floor(Date.now() / 1000);
    const payload = {
        iss: "client",
        aud: ISSUER,
        client_id: "client",
        response_type: "code",
        scope: "openid",
        redirect_uri: REDIRECT_URI,
        iat: now,
        exp: now + 300,
        jti: crypto.randomUUID(),
        ...claims
    };
    for (const name of Object.keys(payload).filter((claim) => payload[claim] === undefined)) {
        delete payload[name];
    }
    return new jose.SignJWT(payload)
        .setProtectedHeader({alg: "RS256", kid: key.kid})
        .sign(await jose.importJWK(key, "RS256"));
}

/**
 * A request object already used for an authorization response is refused with invalid_request_object when it comes
 * again, although the end-user still has a single sign-on session.
 */
async function verifyReusedRequestObject(page, signedRequest) {
    await verifyRequestObjectRefused(page, signedRequest, "client", REDIRECT_URI);
}

/**
 * Request objects that are not issued by the client, not addressed to CAS, without expiration, expired, valid too long
 * or not valid yet are refused with invalid_request_object at the redirect URI.
 */
async function verifyRequestObjectClaims(page) {
    const now = Math.floor(Date.now() / 1000);
    const refused = {
        "no exp": {exp: undefined},
        "expired": {iat: now - 600, exp: now - 300},
        "valid for two hours": {exp: now + 7200},
        "not valid yet": {nbf: now + 600, exp: now + 900},
        "no aud": {aud: undefined},
        "another aud": {aud: "https://localhost:8443/cas/other"},
        "no iss": {iss: undefined},
        "another iss": {iss: "otherclient"}
    };
    for (const [label, claims] of Object.entries(refused)) {
        await cas.log(`Request object with ${label} must be refused`);
        await verifyRequestObjectRefused(page, await signRequestObject(claims), "client", REDIRECT_URI);
    }
}

/**
 * A fresh signed request object, encrypted to the encryption key CAS publishes in its JWKS (OpenID Connect Core 1.0,
 * section 6.3.1): CAS decrypts it and verifies the nested JWT with the client's keys.
 */
async function verifyEncryptedRequestObject(page, signedRequest) {
    const jwks = JSON.parse(await cas.doRequest("https://localhost:8443/cas/oidc/jwks", "GET", {}, 200));
    const encryptionKey = jwks.keys.find((key) => key.use === "enc" && key.kty === "RSA");
    assert(encryptionKey !== undefined, "CAS publishes no RSA encryption key");
    const encryptedRequest = await new jose.CompactEncrypt(new TextEncoder().encode(signedRequest))
        .setProtectedHeader({alg: "RSA-OAEP-256", enc: "A256GCM", cty: "JWT", kid: encryptionKey.kid})
        .encrypt(await jose.importJWK(encryptionKey, "RSA-OAEP-256"));
    assert.equal(encryptedRequest.split(".").length, 5);

    const url = `https://localhost:8443/cas/oidc/authorize?request=${encryptedRequest}&client_id=client&redirect_uri=https://unknown.net`;
    await cas.log(`Browsing to ${url}`);
    await cas.goto(page, url);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page);
    }
    if (await cas.isVisible(page, "#allow")) {
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
    }
    const code = await cas.assertParameter(page, "code");
    await cas.log(`OAuth code ${code} for the encrypted request object`);
    assert(page.url().startsWith("https://localhost:9859/anything/cas"), page.url());
}

/**
 * The same request object with a broken signature is refused with invalid_request_object at the registered redirect URI
 * (OpenID Connect Core 1.0, section 6.3.2), instead of being ignored in favor of the query parameters.
 */
async function verifyTamperedRequestObject(page, signedRequest) {
    const tampered = `${signedRequest.substring(0, signedRequest.lastIndexOf(".") + 1)}AAAA`;
    const redirectUri = "https://localhost:9859/anything/cas";
    const url = `https://localhost:8443/cas/oidc/authorize?request=${tampered}&client_id=client&redirect_uri=${redirectUri}`;
    await cas.log(`Browsing to ${url}`);
    await cas.goto(page, url);
    await cas.sleep(1000);
    assert(page.url().startsWith(redirectUri), page.url());
    const error = new URL(page.url()).searchParams.get("error");
    assert.equal(error, "invalid_request_object");
}

/**
 * Request objects that verify with no key of the client named by client_id are refused with invalid_request_object
 * at the redirect URI: one signed by a key the client never registered, and a genuine request object of client
 * presented under client_id=otherclient, whose own key set did not sign it.
 */
async function verifyForeignRequestObjects(page, signedRequest) {
    const claims = JSON.parse(Buffer.from(signedRequest.split(".")[1], "base64url").toString("utf8"));
    assert.equal(claims.client_id, "client");

    const foreignKey = crypto.generateKeyPairSync("rsa", {modulusLength: 2048})
        .privateKey.export({type: "pkcs8", format: "pem"});
    const foreignRequest = await cas.createJwt(claims, foreignKey, "RS256", {noTimestamp: true});
    await verifyRequestObjectRefused(page, foreignRequest, "client", "https://localhost:9859/anything/cas");
    await verifyRequestObjectRefused(page, signedRequest, "otherclient", "https://localhost:9859/anything/otherclient");
}

async function verifyRequestObjectRefused(page, requestObject, clientId, redirectUri) {
    const url = `https://localhost:8443/cas/oidc/authorize?request=${requestObject}&client_id=${clientId}&redirect_uri=${redirectUri}`;
    await cas.log(`Browsing to ${url}`);
    await cas.goto(page, url);
    await cas.sleep(1000);
    assert(page.url().startsWith(redirectUri), page.url());
    const params = new URL(page.url()).searchParams;
    assert.equal(params.get("error"), "invalid_request_object");
    assert(params.get("code") === null, "No code may be issued for a refused request object");
}
