
const path = require("path");
const zlib = require("zlib");
const assert = require("assert");
const cas = require("../../cas.js");

const AUTHENTICATE = "http://localhost:9443/simplesaml/module.php/core/authenticate.php";
const TAMPERED_ACS = "https://localhost:9859/anything/tampered-acs";

async function cleanUp() {
    await cas.removeDirectoryOrFile(path.join(__dirname, "/saml-md"));
    await cas.removeDirectoryOrFile(path.join(__dirname, "/sp-md"));
}

function tamperAssertionConsumerService(xml) {
    return xml.replace(/AssertionConsumerServiceURL="[^"]+"/, `AssertionConsumerServiceURL="${TAMPERED_ACS}"`);
}

/**
 * A service provider's request is refused: CAS shows its unauthorized view and sends no response to the service provider.
 *
 * @param page the puppeteer page
 * @param serviceProvider the SimpleSAMLphp authentication source that sends the request
 */
async function assertRefused(page, serviceProvider) {
    await cas.goto(page, `${AUTHENTICATE}?as=${serviceProvider}`);
    await cas.sleep(3000);
    await cas.logPage(page);
    assert(page.url().startsWith("https://localhost:8443/cas/"), "The request must stay with CAS");
    await cas.assertInnerText(page, "#content h2", "Application Not Authorized to Use CAS");
}

/**
 * Send the signed authentication request of signed-sp with its assertion consumer service altered on the way to CAS,
 * which breaks its signature. POST binding: rewrite the form; Redirect binding: abort the hop and open the altered URL.
 *
 * @param browser the puppeteer browser
 */
async function submitTamperedAuthnRequest(browser) {
    const page = await cas.newPage(browser, true);
    let handled = false;
    let tampered = false;
    let tamperedRedirectUrl = undefined;
    await page.setRequestInterception(true);
    page.on("request", (request) => {
        const url = new URL(request.url());
        const post = request.method() === "POST";
        const form = new URLSearchParams(post ? request.postData() ?? "" : url.search);
        const samlRequest = form.get("SAMLRequest");
        if (handled || samlRequest === null || !url.pathname.startsWith("/cas/idp/profile/SAML2/") || !url.pathname.endsWith("/SSO")) {
            request.continue();
            return;
        }
        handled = true;
        const encoded = Buffer.from(samlRequest, "base64");
        const xml = post ? encoded.toString("utf8") : zlib.inflateRawSync(encoded).toString("utf8");
        const altered = tamperAssertionConsumerService(xml);
        tampered = altered !== xml;
        cas.log(`Tampered with ${request.method()} authentication request: ${tampered}; signed in the URL: ${form.has("Signature")}`);
        if (post) {
            form.set("SAMLRequest", Buffer.from(altered, "utf8").toString("base64"));
            request.continue({postData: form.toString()});
        } else {
            url.searchParams.set("SAMLRequest", zlib.deflateRawSync(Buffer.from(altered, "utf8")).toString("base64"));
            tamperedRedirectUrl = url.toString();
            request.abort();
        }
    });
    await page.goto(`${AUTHENTICATE}?as=signed-sp`, {waitUntil: "domcontentloaded"})
        .catch((error) => cas.log(`The hop to CAS was stopped: ${error.message}`));
    await cas.sleep(3000);
    if (tamperedRedirectUrl !== undefined) {
        await cas.goto(page, tamperedRedirectUrl);
        await cas.sleep(2000);
    }
    await cas.logPage(page);
    assert(tampered, "The signed authentication request must carry an AssertionConsumerServiceURL to tamper with");
    assert(!page.url().startsWith(TAMPERED_ACS), "No response may be delivered to the tampered ACS");
    await cas.assertInnerText(page, "#content h2", "Application Not Authorized to Use CAS");
    await page.close();
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        const response = await cas.goto(page, "https://localhost:8443/cas/idp/metadata");
        await cas.log(`${response.status()} ${response.statusText()}`);
        assert(response.ok());

        await cas.separator();
        await cas.log("An unsigned request whose ACS is not in the metadata is refused, without an SSO session");
        await assertRefused(page, "default-sp");

        await cas.separator();
        await cas.log("A signed request whose ACS is altered in transit is refused");
        await submitTamperedAuthnRequest(browser);

        await cas.separator();
        await cas.log("A signed request whose ACS is not in the metadata is honored");
        await cas.goto(page, `${AUTHENTICATE}?as=signed-sp`);
        await cas.sleep(2000);
        await cas.loginWith(page);
        await cas.sleep(3000);
        await cas.logPage(page);
        await page.waitForSelector("#table_with_attributes", {visible: true});
        await cas.assertInnerTextContains(page, "#content p", "status page of SimpleSAMLphp");
        assert(page.url().startsWith("http://localhost:9443/simplesaml/"));

        await cas.separator();
        await cas.log("An unsigned request whose ACS is not in the metadata is refused, with an SSO session");
        await cas.gotoLogin(page);
        await cas.assertCookie(page);
        await assertRefused(page, "default-sp");
    } finally {
        await cas.closeBrowser(browser);
        await cleanUp();
    }
})();
