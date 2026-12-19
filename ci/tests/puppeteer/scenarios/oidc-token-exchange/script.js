const assert = require("assert");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const cas = require("../../cas.js");

const BASE_TOKEN_URL = "https://localhost:8443/cas/oidc/token";

async function exchangeToken(token, fromType, toType, subjectExpiresIn, credentials = "client:secret") {
    const grantType = "urn:ietf:params:oauth:grant-type:token-exchange";
    let params = `grant_type=${encodeURIComponent(grantType)}&scope=${encodeURIComponent("openid profile")}`;
    params += `&subject_token=${encodeURIComponent(token)}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
    const fromTokenType = encodeURIComponent(`urn:ietf:params:oauth:token-type:${fromType}`);
    const requestedTokenType = `urn:ietf:params:oauth:token-type:${toType}`;
    params += `&subject_token_type=${fromTokenType}`;
    params += `&requested_token_type=${encodeURIComponent(requestedTokenType)}`;

    const url = `https://localhost:8443/cas/oidc/token?${params}`;
    await cas.log(`Exchanging token ${token}`);
    return cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(credentials)}`
    }, async (payload) => {
        assert(payload.data.expires_in <= subjectExpiresIn);
        switch (toType) {
        case "access_token":
        case "jwt":
            assert(payload.data.access_token !== undefined);
            assert(payload.data.token_type === "Bearer");
            assert(payload.data.expires_in !== undefined);
            assert(payload.data.issued_token_type === requestedTokenType);
            assert(payload.data.scope === "openid profile");
            break;
        case "id_token":
            assert(payload.data.access_token !== undefined);
            assert(payload.data.token_type === "N_A");
            assert(payload.data.expires_in !== undefined);
            assert(payload.data.id_token === undefined);
            assert(payload.data.issued_token_type === requestedTokenType);

            await cas.doGet("https://localhost:8443/cas/oidc/jwks",
                (keys) => {
                    assert(keys.status === 200);
                    assert(keys.data.keys[0]["kid"] !== undefined);
                    cas.log(`Using key identifier ${keys.data.keys[0]["kid"]}`);
                    cas.verifyJwtWithJwk(payload.data.access_token, keys.data.keys[0], "RS256").then((verified) => {
                        cas.log(verified);
                        assert(verified.payload.sub === "client");
                        assert(verified.payload.aud === "client");
                        assert(verified.payload.iss === "https://localhost:8443/cas/oidc");
                        assert(verified.payload.state === undefined);
                        assert(verified.payload.nonce === undefined);
                        assert(verified.payload.iat !== undefined);
                        assert(verified.payload.jti !== undefined);
                        assert(verified.payload.exp !== undefined);
                        assert(verified.payload.at_hash === undefined);
                        assert(verified.payload.preferred_username === "casuser");
                        assert(verified.payload.name === "CAS");
                        assert(verified.payload.gender === "female");
                    });
                },
                (error) => {
                    throw error;
                });

            break;
        }
        if (toType === "jwt") {
            const jwt = payload.data.access_token;
            const decoded = await cas.decodeJwt(jwt);
            assert(decoded.sub === "client");
            assert(decoded.iss === "https://localhost:8443/cas/oidc");
            assert(decoded.aud === "https://localhost:9859/anything/backend");
            assert(decoded.iat !== undefined);
            assert(decoded.jti !== undefined);
        }
        return payload.data;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function verifyRefusedExchange(params, credentials, expectedError) {
    await cas.doPost(`https://localhost:8443/cas/oidc/token?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(credentials)}`
    }, (res) => {
        throw `Token exchange must be refused: ${res.data}`;
    }, (error) => {
        assert(error.response.status === 400);
        assert(error.response.data.error === expectedError);
    });
}

async function verifyTokenExchangeRefusals() {
    const tokenParams = "grant_type=client_credentials&scope=openid";
    const token = await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${tokenParams}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client2:secret2")}`
    }, (res) => res.data.access_token, (error) => {
        throw `Operation failed: ${error}`;
    });

    const grantType = encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange");
    const subjectTokenType = encodeURIComponent("urn:ietf:params:oauth:token-type:access_token");
    const params = `grant_type=${grantType}&subject_token=${token}&subject_token_type=${subjectTokenType}`;
    await cas.log("A client may not exchange tokens of another client its policy does not list");
    await verifyRefusedExchange(params, "client:secret", "invalid_request");

    await cas.log("A token is only exchanged for the audience of a registered application");
    await verifyRefusedExchange(`${params}&audience=${encodeURIComponent("https://unknown.example.org")}`,
        "client2:secret2", "invalid_target");

    await cas.log("A token is only exchanged for a resource the token exchange policy allows");
    await verifyRefusedExchange(`${params}&resource=${encodeURIComponent("https://localhost:9859/anything/other")}`,
        "client2:secret2", "invalid_target");

    await cas.log("A requested token type CAS does not know is refused");
    const resource = encodeURIComponent("https://localhost:9859/anything/backend");
    await verifyRefusedExchange(`${params}&resource=${resource}&requested_token_type=${encodeURIComponent("urn:example:unknown")}`,
        "client2:secret2", "invalid_request");

    await cas.log("A client may not act with the tokens of another client its policy does not list");
    const actorToken = await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${tokenParams}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data.access_token, (error) => {
        throw `Operation failed: ${error}`;
    });
    await verifyRefusedExchange(`${params}&resource=${resource}&actor_token=${actorToken}&actor_token_type=${subjectTokenType}`,
        "client2:secret2", "invalid_request");
}

async function verifyTokenExchangeTypes() {
    let params = `grant_type=client_credentials&scope=${encodeURIComponent("openid profile address phone")}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/api")}`;
    const url = `https://localhost:8443/cas/oauth2.0/token?${params}`;
    await cas.log(`Calling ${url}`);

    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token !== undefined);

        await exchangeToken(res.data.access_token, "access_token", "access_token", res.data.expires_in);
        const exchanged = await exchangeToken(res.data.access_token, "access_token", "jwt", res.data.expires_in);
        await exchangeToken(res.data.access_token, "access_token", "id_token", res.data.expires_in);

        await cas.log("A token exchanged for several target services is issued for all of them");
        let targetParams = `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`;
        targetParams += `&subject_token=${encodeURIComponent(res.data.access_token)}`;
        targetParams += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:access_token")}`;
        targetParams += `&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:jwt")}`;
        targetParams += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
        targetParams += "&audience=client2";
        await cas.doPost(`https://localhost:8443/cas/oidc/token?${targetParams}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client:secret")}`
        }, async (payload) => {
            const decoded = await cas.decodeJwt(payload.data.access_token);
            assert(Array.isArray(decoded.aud));
            assert(decoded.aud.includes("client2"));
            assert(decoded.aud.includes("https://localhost:9859/anything/backend"));
        }, (error) => {
            throw `Token exchange for several targets failed: ${error}`;
        });

        await cas.log("Exchanging the JWT access token signed with the keys of its application, also by another application");
        await exchangeToken(exchanged.access_token, "jwt", "jwt", exchanged.expires_in);
        await exchangeToken(exchanged.access_token, "jwt", "access_token", exchanged.expires_in, "client2:secret2");
        await exchangeToken(exchanged.access_token, "access_token", "access_token", exchanged.expires_in, "client2:secret2");

    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

function deviceSecretHash(deviceSecret) {
    return crypto.createHash("sha512").update(deviceSecret, "utf8").digest("hex");
}

function nativeSsoParams(idToken, deviceSecret) {
    let params = `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`;
    params += `&scope=${encodeURIComponent("openid profile email")}`;
    params += `&audience=${encodeURIComponent("https://localhost:8443/cas/oidc")}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
    params += `&subject_token=${encodeURIComponent(idToken)}`;
    params += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:id_token")}`;
    params += `&actor_token=${encodeURIComponent(deviceSecret)}`;
    params += `&actor_token_type=${encodeURIComponent("urn:openid:params:token-type:device-secret")}`;
    return params;
}

async function refreshWithDeviceSecret(refreshToken, deviceSecret) {
    return cas.doPost(`${BASE_TOKEN_URL}?grant_type=refresh_token&refresh_token=${refreshToken}&device_secret=${encodeURIComponent(deviceSecret)}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data, (error) => {
        throw `Operation failed to refresh the access token: ${error}`;
    });
}

async function obtainNativeSsoTokens(page) {
    const redirectUri = "https://localhost:9859/anything/app";
    let url = "https://localhost:8443/cas/oidc/authorize?response_type=code";
    url += `&redirect_uri=${redirectUri}&client_id=client&scope=${encodeURIComponent("openid email device_sso")}`;

    await cas.goto(page, url);
    await cas.logPage(page);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(3000);

    const code = await cas.assertParameter(page, "code");
    await cas.log(`OAuth code ${code}`);

    let accessTokenParams = "client_id=client&client_secret=secret&grant_type=authorization_code&";
    accessTokenParams += `redirect_uri=${redirectUri}`;
    const accessTokenUrl = `${BASE_TOKEN_URL}?${accessTokenParams}&code=${code}`;
    await cas.log(`Calling ${accessTokenUrl}`);

    return cas.doPost(accessTokenUrl, "", {
        "Content-Type": "application/json"
    }, (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.id_token !== undefined);
        assert(res.data.device_secret !== undefined);
        assert(res.data.refresh_token !== undefined);
        return {
            id_token: res.data.id_token,
            access_token: res.data.access_token,
            refresh_token: res.data.refresh_token,
            device_secret: res.data.device_secret
        };
    }, (error) => {
        throw `Operation failed to obtain access token: ${error}`;
    });
}

async function verifyIdentityAssertionGrant(idToken) {
    await cas.log("Exchanging the ID token for an identity assertion grant (ID-JAG) for another authorization server...");
    const audience = "https://as.example.org";
    let params = `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`;
    params += `&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:id-jag")}`;
    params += `&subject_token=${idToken}`;
    params += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:id_token")}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;

    const response = await cas.doPost(`${BASE_TOKEN_URL}?${params}&audience=${encodeURIComponent(audience)}&scope=${encodeURIComponent("chat.read files.read")}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data, (error) => {
        throw `Operation failed to obtain an identity assertion grant: ${error}`;
    });
    assert(response.issued_token_type === "urn:ietf:params:oauth:token-type:id-jag");
    assert(response.token_type === "N_A");
    assert(response.scope === "chat.read");
    assert(response.expires_in <= 300);
    assert(response.refresh_token === undefined);

    const decoded = await cas.decodeJwt(response.access_token, true);
    assert(decoded.header.typ === "oauth-id-jag+jwt");
    assert(decoded.payload.iss === "https://localhost:8443/cas/oidc");
    assert(decoded.payload.sub === "casuser");
    assert(decoded.payload.aud === audience);
    assert(decoded.payload.client_id === "remote-client");
    assert(decoded.payload.scope === "chat.read");
    assert(decoded.payload.resource === "https://localhost:9859/anything/backend");
    assert(decoded.payload.jti !== undefined);
    assert(decoded.payload.auth_time !== undefined);
    assert(decoded.payload.exp - decoded.payload.iat <= 300);

    await cas.log("Identity assertion grants are refused for an unknown audience, several audiences, or other subject tokens...");
    await verifyRefusedExchange(`${params}&audience=${encodeURIComponent("https://unknown.example.org")}`, "client:secret", "invalid_target");
    await verifyRefusedExchange(`${params}&audience=${encodeURIComponent(audience)}&audience=${encodeURIComponent("https://unknown.example.org")}`,
        "client:secret", "invalid_request");
    await verifyRefusedExchange(`${params}&audience=${encodeURIComponent(audience)}&scope=files.read`, "client:secret", "invalid_scope");
    await verifyRefusedExchange(`${params}&audience=${encodeURIComponent(audience)}`, "client2:secret2", "invalid_request");
}

async function verifyTokenExchangeNativeSso() {

    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const context = await browser.createBrowserContext();
        let tokens = await obtainNativeSsoTokens(await cas.newPage(context));
        await context.close();
        await verifyIdentityAssertionGrant(tokens.id_token);
        const baseTokenUrl = BASE_TOKEN_URL;

        await cas.log("Decoding ID token received from native device SSO...");
        let decoded = await cas.decodeJwt(tokens.id_token);
        assert(decoded.sid !== undefined);
        assert(decoded.ds_hash !== undefined);
        assert(decoded.ds_hash === deviceSecretHash(tokens.device_secret));
        assert(decoded.sid_ref !== undefined);
        assert(decoded.aud === "client");
        assert(decoded.gender === undefined);
        assert(decoded.email === "casuser@apereo.org");

        await cas.log("Refreshing with the device secret keeps it, and the refreshed ID token carries its hash...");
        const refreshed = await cas.doPost(`${baseTokenUrl}?grant_type=refresh_token&refresh_token=${tokens.refresh_token}&device_secret=${tokens.device_secret}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client:secret")}`
        }, (res) => {
            assert(res.data.id_token !== undefined);
            assert(res.data.device_secret === undefined);
            return {
                id_token: res.data.id_token,
                refresh_token: res.data.refresh_token
            };
        }, (error) => {
            throw `Operation failed to refresh the access token: ${error}`;
        });
        const refreshedIdToken = await cas.decodeJwt(refreshed.id_token);
        assert(refreshedIdToken.ds_hash === decoded.ds_hash);
        assert(refreshedIdToken.sid_ref !== undefined);

        await cas.log("Refreshing without the device secret issues a new one...");
        const reissued = await cas.doPost(`${baseTokenUrl}?grant_type=refresh_token&refresh_token=${refreshed.refresh_token ?? tokens.refresh_token}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client:secret")}`
        }, (res) => res.data, (error) => {
            throw `Operation failed to refresh the access token: ${error}`;
        });
        assert(reissued.device_secret !== undefined);
        assert(reissued.device_secret !== tokens.device_secret);
        const reissuedIdToken = await cas.decodeJwt(reissued.id_token);
        assert(reissuedIdToken.ds_hash !== decoded.ds_hash);

        await cas.log("Refreshing with a device secret CAS never issued issues a new one, bound to the refreshed ID token...");
        const unknownDeviceSecret = `ODS-${crypto.randomBytes(32).toString("hex")}`;
        const replaced = await refreshWithDeviceSecret(refreshed.refresh_token ?? tokens.refresh_token, unknownDeviceSecret);
        assert(replaced.device_secret !== undefined);
        assert(replaced.device_secret !== unknownDeviceSecret);
        assert(replaced.device_secret !== tokens.device_secret);
        const replacedIdToken = await cas.decodeJwt(replaced.id_token);
        assert(replacedIdToken.ds_hash === deviceSecretHash(replaced.device_secret));
        assert(replacedIdToken.ds_hash !== deviceSecretHash(unknownDeviceSecret));
        assert(replacedIdToken.ds_hash !== decoded.ds_hash);
        assert(replacedIdToken.sid_ref !== undefined);

        await cas.log("Exchanging the refreshed ID token for access token...");

        const grantType = "urn:ietf:params:oauth:grant-type:token-exchange";
        const subjectTokenType = "urn:ietf:params:oauth:token-type:id_token";
        const actorTokenType = "urn:openid:params:token-type:device-secret";

        await cas.log("Exchanging ID token without its device secret...");
        let params = `grant_type=${encodeURIComponent(grantType)}`;
        params += `&scope=${encodeURIComponent("openid profile")}`;
        params += `&subject_token=${tokens.id_token}`;
        params += `&subject_token_type=${encodeURIComponent(subjectTokenType)}`;
        await cas.doPost(`${baseTokenUrl}?${params}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client2:secret2")}`
        }, (res) => {
            throw `ID token without device secret must be refused: ${res.data}`;
        }, (error) => {
            assert(error.response.status === 400);
            assert(error.response.data.error === "invalid_request");
        });

        params = `grant_type=${encodeURIComponent(grantType)}`;
        params += `&scope=${encodeURIComponent("openid profile email")}`;
        params += `&audience=${encodeURIComponent("https://localhost:8443/cas/oidc")}`;
        params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
        params += `&subject_token=${refreshed.id_token}`;
        params += `&subject_token_type=${encodeURIComponent(subjectTokenType)}`;
        params += `&actor_token=${tokens.device_secret}`;
        params += `&actor_token_type=${encodeURIComponent(actorTokenType)}`;

        const exchanged = await cas.doPost(`${baseTokenUrl}?${params}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client2:secret2")}`
        }, (res) => {
            assert(res.data.access_token !== undefined);
            assert(res.data.refresh_token !== undefined);
            assert(res.data.id_token !== undefined);
            assert(res.data.expires_in !== undefined);
            assert(res.data.token_type === "Bearer");
            assert(res.data.issued_token_type === "urn:ietf:params:oauth:token-type:access_token");

            return {
                id_token: res.data.id_token,
                refresh_token: res.data.refresh_token
            };
        }, (error) => {
            throw `Operation failed to obtain access token: ${error}`;
        });

        await cas.log("Native SSO returns an ID token for the second app, and a refresh token in the same session");
        decoded = await cas.decodeJwt(exchanged.id_token);
        assert(decoded.aud === "client2");
        assert(decoded.act === undefined);
        await cas.doPost(`${baseTokenUrl}?grant_type=refresh_token&refresh_token=${exchanged.refresh_token}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client2:secret2")}`
        }, (res) => {
            assert(res.data.access_token !== undefined);
        }, (error) => {
            throw `Refresh token issued by native SSO must be usable: ${error}`;
        });

        await cas.log("Native SSO refuses a device secret the ID token is not bound to, even one issued for the same session");
        await verifyRefusedExchange(nativeSsoParams(refreshed.id_token, reissued.device_secret), "client2:secret2", "invalid_grant");

        await cas.log("Native SSO asks for interaction when the second app asks for consent");
        await verifyRefusedExchange(nativeSsoParams(refreshed.id_token, tokens.device_secret), "client3:secret3", "interaction_required");

        await cas.log("The device secret is no actor token, so a policy that requires one refuses native SSO");
        await verifyRefusedExchange(nativeSsoParams(refreshed.id_token, tokens.device_secret), "client4:secret4", "invalid_request");

        await cas.log("Signing in on another device starts another session, with its own device secret");
        const otherContext = await browser.createBrowserContext();
        const otherPage = await cas.newPage(otherContext);
        const other = await obtainNativeSsoTokens(otherPage);
        assert(other.device_secret !== tokens.device_secret);
        assert((await cas.decodeJwt(other.id_token)).ds_hash === deviceSecretHash(other.device_secret));

        await cas.log("Native SSO refuses the device secret of another session");
        await verifyRefusedExchange(nativeSsoParams(refreshed.id_token, other.device_secret), "client2:secret2", "invalid_grant");
        await verifyRefusedExchange(nativeSsoParams(other.id_token, tokens.device_secret), "client2:secret2", "invalid_grant");

        await cas.log("Refreshing with the device secret of another session issues a new one");
        const crossed = await refreshWithDeviceSecret(refreshed.refresh_token ?? tokens.refresh_token, other.device_secret);
        assert(crossed.device_secret !== undefined);
        assert(crossed.device_secret !== other.device_secret);
        const crossedIdToken = await cas.decodeJwt(crossed.id_token);
        assert(crossedIdToken.ds_hash === deviceSecretHash(crossed.device_secret));
        assert(crossedIdToken.ds_hash !== deviceSecretHash(other.device_secret));

        await cas.log("Native SSO works in the other session while it lasts");
        await cas.doPost(`${baseTokenUrl}?${nativeSsoParams(other.id_token, other.device_secret)}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client2:secret2")}`
        }, (res) => {
            assert(res.data.access_token !== undefined);
            assert(res.data.id_token !== undefined);
        }, (error) => {
            throw `Native SSO must work while the session lasts: ${error}`;
        });

        await cas.log("Once that session ends, its unexpired ID token and device secret no longer sign in another app");
        await cas.gotoLogout(otherPage);
        await cas.sleep(1000);
        await cas.assertCookie(otherPage, false);
        await verifyRefusedExchange(nativeSsoParams(other.id_token, other.device_secret), "client2:secret2", "invalid_grant");
        await otherContext.close();

        await cas.log("Exchanging ID token for ID token...");

        params = `grant_type=${encodeURIComponent(grantType)}`;
        params += `&scope=${encodeURIComponent("openid profile address phone")}`;
        params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
        params += `&subject_token=${refreshed.id_token}`;
        params += `&subject_token_type=${encodeURIComponent(subjectTokenType)}`;
        params += `&actor_token=${tokens.device_secret}`;
        params += `&actor_token_type=${encodeURIComponent(actorTokenType)}`;
        params += `&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:id_token")}`;

        tokens = await cas.doPost(`${baseTokenUrl}?${params}`, "", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client2:secret2")}`
        }, (res) => {
            assert(res.data.access_token !== undefined);
            assert(res.data.expires_in !== undefined);
            assert(res.data.token_type === "N_A");
            assert(res.data.id_token === undefined);
            assert(res.data.issued_token_type === "urn:ietf:params:oauth:token-type:id_token");

            return {
                id_token: res.data.access_token
            };
        }, (error) => {
            throw `Operation failed to obtain access token: ${error}`;
        });

        await cas.log("Decoding ID token...");
        decoded = await cas.decodeJwt(tokens.id_token);
        assert(decoded.sid !== undefined);
        assert(decoded.email === undefined);
        assert(decoded.gender === "female");
        assert(decoded.name === "CAS");
        assert(decoded.aud === "client2");

    } finally {
        await cas.closeBrowser(browser);
    }
}

async function signOutsideToken(type, payload) {
    const jwks = JSON.parse(fs.readFileSync(path.join(__dirname, "trusted-issuer-keys.json"), "utf8"));
    const key = crypto.createPrivateKey({key: jwks.keys[0], format: "jwk"});
    return cas.createJwt(payload, key, "RS256", {header: {typ: type, kid: jwks.keys[0].kid}});
}

async function verifyTrustedOutsideIssuer() {
    await cas.log("Exchanging a JWT of a trusted outside issuer for an access token...");
    const now = Math.floor(Date.now() / 1000);
    const claims = {
        iss: "https://idp.example.org",
        sub: "casuser",
        aud: "https://localhost:8443/cas/oidc",
        client_id: "client",
        iat: now,
        exp: now + 120,
        jti: crypto.randomUUID()
    };
    const subjectTokenType = encodeURIComponent("urn:ietf:params:oauth:token-type:jwt");
    const exchangeParams = (token) => `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange")}`
        + `&subject_token=${token}&subject_token_type=${subjectTokenType}`
        + `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
    const subjectToken = await signOutsideToken("JWT", claims);
    const exchanged = await cas.doPost(`${BASE_TOKEN_URL}?${exchangeParams(subjectToken)}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data, (error) => {
        throw `Operation failed to exchange the token of a trusted outside issuer: ${error}`;
    });
    assert(exchanged.access_token !== undefined);
    assert(exchanged.refresh_token === undefined);
    assert(exchanged.expires_in <= 120);

    await cas.log("Exchanging a JWT of a trusted outside issuer issued to the application's client at that issuer...");
    const forClient = await cas.doPost(`${BASE_TOKEN_URL}?${exchangeParams(await signOutsideToken("JWT", {...claims, aud: "outside-client"}))}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data, (error) => {
        throw `Operation failed to exchange the token issued to the client at the trusted outside issuer: ${error}`;
    });
    assert(forClient.access_token !== undefined);

    await cas.log("Tokens of a trusted outside issuer are refused for other token types, other audiences, other clients, or applications that do not list the issuer...");
    const unboundClaims = {...claims};
    delete unboundClaims.client_id;
    await verifyRefusedExchange(exchangeParams(await signOutsideToken("JWT", unboundClaims)), "client:secret", "invalid_request");
    await verifyRefusedExchange(exchangeParams(await signOutsideToken("JWT", {...claims, client_id: "client2"})), "client:secret", "invalid_request");
    await verifyRefusedExchange(`${exchangeParams(subjectToken)}&requested_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:refresh_token")}`,
        "client:secret", "invalid_request");
    await verifyRefusedExchange(exchangeParams(await signOutsideToken("JWT", {...claims, aud: "https://other.example.org"})),
        "client:secret", "invalid_request");
    await verifyRefusedExchange(exchangeParams(subjectToken), "client2:secret2", "invalid_request");

    await cas.log("Redeeming an identity assertion grant (ID-JAG) of a trusted outside issuer with the JWT bearer grant...");
    const grantParams = (grant) => `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer")}&assertion=${grant}`;
    const grant = await signOutsideToken("oauth-id-jag+jwt", {...claims, client_id: "client", scope: "openid profile"});
    const redeemed = await cas.doPost(`${BASE_TOKEN_URL}?${grantParams(grant)}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => res.data, (error) => {
        throw `Operation failed to redeem the identity assertion grant: ${error}`;
    });
    assert(redeemed.access_token !== undefined);
    assert(redeemed.token_type === "Bearer");
    assert(redeemed.refresh_token === undefined);
    assert(redeemed.scope.split(" ").includes("openid"));
    await cas.log("An identity assertion grant is redeemed once...");
    await verifyRefusedExchange(grantParams(grant), "client:secret", "invalid_grant");
    await verifyRefusedExchange(grantParams(await signOutsideToken("oauth-id-jag+jwt", {...claims, jti: crypto.randomUUID(), client_id: "client2"})),
        "client:secret", "invalid_grant");
    await verifyRefusedExchange(grantParams(await signOutsideToken("oauth-id-jag+jwt", {...claims, jti: crypto.randomUUID(), client_id: "client", aud: "https://other.example.org"})),
        "client:secret", "invalid_grant");

    await cas.doGet("https://localhost:8443/cas/oidc/.well-known/openid-configuration", (res) => {
        assert(res.data.authorization_grant_profiles_supported.includes("urn:ietf:params:oauth:grant-profile:id-jag"));
    }, (error) => {
        throw error;
    });
}

(async () => {
    await verifyTrustedOutsideIssuer();
    await verifyTokenExchangeTypes();
    await verifyTokenExchangeRefusals();
    await verifyTokenExchangeNativeSso();
})();
