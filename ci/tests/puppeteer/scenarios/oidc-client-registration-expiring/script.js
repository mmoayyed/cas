const cas = require("../../cas.js");
const assert = require("assert");

(async () => {
    await cas.doDelete("https://localhost:8443/cas/actuator/registeredServices", 200);
    
    let service = {
        "redirect_uris": ["https://apereo.github.io"],
        "client_name": "Apereo Blog",
        "contacts": ["cas@example.org"],
        "grant_types": ["client_credentials"]
    };
    let body = JSON.stringify(service, undefined, 2);
    await cas.log(`Sending ${body}`);
    let result = await cas.doRequest("https://localhost:8443/cas/oidc/register", "POST",
        {
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 201, body);
    assert(result !== null);
    const entity = JSON.parse(result.toString());
    await cas.log(entity);
    assert(entity.client_id !== undefined);
    assert(entity.client_secret !== undefined);
    await cas.log("Using registration entry to get a token...");
    await executeRequest(entity.client_id, entity.client_secret, false);
    await cas.sleep(5000);
    await cas.log("Reusing a now-expired registration entry to get a token, which must fail...");
    await executeRequest(entity.client_id, entity.client_secret, true);

    await cas.log("Updating registration entity to renew client secret");
    await cas.separator();
    service = {
        "redirect_uris": ["https://apereo.github.io"],
        "client_name": "Apereo Blog Updated Now",
        "contacts": ["cas@example.org", "new@example.org"],
        "grant_types": ["client_credentials"]
    };
    body = JSON.stringify(service, undefined, 2);
    await cas.log(`Sending ${body}`);

    result = await cas.doRequest(entity.registration_client_uri, "PATCH", {
        "Authorization": `Bearer ${entity.registration_access_token}`,
        "Content-Length": body.length,
        "Content-Type": "application/json"
    }, 200, body);
    const updatedEntity = JSON.parse(result.toString());
    await cas.log("Using the client secret renewed by the update right away, before it expires...");
    await executeRequest(entity.client_id, updatedEntity.client_secret, false);
    await cas.log(updatedEntity);
    assert(updatedEntity.client_secret !== undefined);
    assert(entity.client_secret !== updatedEntity.client_secret);
    assert(updatedEntity.client_name === service.client_name);
    assert(updatedEntity.contacts.length === service.contacts.length);
    assert(entity.client_id === updatedEntity.client_id);
    await cas.log("The client secret replaced by the update must be refused...");
    await executeRequest(entity.client_id, entity.client_secret, true);
    await verifyStoredClientSecret(entity.client_id, updatedEntity.client_secret);

    await cas.separator();
    await cas.log("Letting the renewed client secret expire, so that reading the client configuration renews it again");
    await cas.sleep(5000);
    await executeRequest(entity.client_id, updatedEntity.client_secret, true);
    const renewedAfter = Math.floor(Date.now() / 1000);
    result = await cas.doRequest(entity.registration_client_uri, "GET", {
        "Authorization": `Bearer ${entity.registration_access_token}`
    }, 200);
    const readEntity = JSON.parse(result.toString());
    await cas.log("Using the client secret renewed by reading the client configuration right away, before it expires...");
    await executeRequest(entity.client_id, readEntity.client_secret, false);
    await cas.log(readEntity);
    assert(readEntity.client_secret !== undefined);
    assert(readEntity.client_secret !== updatedEntity.client_secret);
    assert(readEntity.client_secret !== entity.client_secret);
    assert(readEntity.client_id === entity.client_id);
    assert(readEntity.client_secret_expires_at > renewedAfter);
    await cas.log("The client secret replaced by reading the client configuration must be refused...");
    await executeRequest(entity.client_id, updatedEntity.client_secret, true);
    await verifyStoredClientSecret(entity.client_id, readEntity.client_secret);
})();

function unwrapTypedList(value) {
    return Array.isArray(value) && value.length === 2 && typeof value[0] === "string" ? value[1] : value;
}

async function verifyStoredClientSecret(clientId, clientSecret) {
    const response = await cas.doRequest("https://localhost:8443/cas/actuator/registeredServices", "GET", {
        "Accept": "application/json"
    }, 200);
    const services = unwrapTypedList(JSON.parse(response.toString()));
    const registered = services.find((entry) => entry.clientId === clientId);
    assert(registered !== undefined, `No registered service for client ${clientId}`);
    const secrets = unwrapTypedList(registered.clientSecrets);
    await cas.log(`Stored client secrets: ${JSON.stringify(secrets)}`);
    assert.equal(secrets.length, 1);
    assert(secrets[0].value.startsWith("{cas-cipher}"), "The renewed client secret is not stored encrypted");
    assert(!secrets[0].value.includes(clientSecret), "The stored client secret carries the secret in clear text");
}

async function executeRequest(clientId, clientSecret, expectFailure) {
    const params = "&grant_type=client_credentials&scope=openid";
    const url = `https://localhost:8443/cas/oidc/token?${params}`;
    await cas.log(`Calling ${url}`);

    let accessToken = undefined;
    let failure = undefined;
    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa(`${clientId}:${clientSecret}`)}`
    }, async (res) => {
        accessToken = res.data.access_token;
    }, (error) => {
        failure = error;
    });
    if (expectFailure) {
        assert(accessToken === undefined, "The client secret must be refused, yet a token was issued");
        assert(failure !== undefined && failure.response !== undefined, `Unexpected failure: ${failure}`);
        await cas.logr(`Operation has correctly failed with status: ${failure.response.status}`);
        assert.equal(failure.response.status, 401);
        assert.equal(failure.response.headers["www-authenticate"], "Basic realm=\"authentication required\"");
    } else {
        assert(failure === undefined, `Operation failed: ${failure}`);
        assert(accessToken !== undefined, "No access token was issued");
    }
}
