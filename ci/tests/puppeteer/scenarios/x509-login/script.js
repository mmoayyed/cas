
const cas = require("../../cas.js");
const assert = require("assert");
const fs = require("fs");
const https = require("https");
const path = require("path");
const request = require("request");

const SERVICE = "https://localhost:9859/anything/x509-login";
const SUBJECT_DN = "CN=mmoayyed, OU=dev, O=bft, L=mt, C=world";
const USER_AGENT = "x509-login-scenario";
const TICKET_DATABASE = path.join(__dirname, "..", "..", "overlay", path.basename(__dirname), "tickets", "registry");

/*
 * Asks CAS for a service ticket over a connection of its own, presenting the client certificate (tlsOptions) or
 * the ticket-granting cookie, and returns the response without following its redirect. Requests go over IPv4 with
 * one user agent, since the ticket-granting cookie is pinned to the client address and user agent.
 */
function requestServiceTicket(tlsOptions, cookie = undefined) {
    const url = `https://localhost:8443/cas/login?service=${encodeURIComponent(SERVICE)}`;
    const headers = {"User-Agent": USER_AGENT};
    if (cookie !== undefined) {
        headers["Cookie"] = cookie;
    }
    return new Promise((resolve, reject) => {
        const req = https.get(url, {...tlsOptions, headers: headers, family: 4, rejectUnauthorized: false, agent: false}, (res) => {
            res.resume();
            res.on("end", () => resolve({
                status: res.statusCode,
                location: res.headers.location,
                cookies: res.headers["set-cookie"] ?? []
            }));
        });
        req.on("error", reject);
        req.setTimeout(15000, () => req.destroy(new Error(`No response from ${url}`)));
    });
}

function serviceTicketFrom(response) {
    assert.equal(response.status, 302, `CAS did not redirect to the service: ${response.status}`);
    assert(response.location.startsWith(SERVICE), `Unexpected redirect to ${response.location}`);
    const ticket = new URL(response.location).searchParams.get("ticket");
    assert(ticket !== null && ticket.startsWith("ST-"), `No service ticket in ${response.location}`);
    return ticket;
}

async function validateServiceTicket(ticket) {
    const json = await cas.validateTicket(SERVICE, ticket);
    const success = json.serviceResponse.authenticationSuccess;
    assert(success !== undefined, `${ticket} was not validated: ${JSON.stringify(json)}`);
    assert.equal(success.user, SUBJECT_DN);
    assert(JSON.stringify(success.attributes.subjectDn).includes(SUBJECT_DN));
    assert(JSON.stringify(success.attributes.issuerDn).includes(SUBJECT_DN));
    assert(JSON.stringify(success.attributes.mail).includes("casuser@example.org"));
}

/*
 * The jpa variation keeps tickets in a file-based HSQLDB, whose log holds every insert as SQL: the service ticket's
 * JSON body, which embeds its ticket-granting ticket with the certificate-derived principal attributes and the
 * credential metadata, must be there before CAS reads it back to validate the ticket.
 */
async function verifyTicketStoredAsJson(ticket) {
    const files = [`${TICKET_DATABASE}.log`, `${TICKET_DATABASE}.script`];
    const expected = [ticket, "\"subjectX500Principal\"", "X509CertificateCredential"];
    let content = "";
    for (let attempt = 0; attempt < 20; attempt++) {
        content = files.filter((file) => fs.existsSync(file)).map((file) => fs.readFileSync(file, "utf8")).join("\n");
        if (expected.every((value) => content.includes(value))) {
            await cas.log(`${ticket} is stored as JSON in the JPA ticket registry`);
            return;
        }
        await cas.sleep(500);
    }
    const missing = expected.filter((value) => !content.includes(value));
    assert.fail(`The JPA ticket registry database ${TICKET_DATABASE} does not hold ${missing.join(", ")}`);
}

async function verifyServiceTickets(cert, key) {
    const variation = process.env.SCENARIO_VARIATION;
    await cas.log(`Requesting service tickets with the ${variation} ticket registry`);
    const login = await requestServiceTicket({cert: cert, key: key});
    const ticket = serviceTicketFrom(login);
    if (variation === "jpa") {
        await verifyTicketStoredAsJson(ticket);
    }
    await validateServiceTicket(ticket);

    const tgc = login.cookies.map((value) => value.split(";")[0]).find((value) => value.startsWith("TGC="));
    assert(tgc !== undefined, `No ticket-granting cookie in ${login.cookies}`);
    await cas.log("Single sign-on without the certificate issues a service ticket from the stored ticket-granting ticket");
    await validateServiceTicket(serviceTicketFrom(await requestServiceTicket({}, tgc)));
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    await page.setRequestInterception(true);
    const args = process.argv.slice(2);
    const config = JSON.parse(fs.readFileSync(args[0]));

    await cas.log(`Certificate file: ${config.trustStoreCertificateFile}`);
    await cas.log(`Private key file: ${config.trustStorePrivateKeyFile}`);

    const cert = fs.readFileSync(config.trustStoreCertificateFile);
    const key = fs.readFileSync(config.trustStorePrivateKeyFile);

    page.on("request", (interceptedRequest) => {
        const options = {
            uri: interceptedRequest.url(),
            method: interceptedRequest.method(),
            headers: interceptedRequest.headers(),
            body: interceptedRequest.postData(),
            cert: cert,
            key: key
        };

        request(options, (err, resp, body) => {
            if (err) {
                cas.logr(`Unable to call ${options.uri}`, err);
                return interceptedRequest.abort("connectionrefused");
            }

            interceptedRequest.respond({
                status: resp.statusCode,
                contentType: resp.headers["content-type"],
                headers: resp.headers,
                body: body
            });
        });

    });

    await cas.gotoLogin(page);
    await cas.sleep(5000);

    await cas.assertInnerText(page, "#content div h2", "Log In Successful");
    await cas.assertInnerTextContains(page, "#content div p", SUBJECT_DN);

    await cas.closeBrowser(browser);

    await verifyServiceTickets(cert, key);
})();
