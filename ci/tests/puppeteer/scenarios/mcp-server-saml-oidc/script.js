const cas = require("../../cas.js");
const assert = require("assert");
const jose = require("jose");

const MCP_ENDPOINT = "https://localhost:8443/cas/mcp";
const MCP_ADMIN = `Basic ${btoa("mcpadmin:Mellon")}`;
const MCP_OPERATOR = `Basic ${btoa("mcpoperator:Mellon")}`;

let requestId = 0;

function mcpHeaders(sessionId, authorization = MCP_ADMIN) {
    const headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "Authorization": authorization
    };
    if (sessionId !== undefined) {
        headers["Mcp-Session-Id"] = sessionId;
    }
    return headers;
}

function jsonRpc(method, params) {
    requestId++;
    return JSON.stringify({jsonrpc: "2.0", id: requestId, method: method, params: params});
}

async function initialize(authorization = MCP_ADMIN) {
    let sessionId = undefined;
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, authorization), 200,
        jsonRpc("initialize", {
            protocolVersion: "2025-11-25",
            capabilities: {},
            clientInfo: {name: "cas-puppeteer", version: "1.0.0"}
        }),
        async (res) => {
            sessionId = res.headers["mcp-session-id"];
        });
    assert(sessionId !== undefined, "MCP session id must be returned");
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(sessionId, authorization), 202,
        JSON.stringify({jsonrpc: "2.0", method: "notifications/initialized"}));
    return sessionId;
}

async function send(sessionId, method, params, authorization = MCP_ADMIN) {
    const body = await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(sessionId, authorization), 200, jsonRpc(method, params));
    const events = body.split(/\r?\n/)
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.substring("data:".length).trim());
    assert(events.length > 0, `No server-sent event found in ${body}`);
    const response = JSON.parse(events[events.length - 1]);
    assert(response.error === undefined, `Unexpected error: ${JSON.stringify(response.error)}`);
    return response.result;
}

async function callTool(sessionId, name, args, authorization = MCP_ADMIN) {
    await cas.log(`Calling MCP tool ${name} with ${JSON.stringify(args)}`);
    const result = await send(sessionId, "tools/call", {name: name, arguments: args}, authorization);
    assert(result.isError !== true, `Tool ${name} failed: ${JSON.stringify(result)}`);
    const text = result.content[0].text;
    await cas.log(`Tool ${name} returned: ${text}`);
    return JSON.parse(text);
}

async function requestAccessToken(scope, headers = {}, clientSecretPost = true) {
    const params = new URLSearchParams({
        grant_type: "password",
        username: "casuser",
        password: "Mellon",
        scope: scope,
        resource: MCP_ENDPOINT
    });
    if (clientSecretPost) {
        params.append("client_id", "mcp-agent");
        params.append("client_secret", "mcp-agent+secret%value&1");
    }
    return cas.doPost("https://localhost:8443/cas/oidc/token", params, {
        "Content-Type": "application/x-www-form-urlencoded",
        ...headers
    }, (res) => res.data.access_token, (error) => {
        throw `Unable to obtain an access token: ${error}`;
    });
}

async function verifyAccessTokens() {
    await cas.separator();
    const resourceMetadataUrl = "https://localhost:8443/cas/.well-known/oauth-protected-resource/mcp";
    const unauthenticated = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"};
    await cas.doRequest(MCP_ENDPOINT, "POST", unauthenticated, 401, jsonRpc("initialize", {}), async (res) => {
        const challenge = String(res.headers["www-authenticate"]);
        await cas.log(`Challenge: ${challenge}`);
        assert(challenge.includes(`resource_metadata="${resourceMetadataUrl}"`), challenge);
        assert(challenge.includes("scope=\"mcp:read\""), challenge);
        assert(challenge.includes("Basic realm="), challenge);
    });
    const protectedResource = JSON.parse(await cas.doRequest(resourceMetadataUrl, "GET", {"Accept": "application/json"}, 200));
    await cas.log(protectedResource);
    assert(protectedResource.resource === MCP_ENDPOINT);
    assert.deepStrictEqual(protectedResource.authorization_servers, ["https://localhost:8443/cas/oidc"]);
    assert.deepStrictEqual(protectedResource.scopes_supported, ["mcp:read", "mcp:write"]);
    assert.deepStrictEqual(protectedResource.bearer_methods_supported, ["header"]);

    const agent = `Bearer ${await requestAccessToken("openid mcp:read")}`;
    const agentSession = await initialize(agent);
    const agentClient = await callTool(agentSession, "findOidcClient", {clientId: "mcp-agent"}, agent);
    assert(agentClient.id === 2004);
    const agentTokens = await callTool(await initialize(), "findOAuthTokens", {clientId: "mcp-agent"});
    assert(agentTokens.count >= 1 && agentTokens.tokens.every((token) => token.reference.startsWith("token:")), JSON.stringify(agentTokens));
    assert(!JSON.stringify(agentTokens).includes(agent.substring("Bearer ".length)), "Tokens must never be returned");

    await cas.log("A tool that changes CAS is listed to a future operator and asks for the mcp:write scope (step-up authorization)");
    const agentTools = (await send(agentSession, "tools/list", {}, agent)).tools.map((tool) => tool.name);
    assert(agentTools.includes("setLogLevel") && agentTools.includes("findOidcClient"), JSON.stringify(agentTools));
    const logLevel = {loggerName: "org.apereo.cas.mcp", level: "DEBUG"};
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(agentSession, agent), 403,
        jsonRpc("tools/call", {name: "setLogLevel", arguments: logLevel}), async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge: ${challenge}`);
            assert(challenge.startsWith("Bearer error=\"insufficient_scope\""), challenge);
            assert(challenge.includes("scope=\"mcp:read mcp:write\""), challenge);
            assert(challenge.includes(`resource_metadata="${resourceMetadataUrl}"`), challenge);
        });
    await cas.log("Client credentials sent in the Basic header without form-encoding are accepted");
    const operator = `Bearer ${await requestAccessToken("openid mcp:read mcp:write", {
        "Authorization": `Basic ${btoa("mcp-agent:mcp-agent+secret%value&1")}`
    }, false)}`;
    const operatorSession = await initialize(operator);
    const debug = await callTool(operatorSession, "setLogLevel", logLevel, operator);
    assert(debug.level === "DEBUG");
    await callTool(operatorSession, "setLogLevel", {loggerName: "org.apereo.cas.mcp"}, operator);

    const reader = `Bearer ${await requestAccessToken("openid")}`;
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, reader), 403, jsonRpc("initialize", {}), async (res) => {
        const challenge = String(res.headers["www-authenticate"]);
        assert(challenge.startsWith("Bearer error=\"insufficient_scope\""), challenge);
    });
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, "Bearer AT-1-unknown"), 401, jsonRpc("initialize", {}), async (res) => {
        assert(String(res.headers["www-authenticate"]).startsWith("Bearer error=\"invalid_token\""));
    });
}

async function createDPoPProof(key, htu, accessToken) {
    const payload = {
        htm: "POST",
        htu: htu,
        iat: Math.floor(Date.now() / 1000) - 5,
        jti: await cas.randomWord(16, false)
    };
    if (accessToken !== undefined) {
        payload.ath = await cas.base64Url(await cas.sha256(accessToken));
    }
    return cas.createJwt(payload, key.privateKeyPem, "ES256", {header: {jwk: key.publicJwk, typ: "dpop+jwt"}});
}

async function sendWithDPoP(key, accessToken, sessionId, body, status) {
    const headers = {
        ...mcpHeaders(sessionId, `DPoP ${accessToken}`),
        "DPoP": await createDPoPProof(key, MCP_ENDPOINT, accessToken)
    };
    let responseHeaders = undefined;
    const responseBody = await cas.doRequest(MCP_ENDPOINT, "POST", headers, status, body, async (res) => {
        responseHeaders = res.headers;
    });
    return {headers: responseHeaders, body: responseBody};
}

async function verifyDPoPAccessTokens() {
    await cas.separator();
    const protectedResource = JSON.parse(await cas.doRequest("https://localhost:8443/cas/.well-known/oauth-protected-resource/mcp",
        "GET", {"Accept": "application/json"}, 200));
    assert(protectedResource.dpop_signing_alg_values_supported.includes("ES256"));

    const {publicKey, privateKey} = await jose.generateKeyPair("ES256", {extractable: true});
    const key = {publicJwk: await jose.exportJWK(publicKey), privateKeyPem: await jose.exportPKCS8(privateKey)};
    const accessToken = await requestAccessToken("openid mcp:read",
        {"DPoP": await createDPoPProof(key, "https://localhost:8443/cas/oidc/token")});
    await cas.log("Calling the MCP server with a DPoP-bound access token");

    const initialized = await sendWithDPoP(key, accessToken, undefined, jsonRpc("initialize", {
        protocolVersion: "2025-11-25",
        capabilities: {},
        clientInfo: {name: "cas-puppeteer", version: "1.0.0"}
    }), 200);
    const sessionId = initialized.headers["mcp-session-id"];
    assert(sessionId !== undefined);
    await sendWithDPoP(key, accessToken, sessionId, JSON.stringify({jsonrpc: "2.0", method: "notifications/initialized"}), 202);
    const called = await sendWithDPoP(key, accessToken, sessionId,
        jsonRpc("tools/call", {name: "findOidcClient", arguments: {clientId: "mcp-agent"}}), 200);
    const events = called.body.split(/\r?\n/)
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.substring("data:".length).trim());
    const result = JSON.parse(events[events.length - 1]).result;
    assert(result.isError !== true, JSON.stringify(result));
    assert(JSON.parse(result.content[0].text).id === 2004);

    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, `Bearer ${accessToken}`), 401,
        jsonRpc("initialize", {}), async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge: ${challenge}`);
            assert(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
        });
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, `DPoP ${accessToken}`), 401,
        jsonRpc("initialize", {}), async (res) => {
            const challenge = String(res.headers["www-authenticate"]);
            await cas.log(`Challenge: ${challenge}`);
            assert(challenge.startsWith("DPoP error=\"invalid_dpop_proof\""), challenge);
            assert(challenge.includes("algs="), challenge);
            assert(challenge.includes("resource_metadata="), challenge);
        });
}

async function introspect(accessToken) {
    const credentials = `${encodeURIComponent("mcp-agent")}:${encodeURIComponent("mcp-agent+secret%value&1")}`;
    const body = await cas.doRequest(`https://localhost:8443/cas/oidc/introspect?token=${accessToken}`, "GET", {
        "Authorization": `Basic ${btoa(credentials)}`,
        "Content-Type": "application/json",
        "Accept": "application/json"
    }, 200);
    return JSON.parse(body);
}

/**
 * Finds the tokens of a person by username, which must match exactly as session lookups do, then revokes them: they must
 * be gone from the registry, refused by the MCP endpoint and reported inactive by introspection.
 */
async function verifyTokensOfPerson() {
    await cas.separator();
    const accessToken = await requestAccessToken("openid mcp:read");
    const bearer = `Bearer ${accessToken}`;
    await initialize(bearer);
    assert((await introspect(accessToken)).active === true);

    await cas.log("Find the tokens of a person by username");
    const admin = await initialize();
    const found = await callTool(admin, "findOAuthTokens", {username: "casuser"});
    assert(found.count >= 1 && found.tokens.length === Math.min(found.count, 100), JSON.stringify(found));
    assert(found.tokens.every((token) => token.principal === "casuser" && token.clientId === "mcp-agent"
        && token.kind === "ACCESS_TOKEN" && token.reference.startsWith("token:")), JSON.stringify(found));
    assert(!JSON.stringify(found).includes(accessToken), "Tokens must never be returned");
    const forClient = await callTool(admin, "findOAuthTokens", {username: "casuser", clientId: "mcp-agent"});
    assert(forClient.count === found.count, JSON.stringify(forClient));

    await cas.log("Usernames match exactly, as they do when sessions are looked up");
    const otherCase = await callTool(admin, "findOAuthTokens", {username: "CASUSER"});
    assert(otherCase.count === 0 && otherCase.reason === undefined, JSON.stringify(otherCase));

    const operator = await initialize(MCP_OPERATOR);
    const notRevoked = await callTool(operator, "revokeOAuthTokens", {username: "CASUSER"}, MCP_OPERATOR);
    assert(notRevoked.accessTokens === 0 && notRevoked.refreshTokens === 0, JSON.stringify(notRevoked));
    assert((await introspect(accessToken)).active === true, "Revoking another spelling of the username must leave the tokens alone");

    await cas.log("Revoke the tokens of the person");
    const revoked = await callTool(operator, "revokeOAuthTokens", {username: "casuser"}, MCP_OPERATOR);
    assert(revoked.accessTokens === found.count && revoked.refreshTokens === 0 && revoked.reason === undefined, JSON.stringify(revoked));
    assert((await callTool(admin, "findOAuthTokens", {username: "casuser"})).count === 0);
    assert((await introspect(accessToken)).active === false, "A revoked token must be reported inactive");
    await cas.doRequest(MCP_ENDPOINT, "POST", mcpHeaders(undefined, bearer), 401, jsonRpc("initialize", {}), async (res) => {
        const challenge = String(res.headers["www-authenticate"]);
        await cas.log(`Challenge: ${challenge}`);
        assert(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
    });
}

async function verifyClientIdMetadataDocuments(sessionId) {
    await cas.separator();
    const configuration = JSON.parse(await cas.doRequest("https://localhost:8443/cas/oidc/.well-known/openid-configuration",
        "GET", {"Accept": "application/json"}, 200));
    assert(configuration.client_id_metadata_document_supported === true);
    assert(configuration.scopes_supported.includes("mcp:read") && configuration.scopes_supported.includes("mcp:write"),
        "MCP scopes must be supported without being listed among the discovery scopes");
    const clientId = "https://localhost:8443/cas/actuator/info";
    const authorize = `https://localhost:8443/cas/oidc/authorize?response_type=code&client_id=${encodeURIComponent(clientId)}`
        + `&redirect_uri=${encodeURIComponent("http://127.0.0.1:3000/callback")}&scope=openid`
        + "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256";
    await cas.doRequest(authorize, "GET", {}, 0);
    const client = await callTool(sessionId, "findOidcClient", {clientId: clientId});
    assert(client.reason !== undefined, "A client id on a loopback address must not be registered");
}

async function verifyPreviewsResourcesAndPrompts(sessionId) {
    await cas.separator();
    await cas.log("Preview the SAML2 response a service provider would receive");
    const preview = await callTool(sessionId, "previewSamlResponse", {username: "casuser", entityId: "https://sp.example.org/mcp"});
    assert(preview.reason === undefined, JSON.stringify(preview));
    assert(preview.nameId !== undefined && preview.issuer === "https://cas.apereo.org/saml/idp", JSON.stringify(preview));
    assert(preview.audiences.includes("https://sp.example.org/mcp") && preview.destination !== undefined, JSON.stringify(preview));
    const unknown = await callTool(sessionId, "previewSamlResponse", {username: "casuser", entityId: "https://unknown.example.net/sp"});
    assert(unknown.reason !== undefined);

    const lint = await callTool(sessionId, "lintServices", {});
    assert(lint.checkedServices >= 4 && lint.count === lint.findings.length, JSON.stringify(lint));

    await cas.separator();
    await cas.log("Read the documents CAS publishes as an identity provider as resources");
    await cas.doRequest("https://localhost:8443/cas/idp/metadata", "GET", {}, 200);
    const uris = (await send(sessionId, "resources/list", {})).resources.map((resource) => resource.uri);
    for (const uri of ["cas://oidc/discovery", "cas://oidc/jwks", "cas://saml/idp-metadata"]) {
        assert(uris.includes(uri), `Resource ${uri} must be listed`);
    }
    const discovery = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://oidc/discovery"})).contents[0].text);
    assert(discovery.issuer === "https://localhost:8443/cas/oidc", JSON.stringify(discovery));
    const jwks = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://oidc/jwks"})).contents[0].text);
    assert(jwks.keys.length > 0 && jwks.keys.every((key) => key.d === undefined), "Private key material must not be returned");
    const metadata = (await send(sessionId, "resources/read", {uri: "cas://saml/idp-metadata"})).contents[0].text;
    assert(metadata.includes("https://cas.apereo.org/saml/idp"), metadata);
    for (const uri of ["cas://mfa/providers", "cas://health"]) {
        assert(uris.includes(uri), `Resource ${uri} must be listed`);
    }
    const casHealth = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://health"})).contents[0].text);
    assert(casHealth.components !== undefined && Array.isArray(casHealth.failing), JSON.stringify(casHealth));
    const providers = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://mfa/providers"})).contents[0].text);
    assert(providers.count === providers.providers.length, JSON.stringify(providers));
    const flow = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://webflow/login"})).contents[0].text);
    assert(flow.flowId === "login" && flow.stateCount > 0, JSON.stringify(flow));
    const history = JSON.parse((await send(sessionId, "resources/read", {uri: "cas://service-history/2003"})).contents[0].text);
    assert(history.reason !== undefined || history.serviceId === 2003, JSON.stringify(history));
    const flows = await send(sessionId, "completion/complete",
        {ref: {type: "ref/resource", uri: "cas://webflow/{flowId}"}, argument: {name: "flowId", value: "log"}});
    assert(flows.completion.values.includes("login"), JSON.stringify(flows));

    await cas.separator();
    await cas.log("Preview the OpenID Connect claims a client would receive");
    const claims = await callTool(sessionId, "previewOidcClaims", {username: "casuser", clientId: "mcp-client"});
    assert(claims.reason === undefined && claims.subject === "casuser", JSON.stringify(claims));
    assert.deepStrictEqual(claims.scopes.map((scope) => scope.scope), ["openid", "profile"]);
    const outcomes = await callTool(sessionId, "previewOidcClaims", {username: "casuser", clientId: "mcp-client", scopes: "mcp:read unknown"});
    assert.deepStrictEqual(outcomes.scopes.map((scope) => scope.outcome), ["NOT_REGISTERED", "NOT_SUPPORTED"]);

    await cas.separator();
    await cas.log("List the prompts and complete the client id of the audit prompt");
    const prompts = (await send(sessionId, "prompts/list", {})).prompts.map((prompt) => prompt.name);
    for (const name of ["onboardOidcClient", "respondToCompromisedAccount", "deploymentHealthReview"]) {
        assert(prompts.includes(name), `Prompt ${name} must be listed`);
    }
    const health = await send(sessionId, "prompts/get", {name: "deploymentHealthReview"});
    assert(health.messages[0].content.text.includes("lintServices"));
    const completion = await send(sessionId, "completion/complete",
        {ref: {type: "ref/prompt", name: "auditOidcClient"}, argument: {name: "clientId", value: "mcp-"}});
    assert(completion.completion.values.includes("mcp-client"), JSON.stringify(completion));
    const applications = await send(sessionId, "completion/complete",
        {ref: {type: "ref/prompt", name: "diagnoseLoginFailure"}, argument: {name: "service", value: "anything/oidc"}});
    assert(applications.completion.values.includes("https://localhost:9859/anything/oidc"), JSON.stringify(applications));
}

async function verifySigningKeyRotation() {
    await cas.separator();
    await cas.log("Rotate the OpenID Connect signing keys");
    const operator = await initialize(MCP_OPERATOR);
    const rotated = await callTool(operator, "rotateSigningKeys", {action: "rotate"}, MCP_OPERATOR);
    assert(rotated.keys.some((key) => key.state === "CURRENT") && rotated.keys.some((key) => key.state === "PREVIOUS"),
        JSON.stringify(rotated));
    const allowed = ["algorithm", "keyId", "keyType", "state", "use"];
    assert(rotated.keys.every((key) => Object.keys(key).every((field) => allowed.includes(field))), "Only key metadata may be returned");
    const refused = await callTool(operator, "rotateSigningKeys", {action: "delete"}, MCP_OPERATOR);
    assert(refused.reason !== undefined);
}

(async () => {
    const sessionId = await initialize();
    const tools = (await send(sessionId, "tools/list", {})).tools.map((tool) => tool.name);
    await cas.log(`Available tools: ${tools}`);
    for (const tool of ["resolveSamlMetadata", "findOidcClient", "checkOidcClientResource", "listJwksKeys", "previewOidcClaims"]) {
        assert(tools.includes(tool), `Tool ${tool} must be listed when SAML2 and OpenID Connect are included`);
    }
    assert(!tools.includes("findConsentDecisions"));

    await cas.separator();
    const metadata = await callTool(sessionId, "resolveSamlMetadata", {entityId: "https://sp.example.org/mcp"});
    assert(metadata.resolved === true);
    assert(metadata.registeredService.id === 2001);
    const sp = metadata.serviceProvider;
    assert(sp.wantAssertionsSigned === true);
    assert(sp.authnRequestsSigned === false);
    assert(sp.nameIdFormats.includes("urn:oasis:names:tc:SAML:2.0:nameid-format:persistent"));
    assert(sp.assertionConsumerServices.length === 1);
    assert(sp.assertionConsumerServices[0].location === "https://localhost:9859/anything/saml/acs");
    assert(sp.assertionConsumerServices[0].default === true);
    assert(sp.singleLogoutServices[0].location === "https://localhost:9859/anything/saml/slo");
    const signing = sp.keys.find((key) => key.use === "SIGNING");
    assert(signing !== undefined);
    assert(signing.certificates[0].subject.includes("CN=sp.example.org"));
    assert(signing.certificates[0].expired === false);

    const broken = await callTool(sessionId, "resolveSamlMetadata", {entityId: "https://broken.example.org/mcp"});
    assert(broken.resolved === false);
    assert(broken.registeredService.id === 2002);
    assert(broken.error !== undefined || broken.reason !== undefined);

    const unknown = await callTool(sessionId, "resolveSamlMetadata", {entityId: "https://unknown.example.net/sp"});
    assert(unknown.resolved === false && unknown.reason.startsWith("No SAML2 service provider registration"));

    await cas.separator();
    const client = await callTool(sessionId, "findOidcClient", {clientId: "mcp-client"});
    assert(client.id === 2003);
    assert(client.issuer === "https://localhost:8443/cas/oidc");
    assert(client.clientSecretConfigured === true);
    assert(client.scopes.includes("openid"));
    assert(client.supportedGrantTypes.includes("authorization_code"));
    assert(client.idTokenSigningAlg === "RS256");
    assert(!JSON.stringify(client).includes("mcp-client-secret-value"), "Client secrets must not be returned");
    const definition = await send(sessionId, "tools/call", {name: "findService", arguments: {serviceId: 2003}});
    const definitionText = definition.content[0].text;
    assert(!definitionText.includes("mcp-client-secret-value"), "Client secrets must be redacted from service definitions");
    assert(JSON.parse(definitionText).clientSecrets === "<redacted>");
    const missingClient = await callTool(sessionId, "findOidcClient", {clientId: "unknown"});
    assert(missingClient.reason !== undefined);
    assert.deepStrictEqual(client.allowedResources, ["https://localhost:9859/anything/(api|reports)"]);

    const allowedResource = await callTool(sessionId, "checkOidcClientResource",
        {clientId: "mcp-client", resource: "https://localhost:9859/anything/api"});
    assert(allowedResource.allowed === true);
    assert(allowedResource.matchedPattern === "https://localhost:9859/anything/(api|reports)");
    assert.deepStrictEqual(allowedResource.audience, ["mcp-client", "https://localhost:9859/anything/api"]);
    const refusedResource = await callTool(sessionId, "checkOidcClientResource",
        {clientId: "mcp-client", resource: "https://localhost:9859/anything/admin"});
    assert(refusedResource.allowed === false);
    assert(refusedResource.reason !== undefined);
    const mcpResource = await callTool(sessionId, "checkOidcClientResource",
        {clientId: "mcp-client", resource: "https://localhost:8443/cas/mcp"});
    assert(mcpResource.allowed === true);
    assert(mcpResource.matchedBy === "cas.authn.oauth.core.allowed-resources");
    assert(allowedResource.matchedBy === "client");

    const keys = await callTool(sessionId, "listJwksKeys", {});
    assert(keys.issuer === "https://localhost:8443/cas/oidc");
    assert(keys.count > 0);
    assert(keys.keys.some((key) => key.state === "CURRENT"));
    const allowed = ["algorithm", "keyId", "keyType", "state", "use"];
    assert(keys.keys.every((key) => Object.keys(key).every((field) => allowed.includes(field))),
        "Only key metadata may be returned");

    await verifyAccessTokens();
    await verifyDPoPAccessTokens();
    await verifyTokensOfPerson();
    await verifyClientIdMetadataDocuments(sessionId);
    await verifyPreviewsResourcesAndPrompts(sessionId);
    await verifySigningKeyRotation();
})();
