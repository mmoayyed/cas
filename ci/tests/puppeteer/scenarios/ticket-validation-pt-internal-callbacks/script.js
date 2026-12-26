const assert = require("assert");
const cas = require("../../cas.js");
const path = require("path");
const fs = require("fs");
const crypto = require("crypto");
const querystring = require("querystring");

const PROXYING_SERVICE = "https://localhost:9859/anything/proxying";
const PGT_URL = "https://localhost:9859/anything/pgt";
const REDIRECT_URI = "https://localhost:9859/anything/oauth";
const AUTHORIZE_URL = "https://localhost:8443/cas/oauth2.0/authorize?client_id=client&response_type=code"
    + `&redirect_uri=${encodeURIComponent(REDIRECT_URI)}&state=pt4callback`;
const CALLBACK_URL = "https://localhost:8443/cas/oauth2.0/callbackAuthorize";

/**
 * Obtains a proxy-granting ticket for the proxying service: its service ticket is validated with a callback URL, and the
 * proxy-granting ticket comes back encrypted with the public key of the service. The RSA padding is removed here rather
 * than by Node, which no longer decrypts PKCS#1 v1.5 padding.
 *
 * @param page the page, with a single sign-on session
 * @returns the proxy-granting ticket
 */
async function proxyGrantingTicket(page) {
    await cas.gotoLogin(page, PROXYING_SERVICE);
    const ticket = await cas.assertTicketParameter(page);
    const body = await cas.doRequest(`https://localhost:8443/cas/p3/proxyValidate?service=${PROXYING_SERVICE}&ticket=${ticket}&pgtUrl=${PGT_URL}`);
    await cas.log(body);
    const encrypted = body.match(/<cas:proxyGrantingTicket>(.*?)<\/cas:proxyGrantingTicket>/)[1];
    const decrypted = crypto.privateDecrypt(
        {
            key: fs.readFileSync(path.join(__dirname, "private.key"), "utf8"),
            padding: crypto.constants.RSA_NO_PADDING
        },
        Buffer.from(encrypted, "base64")
    ).toString("utf8");
    const pgt = decrypted.substring(decrypted.indexOf("PGT-"));
    assert(pgt.startsWith("PGT-"), `No proxy-granting ticket was released: ${decrypted}`);
    return pgt;
}

/**
 * Requests a proxy ticket for a target service.
 *
 * @param target the proxied service
 * @param pgt the proxy-granting ticket
 * @returns the proxy ticket, or undefined if CAS refused to issue one
 */
async function proxyTicket(target, pgt) {
    const body = await cas.doRequest(`https://localhost:8443/cas/proxy?targetService=${encodeURIComponent(target)}&pgt=${pgt}`, "GET", {}, 0);
    await cas.log(body);
    return body.match(/<cas:proxyTicket>(.*?)<\/cas:proxyTicket>/)?.[1];
}

/**
 * Starts the authorization request of the OAuth client in a browser without a single sign-on session: CAS saves the
 * request and sends the browser to its login form, with its OAuth callback as the service.
 *
 * @param page a page without a single sign-on session
 * @returns the callback URL CAS gave its login form as the service
 */
async function startAuthorization(page) {
    await cas.goto(page, AUTHORIZE_URL);
    await cas.sleep(1000);
    await cas.logPage(page);
    await cas.assertVisibility(page, "#username");
    const callback = new URL(page.url()).searchParams.get("service");
    assert(callback !== null && callback.startsWith(`${CALLBACK_URL}?`), `The login form must name the OAuth callback as its service: ${page.url()}`);
    return callback;
}

/**
 * The REST protocol issues service tickets from ticket-granting tickets only: a proxy-granting ticket named in its place
 * is refused, as an invalid ticket, for any service, the OAuth callback included.
 *
 * @param pgt the proxy-granting ticket
 * @param callback the OAuth callback URL
 */
async function verifyRestRefusesProxyGrantingTickets(pgt, callback) {
    const headers = (body) => ({
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded",
        "Content-Length": Buffer.byteLength(body)
    });
    const credentials = querystring.stringify({username: "casuser", password: "Mellon"});
    const tgt = await cas.doRequest("https://localhost:8443/cas/v1/tickets", "POST", headers(credentials), 201, credentials);
    assert(tgt.startsWith("TGT-"), `Unexpected ticket-granting ticket: ${tgt}`);

    const service = querystring.stringify({service: callback});
    const serviceTicket = await cas.doRequest(`https://localhost:8443/cas/v1/tickets/${tgt}`, "POST", headers(service), 200, service);
    await cas.log(`Service ticket from the ticket-granting ticket: ${serviceTicket}`);
    assert(serviceTicket.startsWith("ST-"), `A ticket-granting ticket must issue a service ticket: ${serviceTicket}`);

    await cas.log("A proxy-granting ticket in its place issues no service ticket");
    const refused = await cas.doRequest(`https://localhost:8443/cas/v1/tickets/${pgt}`, "POST", headers(service), 404, service);
    await cas.log(`Answer for the proxy-granting ticket: ${refused}`);
    assert(!refused.includes("ST-"), `A proxy-granting ticket must not issue a service ticket: ${refused}`);
    assert(refused.includes("could not be found or is considered invalid"), refused);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    const pgt = await proxyGrantingTicket(page);
    await cas.log(`Proxy-granting ticket: ${pgt}`);

    await cas.separator();
    await cas.log("A proxy ticket issued for the OAuth callback does not sign the browser in to the OAuth client");
    const context = await browser.createBrowserContext();
    const victim = await context.newPage();
    const callback = await startAuthorization(victim);
    const pt = await proxyTicket(callback, pgt);
    assert(pt !== undefined && pt.startsWith("PT-"), "CAS must issue the proxy ticket, so that only the callback can refuse it");
    const response = await cas.goto(victim, `${callback}&ticket=${pt}`);
    await cas.sleep(2000);
    await cas.logPage(victim);
    await cas.log(`Callback answered ${response.status()}`);
    assert.equal(response.status(), 401);
    assert(victim.url().startsWith(CALLBACK_URL), `The browser must stay at the callback: ${victim.url()}`);
    assert(!victim.url().startsWith(REDIRECT_URI), "The browser must not reach the redirect URI");
    assert(new URL(victim.url()).searchParams.get("code") === null, "No code may be issued");

    await cas.separator();
    await cas.log("The browser is still not signed in: the authorization request asks for a login, which then issues a code");
    await startAuthorization(victim);
    await cas.loginWith(victim);
    await cas.sleep(2000);
    await cas.logPage(victim);
    await cas.assertPageUrlStartsWith(victim, REDIRECT_URI);
    const code = await cas.assertParameter(victim, "code");
    assert(code.startsWith("OC-"), `Unexpected code: ${code}`);
    assert.equal(await cas.assertParameter(victim, "state"), "pt4callback");
    await context.close();

    await cas.separator();
    await verifyRestRefusesProxyGrantingTickets(pgt, callback);
    await cas.closeBrowser(browser);
})();
