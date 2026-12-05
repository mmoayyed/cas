
const assert = require("assert");
const https = require("https");
const cas = require("../../cas.js");

const LOGIN_URL = "https://localhost:8443/cas/login";

function httpGet(url, headers = {}) {
    return new Promise((resolve, reject) => {
        const request = https.request(url, {method: "GET", headers, rejectUnauthorized: false}, (response) => {
            response.resume();
            response.on("end", () => resolve({status: response.statusCode, headers: response.headers}));
        });
        request.on("error", reject);
        request.end();
    });
}

async function verifyPortRedirect() {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.goto(page, "http://localhost:8080/cas/login");
    await cas.logPage(page);
    await cas.assertPageUrl(page, "https://localhost:8443/cas/login");
    await cas.assertVisibility(page, "#username");
    await cas.assertVisibility(page, "#password");
    await cas.closeBrowser(browser);
}

/*
 * A request cannot come from another address on the runner, so the client address is given the way CAS reads it
 * behind a proxy: the filter checks the address of the client info, which comes from the header named by
 * cas.audit.engine.alternate-client-addr-header-name (X-Forwarded-For by default).
 */
async function verifyRemoteAddress() {
    await cas.log("The loopback address is in the allowed list");
    let response = await httpGet(LOGIN_URL);
    assert.equal(response.status, 200);

    await cas.log("An address matching the denied pattern is refused");
    response = await httpGet(LOGIN_URL, {"X-Forwarded-For": "10.6.6.6"});
    assert.equal(response.status, 401);

    await cas.log("An address that matches no allowed pattern is refused");
    response = await httpGet(LOGIN_URL, {"X-Forwarded-For": "10.7.7.7"});
    assert.equal(response.status, 401);

    /*
     * Not asserted: since the header is trusted from any client, a direct client sending an allowed address in
     * X-Forwarded-For passes the filter. Reported as a security finding; the header must only be trusted from a proxy.
     */
}

async function verifyBasicAuthentication() {
    await cas.log("Pages outside the protected pattern stay open");
    let response = await httpGet(LOGIN_URL);
    assert.equal(response.status, 200);

    await cas.log("The protected pattern asks for basic authentication");
    response = await httpGet("https://localhost:8443/cas/basic-protected");
    assert.equal(response.status, 401);
    const challenge = response.headers["www-authenticate"];
    assert(challenge !== undefined && challenge.startsWith("Basic "), `Expected a basic challenge, but got ${challenge}`);

    await cas.log("CAS accounts are not users of the container realm, so their credentials are refused");
    const credentials = Buffer.from("casuser:Mellon").toString("base64");
    response = await httpGet("https://localhost:8443/cas/basic-protected", {"Authorization": `Basic ${credentials}`});
    assert.equal(response.status, 401);
}

(async () => {
    await verifyPortRedirect();
    switch (process.env.SCENARIO_VARIATION) {
    case "remote-addr":
        await verifyRemoteAddress();
        break;
    case "basic-authn":
        await verifyBasicAuthentication();
        break;
    default:
        throw new Error(`Unknown variation ${process.env.SCENARIO_VARIATION}`);
    }
})();
