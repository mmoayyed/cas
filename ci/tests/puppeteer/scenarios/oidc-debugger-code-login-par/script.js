
const cas = require("../../cas.js");
const assert = require("assert");

const issuer = "https://localhost:8443/cas/oidc";
const authzUrl = `${issuer}/oidcAuthorize`;
const redirectUri = "https://localhost:9859/post";
const authzHeader = `Basic ${Buffer.from("client:secret").toString("base64")}`;

function authorizationParameters(scopes, state = "st4te") {
    return "client_id=client&" +
        `redirect_uri=${redirectUri}&` +
        `scope=${encodeURIComponent(scopes)}&` +
        "response_type=code&" +
        "code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM&code_challenge_method=S256&" +
        "response_mode=form_post&" +
        `state=${encodeURIComponent(state)}&` +
        "nonce=vn4qulthnx";
}

async function pushAuthorizationRequest(scopes, state = "st4te", extraParameters = "") {
    const parameters = `${authorizationParameters(scopes, state)}${extraParameters ? `&${extraParameters}` : ""}`;
    const body = await cas.doRequest(`https://localhost:8443/cas/oidc/oidcPushAuthorize?${parameters}`, "POST", {
        "Content-Type": "application/x-www-form-urlencoded",
        "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/51.0.2704.103 Safari/537.36",
        "Authorization": authzHeader
    }, 201);
    const result = JSON.parse(body);
    await cas.log(result);
    assert(result.request_uri !== undefined);
    return result.request_uri;
}

async function authorizeWithPushedRequest(page, scopes, state = "st4te") {
    const requestUri = await pushAuthorizationRequest(scopes, state);
    const url = `${authzUrl}?client_id=client&request_uri=${requestUri}`;
    await cas.log(`Going to ${url} for scopes ${scopes}`);
    await cas.goto(page, url);
    return requestUri;
}

async function waitForRedirectUri(page, timeout = 10000) {
    const start = Date.now();
    while (!page.url().startsWith(redirectUri) && Date.now() - start < timeout) {
        await cas.sleep(500);
    }
    return page.url().startsWith(redirectUri);
}

async function readFormPostResponse(page) {
    assert(await waitForRedirectUri(page), `The authorization response was not delivered; page is at ${page.url()}`);
    await cas.sleep(500);
    const payload = JSON.parse(await cas.textContent(page, "body"));
    await cas.log(payload);
    return payload.form;
}

async function assertCodeDelivered(page) {
    const form = await readFormPostResponse(page);
    assert(form.code !== undefined);
    assert(form.nonce !== undefined);
    assert(form.iss === issuer, `Unexpected issuer ${form.iss}`);
}

/**
 * Denying consent answers the client with error=access_denied (RFC 6749, section 4.1.2.1; OpenID Connect Core 1.0,
 * section 3.1.2.6) through the response mode of the pushed request, here form_post, with the state of the pushed
 * request and the issuer (RFC 9207), and without a code.
 */
async function assertAccessDenied(page, state) {
    const form = await readFormPostResponse(page);
    assert(form.error === "access_denied", `Unexpected error ${form.error}`);
    assert(form.state === state, `Unexpected state ${form.state}`);
    assert(form.iss === issuer, `Unexpected issuer ${form.iss}`);
    assert(form.code === undefined);
}

async function assertConsentShown(page) {
    await page.waitForSelector("#allow", {visible: true, timeout: 10000});
    await cas.assertPageUrlStartsWith(page, authzUrl);
    await cas.assertVisibility(page, "#scopes");
}

async function approve(page) {
    await assertConsentShown(page);
    await cas.click(page, "#allow");
    await assertCodeDelivered(page);
}

/**
 * Consent decisions are remembered by the browser alone: the consent page keeps the approval key of the last decision
 * per client and user in IndexedDB (handleScopeApproval in cas.js) and follows the approval link by itself when the key
 * of the request matches. The approval key covers the scopes and resources of the request, including those of a
 * pushed authorization request that the authorize URL only refers to with request_uri.
 */
async function verifyRememberedConsent(page) {
    await cas.log("An approved decision is remembered: the same request is answered without asking again");
    await authorizeWithPushedRequest(page, "openid email profile");
    await assertCodeDelivered(page);
    await cas.separator();

    await cas.log("A pushed request for more scopes than were approved asks for consent again");
    const deniedState = "d3n!ed st4te";
    await authorizeWithPushedRequest(page, "openid email profile address phone", deniedState);
    await assertConsentShown(page);

    await cas.log("Denying consent answers the client with access_denied, delivers no code and remembers nothing");
    await cas.click(page, "#cancel");
    await assertAccessDenied(page, deniedState);
    await authorizeWithPushedRequest(page, "openid email profile address phone");
    await approve(page);
    await cas.separator();

    await cas.log("A remembered decision for more scopes applies to the same scopes only");
    await authorizeWithPushedRequest(page, "openid email profile address phone");
    await assertCodeDelivered(page);
    await authorizeWithPushedRequest(page, "openid email");
    await assertConsentShown(page);
}

/**
 * prompt=login in a pushed request cannot be removed from it once the end-user logged in again: CAS asks for a login
 * despite the single sign-on session, and the request then resumes without asking again.
 */
async function verifyPushedFreshLogin(page) {
    await cas.log("prompt=login in a pushed request asks for a fresh login once");
    const requestUri = await pushAuthorizationRequest("openid email profile", "st4te", "prompt=login");
    await cas.goto(page, `${authzUrl}?client_id=client&request_uri=${requestUri}`);
    await cas.sleep(1000);
    await cas.assertVisibility(page, "#username");
    await cas.loginWith(page);
    await assertCodeDelivered(page);
}

/**
 * A browser without IndexedDB cannot remember a decision, so the consent page must ask every time rather than follow
 * the approval link by itself.
 */
async function verifyConsentWithoutBrowserStorage(browser) {
    const page = await cas.newPage(browser, true);
    await page.evaluateOnNewDocument(() => {
        delete window.indexedDB;
        Object.defineProperty(window, "indexedDB", {
            configurable: true,
            get() {
                return undefined;
            }
        });
    });
    await cas.log("Without IndexedDB, a decision the browser remembered elsewhere is still asked for");
    await authorizeWithPushedRequest(page, "openid email profile address phone");
    assert(await page.evaluate(() => window.indexedDB === undefined), "IndexedDB must be unavailable on this page");
    await approve(page);
    await page.close();
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const response = await cas.goto(page, `${authzUrl}?${authorizationParameters("openid email profile")}`);
    await cas.sleep(1000);
    await cas.log(`Status: ${response.status()} ${response.statusText()}`);
    assert(response.status() === 403);

    const requestUri = await authorizeWithPushedRequest(page, "openid email profile");
    await cas.loginWith(page);
    await cas.sleep(1000);
    await approve(page);

    await cas.log(`Attempting to use request_uri ${requestUri}`);
    const reused = await cas.goto(page, `${authzUrl}?client_id=client&request_uri=${requestUri}`);
    await cas.sleep(1000);
    await cas.log(`Status: ${reused.status()} ${reused.statusText()}`);
    assert(reused.status() === 401);
    await cas.separator();

    await verifyPushedFreshLogin(page);
    await cas.separator();

    await verifyRememberedConsent(page);
    await cas.separator();
    await verifyConsentWithoutBrowserStorage(browser);

    await cas.closeBrowser(browser);
})();
