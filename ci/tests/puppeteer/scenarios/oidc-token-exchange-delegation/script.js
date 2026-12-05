const assert = require("assert");
const jose = require("jose");
const cas = require("../../cas.js");

const TOKEN_URL = "https://localhost:8443/cas/oidc/token";
const TOKEN_EXCHANGE_GRANT = "urn:ietf:params:oauth:grant-type:token-exchange";
const ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
const JWT_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:jwt";

async function exchangeToken(subjectToken, subjectTokenType, toType, actorToken, actorTokenType) {
    const grantType = "urn:ietf:params:oauth:grant-type:token-exchange";
    const fromTokenType = encodeURIComponent(`urn:ietf:params:oauth:token-type:${subjectTokenType}`);
    const requestedTokenType = `urn:ietf:params:oauth:token-type:${toType}`;
    const requestedActorTokenType = `urn:ietf:params:oauth:token-type:${actorTokenType}`;

    let params = `grant_type=${encodeURIComponent(grantType)}`;
    params += `&scope=${encodeURIComponent("openid")}`;
    params += `&subject_token=${encodeURIComponent(subjectToken)}`;
    params += `&subject_token_type=${fromTokenType}`;
    params += `&requested_token_type=${encodeURIComponent(requestedTokenType)}`;
    params += `&actor_token=${actorToken}`;
    params += `&actor_token_type=${encodeURIComponent(requestedActorTokenType)}`;

    const url = `https://localhost:8443/cas/oidc/token?${params}`;
    await cas.log(`Exchanging subject token ${subjectToken} for ${toType}`);
    
    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (payload) => {
        switch (toType) {
        case "access_token":
        case "jwt":
            assert(payload.data.access_token !== undefined);
            assert(payload.data.token_type === "Bearer");
            assert(payload.data.expires_in !== undefined);
            assert(payload.data.issued_token_type === requestedTokenType);
            assert(payload.data.scope === "openid");
            break;
        case "id_token":
            assert(payload.data.access_token !== undefined);
            assert(payload.data.token_type === "N_A");
            assert(payload.data.expires_in !== undefined);
            assert(payload.data.id_token === undefined);
            assert(payload.data.issued_token_type === requestedTokenType);
            break;
        }
        if (toType === "jwt") {
            const jwt = payload.data.access_token;
            const decoded = await cas.decodeJwt(jwt);
            assert(decoded.sub === "client");
            assert(decoded.iss === "https://localhost:8443/cas/oidc");
            assert(decoded.act.sub === "client");
        }
        if (toType === "access_token") {
            const profileUrl = `https://localhost:8443/cas/oidc/profile?token=${payload.data.access_token}`;
            await cas.log(`Calling user profile ${profileUrl}`);

            await cas.doPost(profileUrl, "", {
                "Content-Type": "application/json"
            }, (res) => {
                cas.log(res.data);
                assert(res.data.sub !== undefined);
                assert(res.data.act.sub === "client");
            }, (error) => {
                throw `Operation failed: ${error}`;
            });
        }
        if (toType === "id_token") {
            const decoded = await cas.decodeJwt(payload.data.access_token);
            assert(decoded.act.sub === "client");
        }
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
}

function tokenRequestHeaders(credentials, headers = {}) {
    return {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(credentials)}`,
        ...headers
    };
}

async function clientCredentials(credentials, headers = {}) {
    return cas.doPost(`${TOKEN_URL}?grant_type=client_credentials&scope=openid`, "", tokenRequestHeaders(credentials, headers),
        (res) => {
            assert(res.data.access_token !== undefined);
            return res.data;
        }, (error) => {
            throw `Client credentials grant failed for ${credentials}: ${error}`;
        });
}

/*
 * Signs in once and then, in the same single sign-on session, obtains an access token issued to the client by the
 * authorization code grant, optionally with the OIDC claims request parameter.
 */
async function authorizationCodeAccessToken(page, clientId, claims = undefined) {
    const redirectUri = `https://localhost:9859/anything/${clientId}`;
    let url = `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${clientId}&scope=openid`;
    url += `&redirect_uri=${encodeURIComponent(redirectUri)}`;
    if (claims !== undefined) {
        url += `&claims=${encodeURIComponent(JSON.stringify(claims))}`;
    }
    await cas.goto(page, url);
    await cas.sleep(1000);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page);
        await cas.sleep(2000);
    }
    const code = await cas.assertParameter(page, "code");
    const params = `grant_type=authorization_code&code=${code}&redirect_uri=${encodeURIComponent(redirectUri)}`;
    return cas.doPost(`${TOKEN_URL}?${params}`, "", tokenRequestHeaders(`${clientId}:${clientId}-secret`),
        (res) => {
            assert(res.data.access_token !== undefined);
            return res.data.access_token;
        }, (error) => {
            throw `Authorization code grant failed for ${clientId}: ${error}`;
        });
}

function tokenExchangeParams(subjectToken, actorToken = undefined, subjectTokenType = ACCESS_TOKEN_TYPE) {
    let params = `grant_type=${encodeURIComponent(TOKEN_EXCHANGE_GRANT)}&scope=openid`;
    params += `&subject_token=${encodeURIComponent(subjectToken)}`;
    params += `&subject_token_type=${encodeURIComponent(subjectTokenType)}`;
    params += `&requested_token_type=${encodeURIComponent(JWT_TOKEN_TYPE)}`;
    if (actorToken !== undefined) {
        params += `&actor_token=${encodeURIComponent(actorToken)}`;
        params += `&actor_token_type=${encodeURIComponent(ACCESS_TOKEN_TYPE)}`;
    }
    return params;
}

async function exchangeAccepted(credentials, params, headers = {}) {
    return cas.doPost(`${TOKEN_URL}?${params}`, "", tokenRequestHeaders(credentials, headers), async (res) => {
        assert(res.data.access_token !== undefined);
        assert.equal(res.data.issued_token_type, JWT_TOKEN_TYPE);
        return {
            response: res.data,
            claims: await cas.decodeJwt(res.data.access_token)
        };
    }, (error) => {
        throw `Token exchange by ${credentials} must be accepted: ${error}`;
    });
}

async function exchangeRefused(credentials, params, expectedError, headers = {}) {
    await cas.doPost(`${TOKEN_URL}?${params}`, "", tokenRequestHeaders(credentials, headers), (res) => {
        throw `Token exchange by ${credentials} must be refused: ${JSON.stringify(res.data)}`;
    }, (error) => {
        assert.equal(error.response.status, 400);
        assert.equal(error.response.data.error, expectedError);
    });
}

function assertActor(actor, sub, clientId) {
    assert(actor !== undefined, `The exchanged token must name ${sub} as its actor`);
    assert.equal(actor.sub, sub);
    assert.equal(actor.client_id, clientId);
}

/*
 * requireActorToken refuses an exchange without an actor, allowedActorClientIds admits the actor tokens of a listed
 * client (another client's are refused), and exchanging a delegated token again with a new actor nests the prior actor.
 * See OAuth20TokenExchangeGrantTypeTokenRequestValidator (requiresActorToken, verifyActorClient) and
 * OAuth20DefaultTokenGenerator.determineActor.
 */
async function verifyActorClientPolicy() {
    const subject = await clientCredentials("delegator:delegator-secret");
    const actor = await clientCredentials("actor:actor-secret");
    const outsider = await clientCredentials("outsider:outsider-secret");

    await cas.log("A policy that requires an actor token refuses an exchange without one");
    await exchangeRefused("delegator:delegator-secret", tokenExchangeParams(subject.access_token), "invalid_request");

    await cas.log("The actor token of a client that allowedActorClientIds lists is accepted, and named in act");
    const delegated = await exchangeAccepted("delegator:delegator-secret", tokenExchangeParams(subject.access_token, actor.access_token));
    assert.equal(delegated.claims.sub, "delegator");
    assertActor(delegated.claims.act, "actor", "actor");
    assert(delegated.claims.act.act === undefined);

    await cas.log("The actor token of a client that allowedActorClientIds does not list is refused");
    await exchangeRefused("delegator:delegator-secret", tokenExchangeParams(subject.access_token, outsider.access_token), "invalid_request");

    await cas.log("Exchanging the delegated token with a new actor nests the prior actor under it");
    const redelegated = await exchangeAccepted("delegator:delegator-secret",
        tokenExchangeParams(delegated.response.access_token, subject.access_token, JWT_TOKEN_TYPE));
    assert.equal(redelegated.claims.sub, "delegator");
    assertActor(redelegated.claims.act, "delegator", "delegator");
    assertActor(redelegated.claims.act.act, "actor", "actor");
    assert(redelegated.claims.act.act.act === undefined);
}

/*
 * allowedActorsAttribute: the principal attribute of the subject (delegates=actor, from the stub attribute repository)
 * lists who may act for the user. The OIDC claims request parameter of the subject token lands in its authentication
 * attributes, which the policy never reads, so a client cannot name actors with it.
 * See DefaultRegisteredServiceOAuthTokenExchangePolicy.isActorAllowedForSubject.
 *
 * requiredActorTokenAttributes: the actor's attributes must match. A claim the actor token was requested with
 * never stands for an attribute of the actor. See AccessTokenTokenExchangeGrantRequestExtractor.buildActorTokenAuthentication.
 */
async function verifyActorUserPolicies() {
    const actor = await clientCredentials("actor:actor-secret");
    const outsider = await clientCredentials("outsider:outsider-secret");

    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        const subject = await authorizationCodeAccessToken(page, "peruser");
        const claimedSubject = await authorizationCodeAccessToken(page, "peruser",
            {userinfo: {delegates: "outsider", assistants: "actor"}});
        const userActor = await authorizationCodeAccessToken(page, "actor");
        const claimedUserActor = await authorizationCodeAccessToken(page, "actor",
            {userinfo: {clearance: {essential: true, value: "top-secret"}}});

        await cas.log("An actor that the delegates attribute of the user lists may act for the user");
        const delegated = await exchangeAccepted("peruser:peruser-secret", tokenExchangeParams(subject, actor.access_token));
        assert.equal(delegated.claims.sub, "casuser");
        assertActor(delegated.claims.act, "actor", "actor");

        await cas.log("An actor that the delegates attribute of the user does not list may not, though its client is allowed");
        await exchangeRefused("peruser:peruser-secret", tokenExchangeParams(subject, outsider.access_token), "invalid_request");

        await cas.log("Naming the actor with the claims request parameter of the subject token does not list it");
        await exchangeRefused("peruser:peruser-secret", tokenExchangeParams(claimedSubject, outsider.access_token), "invalid_request");

        await cas.log("A user without the attribute has no one acting for them, whatever the subject token was requested with");
        await exchangeAccepted("probe:probe-secret", tokenExchangeParams(claimedSubject));
        await exchangeRefused("probe:probe-secret", tokenExchangeParams(claimedSubject, actor.access_token), "invalid_request");

        await cas.log("An actor with the attributes the policy requires is accepted");
        const administered = await clientCredentials("administered:administered-secret");
        const accepted = await exchangeAccepted("administered:administered-secret",
            tokenExchangeParams(administered.access_token, userActor));
        assert.equal(accepted.claims.sub, "administered");
        assertActor(accepted.claims.act, "casuser", "actor");

        await cas.log("An actor without the attributes the policy requires is refused");
        const cleared = await clientCredentials("clearance:clearance-secret");
        await exchangeRefused("clearance:clearance-secret", tokenExchangeParams(cleared.access_token, userActor), "invalid_request");

        await cas.log("Requesting the required attribute as a claim of the actor token does not give it to the actor");
        await exchangeRefused("clearance:clearance-secret", tokenExchangeParams(cleared.access_token, claimedUserActor), "invalid_request");
    } finally {
        await cas.closeBrowser(browser);
    }
}

async function newProofOfPossessionKey() {
    const {publicKey, privateKey} = await jose.generateKeyPair("ES256", {extractable: true});
    const publicJwk = await jose.exportJWK(publicKey);
    return {
        publicJwk,
        privateKeyPem: await jose.exportPKCS8(privateKey),
        thumbprint: await jose.calculateJwkThumbprint(publicJwk, "sha256")
    };
}

async function proofOfPossession(key) {
    const payload = {
        htm: "POST",
        htu: TOKEN_URL,
        iat: Math.floor(Date.now() / 1000) - 5,
        jti: await cas.randomWord(16, false)
    };
    return cas.createJwt(payload, key.privateKeyPem, "ES256", {header: {jwk: key.publicJwk, typ: "dpop+jwt"}});
}

/*
 * A DPoP-bound subject or actor token is exchanged only with a DPoP proof made with its key (invalid_dpop_proof otherwise),
 * and the exchanged token is bound to the key of the request. See
 * OAuth20TokenExchangeGrantTypeTokenRequestValidator.verifyTokenBinding and OAuth20AccessTokenEndpointController.
 */
async function verifyProofOfPossession() {
    const key = await newProofOfPossessionKey();
    const otherKey = await newProofOfPossessionKey();
    const bound = await clientCredentials("client:secret", {"DPoP": await proofOfPossession(key)});
    assert.equal(bound.token_type, "DPoP");
    const unbound = await clientCredentials("client:secret");
    assert.equal(unbound.token_type, "Bearer");

    await cas.log("A DPoP-bound subject token is not exchanged without a DPoP proof");
    await exchangeRefused("client:secret", tokenExchangeParams(bound.access_token), "invalid_dpop_proof");

    await cas.log("A DPoP-bound subject token is not exchanged with a DPoP proof made with another key");
    await exchangeRefused("client:secret", tokenExchangeParams(bound.access_token), "invalid_dpop_proof",
        {"DPoP": await proofOfPossession(otherKey)});

    await cas.log("A DPoP-bound subject token is exchanged with a DPoP proof made with its key, for a token bound to that key");
    const exchanged = await exchangeAccepted("client:secret", tokenExchangeParams(bound.access_token),
        {"DPoP": await proofOfPossession(key)});
    assert.equal(exchanged.response.token_type, "DPoP");
    assert.equal(exchanged.claims.cnf.jkt, key.thumbprint);

    await cas.log("A DPoP-bound actor token needs the proof as well");
    await exchangeRefused("client:secret", tokenExchangeParams(unbound.access_token, bound.access_token), "invalid_dpop_proof");
    const delegated = await exchangeAccepted("client:secret", tokenExchangeParams(unbound.access_token, bound.access_token),
        {"DPoP": await proofOfPossession(key)});
    assertActor(delegated.claims.act, "client", "client");
}

(async () => {
    await verifyActorClientPolicy();
    await verifyActorUserPolicies();
    await verifyProofOfPossession();

    const params = "grant_type=client_credentials&scope=openid";
    const url = `https://localhost:8443/cas/oidc/token?${params}`;
    await cas.log(`Obtaining access and id tokens from ${url}`);
    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, async (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.refresh_token !== undefined);
        assert(res.data.id_token !== undefined);

        // await exchangeToken(res.data.access_token, "access_token", "jwt", res.data.id_token, "id_token");
        // await exchangeToken(res.data.access_token, "access_token", "access_token", res.data.id_token, "id_token");
        await exchangeToken(res.data.access_token, "access_token", "id_token", res.data.access_token, "access_token");
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
})();
