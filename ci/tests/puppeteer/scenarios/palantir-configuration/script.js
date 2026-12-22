/* global $, CAS_FEATURES, CasActuatorEndpoints, Swal, Tabs, PalantirPages, PalantirScripts,
   PalantirDashboardConfiguration */
const assert = require("assert");
const cas = require("../../cas.js");

/*
 * Palantir's configuration pages with a property source CAS can change, here MongoDb: new, updated and deleted
 * properties, a new external identity provider and a new attribute repository, each saved as properties, and Delete
 * All. After each change Palantir offers to refresh CAS; the scenario declines, since the properties are read back
 * from the property source, from the environment endpoint and from MongoDb itself.
 */
const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

/**
 * Record every uncaught error, console error and failed response for the whole run.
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
 * Wait until the dashboard is shown and its scripts have run.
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
    await cas.logg("Dashboard ready");
}

/**
 * The properties MongoDb holds for CAS, read from the database itself.
 *
 * @returns {Promise<Object<string, string>>} the values by property name
 */
async function storedProperties() {
    const output = await cas.dockerExec("mongodb-server", ["mongosh", "--quiet", "--authenticationDatabase", "admin",
        "mongodb://root:secret@localhost:27017/cas", "--eval",
        "JSON.stringify(db.MongoDbProperty.find({}, {_id: 0, name: 1, value: 1}).toArray())"]);
    return Object.fromEntries(JSON.parse(output.split("\n").pop()).map((entry) => [entry.name, entry.value]));
}

/**
 * The properties of the changeable property sources as the environment endpoint reports them.
 *
 * @param page the puppeteer page
 * @returns {Promise<Object<string, string>>} the values by property name
 */
async function environmentProperties(page) {
    return page.evaluate(async () => {
        const mutable = PalantirDashboardConfiguration.mutablePropertySources();
        const response = await $.get(CasActuatorEndpoints.env());
        return Object.assign({}, ...response.propertySources
            .filter((source) => mutable.some((name) => source.name.endsWith(name)))
            .map((source) => Object.fromEntries(Object.entries(source.properties).map(([name, entry]) => [name, entry.value]))));
    });
}

/**
 * Decline the refresh Palantir offers once a change is saved, after checking that the offer names the change.
 *
 * @param page the puppeteer page
 * @param title the title the offer is expected to have
 */
async function declineRefresh(page, title) {
    await page.waitForFunction((expected) => Swal.isVisible() && Swal.getTitle()?.textContent === expected
        && $(".swal2-cancel").is(":visible"), {timeout: 30000}, title);
    await page.click(".swal2-cancel");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await cas.log(`Declined the refresh offered after: ${title}`);
}

/**
 * Show a page of the dashboard and one of its inner tabs.
 *
 * @param page the puppeteer page
 * @param tab the name of the page in Tabs
 * @param link the selector of the inner tab's link
 * @param ready the selector of a control that is shown once the inner tab is ready
 */
async function openPanel(page, tab, link, ready) {
    await page.evaluate((name) => PalantirPages.open(Tabs[name]), tab);
    await page.waitForFunction((selector) => $(selector).is(":visible"), {timeout: 30000}, link);
    await page.evaluate((selector) => $(selector).trigger("click"), link);
    await page.waitForFunction((selector) => $(selector).is(":visible"), {timeout: 30000}, ready);
}

/**
 * Choose an item of a jQuery UI select menu through the widget, as a click on the item would.
 *
 * @param page the puppeteer page
 * @param id the id of the select
 * @param text the text of the item to choose
 */
async function chooseFromSelectMenu(page, id, text) {
    await page.evaluate((selectId, label) => {
        const select = $(`#${selectId}`);
        select.selectmenu("open");
        const menu = select.selectmenu("menuWidget");
        const item = menu.find("li").filter((index, entry) => $(entry).text().trim() === label).first();
        menu.menu("focus", null, item);
        menu.menu("select", $.Event("click", {target: item[0]}));
    }, id, text);
    await page.waitForFunction((selectId, label) => $(`#${selectId} option:selected`).text().trim() === label,
        {timeout: 10000}, id, text);
}

/**
 * Click a button of the jQuery UI dialog an element belongs to.
 *
 * @param page the puppeteer page
 * @param dialog the selector of the dialog's content
 * @param label the button's text
 */
async function clickDialogButton(page, dialog, label) {
    await page.evaluate((selector, text) => $(selector).closest(".ui-dialog").find(".ui-dialog-buttonpane button")
        .filter((index, button) => $(button).text().trim() === text).trigger("click"), dialog, label);
}

/**
 * Open the row menu of the row of a table that shows a text, and choose an item.
 *
 * @param page the puppeteer page
 * @param table the selector of the table
 * @param text the text the row shows
 * @param item the menu item
 */
async function chooseFromRowMenu(page, table, text, item) {
    const row = await page.evaluateHandle((selector, shown) => $(`${selector} tbody tr`).toArray()
        .find((element) => !element.classList.contains("dtrg-group") && element.textContent.includes(shown)), table, text);
    assert(row.asElement() !== null, `${table} shows ${text}`);
    await row.asElement().click({button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    await page.locator(`.context-menu-list ::-p-text(${item})`).click();
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
}

/**
 * Start from an empty property source: the properties a failed earlier attempt left are removed through the
 * configuration endpoint. The property source is the only one CAS can change, so Palantir offers the New buttons.
 *
 * @param page the puppeteer page
 */
async function verifyChangeablePropertySource(page) {
    await cas.separator();
    const sources = await page.evaluate(() => PalantirDashboardConfiguration.mutablePropertySources());
    await cas.log(`Property sources CAS can change: ${JSON.stringify(sources)}`);
    assert(sources.length === 1 && /MongoDb/i.test(sources[0]), `MongoDb is the property source CAS can change: ${sources}`);
    await page.evaluate(async () => $.ajax({url: CasActuatorEndpoints.casConfig(), method: "DELETE",
        contentType: "application/json", data: JSON.stringify({})}));
    assert(Object.keys(await storedProperties()).length === 0, "MongoDb holds no property before the scenario starts");
}

/**
 * Create a property with New Property, change its value from its row menu, then delete it from the row menu. Each
 * change reaches MongoDb and the environment endpoint, and the table of the property source follows it.
 *
 * @param page the puppeteer page
 */
async function verifyPropertyChanges(page) {
    await cas.separator();
    const name = "palantir.scenario.greeting";
    await openPanel(page, "CONFIGURATION", "a[href='#mutableconfigsource-tab']", "#newConfigPropertyButton");
    await page.click("#newConfigPropertyButton");
    await page.waitForFunction(() => $("#newConfigurationDialog").dialog("isOpen"), {timeout: 10000});
    await page.evaluate(() => {
        const select = $("#newConfigPropertyName")[0].tomselect;
        select.clear(true);
        select.focus();
    });
    await page.keyboard.type(name);
    await page.evaluate(() => $("#newConfigPropertyValue").val("hello"));
    const [created] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST" && /\/casConfig\/update$/i.test(answer.url()), {timeout: 30000}),
        clickDialogButton(page, "#newConfigurationDialog", "OK")
    ]);
    assert(created.ok(), `CAS stores the new property: ${created.status()}`);
    await declineRefresh(page, `New Property ${name} Created`);
    await page.waitForFunction((property) => $("#mutableConfigurationTable").DataTable().rows().data().toArray()
        .some((row) => row.propertyName === property && row.propertyValue === "hello"), {timeout: 30000}, name);
    assert((await storedProperties())[name] === "hello");
    assert((await environmentProperties(page))[name] === "hello");
    await cas.logg(`New property ${name} is stored and listed`);

    await chooseFromRowMenu(page, "#mutableConfigurationTable", name, "Update Configuration Property Value");
    await page.waitForFunction(() => $("#newConfigurationDialog").dialog("isOpen") && $("#newConfigPropertyValue").val() === "hello",
        {timeout: 10000});
    await page.evaluate(() => $("#newConfigPropertyValue").val("hello again"));
    const [updated] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST" && /\/casConfig\/update$/i.test(answer.url()), {timeout: 30000}),
        clickDialogButton(page, "#newConfigurationDialog", "OK")
    ]);
    assert(updated.ok(), `CAS stores the new value: ${updated.status()}`);
    assert(JSON.parse(updated.request().postData()).every((entry) => entry.name === name && entry.value === "hello again"),
        updated.request().postData());
    await declineRefresh(page, `New Property ${name} Created`);
    assert((await storedProperties())[name] === "hello again");
    assert((await environmentProperties(page))[name] === "hello again");
    await cas.logg(`Property ${name} is updated from its row menu`);

    await page.waitForFunction((property) => $("#mutableConfigurationTable").DataTable().rows().data().toArray()
        .some((row) => row.propertyName === property && row.propertyValue === "hello again"), {timeout: 30000}, name);
    await chooseFromRowMenu(page, "#mutableConfigurationTable", name, "Delete Configuration Property Value");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent.startsWith("Are You Sure You Want to Delete This Entry from"),
        {timeout: 10000});
    const [deleted] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE" && /\/casConfig$/i.test(answer.url()), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(deleted.ok(), `CAS removes the property: ${deleted.status()}`);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent.endsWith("Removed"), {timeout: 30000});
    await declineRefresh(page, await page.evaluate(() => Swal.getTitle().textContent));
    await page.waitForFunction((property) => !$("#mutableConfigurationTable").DataTable().rows().data().toArray()
        .some((row) => row.propertyName === property), {timeout: 30000}, name);
    assert(!(name in await storedProperties()));
    assert(!(name in await environmentProperties(page)));
    await cas.logg(`Property ${name} is deleted from its row menu`);
}

/**
 * Add an OpenID Connect identity provider with New on the External Identity Providers panel. OK with nothing filled in
 * sends nothing and points at the first required field; choosing OAuth2 shows the OAuth2 fields instead of the
 * discovery URL, and OpenID Connect shows them again. The provider is saved as the properties of the next OpenID
 * Connect client, with the fields left empty out of it.
 *
 * @param page the puppeteer page
 */
async function verifyNewExternalIdentityProvider(page) {
    await cas.separator();
    await openPanel(page, "AUTHENTICATION", "#delegatedclients", "#newExternalIdentityProvider");
    const updates = [];
    const onRequest = (request) => {
        if (request.method() === "POST" && /\/casConfig\/update$/i.test(request.url())) {
            updates.push(request.postData());
        }
    };
    page.on("request", onRequest);
    await page.click("#newExternalIdentityProvider");
    await page.waitForFunction(() => $("#newExternalIdentityProviderDialog").dialog("isOpen")
        && $("#externalIdPTypeSelect").selectmenu("instance") !== undefined, {timeout: 10000});
    const types = await page.evaluate(() => $("#externalIdPTypeSelect option").toArray().map((option) => option.value));
    await cas.log(`Identity provider types offered: ${types.join(", ")}`);
    assert(JSON.stringify(types) === JSON.stringify(["OIDC", "OAUTH2", "KEYCLOAK"]), types.join(", "));

    await clickDialogButton(page, "#newExternalIdentityProviderDialog", "OK");
    await cas.sleep(1000);
    const focused = await page.evaluate(() => document.activeElement?.id);
    assert(updates.length === 0 && focused === "externalIdentityProviderOAuthOidcClientId",
        `Nothing is sent while a required field is empty, and the first one gets the focus: ${updates.length}, ${focused}`);

    await chooseFromSelectMenu(page, "externalIdPTypeSelect", "OAuth2 Identity Provider");
    const oauth = await page.evaluate(() => ({
        authorize: $("#externalIdentityProviderOAuthAuthorizeUrl").is(":visible"),
        discovery: $("#externalIdentityProviderOidcDiscoveryUrl").is(":visible")
    }));
    assert(oauth.authorize && !oauth.discovery, `OAuth2 shows its own fields: ${JSON.stringify(oauth)}`);
    await chooseFromSelectMenu(page, "externalIdPTypeSelect", "OpenID Connect Provider");
    const oidc = await page.evaluate(() => ({
        authorize: $("#externalIdentityProviderOAuthAuthorizeUrl").is(":visible"),
        discovery: $("#externalIdentityProviderOidcDiscoveryUrl").is(":visible")
    }));
    assert(!oidc.authorize && oidc.discovery, `OpenID Connect shows the discovery URL: ${JSON.stringify(oidc)}`);

    await page.type("#externalIdentityProviderOAuthOidcClientId", "palantir-client");
    await page.type("#externalIdentityProviderOAuthOidcClientSecret", "palantir-secret");
    await page.type("#externalIdentityProviderOidcDiscoveryUrl", "https://localhost:8444/oidc/.well-known/openid-configuration");
    await page.type("#externalIdentityProviderOAuthScope", "openid profile");
    await page.type("#externalIdentityProviderClientName", "PalantirOidcClient");
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST" && /\/casConfig\/update$/i.test(answer.url()), {timeout: 30000}),
        clickDialogButton(page, "#newExternalIdentityProviderDialog", "OK")
    ]);
    assert(response.ok(), `CAS stores the identity provider: ${response.status()}`);
    await declineRefresh(page, "New External Identity Provider Created");
    page.off("request", onRequest);
    const sent = JSON.parse(updates[0]).map((entry) => entry.name);
    await cas.log(`Properties sent: ${sent.join(", ")}`);
    assert(updates.length === 1 && JSON.stringify(sent) === JSON.stringify([
        "cas.authn.pac4j.oidc[].generic.id",
        "cas.authn.pac4j.oidc[].generic.secret",
        "cas.authn.pac4j.oidc[].generic.discovery-uri",
        "cas.authn.pac4j.oidc[].generic.scope",
        "cas.authn.pac4j.oidc[].generic.client-name"
    ]), "Only the fields filled in are sent; Auto Redirect is left at None, so it is not sent");
    const stored = await storedProperties();
    assert(stored["cas.authn.pac4j.oidc[0].generic.id"] === "palantir-client"
        && stored["cas.authn.pac4j.oidc[0].generic.client-name"] === "PalantirOidcClient", JSON.stringify(stored));
    assert(!await page.evaluate(() => $("#newExternalIdentityProviderDialog").length), "The dialog is closed");
    await cas.logg("New external identity provider is stored as the next OpenID Connect client");
}

/**
 * Add a STUB attribute repository with New on the Attribute Repositories panel. Add with no mapped attribute sends
 * nothing; once one is filled in, it is saved as a STUB attribute in the property source.
 *
 * @param page the puppeteer page
 */
async function verifyNewAttributeRepository(page) {
    await cas.separator();
    await openPanel(page, "PERSON_DIRECTORY", "#attributeRepositoriesTab", "#newAttributeRepositoryButton");
    const updates = [];
    const onRequest = (request) => {
        if (request.method() === "POST" && /\/casConfig\/update$/i.test(request.url())) {
            updates.push(request.postData());
        }
    };
    page.on("request", onRequest);
    await page.click("#newAttributeRepositoryButton");
    await page.waitForFunction(() => $("#newAttributeRepositoryDialog").dialog("isOpen")
        && $("#attributeRepositoryType").val() === "STUB", {timeout: 30000});
    const shown = await page.evaluate(() => ({
        stub: $("#registeredServiceAttributeRepositoryStubAttributeKeyMapContainer").is(":visible"),
        ldap: $("#attributeRepositoryLdapUrl").is(":visible"),
        jdbc: $("#attributeRepositoryJdbcUrl").is(":visible")
    }));
    assert(shown.stub && !shown.ldap && !shown.jdbc, `Only the STUB fields are shown: ${JSON.stringify(shown)}`);

    await page.click("#addAttributeRepositoryButton");
    await cas.sleep(1000);
    assert(updates.length === 0, "Nothing is sent without a mapped attribute");

    const row = "#registeredServiceAttributeRepositoryStubAttributeKeyMapContainer [data-mapped-input-row='true']";
    await page.type(`${row} input[data-mapped-field-role='key']`, "palantirColor");
    await page.type(`${row} input[data-mapped-field-role='value']`, "blue");
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST" && /\/casConfig\/update$/i.test(answer.url()), {timeout: 30000}),
        page.click("#addAttributeRepositoryButton")
    ]);
    assert(response.ok(), `CAS stores the attribute repository: ${response.status()}`);
    await declineRefresh(page, "New STUB Attribute Repository Created");
    page.off("request", onRequest);
    const sent = JSON.parse(updates[0]);
    await cas.log(`Properties sent: ${JSON.stringify(sent)}`);
    assert(updates.length === 1 && sent.length === 1 && sent[0].name === "cas.authn.attribute-repository.stub.attributes.palantirColor"
        && sent[0].value === "blue" && /MongoDb/i.test(sent[0].propertySource), JSON.stringify(sent));
    assert((await storedProperties())["cas.authn.attribute-repository.stub.attributes.palantirColor"] === "blue");
    assert(!await page.evaluate(() => $("#newAttributeRepositoryDialog").length), "The dialog is closed and removed");
    await cas.logg("New STUB attribute repository is stored");
}

/**
 * Delete All on the property source's panel removes every property the scenario added, once confirmed.
 *
 * @param page the puppeteer page
 */
async function verifyDeleteAll(page) {
    await cas.separator();
    assert(Object.keys(await storedProperties()).length > 0, "The scenario left properties to delete");
    await openPanel(page, "CONFIGURATION", "a[href='#mutableconfigsource-tab']", "#deleteAllConfigurationPropertiesButton");
    await page.click("#deleteAllConfigurationPropertiesButton");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Delete Configuration Properties", {timeout: 10000});
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE" && /\/casConfig$/i.test(answer.url()), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(response.ok(), `CAS removes every property: ${response.status()}`);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent.endsWith("All Properties Removed"), {timeout: 30000});
    await declineRefresh(page, await page.evaluate(() => Swal.getTitle().textContent));
    assert(Object.keys(await storedProperties()).length === 0, "MongoDb holds no property after Delete All");
    await page.waitForFunction(() => $("#mutableConfigurationTable").DataTable().rows().count() === 0, {timeout: 30000});
    await cas.logg("Delete All removes every property of the property source");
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
        assert(login.status() === 200);
    }
    await page.evaluate(() => window.localStorage.clear());
    const response = await cas.goto(page, DASHBOARD_URL);
    assert(response.ok());
    await waitForDashboard(page);

    await verifyChangeablePropertySource(page);
    await verifyPropertyChanges(page);
    await verifyNewExternalIdentityProvider(page);
    await verifyNewAttributeRepository(page);
    await verifyDeleteAll(page);

    if (failures.length > 0) {
        await cas.logr(`Browser reported ${failures.length} error(s):`);
        for (const failure of failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert(failures.length === 0, `Browser errors: ${failures.join(" | ")}`);
    await cas.logg("Palantir configuration changes verified with no browser errors");
    await cas.closeBrowser(browser);
})();
