/* global $, CAS_FEATURES, PalantirMcp, PalantirScripts, Swal, Tabs, PalantirPages */
const assert = require("assert");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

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

/**
 * Open the MCP Server page and wait for the catalog, which offers to sign in with CAS since OpenID Connect is included.
 *
 * @param page the puppeteer page
 */
async function openMcpServer(page) {
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined" && typeof PalantirScripts === "function", {timeout: 60000});
    await page.evaluate(() => $("#mcpServerTabButton").trigger("click"));
    await page.waitForFunction(() => PalantirPages.active === Tabs.MCP_SERVER.index, {timeout: 30000});
    await page.waitForSelector("#mcpCatalogList [data-mcp-entry]", {visible: true, timeout: 60000});
    const signIn = await page.evaluate(() => PalantirMcp.catalog.signIn);
    await cas.log(`Sign in with CAS: ${JSON.stringify(signIn)}`);
    assert(signIn.clientId === "cas-palantir-mcp");
    assert(signIn.redirectUri === "https://localhost:8443/cas/palantir/mcp-callback");
    assert(signIn.resource === "https://localhost:8443/cas/mcp");
    assert(signIn.discoveryUrl === "https://localhost:8443/cas/oidc/.well-known/openid-configuration");
    assert.deepStrictEqual(signIn.scopes, ["openid", "mcp:read"]);
}

/**
 * Sign in with CAS from the connect dialog: CAS opens in a new window, signs the person in, asks to allow Palantir to use the
 * MCP server and returns to Palantir, which exchanges the code for an access token and connects with it.
 *
 * @param page the puppeteer page
 */
async function signInWithCas(page) {
    await cas.separator();
    await page.click("#mcpConnection [data-mcp-action='connect']");
    await page.waitForSelector("#mcpAuthKind", {visible: true, timeout: 10000});
    assert(await page.evaluate(() => $("#mcpAuthKind").val() === "cas" && !$("#mcpUsername").is(":visible")));
    const opened = new Promise((resolve) => page.once("popup", resolve));
    const waitForPopup = (seconds) => Promise.race([opened, cas.sleep(seconds * 1000).then(() => null)]);
    await page.click(".swal2-confirm");
    let popup = await waitForPopup(15);
    if (popup === null && await page.evaluate(() => Swal.isVisible() && $(".swal2-confirm").is(":visible"))) {
        await cas.logy("The sign-in window did not open; the click on Sign In With CAS was lost, so it is clicked again");
        await page.click(".swal2-confirm");
        popup = await waitForPopup(30);
    }
    assert(popup !== null, "The sign-in window opens");
    await popup.waitForFunction(() => document.readyState === "complete" && window.location.href !== "about:blank", {timeout: 30000});
    await cas.log(`Sign-in window: ${popup.url()}`);
    if (await cas.isVisible(popup, "#username")) {
        await cas.loginWith(popup);
    }
    await cas.sleep(1000);
    if (!popup.isClosed() && await cas.isVisible(popup, "#allow")) {
        await cas.screenshot(popup);
        await popup.click("#allow");
    }
    await page.waitForFunction(() => PalantirMcp.connection !== null && PalantirMcp.allowed !== null, {timeout: 60000});
    const connection = await page.evaluate(() => ({
        kind: PalantirMcp.connection.kind,
        user: PalantirMcp.connection.user,
        bearer: PalantirMcp.connection.authorization.startsWith("Bearer "),
        allowed: PalantirMcp.allowed.size,
        text: $("#mcpConnection").text()
    }));
    await cas.log(`Connected: ${JSON.stringify({...connection, text: connection.text.replace(/\s+/g, " ").trim()})}`);
    assert(connection.kind === "cas" && connection.bearer && connection.allowed > 0);
    assert(connection.text.includes(connection.user) && connection.text.includes("MCP Admin"));
    await cas.logg("Signed in to the MCP server with CAS from Palantir");
}

/**
 * A reload keeps the sign-in: the page connects again with the access token CAS issued, without opening CAS again, and
 * Disconnect forgets it, so the next reload is not connected.
 *
 * @param page the puppeteer page
 */
async function verifyKeptAcrossReload(page) {
    await cas.separator();
    let opened = false;
    page.once("popup", () => {
        opened = true;
    });
    await page.reload({waitUntil: "networkidle2"});
    await openMcpServer(page);
    await page.waitForFunction(() => PalantirMcp.connection?.kind === "cas" && PalantirMcp.allowed !== null, {timeout: 30000});
    assert(!opened, "No sign-in window opens after a reload");
    assert(await page.evaluate(() => Object.keys(sessionStorage).includes("palantir.secret.mcp")));
    await cas.logg("The MCP sign-in is kept across a reload");

    await page.evaluate(() => $("#mcp-server-tabs").tabs("option", "active", 2));
    await page.waitForFunction(() => $.fn.dataTable.isDataTable("#mcpSessionsTable")
        && $("#mcpSessionsTable").DataTable().rows().data().toArray().some((row) => row.user === PalantirMcp.connection.user),
    {timeout: 30000});
    await page.evaluate(() => $("#mcp-server-tabs").tabs("option", "active", 0));
    await cas.logg("Sessions lists the MCP session when the MCP Server page is the first page opened");
}

/**
 * Run a tool that reads with the access token CAS issued.
 *
 * @param page the puppeteer page
 */
async function runWithAccessToken(page) {
    await cas.separator();
    await page.click("#mcpCatalogList [data-mcp-entry='tool:describeDeployment']");
    await page.click("#mcpDetail [type=submit]");
    await page.waitForFunction(() => PalantirMcp.last?.name === "describeDeployment", {timeout: 30000});
    const result = await page.evaluate(() => ({ok: PalantirMcp.last.ok, text: PalantirMcp.outputText()}));
    await cas.log(`describeDeployment: ${JSON.stringify(result).slice(0, 300)}`);
    assert(result.ok && result.text.includes("https://localhost:8443"));
    await page.click("#mcpConnection [data-mcp-action='disconnect']");
    await page.waitForFunction(() => PalantirMcp.connection === null, {timeout: 10000});
    assert(await page.evaluate(() => !Object.keys(sessionStorage).includes("palantir.secret.mcp")), "Disconnect forgets the token");
    await page.reload({waitUntil: "networkidle2"});
    await openMcpServer(page);
    await cas.sleep(2000);
    assert(await page.evaluate(() => PalantirMcp.connection === null), "A reload after Disconnect is not connected");
    await cas.logg("A tool runs with the access token CAS issued to Palantir, and Disconnect forgets it");
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const violations = await trackContentSecurityPolicyViolations(page);
    await cas.gotoLogout(page);
    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
    }
    const response = await cas.goto(page, DASHBOARD_URL);
    assert(response.ok());
    await openMcpServer(page);
    await signInWithCas(page);
    await verifyKeptAcrossReload(page);
    await runWithAccessToken(page);
    for (const violation of violations) {
        await cas.logr(`Content security policy violation: ${violation}`);
    }
    assert(violations.length === 0, `Palantir runs under the default content security policy: ${violations.join(" | ")}`);
    await cas.closeBrowser(browser);
})();
