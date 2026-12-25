/* global $, CasActuatorEndpoints, CAS_FEATURES, PalantirMcp, PalantirMcpAccess, PalantirScripts, Swal, Tabs,
   PalantirPages */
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
 * Open the MCP Server page, under Platform, and wait for the catalog.
 *
 * @param page the puppeteer page
 */
async function openMcpServer(page) {
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined" && typeof PalantirScripts === "function", {timeout: 60000});
    assert(await page.evaluate(() => Boolean(CasActuatorEndpoints.mcpServer())), "The MCP server endpoint is offered");
    assert(await page.evaluate(() => $("#mcpServerTabButton").length === 1 && !$("#mcpServerTabButton").hasClass("d-none")),
        "MCP Server is offered under Platform");
    await page.evaluate(() => $("#mcpServerTabButton").trigger("click"));
    await page.waitForFunction(() => PalantirPages.active === Tabs.MCP_SERVER.index, {timeout: 30000});
    await page.waitForSelector("#mcpCatalogList [data-mcp-entry]", {visible: true, timeout: 60000});
    const catalog = await page.evaluate(() => ({
        tools: PalantirMcp.catalog.tools.length,
        writes: PalantirMcp.catalog.tools.filter((tool) => tool.changesCas).map((tool) => tool.name),
        endpoint: PalantirMcp.catalog.endpoint,
        listed: $("#mcpCatalogList [data-mcp-entry]").length
    }));
    await cas.log(`MCP catalog: ${JSON.stringify(catalog)}`);
    assert(catalog.tools > 10 && catalog.writes.includes("releaseThrottledLogins") && catalog.endpoint === "/mcp");
    assert(await page.evaluate(() => $("#mcpDetail .palantir-mcp__actions").prop("hidden")
        && $("#mcpDetail [type=submit]").prop("disabled")), "Nothing runs before connecting, and the run buttons are hidden");
    await cas.logg(`The MCP Server panel lists ${catalog.listed} tools, resources and prompts`);
}

/**
 * Wait for a dialog to close; until its backdrop is gone, it takes the clicks meant for the page.
 *
 * @param page the puppeteer page
 */
async function waitForDialogToClose(page) {
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
}

/**
 * Connect with MCP credentials through the connect dialog, and wait for the dialog to close.
 *
 * @param page the puppeteer page
 * @param username the username
 */
async function connect(page, username) {
    await page.click("#mcpConnection [data-mcp-action='connect']");
    await page.waitForSelector("#mcpUsername", {visible: true, timeout: 10000});
    await page.type("#mcpUsername", username);
    await page.type("#mcpPassword", "Mellon");
    await page.keyboard.press("Enter");
    await page.waitForFunction(() => PalantirMcp.connection !== null && PalantirMcp.allowed !== null, {timeout: 30000});
    await waitForDialogToClose(page);
    const connected = await page.$eval("#mcpConnection", (element) => element.textContent);
    assert(connected.includes(username), connected);
    assert(await page.evaluate(() => !$("#mcpDetail .palantir-mcp__actions").prop("hidden")), "The run buttons show once connected");
}

/**
 * Select a tool, fill its fields and run it.
 *
 * @param page the puppeteer page
 * @param name the tool
 * @param fields the values of its fields, by parameter name
 */
async function run(page, name, fields = {}) {
    await page.click(`#mcpCatalogList [data-mcp-entry='tool:${name}']`);
    for (const [field, value] of Object.entries(fields)) {
        await page.type(`#mcpField-${field}`, value);
    }
    await page.click("#mcpDetail [type=submit]");
}

/**
 * An MCP administrator runs a tool that reads; tools that change CAS are locked for that user.
 *
 * @param page the puppeteer page
 */
async function verifyReadTool(page) {
    await cas.separator();
    await connect(page, "mcpadmin");
    const locked = await page.evaluate(() => $("#mcpCatalogList [data-mcp-entry='tool:releaseThrottledLogins']").hasClass("is-locked"));
    assert(locked, "An MCP administrator may not run tools that change CAS");
    await run(page, "describeDeployment");
    await page.waitForFunction(() => PalantirMcp.last?.name === "describeDeployment", {timeout: 30000});
    const result = await page.evaluate(() => ({ok: PalantirMcp.last.ok, text: PalantirMcp.outputText()}));
    await cas.log(`describeDeployment: ${JSON.stringify(result).slice(0, 300)}`);
    assert(result.ok && result.text.includes("Succeeded") && result.text.includes("https://localhost:8443"));
    await page.click("#mcpConnection [data-mcp-action='disconnect']");
    await page.waitForFunction(() => PalantirMcp.connection === null, {timeout: 10000});
    await page.waitForSelector("#mcpConnection [data-mcp-action='connect']", {visible: true, timeout: 10000});
    await cas.logg("An MCP administrator runs a read tool from Palantir");
}

/**
 * An MCP operator runs a tool that changes CAS: CAS asks to confirm, a declined change is not made, and a confirmed one is.
 *
 * @param page the puppeteer page
 */
async function verifyConfirmedChange(page) {
    await cas.separator();
    await connect(page, "mcpoperator");
    await run(page, "releaseThrottledLogins", {username: "casuser"});
    await page.waitForSelector(".swal2-popup [data-mcp-elicit='confirm']", {visible: true, timeout: 30000});
    await page.click(".swal2-deny");
    await page.waitForFunction(() => PalantirMcp.last?.name === "releaseThrottledLogins", {timeout: 30000});
    const declined = await page.evaluate(() => ({ok: PalantirMcp.last.ok, confirmed: PalantirMcp.last.confirmed, text: PalantirMcp.outputText()}));
    await cas.log(`Declined: ${JSON.stringify(declined).slice(0, 300)}`);
    assert(!declined.ok && !declined.confirmed && declined.text.includes("not confirmed"));

    await waitForDialogToClose(page);
    await page.click("#mcpDetail [type=submit]");
    await page.waitForSelector(".swal2-popup [data-mcp-elicit='confirm']", {visible: true, timeout: 30000});
    await page.click(".swal2-popup [data-mcp-elicit='confirm']");
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => PalantirMcp.history.length >= 2 && PalantirMcp.last.confirmed, {timeout: 30000});
    const confirmed = await page.evaluate(() => ({ok: PalantirMcp.last.ok, text: PalantirMcp.outputText()}));
    await cas.log(`Confirmed: ${JSON.stringify(confirmed).slice(0, 300)}`);
    assert(confirmed.ok && confirmed.text.includes("Succeeded"));
    await cas.logg("An MCP operator confirms a change from Palantir, and a declined change is not made");
}

/**
 * The Sessions tab lists the MCP sessions of this node by their reference, and ends one from its menu; the Access tab lists
 * the calls of the MCP endpoint from the audit trail, the declined change and the ended session among them.
 *
 * @param page the puppeteer page
 */
async function verifySessionsAndAccess(page) {
    await cas.separator();
    await waitForDialogToClose(page);
    await page.evaluate(() => $("#mcp-server-tabs").tabs("option", "active", 2));
    await page.waitForFunction(() => $("#mcpSessionsTable").DataTable().rows().data().toArray()
        .some((row) => row.user === "mcpoperator"), {timeout: 30000});
    const sessions = await page.evaluate(() => $("#mcpSessionsTable").DataTable().rows().data().toArray()
        .map((row) => ({reference: row.reference, user: row.user})));
    await cas.log(`MCP sessions: ${JSON.stringify(sessions)}`);
    assert(sessions.every((session) => session.reference.startsWith("mcp:")));
    const row = await page.evaluate(() => $("#mcpSessionsTable tbody tr").toArray()
        .findIndex((element) => element.textContent.includes("mcpoperator")) + 1);
    await page.click(`#mcpSessionsTable tbody tr:nth-child(${row}) td:first-child`, {button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    await page.evaluate(() => $(".context-menu-list:visible .context-menu-item")
        .filter((index, item) => item.textContent.trim() === "End Session").attr("data-scenario-end-session", "true"));
    await page.click("[data-scenario-end-session]");
    await page.waitForSelector(".swal2-confirm", {visible: true, timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => $("#mcpSessionsTable").DataTable().rows().data().toArray()
        .every((entry) => entry.user !== "mcpoperator"), {timeout: 30000});
    await cas.logg("The MCP session of the operator is ended from Palantir");

    await page.evaluate(() => $("#mcp-server-tabs").tabs("option", "active", 1));
    await page.waitForFunction(() => {
        PalantirMcpAccess.readAccess();
        const actions = $("#mcpAccessTable").DataTable().rows().data().toArray().map((entry) => String(entry[2]));
        return ["MCP_<wbr>TOOL_<wbr>CALL_<wbr>SUCCESS", "MCP_<wbr>TOOL_<wbr>CALL_<wbr>NOT_<wbr>CONFIRMED",
            "MCP_<wbr>SESSION_<wbr>END_<wbr>SUCCESS"].every((action) => actions.some((shown) => shown.includes(action)));
    }, {timeout: 60000, polling: 2000});
    const operations = await page.evaluate(() => $("#mcpAccessTable tbody").text());
    assert(operations.includes("releaseThrottledLogins") && operations.includes("describeDeployment"), operations);
    await cas.logg("The calls of the MCP endpoint are listed from the audit trail");

    await page.waitForFunction(() => {
        PalantirMcpAccess.readAccess();
        return (PalantirMcpAccess.toolsChart?.data.labels ?? []).includes("describeDeployment");
    }, {timeout: 60000, polling: 2000});
    const measured = await page.evaluate(() => PalantirMcpAccess.toolsChart.data.calls
        .find((call) => call.name === "describeDeployment"));
    await cas.log(`describeDeployment as measured: ${JSON.stringify(measured)}`);
    assert(measured.kind === "tool" && measured.calls >= 1 && measured.meanMillis >= 0);
    await cas.logg("The Slowest Tools chart shows the tools this node measured");
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const violations = await trackContentSecurityPolicyViolations(page);
    await cas.gotoLogout(page);
    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        const login = await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        assert(login.status() === 200);
    }
    const response = await cas.goto(page, DASHBOARD_URL);
    assert(response.ok());
    await openMcpServer(page);
    await verifyReadTool(page);
    await verifyConfirmedChange(page);
    await verifySessionsAndAccess(page);
    for (const violation of violations) {
        await cas.logr(`Content security policy violation: ${violation}`);
    }
    assert(violations.length === 0, `Palantir runs under the default content security policy: ${violations.join(" | ")}`);
    await cas.closeBrowser(browser);
})();
