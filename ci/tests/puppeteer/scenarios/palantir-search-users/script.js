/* global $, CAS_FEATURES, CasActuatorEndpoints, registeredServicesById, PalantirUserLookup, Tabs,
   PalantirCommandPalette, PalantirAccessCheck, PalantirAvailability, Swal, PalantirAttributeRelease,
   initializeDashboardTab, PalantirScripts, lookUpPalantirUser, PalantirEntityLinks, ace,
   PalantirApplicationMatcher, PalantirTicketBrowser, PalantirPages, PalantirRegisteredServices */
const assert = require("assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

/**
 * Record every uncaught error and console error for the whole run.
 *
 * Tabs, widgets and wizard sections are all built on demand now, and a builder that throws is
 * caught and logged rather than surfaced, so the console is the only place a broken panel shows up.
 *
 * @param page the puppeteer page
 * @returns {string[]} the live array failures are appended to
 */
function trackFailures(page) {
    const failures = [];
    page.on("pageerror", (error) => failures.push(`pageerror: ${error.message}`));
    page.on("console", (message) => {
        if (message.type() === "error") {
            const url = message.location()?.url;
            failures.push(url ? `console: ${message.text()} [${url}]` : `console: ${message.text()}`);
        }
    });
    page.on("response", (response) => {
        if (response.status() >= 400) {
            failures.push(`response: ${response.status()} ${response.request().method()} ${response.url()}`);
        }
    });
    return failures;
}

/**
 * Wait until the dashboard has finished starting up.
 *
 * The rail is only populated once the feature catalog resolves, so a visible dashboard means
 * initializePalantir got past the point where it decides which tabs exist.
 *
 * @param page the puppeteer page
 */
async function waitForDashboard(page) {
    await page.waitForFunction(() => {
        const dashboard = document.querySelector("#dashboard");
        return dashboard !== null
            && !dashboard.classList.contains("d-none")
            && typeof CAS_FEATURES !== "undefined"
            && typeof PalantirScripts === "function";
    }, {timeout: 60000});
    const features = await page.evaluate(() => CAS_FEATURES.length);
    await cas.logg(`Dashboard ready with ${features} CAS features`);
    assert(features > 0);
}

/**
 * Wait for the command palette to open with its search field focused, then type a query.
 *
 * @param page the puppeteer page
 * @param query what to type
 */
async function searchCommandPalette(page, query) {
    try {
        await page.waitForFunction(() => $("#palantirCommandPalette").dialog("instance") !== undefined
            && $("#palantirCommandPalette").dialog("isOpen")
            && document.activeElement?.id === "palantirCommandPaletteInput", {timeout: 10000});
    } catch (error) {
        const state = await page.evaluate(() => ({
            open: $("#palantirCommandPalette").dialog("instance") !== undefined && $("#palantirCommandPalette").dialog("isOpen"),
            focused: `${document.activeElement?.tagName}#${document.activeElement?.id}.${document.activeElement?.className}`,
            dialogs: $(".ui-dialog:visible .ui-dialog-title").toArray().map((title) => title.textContent),
            alert: $(".swal2-title:visible").text()
        }));
        await cas.logr(`The command palette did not open: ${JSON.stringify(state)}`);
        throw error;
    }
    await page.type("#palantirCommandPaletteInput", query);
    await page.waitForFunction((term) => $("#palantirCommandPaletteInput").paletteautocomplete("instance").term === term
        && $(".palantir-command-palette__item.ui-state-active").length === 1, {timeout: 10000}, query);
    return page.evaluate(() => $(".palantir-command-palette__item.ui-state-active .palantir-command-palette__label").text());
}

/**
 * Open the command palette with Ctrl+K and with "/", and check that Enter goes to the chosen match: a page by its
 * name, then the second of two applications with the same name, whose row alone is marked.
 *
 * The page opened first is never Users: that tab puts the focus in its username field once it has loaded,
 * which can happen after the "/" below is pressed, and "/" typed in a field is a slash, not the shortcut.
 *
 * @param page the puppeteer page
 */
async function verifyCommandPalette(page) {
    await cas.separator();
    const target = await page.evaluate(() => {
        const item = $("nav.sidebar-navigation ul li[data-tab-index]").toArray()
            .find((li) => Number(li.dataset.tabIndex) > 0 && Number(li.dataset.tabIndex) < 100
                && li.id !== "usersTabButton" && $(li).is(":visible"));
        return {index: Number(item.dataset.tabIndex), label: $(item).find(".sidebar-navigation-label").text().trim()};
    });
    await page.keyboard.down("Control");
    await page.keyboard.press("k");
    await page.keyboard.up("Control");
    const first = await searchCommandPalette(page, target.label);
    const placement = await page.evaluate(() => {
        const box = $(".palantir-command-palette-dialog")[0].getBoundingClientRect();
        return {
            width: Math.round(box.width),
            expectedWidth: Math.min(880, window.innerWidth - 32),
            offsetX: Math.round(box.left + box.width / 2 - window.innerWidth / 2),
            offsetY: Math.round(box.top + box.height / 2 - window.innerHeight / 2)
        };
    });
    await cas.log(`Command palette placement: ${JSON.stringify(placement)}`);
    assert(Math.abs(placement.width - placement.expectedWidth) <= 2 && Math.abs(placement.offsetX) <= 2 && Math.abs(placement.offsetY) <= 2);
    await cas.logg("The command palette is large and in the middle of the screen");
    await cas.logg(`Command palette offers ${first} first for "${target.label}"`);
    assert(first === target.label);
    await page.keyboard.press("Enter");
    await page.waitForFunction((index) => PalantirPages.active === index
        && !$("#palantirCommandPalette").dialog("isOpen"), {timeout: 10000}, target.index);
    await cas.logg(`Command palette opened ${target.label}`);

    await page.keyboard.down("Control");
    await page.keyboard.press("k");
    await page.keyboard.up("Control");
    await page.waitForFunction((label) => $("#palantirCommandPalette").dialog("isOpen")
        && $(".palantir-command-palette__item.ui-state-active .palantir-command-palette__label").text() === label,
    {timeout: 10000}, target.label);
    const restored = await page.evaluate(() => {
        const input = $("#palantirCommandPaletteInput")[0];
        return {value: input.value, selected: input.selectionStart === 0 && input.selectionEnd === input.value.length};
    });
    await cas.logg(`Command palette reopens with ${JSON.stringify(restored)} and ${target.label} marked`);
    assert(restored.value === target.label && restored.selected);
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !$("#palantirCommandPalette").dialog("isOpen"), {timeout: 10000});

    const application = "Portal";
    await cas.sleep(1000);
    await page.evaluate(() => document.activeElement?.blur());
    await page.keyboard.press("/");
    const match = await searchCommandPalette(page, application);
    assert(match === application);
    await page.keyboard.press("ArrowDown");
    const chosen = await page.evaluate(() => $(".palantir-command-palette__item.ui-state-active .palantir-command-palette__detail")
        .text().match(/#(\d+)/)?.[1]);
    await cas.log(`Command palette chose the application ${application} with id ${chosen}`);
    assert(chosen === "1" || chosen === "2");
    await page.keyboard.press("Enter");
    await page.waitForFunction((id) => {
        const selected = $("#applicationsTable").DataTable().rows(".selected").data().toArray();
        return PalantirPages.active === 0 && selected.length === 1 && String(selected[0].serviceId) === id
            && $("#applicationDetail").is(":visible") && location.hash === `#applications/${id}`;
    }, {timeout: 10000}, chosen);
    await cas.logg(`Command palette opened the application ${application} with id ${chosen} on its page, and marked only that one`);

    const nested = await page.evaluate(() => PalantirCommandPalette.sectionEntries(PalantirCommandPalette.navigationItems())
        .map((entry) => entry.label)
        .find((label) => label.split(" › ").length > 2));
    if (nested) {
        await cas.sleep(1000);
        await page.evaluate(() => document.activeElement?.blur());
        await page.keyboard.press("/");
        const match = await searchCommandPalette(page, nested.split(" › ").at(-1));
        await cas.log(`Command palette offers ${match} for a section inside a section`);
        await page.evaluate((label) => PalantirCommandPalette.search(label).find((entry) => entry.label === label).run(), nested);
        await page.evaluate(() => $("#palantirCommandPalette").dialog("close"));
        const tab = nested.split(" › ").at(-1);
        await page.waitForFunction((name) => $(".jqueryui-tabs > ul > li.ui-tabs-active:visible").toArray()
            .some((element) => $(element).find("a").first().text().replace(/\s+/g, " ").trim() === name), {timeout: 15000}, tab);
        await cas.logg(`Command palette opened the nested section ${nested}`);
    }
    await cas.screenshot(page);
}

/**
 * Act on the text typed in the command palette: an address finds the application CAS uses for it on Application
 * Matching, a ticket id is offered for lookup but never remembered once the palette closes, and a username offers to
 * check the user's access, which opens the access check with the username filled in, and to end the user's sessions.
 *
 * @param page the puppeteer page
 */
async function verifyPaletteActions(page) {
    await cas.separator();
    const service = "https://portal.example.org/one/home";
    await cas.click(page, "#palantirCommandPaletteButton");
    const first = await searchCommandPalette(page, service);
    assert(first === `Find Application for ${service}`, `First match was ${first}`);
    await page.keyboard.press("Enter");
    await page.waitForFunction((url) => PalantirPages.active === Tabs.ACCESS_STRATEGY.index
        && typeof PalantirApplicationMatcher !== "undefined" && PalantirApplicationMatcher.shown === url
        && $("#applicationMatchingService").val() === url, {timeout: 30000}, service);
    await cas.logg(`The command palette finds the application CAS uses for ${service}`);

    const ticket = "TGT-1-abcdefghijklmnopqrstuvwxyz-palantir";
    await cas.click(page, "#palantirCommandPaletteButton");
    const offered = await searchCommandPalette(page, ticket);
    assert(offered === `Look Up Ticket ${ticket.slice(0, 12)}…`, `A ticket id is offered as ${offered}`);
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !$("#palantirCommandPalette").dialog("isOpen"), {timeout: 10000});
    const remembered = await page.evaluate(() => localStorage.getItem(PalantirCommandPalette.STORAGE_KEY) ?? "");
    assert(!remembered.includes("TGT-"), `A ticket id is not remembered: ${remembered}`);
    const secrets = await page.evaluate(() => ({
        iou: PalantirCommandPalette.isSecret("PGTIOU-1-abcdefghijklmnop-palantir"),
        jwt: PalantirCommandPalette.isSecret("eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJjYXN1c2VyIn0.c2lnbmF0dXJl"),
        jwe: PalantirCommandPalette.isSecret("eyJhbGciOiJkaXIifQ..aXZpdml2aXY.Y2lwaGVydGV4dA.dGFndGFn"),
        offered: PalantirCommandPalette.typedEntries("eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJjYXN1c2VyIn0.c2lnbmF0dXJl").length,
        username: PalantirCommandPalette.isSecret("casuser") || PalantirCommandPalette.isSecret("jonathan.williams.jr")
    }));
    assert(secrets.iou && secrets.jwt && secrets.jwe && secrets.offered === 0 && !secrets.username, `Secrets are recognized: ${JSON.stringify(secrets)}`);
    await cas.logg("The command palette offers to look a ticket up, and does not remember it");

    const labels = await page.evaluate(() => PalantirCommandPalette.search("casuser").map((entry) => entry.label));
    await cas.log(`For a username the command palette offers: ${labels.join(", ")}`);
    assert(labels.includes("Check Access for casuser") && labels.includes("End Sessions of casuser"));
    await page.evaluate(() => PalantirCommandPalette.search("casuser").find((entry) => entry.label === "Check Access for casuser").run());
    await page.waitForFunction(() => PalantirPages.active === Tabs.ACCESS_STRATEGY.index && $("#accessUsername").val() === "casuser"
        && document.activeElement?.id === "accessApplication", {timeout: 30000});
    await page.evaluate(() => $("#accessUsername").val("").trigger("input"));
    await cas.logg("Check Access for casuser opens the access check with casuser filled in");
}

/**
 * Look a user up from the command palette and check that every source the deployment enables draws
 * a card that settles without an error.
 *
 * An endpoint that answers 404 has nothing for the user, which the page shows as an empty card, so
 * those responses are not counted as browser errors.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifyUserLookup(page, failures) {
    await cas.separator();
    if (!await page.evaluate(() => $("#usersTabButton").is(":visible"))) {
        await cas.logy("No per-user endpoint is enabled; skipping the user lookup");
        return;
    }
    const before = failures.length;
    await cas.click(page, "#palantirCommandPaletteButton");
    const first = await searchCommandPalette(page, "casuser");
    assert(first === "Look Up User casuser", `First match was ${first}`);
    await page.keyboard.press("Enter");
    await page.waitForFunction(() => PalantirPages.active === 16
        && $("#userLookupResults .palantir-user-card").length > 0
        && $("#userLookupResults .palantir-user-card.is-loading").length === 0, {timeout: 60000});
    await page.waitForFunction(() => document.activeElement?.id === "userLookupUsername", {timeout: 10000});
    await cas.logg("The Users page puts the cursor in the username field");
    const lookup = await page.evaluate(() => ({
        sources: PalantirUserLookup.availableSources().length,
        cards: $("#userLookupResults .palantir-user-card").toArray()
            .map((card) => `${card.dataset.userSource}:${card.className.match(/is-(loaded|empty|error)/)?.[1]}`),
        summary: $("#userLookupSummary").text()
    }));
    await cas.log(`User lookup: ${lookup.cards.join(", ")}`);
    await cas.logg(lookup.summary);
    assert(lookup.cards.length === lookup.sources);
    assert(lookup.cards.every((card) => !card.endsWith(":error")), `Failed sources: ${lookup.cards.join(", ")}`);
    const tokens = await page.evaluate(() => ({
        available: PalantirUserLookup.availableSources().some((source) => source.key === "oauthTokens"),
        read: PalantirUserLookup.counts.has("oauthTokens"),
        buttons: $("#userLookupResults [data-user-read]").length
    }));
    await cas.log(`OAuth and OpenID Connect tokens load with the other sources: ${JSON.stringify(tokens)}`);
    assert(tokens.buttons === 0 && (!tokens.available || tokens.read));
    const empty = await page.evaluate(() => PalantirUserLookup.availableSources()
        .filter((source) => PalantirUserLookup.counts.get(source.key) === 0 && !source.shownEmpty)
        .map((source) => ({key: source.key, hidden: $(`#userLookupResults [data-user-source="${source.key}"]`).prop("hidden") === true})));
    await cas.log(`Sources with nothing recorded have no card: ${JSON.stringify(empty)}`);
    assert(empty.every((source) => source.hidden));
    const release = await page.evaluate(async () => {
        const card = $("#userLookupResults [data-user-source='release']");
        if (card.length === 0 || card.prop("hidden") || PalantirAttributeRelease.choices.length === 0) {
            return null;
        }
        card.prop("open", true);
        $("#userReleaseApplication").val("").trigger("focus").autocomplete("search", "");
        await new Promise((resolve) => setTimeout(resolve, 500));
        const menu = $("#userReleaseApplication").autocomplete("widget");
        const shown = {
            styled: menu.hasClass("palantir-access__suggestions") && menu.is(":visible"),
            header: menu.find(".palantir-access__suggestions-header").text(),
            first: menu.find(".palantir-access__suggestion").length > 0
        };
        menu.find(".ui-menu-item").not(".palantir-access__suggestions-header").first().find(".ui-menu-item-wrapper").trigger("click");
        return {...shown, picked: $("#userReleaseApplication").val(), selected: PalantirAttributeRelease.selected?.name ?? null,
            select: $("#userLookupResults select#userReleaseApplication").length};
    });
    if (release !== null) {
        await cas.log(`Attribute release picks its application like the access check: ${JSON.stringify(release)}`);
        assert(release.styled && /Application/.test(release.header) && release.first);
        assert(release.selected !== null && release.picked === release.selected && release.select === 0);
    }
    const activity = await page.evaluate(() => ({
        shown: $("#userLookupActivityTable").length > 0,
        headers: $("#userLookupActivityTable thead th").toArray().map((cell) => cell.textContent.trim()),
        targets: $("#userLookupActivityTable tbody td:nth-child(3)").toArray()
            .filter((cell) => $(cell).find(".audit-target-application, .audit-target-value, .audit-target-none").length > 0).length,
        actions: $("#userLookupActivityTable tbody td:nth-child(2)").toArray()
            .filter((cell) => $(cell).find(".audit-action-tag:is(.audit-action-success, .audit-action-failure, .audit-action-warning, .audit-action-unknown)").length === 1).length,
        rows: $("#userLookupActivityTable tbody tr").not(":has(.dt-empty)").length
    }));
    await cas.log(`Recent activity of the user: ${JSON.stringify(activity)}`);
    if (activity.shown) {
        assert(JSON.stringify(activity.headers) === JSON.stringify(["When", "Action", "Target", "Resource", "Client"]));
        assert(activity.targets === activity.rows && activity.actions === activity.rows);
        await cas.logg("Recent activity lists the outcome and target of each record, as the audit log does");
    }
    await cas.screenshot(page);
    const linked = await page.evaluate(() => location.hash);
    assert(linked.startsWith("#users/"), `The lookup is linked as ${linked}`);
    await page.evaluate(() => history.back());
    await page.waitForFunction(() => location.hash === "#users" && $("#userLookupResults").children().length === 0
        && $("#userLookupSummary").text() === "" && $("#userLookupUsername").val() === "", {timeout: 10000});
    await cas.logg(`Going Back from ${linked} to #users clears the user that was shown`);
    await page.evaluate(() => history.forward());
    await page.waitForFunction((hash) => location.hash === hash && $("#userLookupResults .palantir-user-card").length > 0,
        {timeout: 60000}, linked);
    await cas.logg(`Going Forward to ${linked} shows that user again`);
    const unexpected = failures.splice(before).filter((failure) => !/^response: 404 GET .*\/actuator\//.test(failure)
        && !/status of 404/.test(failure));
    failures.push(...unexpected);
}

/**
 * Draw an SSO session and tokens of two applications and check that each is a card of its own with labelled facts,
 * the applications and scopes as chips, the tokens grouped by application, and only shortened ids on show.
 * A lookup of the user shown before may still be answered here, and an endpoint that answers 404 has nothing for the
 * user, so those responses are not counted as browser errors.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifySessionAndTokenCards(page, failures) {
    const before = failures.length;
    const drawn = await page.evaluate(() => {
        const now = Date.now();
        const ticket = "TGT-1-abcdefghijklmnopqrstuvwxyz0123456789-example";
        const session = PalantirUserLookup.sessionCards([{
            authentication_date: new Date(now - 600000).toISOString(),
            number_of_uses: 3,
            ticket_granting_ticket: ticket,
            remember_me: true,
            authentication_attributes: {clientIpAddress: ["127.0.0.1"]},
            expiration_policy: {maxExpirationTime: new Date(now + 3600000).toISOString()},
            authenticated_services: {"ST-1": {originalUrl: "https://app.example.org/home"}, "ST-2": {originalUrl: "https://app.example.org/home"}}
        }]);
        const secret = "AT-1-abcdefghijklmnopqrstuvwxyz0123456789-example";
        const tokens = PalantirUserLookup.tokenGroups([
            {id: secret, clientId: "client-one", scopes: ["openid", "profile"], grantType: "AUTHORIZATION_CODE",
                creationTime: new Date(now - 60000).toISOString(), expirationPolicy: {timeToLive: 3600, timeToIdle: 600}},
            {id: "RT-1-abcdefghijklmnopqrstuvwxyz-example", "@class": "OAuth20DefaultRefreshToken", clientId: "client-one",
                scopes: ["offline_access"], creationTime: new Date(now - 60000).toISOString()},
            {id: "AT-2-zyxwvutsrqponmlkjihgfedcba-example", clientId: "client-two", scopes: ["openid"],
                creationTime: new Date(now - 120000).toISOString()}
        ]);
        const sessionView = $(`<div>${session}</div>`);
        const tokenView = $(`<div>${tokens}</div>`);
        return {
            sessionLabels: sessionView.find(".palantir-identity-facts dt").toArray().map((label) => label.textContent.trim()),
            badges: sessionView.find(".palantir-identity-badge").toArray().map((badge) => badge.textContent.trim()),
            applications: sessionView.find(".palantir-identity-chip").toArray().map((chip) => chip.textContent.trim()),
            ends: sessionView.find(".palantir-identity-facts__fact:contains('Ends') dd").text().trim(),
            ticketShown: sessionView.find(".palantir-identity-item__code").text().includes(ticket),
            ticketCopied: sessionView.find("[data-user-copy]").attr("data-user-copy") === ticket,
            end: sessionView.find("[data-user-action='end-session']").text().trim(),
            endAll: sessionView.find("[data-user-action='end-all-sessions']").text().trim(),
            endAllWrite: sessionView.find("[data-user-action='end-all-sessions']").attr("data-palantir-write"),
            sessionCount: sessionView.find(".palantir-token-summary__text").text().trim(),
            clients: tokenView.find(".palantir-token-client__name").toArray().map((name) => name.textContent.trim()),
            kinds: tokenView.find(".palantir-token .palantir-identity-item__name").toArray().map((name) => name.textContent.trim()),
            scopes: tokenView.find(".palantir-identity-chip.is-scope").length,
            grant: tokenView.find(".palantir-identity-facts__fact:contains('Grant') dd").first().text().trim(),
            secretShown: tokenView.text().includes(secret),
            revokeAll: tokenView.find("[data-user-action='revoke-all-tokens']").text().trim(),
            revokes: tokenView.find("[data-user-action='revoke-token']").length
        };
    });
    await cas.log(`Session and token cards: ${JSON.stringify(drawn)}`);
    assert(JSON.stringify(drawn.sessionLabels) === JSON.stringify(["IP Address", "Ends", "Uses"]));
    assert(JSON.stringify(drawn.badges) === JSON.stringify(["Active", "Remember Me"]));
    assert(JSON.stringify(drawn.applications) === JSON.stringify(["app.example.org/home"]));
    assert(drawn.ends.length > 0 && !drawn.ticketShown && drawn.ticketCopied && drawn.end === "End Session");
    assert(drawn.endAll === "End All Sessions" && drawn.endAllWrite === "ssoSessions" && drawn.sessionCount === "1 session",
        `A user's sessions can all be ended at once: ${JSON.stringify(drawn)}`);
    assert(JSON.stringify(drawn.clients) === JSON.stringify(["client-one", "client-two"]));
    assert(JSON.stringify(drawn.kinds) === JSON.stringify(["Access Token", "Refresh Token", "Access Token"]));
    assert(drawn.scopes === 4 && drawn.grant === "Authorization Code" && !drawn.secretShown);
    assert(drawn.revokeAll === "Revoke All Tokens" && drawn.revokes === 3);
    await cas.logg("SSO sessions and tokens are drawn as cards with labelled facts, grouped tokens and shortened ids");

    const accounts = await page.evaluate(() => {
        const account = $(`<div>${PalantirUserLookup.accountCards([{username: "casuser", name: "Example User", email: "casuser@example.org",
            phone: "+15550100", source: "json", multifactorAuthenticationEligible: "TRUE", delegatedAuthenticationEligible: "UNDEFINED",
            requestPassword: false, allowedDelegatedClients: ["GitHubClient"], attributes: {department: ["engineering"]}}])}</div>`);
        const devices = $(`<div>${PalantirUserLookup.deviceCards([
            {id: "1", name: "Phone", type: "Mobile", source: "Duo Security", details: {providerId: "mfa-duo"}},
            {id: "2", name: "Key", source: "Web Authn", details: {providerId: "mfa-campus-key"}, lastUsedDateTime: new Date().toISOString()}],
        "casuser")}</div>`);
        return {
            avatar: account.find(".palantir-account__avatar").text().trim(),
            contacts: account.find(".palantir-account__contact").toArray().map((contact) => contact.textContent.trim()),
            facts: account.find(".palantir-identity-facts__fact").toArray()
                .map((fact) => `${$(fact).find("dt").text().trim()}=${$(fact).find("dd").text().trim()}`),
            chips: account.find(".palantir-identity-chip").length,
            kinds: devices.find(".palantir-device").toArray().map((device) => device.className.match(/is-(\w+)/)[1]),
            dated: devices.find(".palantir-device.is-webauthn dt").toArray().map((label) => label.textContent.trim()),
            removes: devices.find("[data-user-action='remove-mfa-device']").toArray()
                .map((button) => `${button.dataset.provider}/${button.dataset.key}/${button.textContent.trim()}`)
        };
    });
    await cas.log(`Passwordless account and MFA device cards: ${JSON.stringify(accounts)}`);
    assert(accounts.avatar === "EU" && JSON.stringify(accounts.contacts) === JSON.stringify(["casuser@example.org", "+15550100"]));
    assert(JSON.stringify(accounts.facts) === JSON.stringify(["MFA Eligible=Yes", "Delegated Sign-In=Default",
        "Asks For Password=No", "Selection Menu=Hidden"]) && accounts.chips === 2);
    assert(JSON.stringify(accounts.kinds) === JSON.stringify(["duo", "webauthn"]));
    assert(JSON.stringify(accounts.dated) === JSON.stringify(["Registered"]), `A WebAuthn device shows when it was registered: ${accounts.dated}`);
    assert(JSON.stringify(accounts.removes) === JSON.stringify(["mfa-duo/1/Remove", "mfa-campus-key/2/Remove"]));
    failures.push(...failures.splice(before).filter((failure) => !/^response: 404 GET .*\/actuator\//.test(failure)
        && !/status of 404/.test(failure)));
    await cas.logg("Passwordless accounts and MFA devices are drawn as cards with labelled facts");
}

/**
 * Sign in at the CAS login page. Passwordless authentication is on, so the page asks for the username first; the
 * passwordless accounts of this scenario then ask for their password.
 *
 * @param page the puppeteer page
 * @param username the username
 * @param password the password
 */
async function signInWithPassword(page, username = "casuser", password = "Mellon") {
    await cas.gotoLogin(page);
    await cas.type(page, "#username", username);
    await cas.pressEnter(page);
    await cas.waitForNavigation(page);
    await page.waitForSelector("#password", {visible: true, timeout: 10000});
    await cas.type(page, "#password", password, true);
    await cas.pressEnter(page);
    await cas.waitForNavigation(page);
}

/**
 * Sign casuser in twice from another browser, then end every SSO session of casuser from the Users page: the page
 * asks first, naming the user, and CAS holds no session of casuser afterwards.
 *
 * @param browser the puppeteer browser
 * @param page the puppeteer page
 */
async function verifyEndAllSessions(browser, page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.ssoSessions()))) {
        await cas.logy("The SSO sessions endpoint is not available; skipping");
        return;
    }
    for (let attempt = 0; attempt < 2; attempt++) {
        const context = await browser.createBrowserContext();
        const other = await cas.newPage(context);
        await signInWithPassword(other);
        await context.close();
    }
    const before = await page.evaluate(async () => (await $.get(`${CasActuatorEndpoints.ssoSessions()}/users/casuser`)).activeSsoSessions?.length ?? 0);
    assert(before >= 2, `casuser has SSO sessions to end: ${before}`);
    await verifySessionLinks(page);
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    const button = "#userLookupResults [data-user-source='sessions'] [data-user-action='end-all-sessions']";
    await page.waitForSelector(button, {timeout: 30000});
    await page.$eval(button, (element) => element.click());
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "End Every SSO Session of casuser?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => $("#userLookupResults [data-user-action='end-session']").length === 0, {timeout: 30000});
    const after = await page.evaluate(async () => (await $.get(`${CasActuatorEndpoints.ssoSessions()}/users/casuser`)).activeSsoSessions?.length ?? 0);
    assert(after === 0, `Every SSO session of casuser is ended: ${after}`);
    await cas.logg(`Ended all ${before} SSO sessions of casuser from the Users page`);
}

/**
 * Revoke every consent decision of casuser from the Users page: the consent card counts the decisions, offers one
 * Revoke per decision and one to revoke them all, which asks first, naming the user, and then asks CAS to delete the
 * decisions of that user in one request. A decision imported for casuser beforehand is gone afterwards.
 *
 * @param page the puppeteer page
 */
async function verifyRevokeAllConsent(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.attributeConsent()))) {
        await cas.logy("Attribute consent endpoint is not available; skipping");
        return;
    }
    const drawn = await page.evaluate(() => {
        const view = $(`<div>${PalantirUserLookup.consentDecisions([
            {decision: {id: 1, principal: "casuser", service: "https://app.example.org", createdDate: new Date().toISOString()}, attributes: {mail: ["casuser@example.org"]}},
            {decision: {id: 2, principal: "casuser", service: "https://other.example.org", createdDate: new Date().toISOString()}, attributes: {}}
        ])}</div>`);
        return {
            count: view.find(".palantir-token-summary__text").text().trim(),
            revokeAll: view.find("[data-user-action='revoke-all-consent']").text().trim(),
            revokeAllWrite: view.find("[data-user-action='revoke-all-consent']").attr("data-palantir-write"),
            revokes: view.find("[data-user-action='revoke-consent']").toArray().map((button) => `${button.dataset.principal}/${button.dataset.id}`)
        };
    });
    await cas.log(`Consent decisions card: ${JSON.stringify(drawn)}`);
    assert(drawn.count === "2 decisions" && drawn.revokeAll === "Revoke All Decisions" && drawn.revokeAllWrite === "attributeConsent");
    assert(JSON.stringify(drawn.revokes) === JSON.stringify(["casuser/1", "casuser/2"]));

    const imported = await page.evaluate(async () => {
        const decision = {
            "@class": "org.apereo.cas.consent.ConsentDecision",
            id: Date.now(),
            principal: "casuser",
            service: "https://localhost:9859/anything/palantir-consent",
            options: "ATTRIBUTE_NAME",
            reminder: 14,
            reminderTimeUnit: "DAYS",
            attributes: ""
        };
        const xhr = $.ajax({url: `${CasActuatorEndpoints.attributeConsent()}/import`, type: "POST",
            contentType: "application/json", data: JSON.stringify(decision)});
        try {
            await xhr;
        } catch (error) {
            console.debug("The consent decision was not imported", error);
        }
        return xhr.status;
    });
    const before = await page.evaluate(async () => (await $.get(`${CasActuatorEndpoints.attributeConsent()}/casuser`)).length);
    await cas.log(`Imported a consent decision for casuser: ${imported}; casuser has ${before}`);
    assert(imported === 201 && before >= 1, `casuser has a consent decision to revoke: ${imported}, ${before}`);

    await page.evaluate(() => lookUpPalantirUser("casuser"));
    await page.waitForFunction(() => PalantirUserLookup.currentUsername === "casuser"
        && $("#userLookupResults .palantir-user-card.is-loading").length === 0, {timeout: 60000});
    const button = "#userLookupResults [data-user-source='consent'] [data-user-action='revoke-all-consent']";
    await page.waitForSelector(button, {timeout: 10000});
    await page.$eval(button, (element) => element.click());
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Revoke Every Consent Decision of casuser?", {timeout: 10000});
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().toLowerCase().endsWith("/attributeconsent/casuser"), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(response.ok(), `CAS deletes every consent decision of casuser: ${response.status()}`);
    const after = await page.evaluate(async () => (await $.get(`${CasActuatorEndpoints.attributeConsent()}/casuser`)).length);
    assert(after === 0, `casuser has no consent decision left: ${after}`);
    await cas.logg(`Revoked all ${before} consent decisions of casuser from the Users page`);
}

/**
 * Browse the ticket-granting tickets of casuser on the Tickets page: the table lists only that user's tickets, with
 * their ids shortened and never in the address; selecting one shows its facts and the time it has left beside the
 * table, Copy copies the whole id and Show JSON shows the decoded ticket. The counts by type come from the statistics
 * endpoint, which keeps its counts for 15 seconds and was read when the page opened, possibly while the sessions just
 * ended were gone; they are read again until the tickets are counted.
 *
 * @param page the puppeteer page
 * @param ticket a ticket-granting ticket of casuser
 */
async function verifyTicketBrowser(page, ticket) {
    await page.evaluate(() => {
        $("#ticket").val("");
        $("#ticketUsername").val("casuser");
    });
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("/ticketRegistry/query") && answer.url().includes("principal=casuser"), {timeout: 30000}),
        page.click("#searchTicketButton")
    ]);
    assert(response.ok(), `Browsing the tickets of casuser answered ${response.status()}`);
    await page.waitForFunction(() => $("#ticketsTable").DataTable().rows().count() > 0, {timeout: 30000});
    await page.waitForFunction(async () => {
        await Promise.resolve(PalantirTicketBrowser.count()).catch(() => null);
        return $("#ticketTypeCounts [data-ticket-prefix]").length > 0;
    }, {polling: 2000, timeout: 40000});
    const browsed = await page.evaluate((id) => {
        const rows = $("#ticketsTable").DataTable().rows().data().toArray();
        return {
            count: rows.length,
            users: [...new Set(rows.map((row) => row.user))],
            prefixes: [...new Set(rows.map((row) => row.prefix))],
            listed: rows.some((row) => row.id === id),
            shown: $("#ticketsTable tbody").text().includes(id),
            counts: $("#ticketTypeCounts [data-ticket-prefix]").length
        };
    }, ticket);
    await cas.log(`Tickets of casuser: ${JSON.stringify(browsed)}`);
    assert(browsed.count > 0 && JSON.stringify(browsed.users) === JSON.stringify(["casuser"]));
    assert(JSON.stringify(browsed.prefixes) === JSON.stringify(["TGT"]) && browsed.listed && !browsed.shown,
        "Only ticket-granting tickets of casuser are listed, with shortened ids");
    assert(browsed.counts > 0, "The counts of tickets by type are shown");
    await page.click("#ticketsTable tbody tr[data-ticket-key]", {button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    const menu = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:not(.context-menu-separator)")
        .toArray().map((item) => item.textContent.trim()));
    await cas.log(`Context menu of a ticket: ${JSON.stringify(menu)}`);
    assert(["Show Details", "Copy Ticket Id", "Show JSON", "Show Tickets of casuser", "End Session"].every((label) => menu.includes(label)),
        "The context menu of a ticket-granting ticket offers its actions");
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    await page.click("#ticketsTable tbody tr[data-ticket-key]", {button: "right"});
    await page.locator(".context-menu-list ::-p-text(Show Details)").click();
    await page.waitForFunction(() => $("#ticketDetail").is(":visible") && $("#ticketDetailBody").text().includes("casuser"), {timeout: 10000});
    await page.click("#ticketDetail [data-ticket-action='json']");
    await page.waitForFunction(() => $("#ticketJsonDialog").hasClass("mdc-dialog--open")
        && ace.edit("ticketEditor").getValue().includes("casuser"), {timeout: 10000});
    await page.click("#ticketJsonDialog .mdc-dialog__actions [data-mdc-dialog-action='close']");
    await page.waitForFunction(() => !$("#ticketJsonDialog").hasClass("mdc-dialog--open"), {timeout: 10000});
    const address = await page.evaluate(() => location.href);
    assert(!address.includes("TGT-"), `No ticket id in the address: ${address}`);
    await page.evaluate(() => $("#ticketUsername").val(""));
    await cas.logg(`Browsed ${browsed.count} ticket-granting tickets of casuser and opened one beside the table`);
}

/**
 * Follow the links of an SSO session on the Users page: its ticket opens the Tickets page and looks the ticket up there
 * without putting it in the address, and a service URL opens the application CAS picks for it. A tenant links to the
 * Multitenancy page when that page is offered, and is plain text otherwise.
 *
 * @param page the puppeteer page
 */
async function verifySessionLinks(page) {
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    const link = "#userLookupResults [data-user-source='sessions'] [data-palantir-open='ticket']";
    await page.waitForSelector(link, {timeout: 30000});
    const ticket = await page.$eval(link, (element) => element.dataset.palantirTarget);
    assert(ticket.startsWith("TGT-"), `The session links its ticket: ${ticket}`);
    await page.$eval(link, (element) => element.click());
    await page.waitForFunction((id) => PalantirPages.active === Tabs.TICKETS.index && $("#ticket").val() === id
        && PalantirTicketBrowser.selected?.id === id && $("#ticketDetail").is(":visible"), {timeout: 30000}, ticket);
    const address = await page.evaluate(() => location.hash);
    assert(address === "#tickets", `The ticket stays out of the address: ${address}`);
    await cas.logg("The ticket of an SSO session opens the Tickets page and is looked up there");
    await verifyTicketBrowser(page, ticket);

    const service = "https://portal.example.org/one/home";
    const chip = await page.evaluate((url) => PalantirUserLookup.serviceChip(url), service);
    assert(chip.startsWith("<button") && chip.includes("data-palantir-open=\"service\""), `A service chip opens its application: ${chip}`);
    await page.evaluate((markup) => $("<div id='palantirLinkCheck'>").html(markup).appendTo("body"), chip);
    await page.$eval("#palantirLinkCheck [data-palantir-open='service']", (element) => element.click());
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index && location.hash === "#applications/1", {timeout: 30000});
    await page.evaluate(() => $("#palantirLinkCheck").remove());
    await cas.logg(`${service} opens the application CAS picks for it, Portal with id 1`);

    const tenant = await page.evaluate(() => ({
        markup: PalantirEntityLinks.tenant("acme"),
        offered: PalantirPages.available(Tabs.MULTITENANCY)
    }));
    assert(tenant.offered
        ? tenant.markup.includes("data-palantir-open=\"tenant\"") && tenant.markup.includes("#tenants/acme")
        : tenant.markup === "acme", `A tenant links to the Multitenancy page only when it is offered: ${JSON.stringify(tenant)}`);
}

/**
 * Follow a username in the audit log to the Users page, which looks that user up under its own address.
 *
 * @param page the puppeteer page
 */
async function verifyAuditUserLink(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.auditLog()))) {
        await cas.logy("Audit log endpoint is not available; skipping");
        return;
    }
    const link = "#auditEventsTable a[data-palantir-open='user']";
    await page.waitForSelector(link, {visible: true, timeout: 30000});
    const username = await page.$eval(link, (element) => element.dataset.palantirTarget);
    await page.click(link);
    await page.waitForFunction((user) => PalantirPages.active === Tabs.USERS.index
        && location.hash === `#users/${encodeURIComponent(user)}` && $("#userLookupUsername").val() === user
        && $("#userLookupResults .palantir-user-card").length > 0, {timeout: 30000}, username);
    await cas.logg(`The audit record of ${username} opens ${username} on the Users page`);
}

/**
 * Ask the Interrupts section of the Authentication page which interrupt a user would see, and check that it
 * reports the resolved user and the answer of every interrupt source.
 *
 * @param page the puppeteer page
 */
async function verifyInterruptInquiry(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.interrupts()))) {
        await cas.logy("Interrupts endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $("#authenticationTabButton").trigger("click"));
    await page.waitForFunction(() => $.fn.dataTable.isDataTable("#interruptInquirersTable"), {timeout: 30000});
    await page.evaluate(() => {
        const tabs = $("#authentication-tabs");
        tabs.tabs("option", "active", tabs.find("> ul > li").index($("#interrupts").parent()));
    });
    await page.waitForSelector("#interruptUsername", {visible: true});
    await page.type("#interruptUsername", "casuser");
    await page.keyboard.press("Enter");
    await page.waitForFunction(() => $("#interruptInquiryResult").is(":visible")
        || $("#interruptInquiryMessage").is(":visible"), {timeout: 30000});
    const inquiry = await page.evaluate(() => ({
        principal: $("#interruptInquiryPrincipal").text(),
        status: $("#interruptInquiryStatus").text(),
        sources: $("#interruptInquirersTable").DataTable().rows().count(),
        message: $("#interruptInquiryMessage").is(":visible") ? $("#interruptInquiryMessage").text().trim() : ""
    }));
    await cas.logg(`Interrupt inquiry for ${inquiry.principal}: ${inquiry.status}, ${inquiry.sources} source(s)`);
    assert(inquiry.message === "", inquiry.message);
    assert(inquiry.principal === "casuser");
    await cas.screenshot(page);
}

/**
 * List the accounts casuser may impersonate on the Impersonation section of the Authentication page, which shows one
 * card per account, then fetch the attributes of one of them, which opens attribute resolution on the person
 * directory page with that account filled in and its attributes listed.
 *
 * @param page the puppeteer page
 */
async function verifyImpersonationAccounts(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.impersonation()))) {
        await cas.logy("Impersonation endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $("#authenticationTabButton").trigger("click"));
    await page.waitForFunction(() => $("#authentication-tabs").data("ui-tabs") !== undefined, {timeout: 30000});
    await page.evaluate(() => {
        const tabs = $("#authentication-tabs");
        tabs.tabs("option", "active", tabs.find("> ul > li").index($("#surrogacy").parent()));
    });
    await page.waitForSelector("#surrogateUsername", {visible: true});
    await page.type("#surrogateUsername", "casuser");
    await page.click("#fetchSurrogateAccountsButton");
    await page.waitForFunction(() => $("#surrogateAccountsCards [data-surrogate-account]").length === 2, {timeout: 30000});
    const accounts = await page.evaluate(() => $("#surrogateAccountsCards [data-surrogate-account]").toArray()
        .map((card) => card.dataset.surrogateAccount).sort());
    await cas.logg(`${await page.evaluate(() => $("#surrogateAccountsSummary").text())} ${accounts.join(", ")}`);
    assert(accounts.join(",") === "banderson,jsmith");
    await cas.screenshot(page);
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.personDirectory()))) {
        await cas.logy("Person directory endpoint is not available; skipping the attributes of an account");
        return;
    }
    await page.click("#surrogateAccountsCards [data-surrogate-attributes='banderson']");
    await page.waitForFunction(() => PalantirPages.active === Tabs.PERSON_DIRECTORY.index
        && $("#personUsername").val() === "banderson"
        && $("#personDirectoryTable").DataTable().rows().count() > 0, {timeout: 30000});
    const attributes = await page.evaluate(() => $("#personDirectoryTable").DataTable().rows().count());
    await cas.logg(`Attribute resolution for banderson lists ${attributes} attribute(s)`);
    await cas.screenshot(page);
}

/**
 * Look up the throttled attempts of one username, and then of one IP address, on the Throttles page, check the hint and
 * the button that shows all attempts again, then show them all. The page needs the throttles endpoint, which the
 * throttle module provides.
 *
 * @param page the puppeteer page
 */
async function verifyThrottlesUsername(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles()))) {
        await cas.logy("Throttles endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.THROTTLES.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#throttlesUsername").is(":visible"), {timeout: 30000});
    await page.evaluate(() => $("#throttlesUsername").val("PalantirNobody"));
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("/throttles?username=PalantirNobody"), {timeout: 30000}),
        page.click("#filterThrottlesButton")
    ]);
    await page.waitForFunction(() => $("#throttlesUsernameHint").text().startsWith("0 throttled attempts for PalantirNobody")
        && $("#showAllThrottlesButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Throttled attempts of one username: ${response.status()}, ${await page.evaluate(() => $("#throttlesUsernameHint").text())}`);
    assert(response.status() === 200);
    await page.evaluate(() => $("#throttlesUsername").val(""));
    await page.evaluate(() => $("#throttlesAddress").val("203.0.113.250"));
    const [byAddress] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("/throttles?address=203.0.113.250"), {timeout: 30000}),
        page.click("#filterThrottlesButton")
    ]);
    await page.waitForFunction(() => $("#throttlesUsernameHint").text().startsWith("0 throttled attempts from 203.0.113.250")
        && !$("#unlockThrottledAddressButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Throttled attempts of one IP address: ${byAddress.status()}, ${await page.evaluate(() => $("#throttlesUsernameHint").text())}`);
    assert(byAddress.status() === 200);
    await page.click("#showAllThrottlesButton");
    await page.waitForFunction(() => $("#throttlesUsername").val() === "" && $("#throttlesAddress").val() === ""
        && !$("#showAllThrottlesButton").is(":visible"), {timeout: 10000});
    await page.waitForFunction(() => $(`#attribute-tab-${Tabs.THROTTLES.index} .palantir-poll-status[data-poll] .palantir-poll-status__text`).text()
        .startsWith("Updated "), {timeout: 10000});
    await cas.logg("The throttled attempts are read again on their own, and say when they were read");
    await page.waitForFunction(() => !$("#throttlesSummary").prop("hidden")
        && $("#throttlesSummaryTiles [data-throttles-summary=failures]").length === 1
        && $("#throttlesHealth").is(":visible"), {timeout: 30000});
    const summary = await page.evaluate(() => ({
        health: $("#throttlesHealth").text().trim(),
        tiles: $("#throttlesSummaryTiles [data-throttles-summary]").toArray().map((tile) => tile.dataset.throttlesSummary)
    }));
    await cas.logg(`Authentication throttling summary: ${JSON.stringify(summary)}`);
    assert(summary.health.startsWith("Store OK"), `The throttle store can be read: ${summary.health}`);
    assert(["failures", "refused", "locks"].every((tile) => summary.tiles.includes(tile)), `Summary tiles: ${summary.tiles}`);
    await cas.screenshot(page);
}

/**
 * Fail to sign in as a user several times from another browser, then unlock that user from the Throttles page, which
 * lists how many times the user failed and where the last failure was made: the page asks first, naming the user,
 * removes every throttled attempt of the user in one request, and shows none left. Unlocking the user again, as when
 * the attempts expired after they were shown, says that there was nothing to unlock.
 * Sign-in asks for the username first; once the user is throttled, CAS refuses that step (429) and no password is
 * asked for, which ends the attempts.
 *
 * @param browser the puppeteer browser
 * @param page the puppeteer page
 */
async function verifyUnlockUser(browser, page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles()))) {
        await cas.logy("Throttles endpoint is not available; skipping");
        return;
    }
    const username = "palantirlocked";
    const context = await browser.createBrowserContext();
    const other = await cas.newPage(context);
    for (let attempt = 0; attempt < 3; attempt++) {
        await cas.gotoLogin(other);
        await cas.type(other, "#username", username);
        await cas.pressEnter(other);
        await cas.waitForNavigation(other);
        const asked = await other.waitForSelector("#password", {visible: true, timeout: 5000}).then(() => true, () => false);
        if (!asked) {
            await cas.log(`${username} is throttled after ${attempt} failed attempt(s)`);
            break;
        }
        await cas.type(other, "#password", "WrongPassword", true);
        await cas.pressEnter(other);
        await cas.waitForNavigation(other);
    }
    await context.close();
    const before = await page.evaluate(async (user) => (await $.get(`${CasActuatorEndpoints.throttles()}?username=${user}`)).length, username);
    await cas.log(`Throttled attempts of ${username}: ${before}`);
    assert(before > 0, `${username} has throttled attempts to remove`);

    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.THROTTLES.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#throttlesUsername").is(":visible"), {timeout: 30000});
    await page.evaluate((user) => $("#throttlesUsername").val(user), username);
    await page.click("#filterThrottlesButton");
    await page.waitForSelector("#unlockThrottledUserButton:not([hidden])", {timeout: 10000});
    const listed = await page.evaluate(() => {
        const headers = $("#throttlesTable thead th").toArray().map((cell) => cell.textContent.trim());
        const cells = $("#throttlesTable tbody tr").first().find("td").toArray().map((cell) => cell.textContent.trim());
        return Object.fromEntries(headers.map((header, index) => [header, cells[index]]));
    });
    await cas.log(`Throttled attempt of ${username}: ${JSON.stringify(listed)}`);
    assert(Number(listed.Failures) >= 1, "The table counts the failed attempts");
    assert(listed.Endpoint.endsWith("/login") && listed.Node !== "", "The table names the endpoint and node of the last failure");
    assert(!("Tenant" in listed), "The tenant column is hidden without tenants");
    await page.click("#unlockThrottledUserButton");
    await page.waitForFunction((user) => Swal.isVisible() && Swal.getTitle()?.textContent === `Unlock ${user}?`, {timeout: 10000}, username);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().includes(`/throttles?username=${username}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    const removed = (await response.json()).removed;
    await cas.log(`Unlocked ${username}: ${response.status()}, ${removed} removed`);
    assert(response.ok() && removed === before);
    await page.waitForFunction((user) => $("#throttlesUsernameHint").text().startsWith(`0 throttled attempts for ${user}`)
        && $("#unlockThrottledUserButton").prop("hidden"), {timeout: 10000}, username);
    await cas.logg(`Unlocked ${username} from the Throttles page`);

    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.evaluate(() => $("#unlockThrottledUserButton").prop("hidden", false));
    await page.click("#unlockThrottledUserButton");
    await page.waitForFunction((user) => Swal.isVisible() && Swal.getTitle()?.textContent === `Unlock ${user}?`, {timeout: 10000}, username);
    const [again] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().includes(`/throttles?username=${username}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(again.ok() && (await again.json()).removed === 0, "Nothing is left to remove");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Nothing to Unlock", {timeout: 10000});
    const nothing = await page.evaluate(() => Swal.getHtmlContainer()?.textContent ?? "");
    assert(nothing === `${username} has no throttled attempts, so nothing was removed.`, nothing);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.click("#showAllThrottlesButton");
    await cas.logg(`Unlocking ${username} again says there was nothing to unlock`);
}

/**
 * The multifactor credential repositories each get a card with their counts; an export of Google Authenticator
 * accounts imports back as an archive, and deleting every record asks for the repository's name first.
 *
 * @param page the puppeteer page
 */
async function verifyCredentialRepositories(page) {
    await cas.separator();
    const expected = await page.evaluate(() => Object.entries(PalantirAvailability.CREDENTIAL_REPOSITORIES)
        .filter(([, endpoint]) => Boolean(endpoint())).map(([key]) => key));
    if (expected.length === 0) {
        await cas.logy("No multifactor credential repository endpoint is available; skipping");
        return;
    }
    await page.evaluate(() => {
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.MFA.index}]`).trigger("click");
        $("#mfaRepositoriesTab").trigger("click");
    });
    await page.waitForFunction((count) => $("#mfaRepositoriesCards [data-mfa-repository]").length === count
        && $("#mfaRepositoriesCards .palantir-record-card__title p").toArray().every((line) => /user/.test(line.textContent)),
    {timeout: 30000}, expected.length);
    const lines = await page.evaluate(() => $("#mfaRepositoriesCards .palantir-record-card__title p").toArray().map((line) => line.textContent));
    await cas.logg(`Credential repositories: ${lines.join(" | ")}`);

    if (expected.includes("gauthCredentialRepository")) {
        const roundTrip = await page.evaluate(async () => {
            const endpoint = CasActuatorEndpoints.gauthCredentialRepository();
            const exported = await fetch(`${endpoint}/export`, {credentials: "include"});
            const archive = await exported.blob();
            const imported = await fetch(`${endpoint}/import`, {
                method: "POST",
                credentials: "include",
                headers: {"Content-Type": "application/zip", "Accept": "application/json"},
                body: archive
            });
            return {exported: exported.status, imported: imported.status, body: await imported.json()};
        });
        await cas.log(`Google Authenticator export ${roundTrip.exported}, import ${roundTrip.imported}: ${JSON.stringify(roundTrip.body)}`);
        assert(roundTrip.exported === 200 && roundTrip.imported === 201 && typeof roundTrip.body.imported === "number");
    }

    await page.evaluate(() => {
        $("#mfaRepositoriesCards [data-mfa-repository] [data-mfa-repository-action=import]").first().closest("[data-mfa-repository]")
            .find("[data-mfa-repository-action=delete]").prop("disabled", false).trigger("click");
    });
    await page.waitForFunction(() => Swal.isVisible() && $(".swal2-confirm").is(":visible"), {timeout: 10000});
    const confirmation = await page.evaluate(() => ({
        typed: $(".swal2-input").is(":visible"),
        confirm: $(".swal2-confirm").text().trim(),
        cancel: $(".swal2-cancel").text().trim()
    }));
    await cas.logg(`Deleting every record asks: ${JSON.stringify(confirmation)}`);
    assert(!confirmation.typed && confirmation.confirm === "Delete All" && confirmation.cancel === "Cancel");
    await page.click(".swal2-cancel");
    await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});
}

/**
 * Show the audit records of one username on the audit events page, then those of every username again. The admin
 * who signed in has audit records, and every record shown must be one of theirs.
 *
 * @param page the puppeteer page
 */
async function verifyAuditEventsUsername(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.auditLog()))) {
        await cas.logy("Audit log endpoint is not available; skipping");
        return;
    }
    await page.evaluate(async () => {
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.LOGGING.index}]`).trigger("click");
        await initializeDashboardTab(Tabs.LOGGING);
        $("#auditEvents").trigger("click");
    });
    await page.waitForFunction(() => $("#auditEventsUsername").is(":visible"), {timeout: 30000});
    await page.evaluate(() => $("#auditEventsUsername").val("CASADMIN"));
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("principal=%5ECASADMIN%24"), {timeout: 30000}),
        page.click("#filterAuditEventsButton")
    ]);
    assert(response.status() === 200);
    await page.waitForFunction(() => $("#auditEventsUsernameHint").text().includes("for CASADMIN")
        && $("#showAllAuditEventsButton").is(":visible"), {timeout: 15000});
    const principals = await page.evaluate(() => $("#auditEventsTable").DataTable().rows().data().toArray()
        .map((entry) => String(entry.principal).toLowerCase()));
    await cas.logg(`Audit records of one username: ${await page.evaluate(() => $("#auditEventsUsernameHint").text())}`);
    assert(principals.every((principal) => principal === "casadmin"));
    await page.click("#showAllAuditEventsButton");
    await page.waitForFunction(() => $("#auditEventsUsername").val() === "" && !$("#showAllAuditEventsButton").is(":visible"), {timeout: 15000});
    await page.evaluate(() => $("#auditEventsActionFilter").val("success").selectmenu("refresh"));
    const [filtered] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("actionPerformed="), {timeout: 30000}),
        page.click("#refreshAuditEventsButton")
    ]);
    assert(filtered.status() === 200);
    const actions = (await filtered.json()).map((entry) => String(entry.actionPerformed));
    await cas.log(`Successful actions only: ${[...new Set(actions)].join(", ")}`);
    assert(actions.length > 0 && actions.every((action) => !/fail|deny|denied|error|exception|unauthori[sz]ed|invalid/i.test(action)),
        "The action filter is applied by CAS before it counts the records");
    await page.evaluate(() => $("#auditEventsActionFilter").val("all").selectmenu("refresh"));
}

/**
 * Show the consent decisions of one username on the Consent page, then every decision again. The username has no
 * decisions, so the page asks for that username alone and says it found none.
 *
 * @param page the puppeteer page
 */
async function verifyConsentUsername(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.attributeConsent()))) {
        await cas.logy("Attribute consent endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.CONSENT.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#consentUsername").is(":visible"), {timeout: 30000});
    await page.evaluate(() => $("#consentUsername").val("PalantirNobody"));
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().toLowerCase().endsWith("/attributeconsent/palantirnobody"), {timeout: 30000}),
        page.click("#filterConsentButton")
    ]);
    await page.waitForFunction(() => $("#consentUsernameHint").text().startsWith("0 consent decisions for PalantirNobody")
        && $("#showAllConsentButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Consent decisions of one username: ${response.status()}, ${await page.evaluate(() => $("#consentUsernameHint").text())}`);
    assert(response.status() === 200);
    await page.click("#showAllConsentButton");
    await page.waitForFunction(() => $("#consentUsername").val() === "" && !$("#showAllConsentButton").is(":visible"), {timeout: 10000});
    await page.waitForFunction(() => $(`#attribute-tab-${Tabs.CONSENT.index} .palantir-poll-status[data-read] .palantir-poll-status__text`).text()
        .startsWith("Read "), {timeout: 10000});
}

/**
 * Import files on the Consent page. A file that holds one consent decision is stored once the operator confirms, and
 * CAS then holds the decision for its user. A file that holds no consent decision is refused: the page asks first,
 * naming the file, and says that nothing was imported once CAS refuses it. The 400 CAS answers is not counted as a
 * browser error.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifyConsentImport(page, failures) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.attributeConsent()))) {
        await cas.logy("Attribute consent endpoint is not available; skipping");
        return;
    }
    const decision = path.join(os.tmpdir(), "palantir-consent-decision.json");
    fs.writeFileSync(decision, JSON.stringify({
        "@class": "org.apereo.cas.consent.ConsentDecision",
        id: Date.now(),
        principal: "palantirimport",
        service: "https://localhost:9859/anything/palantir-consent-import",
        options: "ATTRIBUTE_NAME",
        reminder: 14,
        reminderTimeUnit: "DAYS",
        attributes: ""
    }, null, 2));
    await (await page.$("#importConsentFile")).uploadFile(decision);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Import palantir-consent-decision.json?", {timeout: 10000});
    const [stored] = await Promise.all([
        page.waitForResponse((answer) => answer.url().toLowerCase().endsWith("/attributeconsent/import"), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(stored.status() === 201, `CAS stores the imported consent decision: ${stored.status()}`);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Imported", {timeout: 10000});
    const done = await page.evaluate(() => Swal.getHtmlContainer()?.textContent ?? "");
    assert(done === "1 consent decision imported.", done);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    const held = await page.evaluate(async () => (await $.get(`${CasActuatorEndpoints.attributeConsent()}/palantirimport`))
        .map((entry) => entry.decision?.service ?? entry.service));
    await cas.log(`Consent decisions of palantirimport: ${JSON.stringify(held)}`);
    assert(held.includes("https://localhost:9859/anything/palantir-consent-import"), "CAS holds the imported decision");
    await page.evaluate(async () => $.ajax({url: `${CasActuatorEndpoints.attributeConsent()}/palantirimport`, type: "DELETE"}));
    fs.rmSync(decision, {force: true});
    await cas.logg("A file with one consent decision is imported");

    const before = failures.length;
    const file = path.join(os.tmpdir(), "palantir-consent.json");
    fs.writeFileSync(file, JSON.stringify({palantir: "not a consent decision"}));
    await (await page.$("#importConsentFile")).uploadFile(file);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Import palantir-consent.json?", {timeout: 10000});
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().toLowerCase().endsWith("/attributeconsent/import"), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(response.status() === 400, `CAS refuses a file without a consent decision: ${response.status()}`);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Nothing Imported", {timeout: 10000});
    const text = await page.evaluate(() => Swal.getHtmlContainer()?.textContent ?? "");
    assert(text.includes("palantir-consent.json"), text);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});
    failures.push(...failures.splice(before).filter((failure) => !/400/.test(failure) || !/attributeConsent\/import/i.test(failure)));
    fs.rmSync(file, {force: true});
    await cas.logg(`Importing a file without a consent decision: ${text}`);
}

/**
 * Check access from the access page: a user without the group an application requires is denied, with the failed
 * step and the missing value shown, and an application without rules lets the user in. Both checks are listed as
 * recent checks. The applications are read before the field is used, so the suggestions shown when it gets focus are
 * settled before typing narrows them, and the 403 the service access endpoint answers for the denied user is not
 * counted as a browser error.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifyAccessCheck(page, failures) {
    await cas.separator();
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.ACCESS_STRATEGY.index}]`).trigger("click"));
    await page.waitForFunction(() => PalantirPages.active === Tabs.ACCESS_STRATEGY.index
        && typeof PalantirAccessCheck !== "undefined" && PalantirAccessCheck.editor !== null, {timeout: 30000});
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.serviceAccess()))) {
        await cas.logy("The service access endpoint is not available; skipping the access check");
        return;
    }
    const before = failures.length;
    await page.evaluate(() => localStorage.removeItem(PalantirAccessCheck.STORAGE_KEY));
    await page.evaluate(() => PalantirAccessCheck.loadApplications());
    await page.click("#accessApplication");
    await page.waitForFunction(() => $(".palantir-access__suggestions:visible .palantir-access__suggestion").length > 0, {timeout: 10000});
    await page.type("#accessApplication", "Staff");
    await page.waitForFunction(() => $(".palantir-access__suggestions:visible .palantir-access__suggestions-header").text().trim() === "1 Application",
        {timeout: 10000}).catch(() => null);
    const header = await page.evaluate(() => $(".palantir-access__suggestions:visible .palantir-access__suggestions-header").text().trim());
    await cas.log(`Suggestions: ${header}`);
    assert(header === "1 Application");
    await page.evaluate(() => $(".palantir-access__suggestions:visible .ui-menu-item:not(.palantir-access__suggestions-header)")
        .first().trigger("mouseenter").trigger("click"));
    await page.waitForFunction(() => PalantirAccessCheck.selected?.name === "Staff Portal", {timeout: 10000});
    const prefilled = await page.evaluate(() => ({
        value: $("#accessApplication").val(),
        resolved: $("#accessTargetHint").hasClass("is-resolved"),
        name: $("#accessTargetHint strong").text().trim()
    }));
    await cas.log(`Staff Portal is checked with ${prefilled.value}, resolved to ${prefilled.name}`);
    assert(prefilled.value === "https://staff.example.org/" && prefilled.resolved && prefilled.name === "Staff Portal");
    await page.evaluate(() => {
        $("#accessApplication").val("https://staff.example.org/home");
        PalantirAccessCheck.update();
    });
    await page.type("#accessUsername", "casuser");
    await page.click("#accessStrategyButton");
    await page.waitForFunction(() => $("#accessResult .palantir-access__verdict").length === 1, {timeout: 30000});
    const denied = await page.evaluate(() => ({
        verdict: $("#accessResult .palantir-access__verdict").attr("class"),
        title: $("#accessResult .palantir-access__verdict h3").text().trim(),
        reason: $("#accessResult .palantir-access__verdict p").text().trim(),
        failed: $("#accessResult .palantir-access__gate.is-failed .palantir-access__gate-title").toArray().map((gate) => gate.textContent.trim()),
        missing: $("#accessResult .palantir-access__rule.is-failed code").toArray().map((code) => code.textContent.trim())
    }));
    await cas.logg(`Access check for Staff Portal: ${JSON.stringify(denied)}`);
    assert(denied.verdict.includes("is-denied") && denied.title === "casuser Is Denied");
    assert(denied.failed.includes("Required Attributes") && denied.missing.includes("memberOf"));
    assert(denied.reason.includes("memberOf needs admins"));
    failures.push(...failures.splice(before).filter((failure) => !/\/actuator\/serviceAccess/.test(failure) || !/403/.test(failure)));

    await page.evaluate(() => $("#accessTargetField [data-access-action=clear]").trigger("click"));
    assert(await page.evaluate(() => $("#accessApplication").val() === "" && PalantirAccessCheck.selected === null));
    await page.type("#accessApplication", "https://portal.example.org/one/home");
    await page.click("#accessStrategyButton");
    await page.waitForFunction(() => $("#accessResult .palantir-access__verdict.is-allowed").length === 1, {timeout: 30000});
    const allowed = await page.evaluate(() => ({
        title: $("#accessResult .palantir-access__verdict h3").text().trim(),
        gates: $("#accessResult .palantir-access__gate").length,
        recent: $("#accessRecentList [data-access-recent]").length
    }));
    await cas.logg(`Access check for Portal: ${JSON.stringify(allowed)}`);
    assert(allowed.title === "casuser May Access Portal" && allowed.gates > 0 && allowed.recent === 2);

    await page.evaluate(() => PalantirAccessCheck.openFor(3));
    await page.waitForFunction(() => $("#accessApplication").val() === "https://staff.example.org/"
        && PalantirAccessCheck.selected?.id === 3, {timeout: 10000});
    await cas.log("The applications' Check Access action opens the access check with Staff Portal picked");

    const protocols = await page.evaluate(() => {
        const saved = new Map(registeredServicesById);
        registeredServicesById.clear();
        PalantirRegisteredServices.version++;
        [
            {"@class": "org.apereo.cas.support.saml.services.SamlRegisteredService", id: 91, name: "Every SP", serviceId: ".*", evaluationOrder: 0},
            {"@class": "org.apereo.cas.services.OidcRegisteredService", id: 92, name: "Every RP", serviceId: "^http.*", clientId: "Client-One", evaluationOrder: 1},
            {"@class": "org.apereo.cas.services.CasRegisteredService", id: 93, name: "Every Client", serviceId: "^http.*", evaluationOrder: 2}
        ].forEach((service) => registeredServicesById.set(String(service.id), service));
        const resolved = (value) => {
            const answer = PalantirAccessCheck.resolve(value);
            return `${answer.parameter?.name}:${answer.service?.id}`;
        };
        PalantirAccessCheck.choose(null);
        const url = resolved("https://app.example.org/");
        const client = resolved("client-one");
        PalantirAccessCheck.choose(registeredServicesById.get("91"));
        const entity = resolved("https://sp.example.org/shibboleth");
        PalantirAccessCheck.choose(null);
        registeredServicesById.set("94", {"@class": "org.apereo.cas.support.saml.services.SamlRegisteredService", id: 94, name: "Named SP",
            serviceId: "https://named\\.example\\.org/sp", evaluationOrder: -1});
        PalantirRegisteredServices.version++;
        const pasted = PalantirAccessCheck.resolve("https://named.example.org/sp");
        $("#accessApplication").val("https://named.example.org/sp");
        PalantirAccessCheck.update();
        const offered = $("#accessTargetHint [data-access-action='pick']").map((_, button) => button.dataset.serviceId).get();
        $("#accessTargetHint [data-access-action='pick'][data-service-id='94']").trigger("click");
        const picked = resolved("https://named.example.org/sp");
        const kept = $("#accessApplication").val();
        PalantirAccessCheck.choose(null);
        registeredServicesById.clear();
        saved.forEach((service, id) => registeredServicesById.set(id, service));
        PalantirRegisteredServices.version++;
        return {url, client, entity, ambiguous: (pasted.choices ?? []).map((service) => service.id), offered, picked, kept};
    });
    const unavailable = await page.evaluate(() => [
        PalantirAccessCheck.verdict({username: "casuser", label: "Portal"}, 404, null).style,
        PalantirAccessCheck.verdict({username: "casuser", label: "Portal"}, 500, {allowed: false, reason: "broken", steps: []}).style
    ]);
    assert(unavailable.every((style) => style === "is-unavailable"));
    const repeated = await page.evaluate(() => {
        $("#accessCheckPassword").prop("checked", false).trigger("change");
        PalantirAccessCheck.repeat({label: "Portal", username: "casuser", password: true,
            parameter: {name: "service", value: "https://portal.example.org/one/home"}, applicationId: "1"});
        const asked = $("#accessCheckPassword").prop("checked") && !$("#accessPasswordField").prop("hidden")
            && document.activeElement?.id === "accessPassword";
        $("#accessCheckPassword").prop("checked", false).trigger("change");
        return asked;
    });
    await cas.log(`Repeating a check that checked the password asks for it: ${repeated}`);
    assert(repeated);
    await cas.log(`With catch-all SAML, OIDC and CAS applications: ${JSON.stringify(protocols)}`);
    assert(protocols.url === "service:93" && protocols.client === "client_id:92" && protocols.entity === "entityId:91");
    assert(JSON.stringify(protocols.ambiguous) === JSON.stringify([94, 93]) && JSON.stringify(protocols.offered) === JSON.stringify(["94", "93"]));
    assert(protocols.picked === "entityId:94" && protocols.kept === "https://named.example.org/sp");
}

/**
 * The Users page shows the QR Code Devices card for casuser even with no device, authorizes a device typed on it
 * through the QR devices endpoint, lists it, and removes it after asking first; the endpoint no longer lists it.
 *
 * @param page the puppeteer page
 */
async function verifyQrDevices(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.qrDevices()))) {
        await cas.logy("The QR devices endpoint is not available; skipping");
        return;
    }
    const device = "palantir-qr-device";
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    await page.waitForSelector("#userLookupResults [data-user-source='qrDevices'] #userQrDeviceId", {timeout: 30000});
    await page.evaluate(() => $("#userLookupResults [data-user-source='qrDevices']").prop("open", true));
    await page.type("#userQrDeviceId", device);
    await page.click("#userLookupResults [data-user-qr-authorize]");
    const button = `#userLookupResults [data-user-source='qrDevices'] [data-user-action='remove-qr-device'][data-key='${device}']`;
    await page.waitForSelector(button, {timeout: 30000});
    const title = await page.evaluate(() => $("#userLookupResults [data-user-source='qrDevices'] summary").text().replace(/\s+/g, " ").trim());
    await cas.logg(`QR code devices of casuser: ${title}`);
    await page.$eval(button, (element) => element.click());
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Remove This QR Code Device?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((selector) => $(selector).length === 0, {timeout: 30000}, button);
    const devices = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/qrDevices/casuser", "GET", {}, 200));
    assert(!devices.includes(device), `The QR code device is removed: ${devices}`);
    await cas.logg(`Removed the QR code device ${device} of casuser from the Users page`);
    await cas.screenshot(page);
}

/**
 * The CAS Simple provider on the multifactor page issues a token of the provider for casuser and a registered
 * application, and shows it once with its user, service and lifetime; a wrong password issues no token, which CAS
 * answers with 400.
 *
 * @param page the puppeteer page
 * @param failures the browser errors recorded so far
 */
async function verifySimpleMfaToken(page, failures) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.mfaSimple()))) {
        await cas.logy("The simple multifactor endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => {
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.MFA.index}]`).trigger("click");
        $("#mfaProvidersTab").trigger("click");
    });
    await page.waitForSelector("[data-mfa-provider-id='mfa-simple']", {timeout: 60000});
    await page.click("[data-mfa-provider-id='mfa-simple']");
    const button = "#mfaProviderDetail [data-mfa-provider-action='simple-token']";
    await page.waitForSelector(button, {timeout: 10000});
    const before = failures.length;
    for (const [password, expected] of [["Mellon", "Simple MFA Token Issued"], ["wrong", "No Token Issued"]]) {
        await page.click(button);
        await page.waitForFunction(() => Swal.isVisible() && $("#mfaSimpleUsername").length === 1, {timeout: 10000});
        await page.type("#mfaSimpleUsername", "casuser");
        await page.type("#mfaSimplePassword", password);
        await page.type("#mfaSimpleService", "https://portal.example.org/one");
        await page.click(".swal2-confirm");
        await page.waitForFunction((title) => Swal.isVisible() && Swal.getTitle()?.textContent === title, {timeout: 30000}, expected);
        const shown = await page.evaluate(() => $(".palantir-mfa-simple__token dd").toArray().map((entry) => entry.textContent.trim()));
        await cas.logg(`${expected}: ${JSON.stringify(shown)}`);
        if (password === "Mellon") {
            assert(/^CASMFA-/.test(shown[0]) && shown[1] === "casuser" && shown[2] === "https://portal.example.org/one", `Token shown: ${shown}`);
        }
        await cas.screenshot(page);
        await page.evaluate(() => Swal.close());
        await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});
    }
    failures.push(...failures.splice(before).filter((failure) => !/400/.test(failure) || !/actuator\/mfaSimple/.test(failure)));
}

/**
 * Open the Applications page and wait until its table is built. A new visit lands on Home, and the applications
 * steps of this scenario need the table, the cards and the applications loaded.
 *
 * @param page the puppeteer page
 */
async function openApplications(page) {
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.APPLICATIONS.index}]`).trigger("click"));
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index
        && $.fn.dataTable.isDataTable("#applicationsTable"), {timeout: 30000});
}

/**
 * Wait for the two applications of the scenario to be loaded, since the command palette finds an application among
 * them. Both are named Portal, so going to one must mark it by its id rather than by its name.
 *
 * @param page the puppeteer page
 */
async function waitForApplications(page) {
    await page.waitForFunction(() => [...registeredServicesById.values()].filter((service) => service.name === "Portal").length === 2,
        {timeout: 30000});
    await cas.logg("Both applications named Portal are loaded");
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const failures = trackFailures(page);

    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        const login = await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        await cas.log(`${login.status()} ${login.statusText()}`);
        assert(login.status() === 200);
    }
    await cas.screenshot(page);

    await page.evaluate(() => window.localStorage.clear());
    const response = await cas.goto(page, DASHBOARD_URL);
    await cas.log(`${response.status()} ${response.statusText()}`);
    assert(response.ok());

    await waitForDashboard(page);
    await openApplications(page);
    await waitForApplications(page);
    await verifyCommandPalette(page);
    await verifyPaletteActions(page);
    await verifyUserLookup(page, failures);
    await verifySessionAndTokenCards(page, failures);
    await verifyEndAllSessions(browser, page);
    await verifyRevokeAllConsent(page);
    await verifyInterruptInquiry(page);
    await verifyImpersonationAccounts(page);
    await verifyThrottlesUsername(page);
    await verifyUnlockUser(browser, page);
    await verifyConsentUsername(page);
    await verifyConsentImport(page, failures);
    await verifyAuditEventsUsername(page);
    await verifyAuditUserLink(page);
    await verifyCredentialRepositories(page);
    await verifyQrDevices(page);
    await verifySimpleMfaToken(page, failures);
    await verifyAccessCheck(page, failures);

    if (failures.length > 0) {
        await cas.logr(`Browser reported ${failures.length} error(s):`);
        for (const failure of failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert(failures.length === 0, `Browser errors: ${failures.join(" | ")}`);
    await cas.logg("Palantir search and user lookups verified with no browser errors");
    await cas.closeBrowser(browser);
})();
