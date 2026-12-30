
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

    const redirectUrl = "https://localhost:9859/anything/cas";
    const request = await signRequestObject();
    const url = `https://localhost:8443/cas/oidc/authorize?request=${request}&client_id=client&scope=openid&state=vIN1b0Y4Ck&nonce=1N9mqPO9ft&redirect_uri=https://unknown.net`;

    await cas.log(`Navigating to ${url}`);
    await cas.goto(page, url);
    await cas.loginWith(page);

    if (await cas.isVisible(page, "#allow")) {
        await cas.click(page, "#allow");
        await cas.waitForNavigation(page);
    }

    const code = await cas.assertParameter(page, "code");
    await cas.log(`OAuth code ${code}`);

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
        assert(decoded.sub !== undefined);
        assert(decoded.aud !== undefined);
        assert(decoded.jti !== undefined);
        assert(decoded.sid !== undefined);
        assert(decoded.iss !== undefined);
        assert(decoded.state !== undefined);
        assert(decoded.nonce !== undefined);
    }, (error) => {
        throw `Operation failed to obtain access token: ${error}`;
    });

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
