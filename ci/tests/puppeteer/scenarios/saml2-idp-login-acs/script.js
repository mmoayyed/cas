
const path = require("path");
const zlib = require("zlib");
const assert = require("assert");
const cas = require("../../cas.js");

const AUTHENTICATE = "http://localhost:9443/simplesaml/module.php/core/authenticate.php";
const TAMPERED_ACS = "https://localhost:9859/anything/tampered-acs";
const ARTIFACT_BINDING = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Artifact";
const POST_SP_ACS = "http://localhost:9443/simplesaml/module.php/saml/sp/saml2-acs.php/post-sp";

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
 * Send the authentication request of a service provider altered on the way to CAS. POST binding: rewrite the form;
 * Redirect binding: abort the hop and open the altered URL. The request is refused: no response reaches the service
 * provider, and CAS shows its unauthorized view.
 *
 * @param browser the puppeteer browser
 * @param serviceProvider the SimpleSAMLphp authentication source that sends the request
 * @param tamper the function that alters the XML of the request
 * @param refusedLocation a location no response may be delivered to
 */
async function submitTamperedAuthnRequest(browser, serviceProvider, tamper, refusedLocation = TAMPERED_ACS) {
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
        const altered = tamper(xml);
        tampered = altered !== xml;
        cas.log(`Tampered with ${request.method()} authentication request of ${serviceProvider}: ${tampered}; signed in the URL: ${form.has("Signature")}`);
        cas.log(altered);
        if (post) {
            form.set("SAMLRequest", Buffer.from(altered, "utf8").toString("base64"));
            request.continue({postData: form.toString()});
        } else {
            url.searchParams.set("SAMLRequest", zlib.deflateRawSync(Buffer.from(altered, "utf8")).toString("base64"));
            tamperedRedirectUrl = url.toString();
            request.abort();
        }
    });
    await page.goto(`${AUTHENTICATE}?as=${serviceProvider}`, {waitUntil: "domcontentloaded"})
        .catch((error) => cas.log(`The hop to CAS was stopped: ${error.message}`));
    await cas.sleep(3000);
    if (tamperedRedirectUrl !== undefined) {
        await cas.goto(page, tamperedRedirectUrl);
        await cas.sleep(2000);
    }
    await cas.logPage(page);
    assert(tampered, `The authentication request of ${serviceProvider} must carry the value to tamper with`);
    assert(!page.url().startsWith(refusedLocation), "No response may be delivered to the tampered ACS");
    assert(page.url().startsWith("https://localhost:8443/cas/"), "The request must stay with CAS");
    await cas.assertInnerText(page, "#content h2", "Application Not Authorized to Use CAS");
    await page.close();
}

/**
 * Ask for the HTTP-Artifact binding, for which the metadata lists no assertion consumer service.
 *
 * @param xml the authentication request
 * @returns the altered request
 */
function askForArtifactBinding(xml) {
    const protocolBinding = /ProtocolBinding="[^"]*"/;
    if (protocolBinding.test(xml)) {
        return xml.replace(protocolBinding, `ProtocolBinding="${ARTIFACT_BINDING}"`);
    }
    return xml.replace(/(<(?:\w+:)?AuthnRequest\b)/, `$1 ProtocolBinding="${ARTIFACT_BINDING}"`);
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
        await submitTamperedAuthnRequest(browser, "signed-sp", tamperAssertionConsumerService);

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

        await cas.separator();
        await cas.log("A request for the HTTP-Artifact binding, for which the metadata lists no ACS, is refused");
        await submitTamperedAuthnRequest(browser, "post-sp", askForArtifactBinding, POST_SP_ACS);

        await cas.separator();
        await cas.log("An unsigned request whose ACS the metadata does not list, under any binding, is refused");
        await submitTamperedAuthnRequest(browser, "post-sp", tamperAssertionConsumerService);

        await cas.separator();
        await cas.log("An ACS the metadata lists only under HTTP-Redirect is the service provider's own: the response is posted there");
        await cas.goto(page, `${AUTHENTICATE}?as=post-sp`);
        await cas.sleep(2000);
        if (await cas.isVisible(page, "#username")) {
            await cas.loginWith(page);
            await cas.sleep(3000);
        }
        await cas.logPage(page);
        await page.waitForSelector("#table_with_attributes", {visible: true});
        await cas.assertInnerTextContains(page, "#content p", "status page of SimpleSAMLphp");
        assert(page.url().startsWith("http://localhost:9443/simplesaml/"));
        await cleanUp();
    } finally {
        await cas.closeBrowser(browser);
    }
})();
