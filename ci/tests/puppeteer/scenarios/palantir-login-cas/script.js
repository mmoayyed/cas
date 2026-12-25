/* global CAS_FEATURES, PalantirScripts */
const assert = require("assert");
const cas = require("../../cas.js");

/**
 * Record, for the whole run, every content security policy message the browser writes to the page's console (a refused
 * script, worker, eval or inline handler) and every securitypolicyviolation event of the page, logged from a listener
 * added before any script of the page runs.
 *
 * @param page the puppeteer page
 * @returns {Promise<string[]>} the live array violations are appended to
 */
async function trackContentSecurityPolicyViolations(page) {
    const violations = [];
    await page.evaluateOnNewDocument(() => {
        document.addEventListener("securitypolicyviolation", (event) => {
            console.warn(`Content Security Policy violation: ${event.violatedDirective} blocked ${event.blockedURI} `
                + `at ${event.sourceFile}:${event.lineNumber}`);
        });
    });
    page.on("console", (message) => {
        if (/Content Security Policy/i.test(message.text())) {
            const url = message.location()?.url;
            violations.push(url ? `${message.text()} [${url}]` : message.text());
        }
    });
    return violations;
}

(async () => {
    await cas.doRequest("https://localhost:8443/cas/actuator/info", "GET", {"Accept": "application/json"}, 401, undefined,
        async (res) => assert(String(res.headers["www-authenticate"]).startsWith("Basic"), "Only Palantir redirects to the CAS login"));
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const violations = await trackContentSecurityPolicyViolations(page);
    await cas.goto(page, "https://localhost:8443/cas/palantir/dashboard");
    let response = await cas.loginWith(page);
    await cas.sleep(2000);
    await cas.log(`${response.status()} ${response.statusText()}`);
    await cas.sleep(2000);
    await cas.screenshot(page);
    assert(response.status() === 200);
    response = await cas.goto(page, "https://localhost:8443/cas/palantir/dashboard");
    await cas.log(`${response.status()} ${response.statusText()}`);
    await cas.screenshot(page);
    assert(response.ok());
    const policy = response.headers()["content-security-policy"] ?? "";
    await cas.log(`Content security policy of the dashboard: ${policy}`);
    assert(policy.includes("script-src"), `The dashboard carries the default content security policy: ${policy}`);
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined" && typeof PalantirScripts === "function", {timeout: 60000});

    await cas.click(page, "#palantirLogoutButton");
    await cas.sleep(2000);
    await cas.assertPageUrlStartsWith(page, "https://localhost:8443/cas/logout");
    await cas.assertCookie(page, false);
    for (const violation of violations) {
        await cas.logr(`Content security policy violation: ${violation}`);
    }
    assert(violations.length === 0, `Palantir runs under the default content security policy: ${violations.join(" | ")}`);
    await cas.closeBrowser(browser);
})();
