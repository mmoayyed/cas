
const assert = require("assert");
const cas = require("../../cas.js");
const path = require("path");

const LOGOUT_SERVICE = "https://localhost:9859/anything/slo";

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    await cas.gotoLogin(page);
    await cas.sleep(2000);

    await cas.click(page, "li #SAML2Client");
    await cas.waitForNavigation(page);

    await cas.loginWith(page, "user1", "password");
    await cas.sleep(2000);

    await cas.assertCookie(page);
    await cas.assertPageTitle(page, "CAS - Central Authentication Service Log In Successful");
    await cas.assertInnerText(page, "#content div h2", "Log In Successful");

    await cas.separator();
    await cas.log("Logging out with a service: CAS asks the identity provider to log out, and resumes with the service once it answers");
    const navigations = [];
    page.on("request", (request) => {
        if (request.isNavigationRequest() && request.frame() === page.mainFrame()) {
            navigations.push({method: request.method(), url: request.url(), postData: request.postData() ?? ""});
        }
    });
    await cas.goto(page, `https://localhost:8443/cas/logout?service=${encodeURIComponent(LOGOUT_SERVICE)}`);
    await cas.sleep(6000);
    await cas.logPage(page);
    for (const navigation of navigations) {
        await cas.log(`${navigation.method} ${navigation.url}`);
    }
    assert(navigations.some((navigation) => navigation.url.startsWith("http://localhost:9443/simplesaml/")),
        "The logout request must be sent to the identity provider");
    assert(navigations.some((navigation) => navigation.url.startsWith("https://localhost:8443/cas/")
        && (navigation.url.includes("SAMLResponse=") || navigation.postData.includes("SAMLResponse="))),
    "The identity provider must answer CAS with its logout response");
    await cas.assertPageUrlStartsWith(page, LOGOUT_SERVICE);
    const cookies = await page.cookies("https://localhost:8443/cas/");
    assert(!cookies.some((cookie) => cookie.name === "TGC"), "No ticket-granting cookie may remain");

    await cas.gotoLogin(page);
    await cas.sleep(2000);
    await cas.logPage(page);
    await cas.assertCookie(page, false);
    await cas.removeDirectoryOrFile(path.join(__dirname, "/saml-md"));
    await cas.closeBrowser(browser);
})();
