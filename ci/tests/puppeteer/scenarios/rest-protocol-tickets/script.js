const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");

const TICKETS_URL = "https://localhost:8443/cas/v1/tickets";
const SERVICE = "https://github.com/apereo/cas";
/**
 * Services of the refusal checks are matched by the default HTTPS service definition. Nothing listens
 * on them, so the back-channel logout CAS sends when a ticket-granting ticket is deleted goes nowhere.
 */
const LOCAL_SERVICE = "https://localhost:9859/anything/rest-tickets";
const OTHER_LOCAL_SERVICE = "https://localhost:9859/anything/rest-tickets-other";

(async () => {
    const formData = {
        username: "casuser",
        password: "Mellon"
    };
    const postData = querystring.stringify(formData);

    const tgt = await executeRequest(TICKETS_URL, "POST", 201, "application/x-www-form-urlencoded", postData);
    await cas.log(tgt);
    assert(tgt !== undefined);

    await executeRequest(`${TICKETS_URL}/${tgt}`, "GET", 200);
    const st = await executeRequest(`${TICKETS_URL}/${tgt}`, "POST", 200, "application/x-www-form-urlencoded", `service=${SERVICE}`);
    await cas.log(st);
    assert(st !== undefined);

    await executeRequest(`${TICKETS_URL}/${st}`, "GET", 200);
    await cas.doDelete(`${TICKETS_URL}/${st}`);
    await cas.sleep(2000);
    await cas.doDelete(`${TICKETS_URL}/${tgt}`);
    await executeRequest(`${TICKETS_URL}/${tgt}`, "GET", 404);

    await verifyMissingParameters();
    await verifyServiceTicketRefusals();
    await verifyServiceTicketValidation();
    await verifyTicketGrantingTicketDeletion();
    await verifyBadCredentialsAndThrottling();
})();

async function createTicketGrantingTicket(username = "casuser", password = "Mellon", statusCode = 201) {
    const body = querystring.stringify({username, password});
    return executeRequest(TICKETS_URL, "POST", statusCode, "application/x-www-form-urlencoded", body);
}

async function createServiceTicket(tgt, service = LOCAL_SERVICE, statusCode = 200) {
    return executeRequest(`${TICKETS_URL}/${tgt}`, "POST", statusCode,
        "application/x-www-form-urlencoded", querystring.stringify({service}));
}

/**
 * DefaultRestAuthenticationService refuses a request it cannot extract credentials from with
 * BadRestRequestException, which TicketGrantingTicketResource answers with 400.
 */
async function verifyMissingParameters() {
    await cas.log("Requesting a ticket-granting ticket without credentials");
    let body = await executeRequest(TICKETS_URL, "POST", 400, "application/x-www-form-urlencoded", "");
    assert(body.includes("No credentials can be extracted"));
    body = await executeRequest(TICKETS_URL, "POST", 400, "application/x-www-form-urlencoded", "username=casuser");
    assert(body.includes("No credentials can be extracted"));
    body = await executeRequest(TICKETS_URL, "POST", 400, "application/x-www-form-urlencoded", "password=Mellon");
    assert(body.includes("No credentials can be extracted"));

    await cas.log("Requesting a service ticket without a service");
    const tgt = await createTicketGrantingTicket();
    body = await executeRequest(`${TICKETS_URL}/${tgt}`, "POST", 400, "application/x-www-form-urlencoded", "");
    assert(body.includes("unspecified or unrecognized"));
    await cas.doRequest(`${TICKETS_URL}/${tgt}`, "DELETE", {}, 200);
}

async function verifyServiceTicketRefusals() {
    const tgt = await createTicketGrantingTicket();
    await cas.log("Requesting a service ticket for a service that is not registered");
    await createServiceTicket(tgt, "http://unregistered.example.org/app", 403);

    await cas.log("Requesting a service ticket from a ticket-granting ticket that does not exist");
    const unknownTgt = "TGT-1-UnknownTicketGrantingTicket-localhost";
    let body = await createServiceTicket(unknownTgt, LOCAL_SERVICE, 404);
    assert(body.includes("could not be found or is considered invalid"));
    body = await executeRequest(`${TICKETS_URL}/${unknownTgt}`, "GET", 404);
    assert(body.includes("Ticket could not be found"));

    await cas.log("Requesting a service ticket with a service ticket in place of the ticket-granting ticket");
    const st = await createServiceTicket(tgt);
    assert(st.startsWith("ST-"));
    body = await createServiceTicket(st, LOCAL_SERVICE, 404);
    assert(body.includes("could not be found or is considered invalid"));
    await cas.doRequest(`${TICKETS_URL}/${tgt}`, "DELETE", {}, 200);
}

async function verifyServiceTicketValidation() {
    const tgt = await createTicketGrantingTicket();

    await cas.log("Validating a service ticket issued over REST, then replaying it");
    let st = await createServiceTicket(tgt);
    let json = await cas.validateTicket(LOCAL_SERVICE, st);
    assert.equal(json.serviceResponse.authenticationSuccess.user, "casuser");
    json = await cas.validateTicket(LOCAL_SERVICE, st);
    assert.equal(json.serviceResponse.authenticationFailure.code, "INVALID_TICKET");

    await cas.log("Validating a service ticket for another service consumes it");
    st = await createServiceTicket(tgt);
    json = await cas.validateTicket(OTHER_LOCAL_SERVICE, st);
    assert.equal(json.serviceResponse.authenticationFailure.code, "INVALID_SERVICE");
    json = await cas.validateTicket(LOCAL_SERVICE, st);
    assert.equal(json.serviceResponse.authenticationFailure.code, "INVALID_TICKET");
    await cas.doRequest(`${TICKETS_URL}/${tgt}`, "DELETE", {}, 200);
}

async function verifyTicketGrantingTicketDeletion() {
    const tgt = await createTicketGrantingTicket();
    const st = await createServiceTicket(tgt, OTHER_LOCAL_SERVICE);

    await cas.log(`Deleting ticket-granting ticket ${tgt}`);
    await cas.doRequest(`${TICKETS_URL}/${tgt}`, "DELETE", {"Accept": "application/json"}, 200);
    await executeRequest(`${TICKETS_URL}/${tgt}`, "GET", 404);
    const body = await createServiceTicket(tgt, LOCAL_SERVICE, 404);
    assert(body.includes("could not be found or is considered invalid"));

    await cas.log("A service ticket issued before the ticket-granting ticket was deleted is no longer valid");
    const json = await cas.validateTicket(OTHER_LOCAL_SERVICE, st);
    assert.equal(json.serviceResponse.authenticationFailure.code, "INVALID_TICKET");
}

/**
 * Bad credentials are answered by RestResourceUtils.createResponseEntityForAuthnFailure: 401 with the
 * handler errors under authentication_exceptions, each as "message:translated message". Throttling covers
 * /v1/** (CasRestThrottleConfiguration); a 401 is recorded as a failure for the address and username, and
 * with a threshold of 2 per 10 seconds the attempts after two failures are refused with 429, even with the
 * right password, until 10 seconds have passed since the first failure.
 */
async function verifyBadCredentialsAndThrottling() {
    await cas.log("Requesting a ticket-granting ticket for an unknown user");
    let body = await createTicketGrantingTicket("unknown-rest-user", "Mellon", 401);
    assert(body.includes("authentication_exceptions"));
    assert(body.includes("unknown-rest-user not found in backing map"));
    assert(body.includes("Your account is not recognized"));

    await cas.log("Requesting a ticket-granting ticket with a wrong password");
    body = await createTicketGrantingTicket("casuser", "BadPassw0rd", 401);
    assert(body.includes("authentication_exceptions"));
    assert(body.includes("Authentication Failure"));
    assert(body.includes("likely due to invalid credentials"));
    assert(!body.includes("TGT-"));
    await createTicketGrantingTicket("casuser", "BadPassw0rd", 401);

    await cas.log("The next attempt for the same user is throttled, whatever the password");
    await createTicketGrantingTicket("casuser", "Mellon", 429);
    await createTicketGrantingTicket("casuser", "BadPassw0rd", 429);

    await cas.log("Waiting for the failure range to pass");
    await cas.sleep(11000);
    const tgt = await createTicketGrantingTicket();
    assert(tgt.startsWith("TGT-"));
    await cas.doRequest(`${TICKETS_URL}/${tgt}`, "DELETE", {}, 200);
}

async function executeRequest(url, method, statusCode, contentType = "application/x-www-form-urlencoded", requestBody = undefined) {
    return cas.doRequest(url, method,
        {
            "Accept": "application/json",
            "Content-Length": requestBody === undefined ? 0 : Buffer.byteLength(requestBody),
            "Content-Type": contentType
        },
        statusCode, requestBody);
}
