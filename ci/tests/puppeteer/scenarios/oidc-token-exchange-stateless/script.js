const assert = require("assert");
const crypto = require("crypto");
const cas = require("../../cas.js");

const TOKEN_URL = "https://localhost:8443/cas/oidc/token";

async function exchangeForJwt(subjectToken, subjectTokenType, actorToken) {
    let params = `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`;
    params += `&scope=${encodeURIComponent("openid")}`;
    params += `&subject_token=${encodeURIComponent(subjectToken)}`;
    params += `&subject_token_type=${encodeURIComponent(`urn:ietf:params:oauth:token-type:${subjectTokenType}`)}`;
    params += `&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:jwt")}`;
    params += `&actor_token=${encodeURIComponent(actorToken)}`;
    params += `&actor_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:access_token")}`;
    await cas.log(`Exchanging ${subjectTokenType} subject token for a JWT, with an actor`);
    return cas.doPost(`https://localhost:8443/cas/oidc/token?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.issued_token_type === "urn:ietf:params:oauth:token-type:jwt");
        return res.data.access_token;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function verifyRefreshTokenIsNotIssued(subjectToken) {
    let params = `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`;
    params += `&scope=${encodeURIComponent("openid")}`;
    params += `&subject_token=${encodeURIComponent(subjectToken)}`;
    params += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:access_token")}`;
    params += `&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:refresh_token")}`;
    await cas.log("A token exchange issues no refresh token with a stateless ticket registry, whose compact tickets cannot keep it");
    await cas.doPost(`${TOKEN_URL}?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => {
        throw `A refresh token must not be issued by a token exchange with a stateless ticket registry: ${JSON.stringify(res.data)}`;
    }, (error) => {
        assert(error.response.status === 400);
        assert(error.response.data.error === "invalid_request");
    });
}

function deviceSecretHash(deviceSecret) {
    return crypto.createHash("sha512").update(deviceSecret, "utf8").digest("hex");
}

async function refreshWithDeviceSecret(refreshToken, deviceSecret) {
    const params = `grant_type=refresh_token&refresh_token=${encodeURIComponent(refreshToken)}&device_secret=${encodeURIComponent(deviceSecret)}`;
    return cas.doPost(`${TOKEN_URL}?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.id_token !== undefined);
        assert(res.data.device_secret !== undefined, "A stateless ticket registry keeps no device secret, so each refresh must issue a new one");
        assert(res.data.device_secret !== deviceSecret);
        const idToken = await cas.decodeJwt(res.data.id_token);
        assert(idToken.ds_hash === deviceSecretHash(res.data.device_secret));
        assert(idToken.ds_hash !== deviceSecretHash(deviceSecret));
        return {
            refresh_token: res.data.refresh_token ?? refreshToken,
            device_secret: res.data.device_secret
        };
    }, (error) => {
        throw `Operation failed to refresh the access token: ${error}`;
    });
}

/**
 * The application's scopes are only openid and device_sso, neither of which releases claims of its own, so it keeps its
 * attribute release policy and releases its allowed attributes, whatever the requested scopes. With the code flow they are
 * not ID token claims, which the discovery claims settle; the userinfo endpoint returns them.
 */
async function verifyReleasedClaims(accessToken) {
    await cas.log("An application with only the openid and device_sso scopes releases what its attribute release policy allows");
    const profile = await cas.doGet("https://localhost:8443/cas/oidc/profile", (res) => res.data, (error) => {
        throw `Operation failed to fetch the user profile: ${error}`;
    }, {"Authorization": `Bearer ${accessToken}`});
    assert.equal(profile.sub, "casuser");
    assert.equal(profile.attributes.firstName, "CAS");
    assert.equal(profile.attributes.lastName, "Apereo");
    assert.equal(profile.attributes.displayName, "ApereoCAS");
    assert.equal(profile.attributes.mail, "casuser2@apereo.org");
    assert.equal(profile.attributes.email, undefined, "email is not among the attributes the policy allows");
}

async function verifyDeviceSecretIsReissuedOnRefresh() {
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        const redirectUri = "https://localhost:9859/anything/app";
        let url = "https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=client";
        url += `&redirect_uri=${redirectUri}&scope=${encodeURIComponent("openid device_sso")}`;
        await cas.goto(page, url);
        await cas.sleep(1000);
        await cas.loginWith(page);
        await cas.sleep(3000);
        const code = await cas.assertParameter(page, "code");

        const params = `grant_type=authorization_code&redirect_uri=${redirectUri}&code=${code}`;
        const tokens = await cas.doPost(`${TOKEN_URL}?${params}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client:secret")}`
        }, async (res) => {
            assert(res.data.refresh_token !== undefined);
            assert(res.data.device_secret !== undefined);
            const idToken = await cas.decodeJwt(res.data.id_token);
            assert(idToken.ds_hash === deviceSecretHash(res.data.device_secret));
            return {
                access_token: res.data.access_token,
                refresh_token: res.data.refresh_token,
                device_secret: res.data.device_secret
            };
        }, (error) => {
            throw `Operation failed to obtain access token: ${error}`;
        });
        await verifyReleasedClaims(tokens.access_token);

        await cas.log("A stateless ticket registry records no device secret, so a refresh with a device secret issues a new one");
        const refreshed = await refreshWithDeviceSecret(tokens.refresh_token, tokens.device_secret);
        await cas.log("...and so does the next refresh, with the device secret just issued");
        await refreshWithDeviceSecret(refreshed.refresh_token, refreshed.device_secret);
    } finally {
        await cas.closeBrowser(browser);
    }
}

(async () => {
    const url = "https://localhost:8443/cas/oidc/token?grant_type=client_credentials&scope=openid";
    await cas.log(`Obtaining an access token from ${url}`);
    const accessToken = await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data.access_token, (error) => {
        throw `Operation failed: ${error}`;
    });

    await cas.log("A delegated token issued by a stateless ticket registry keeps its actor");
    const delegated = await exchangeForJwt(accessToken, "access_token", accessToken);
    const decoded = await cas.decodeJwt(delegated);
    assert(decoded.sub === "client");
    assert(decoded.act.sub === "client");
    assert(decoded.act.act === undefined);

    await cas.log("Exchanging the delegated token again nests its actor under the new one");
    const redelegated = await exchangeForJwt(delegated, "jwt", accessToken);
    const redecoded = await cas.decodeJwt(redelegated);
    assert(redecoded.sub === "client");
    assert(redecoded.act.sub === "client");
    assert(redecoded.act.act.sub === "client");

    await verifyRefreshTokenIsNotIssued(accessToken);
    await verifyDeviceSecretIsReissuedOnRefresh();
})();
