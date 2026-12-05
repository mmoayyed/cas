const assert = require("assert");
const cas = require("../../cas.js");

async function exchangeToken(token, fromType, toType, subjectExpiresIn) {
    const grantType = "urn:ietf:params:oauth:grant-type:token-exchange";
    let params = `grant_type=${encodeURIComponent(grantType)}&scope=${encodeURIComponent("read")}`;
    params += `&subject_token=${encodeURIComponent(token)}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
    const fromTokenType = encodeURIComponent(`urn:ietf:params:oauth:token-type:${fromType}`);
    const requestedTokenType = `urn:ietf:params:oauth:token-type:${toType}`;
    params += `&subject_token_type=${fromTokenType}`;
    params += `&requested_token_type=${encodeURIComponent(requestedTokenType)}`;

    const url = `https://localhost:8443/cas/oauth2.0/token?${params}`;
    await cas.log(`Exchanging token ${token}`);
    return cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.token_type === "Bearer");
        assert(res.data.expires_in !== undefined);
        assert(res.data.issued_token_type === requestedTokenType);
        assert(res.data.scope === "read");
        assert(res.data.expires_in <= subjectExpiresIn);

        if (toType === "jwt") {
            const jwt = res.data.access_token;
            const decoded = await cas.decodeJwt(jwt);
            assert(decoded.sub === "client");
            assert(decoded.iss === "https://localhost:8443/cas");
            assert(decoded.aud === "https://localhost:9859/anything/backend");
            assert(decoded.iat !== undefined);
            assert(decoded.jti !== undefined);
            assert(decoded.grant_type === grantType);
            assert(decoded.client_id === "client");
        }
        return res.data;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function exchangeTokenForRefreshToken(token, subjectExpiresIn) {
    const grantType = "urn:ietf:params:oauth:grant-type:token-exchange";
    const refreshTokenType = "urn:ietf:params:oauth:token-type:refresh_token";
    let params = `grant_type=${encodeURIComponent(grantType)}&scope=${encodeURIComponent("read")}`;
    params += `&subject_token=${encodeURIComponent(token)}`;
    params += `&resource=${encodeURIComponent("https://localhost:9859/anything/backend")}`;
    params += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:access_token")}`;
    params += `&requested_token_type=${encodeURIComponent(refreshTokenType)}`;
    await cas.log(`Exchanging token ${token} for a refresh token`);
    return cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token === undefined);
        assert(res.data.token_type === "N_A");
        assert(res.data.issued_token_type === refreshTokenType);
        assert(res.data.scope === "read");
        assert(res.data.expires_in <= subjectExpiresIn);
        return res.data;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function refreshAccessToken(refreshToken, refreshTokenExpiresIn) {
    const params = `grant_type=refresh_token&refresh_token=${encodeURIComponent(refreshToken)}`;
    await cas.log(`Refreshing with the exchanged refresh token ${refreshToken}`);
    await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.token_type === "Bearer");
        assert(res.data.expires_in <= refreshTokenExpiresIn);
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

async function verifyRefreshTokenSubjectIsRefused(refreshToken) {
    const grantType = encodeURIComponent("urn:ietf:params:oauth:grant-type:token-exchange");
    let params = `grant_type=${grantType}&subject_token=${encodeURIComponent(refreshToken)}`;
    params += `&subject_token_type=${encodeURIComponent("urn:ietf:params:oauth:token-type:refresh_token")}`;
    await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${params}`, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => {
        throw `Token exchange of a refresh token must be refused: ${res.data}`;
    }, (error) => {
        assert(error.response.status === 400);
        assert(error.response.data.error === "invalid_request");
    });
}

const TOKEN_URL = "https://localhost:8443/cas/oauth2.0/token";
const TOKEN_EXCHANGE_GRANT = "urn:ietf:params:oauth:grant-type:token-exchange";
const TOKEN_TYPE_PREFIX = "urn:ietf:params:oauth:token-type:";
const MAX_TIME_TO_LIVE = 120;

function basicAuthorization(credentials) {
    return {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(credentials)}`
    };
}

async function clientCredentials(credentials) {
    return cas.doPost(`${TOKEN_URL}?grant_type=client_credentials&scope=read`, "", basicAuthorization(credentials),
        (res) => {
            assert(res.data.access_token !== undefined);
            assert(res.data.refresh_token !== undefined);
            return res.data;
        }, (error) => {
            throw `Client credentials grant failed for ${credentials}: ${error}`;
        });
}

function tokenExchangeParams(subjectToken, subjectType, requestedType) {
    let params = `grant_type=${encodeURIComponent(TOKEN_EXCHANGE_GRANT)}&scope=read`;
    params += `&subject_token=${encodeURIComponent(subjectToken)}`;
    params += `&subject_token_type=${encodeURIComponent(`${TOKEN_TYPE_PREFIX}${subjectType}`)}`;
    params += `&requested_token_type=${encodeURIComponent(`${TOKEN_TYPE_PREFIX}${requestedType}`)}`;
    return params;
}

async function exchange(credentials, subjectToken, subjectType, requestedType) {
    return cas.doPost(`${TOKEN_URL}?${tokenExchangeParams(subjectToken, subjectType, requestedType)}`, "",
        basicAuthorization(credentials), (res) => {
            assert(res.data.access_token !== undefined);
            assert(res.data.issued_token_type === `${TOKEN_TYPE_PREFIX}${requestedType}`);
            assert(res.data.token_type === (requestedType === "refresh_token" ? "N_A" : "Bearer"));
            return res.data;
        }, (error) => {
            throw `Token exchange of ${subjectType} for ${requestedType} by ${credentials} failed: ${error}`;
        });
}

async function refresh(credentials, refreshToken) {
    return cas.doPost(`${TOKEN_URL}?grant_type=refresh_token&refresh_token=${encodeURIComponent(refreshToken)}`, "",
        basicAuthorization(credentials), (res) => {
            assert(res.data.access_token !== undefined);
            return res.data;
        }, (error) => {
            throw `Refreshing ${refreshToken} failed: ${error}`;
        });
}

async function verifyExchangeRefused(credentials, subjectToken, subjectType, requestedType, expectedError) {
    await cas.doPost(`${TOKEN_URL}?${tokenExchangeParams(subjectToken, subjectType, requestedType)}`, "",
        basicAuthorization(credentials), (res) => {
            throw `Token exchange of ${subjectType} by ${credentials} must be refused: ${JSON.stringify(res.data)}`;
        }, (error) => {
            assert.equal(error.response.status, 400);
            assert.equal(error.response.data.error, expectedError);
        });
}

async function introspect(token, expectedActive) {
    await cas.doGet(`https://localhost:8443/cas/oauth2.0/introspect?token=${encodeURIComponent(token)}`,
        (res) => {
            assert.equal(res.data.active, expectedActive, `Token ${token} must be ${expectedActive ? "active" : "inactive"}`);
        }, (error) => {
            throw `Introspection of ${token} failed: ${error}`;
        }, basicAuthorization("client:secret"));
}

function assertCappedByPolicy(expiresIn) {
    assert(expiresIn > 0 && expiresIn <= MAX_TIME_TO_LIVE,
        `Token lifetime ${expiresIn} must be within the maxTimeToLive of the token exchange policy`);
}

/*
 * The maxTimeToLive of the requester's token exchange policy (PT2M) caps exchanged access and refresh tokens, and the
 * access tokens refreshed from an exchanged refresh token, well below the lifetime of the subject token.
 * See OAuth20DefaultTokenGenerator.limitExpirationToTokenExchangePolicy and keepExchangedRefreshTokenLimits.
 */
async function verifyMaxTimeToLive() {
    const subject = await clientCredentials("exchanger:exchanger-secret");
    assert(subject.expires_in > MAX_TIME_TO_LIVE);

    await cas.log("An exchanged access token lives no longer than the maxTimeToLive of the policy");
    const accessToken = await exchange("exchanger:exchanger-secret", subject.access_token, "access_token", "access_token");
    assertCappedByPolicy(accessToken.expires_in);

    await cas.log("An exchanged refresh token, and the access tokens refreshed from it, live no longer than that either");
    const refreshToken = await exchange("exchanger:exchanger-secret", subject.access_token, "access_token", "refresh_token");
    assertCappedByPolicy(refreshToken.expires_in);
    const refreshed = await refresh("exchanger:exchanger-secret", refreshToken.access_token);
    assertCappedByPolicy(refreshed.expires_in);
}

/*
 * allowRefreshTokenSubject lets the client exchange its own refresh tokens; another client's refresh token is refused
 * with invalid_request even though allowedSubjectClientIds lists that client, whose access tokens it does exchange.
 * See OAuth20TokenExchangeGrantTypeTokenRequestValidator.verifyRefreshTokenSubject, which runs before verifySubjectClient.
 */
async function verifyRefreshTokenSubjects() {
    const own = await clientCredentials("exchanger:exchanger-secret");
    await cas.log("A client whose policy allows refresh tokens as subject tokens exchanges its own refresh token");
    const exchanged = await exchange("exchanger:exchanger-secret", own.refresh_token, "refresh_token", "access_token");
    assert.equal(exchanged.scope, "read");
    assertCappedByPolicy(exchanged.expires_in);

    const other = await clientCredentials("client:secret");
    await cas.log("The policy lists client among its subject clients, so its access token is exchanged");
    await exchange("exchanger:exchanger-secret", other.access_token, "access_token", "access_token");
    await cas.log("The refresh token of client is still refused: refresh tokens are only exchanged by their own client");
    await verifyExchangeRefused("exchanger:exchanger-secret", other.refresh_token, "refresh_token", "access_token", "invalid_request");
}

/*
 * Revoking the subject token at the revocation endpoint revokes what was exchanged from it: the exchanged access token,
 * the token exchanged from that one in turn, the exchanged refresh token and the access token refreshed from it.
 * See OAuth20Utils.revokeToken and OAuth20DefaultTokenGenerator.recordTokensExchangedFromSubject and
 * recordTokensRefreshedFromExchange.
 */
async function verifyRevocationCascade() {
    const subject = await clientCredentials("client:secret");
    const accessToken = await exchange("client:secret", subject.access_token, "access_token", "access_token");
    const exchangedAgain = await exchange("client:secret", accessToken.access_token, "access_token", "access_token");
    const refreshToken = await exchange("client:secret", subject.access_token, "access_token", "refresh_token");
    const refreshed = await refresh("client:secret", refreshToken.access_token);

    const tokens = [subject.access_token, accessToken.access_token, exchangedAgain.access_token,
        refreshToken.access_token, refreshed.access_token];
    for (const token of tokens) {
        await introspect(token, true);
    }

    await cas.log(`Revoking the subject token ${subject.access_token}`);
    await cas.doPost(`https://localhost:8443/cas/oauth2.0/revoke?token=${encodeURIComponent(subject.access_token)}`, "",
        basicAuthorization("client:secret"), (res) => {
            assert.equal(res.status, 200);
        }, (error) => {
            throw `Revocation of ${subject.access_token} failed: ${error}`;
        });

    await cas.log("Tokens exchanged from the revoked subject token, and those issued from them, are no longer active");
    for (const token of tokens) {
        await introspect(token, false);
    }
    await verifyExchangeRefused("client:secret", accessToken.access_token, "access_token", "access_token", "invalid_request");
    await cas.doPost(`${TOKEN_URL}?grant_type=refresh_token&refresh_token=${encodeURIComponent(refreshToken.access_token)}`, "",
        basicAuthorization("client:secret"), (res) => {
            throw `The revoked exchanged refresh token must be refused: ${JSON.stringify(res.data)}`;
        }, (error) => {
            assert.equal(error.response.status, 400);
            assert.equal(error.response.data.error, "invalid_grant");
        });
}

(async () => {
    const params = "grant_type=client_credentials&scope=read";
    const url = `https://localhost:8443/cas/oauth2.0/token?${params}`;
    await cas.log(`Calling ${url}`);

    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        await cas.log(res.data);
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token !== undefined);

        await exchangeToken(res.data.access_token, "access_token", "access_token", res.data.expires_in);
        const exchanged = await exchangeToken(res.data.access_token, "access_token", "jwt", res.data.expires_in);

        await cas.log("Exchanging the JWT access token, as a JWT and as an access token");
        await exchangeToken(exchanged.access_token, "jwt", "access_token", exchanged.expires_in);
        await exchangeToken(exchanged.access_token, "access_token", "jwt", exchanged.expires_in);

        await cas.log("Exchanging the access token for a refresh token, and refreshing with it");
        const issuedRefreshToken = await exchangeTokenForRefreshToken(res.data.access_token, res.data.expires_in);
        await refreshAccessToken(issuedRefreshToken.access_token, issuedRefreshToken.expires_in);

        await cas.log("Refresh tokens are not subject tokens unless the token exchange policy allows them");
        await verifyRefreshTokenSubjectIsRefused(res.data.refresh_token);

    }, (error) => {
        throw `Operation failed: ${error}`;
    });

    await verifyMaxTimeToLive();
    await verifyRefreshTokenSubjects();
    await verifyRevocationCascade();
})();
