const cas = require("../../cas.js");
const assert = require("assert");
const path = require("path");
const fs = require("fs");
const crypto = require("crypto");
const jwkToPem = require("jwk-to-pem");

async function createAssertion(clientId, privateKey) {
    const assertion = await cas.createJwt({
        "jti": crypto.randomUUID(),
        "iss": clientId,
        "aud": "https://localhost:8443/cas/oidc/token",
        "exp": 185542587100,
        "iat": Math.floor(Date.now() / 1000),
        "sub": "casuser",
        "client_id": clientId
    }, privateKey);
    await cas.logb(`Created assertion JWT for ${clientId}: ${assertion}`);
    return assertion;
}

function accessTokenUrl(assertion) {
    let accessTokenParams = `assertion=${assertion}&`;
    accessTokenParams += `scope=${encodeURIComponent("openid email profile")}&`;
    accessTokenParams += "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer";
    return `https://localhost:8443/cas/oidc/token?${accessTokenParams}`;
}

async function verifyGrantAllowed(privateKey) {
    const assertion = await createAssertion("client", privateKey);
    await cas.doPost(accessTokenUrl(assertion), "", {"Content-Type": "application/json"},
        async (res) => {
            const accessToken = res.data.access_token;
            const refreshToken = res.data.refresh_token;
            const idToken = res.data.id_token;
            assert(accessToken !== undefined, "Access Token cannot be null");
            assert(refreshToken !== undefined, "Refresh Token cannot be null");
            assert(idToken !== undefined, "ID Token cannot be null");

            await cas.log("Decoding JWT ID token...");
            const decoded = await cas.decodeJwt(idToken);
            assert(decoded.sub !== undefined);
            assert(decoded.aud !== undefined);
            assert(decoded.jti !== undefined);
            assert(decoded.iss !== undefined);
            assert(decoded.exp !== undefined);
            assert(decoded.client_id !== undefined);
            assert(decoded.preferred_username !== undefined);
        },
        (error) => {
            throw `Operation failed to obtain access token: ${error}`;
        });
}

async function verifyGrantRefusedForClientWithoutGrant(privateKey) {
    await cas.log("Client client2 does not list the JWT bearer grant and must be refused");
    const assertion = await createAssertion("client2", privateKey);
    await cas.doPost(accessTokenUrl(assertion), "", {"Content-Type": "application/json"},
        (res) => {
            throw `client2 must not obtain an access token with the JWT bearer grant: ${JSON.stringify(res.data)}`;
        },
        (error) => {
            assert(error.response !== undefined, `Expected an error response but got ${error}`);
            assert.equal(error.response.status, 400);
            assert.equal(error.response.data.error, "unauthorized_client");
            assert(error.response.data.access_token === undefined, "No access token may be issued");
        });
}

(async () => {
    const configFilePath = path.join(__dirname, "/keystore.json");
    const key = JSON.parse(fs.readFileSync(configFilePath)).keys[0];
    await cas.log(`Using JWK:\n${JSON.stringify(key)}\n`);

    const privateKey = jwkToPem(key, {private: true});
    await cas.log(`Using private key (PEM):\n${privateKey}`);

    await verifyGrantRefusedForClientWithoutGrant(privateKey);
    await verifyGrantAllowed(privateKey);
})();
