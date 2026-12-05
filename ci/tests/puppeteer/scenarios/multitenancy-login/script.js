const cas = require("../../cas.js");
const assert = require("assert");

const SERVICE = "https://localhost:9859/anything/cas";
const ATTRIBUTES_SERVICE = "https://localhost:9859/anything/tenantattributes";
const CAS_V1_FAILURE = "no\n\n";
const API_TOKEN = "elvish-9f3c1a";
const TENANT_USERS = {
    shire: ["casadmin", "P@ssw0rd"],
    moria: ["casweb", "p@ssw0rd"],
    rivendell: ["casweb", "p@ssw0rd"]
};

async function serviceTicket(page, tenantId, service = SERVICE) {
    await cas.gotoLoginForTenant(page, tenantId, service);
    await cas.sleep(1000);
    if (await cas.isVisible(page, "#username")) {
        const [username, password] = TENANT_USERS[tenantId];
        await cas.loginWith(page, username, password);
        await cas.sleep(1000);
    }
    return cas.assertTicketParameter(page);
}

async function validateJson(path, ticket, service = SERVICE, headers = {}) {
    const body = await cas.doRequest(`https://localhost:8443/cas/${path}?service=${service}&ticket=${ticket}&format=JSON`,
        "GET", headers, 200);
    await cas.log(body);
    return JSON.parse(body).serviceResponse;
}

async function validateCas1(path, ticket, service = SERVICE) {
    const body = await cas.doRequest(`https://localhost:8443/cas/${path}?service=${service}&ticket=${ticket}`, "GET", {}, 200);
    await cas.log(body);
    return body;
}

async function verifyTenant(browser, tenantId) {
    const context = await browser.createBrowserContext();

    const page = await cas.newPage(browser);
    let response = await cas.gotoLogin(page);
    assert(response.status() === 404);
    response = await cas.gotoLogout(page);
    assert(response.status() === 404);

    await cas.gotoLoginForTenant(page, tenantId);
    await cas.sleep(1000);

    switch (tenantId) {
    case "shire":
        await cas.assertVisibility(page, "li #CasClient1");
        await cas.assertInvisibility(page, "li #CasClient2");
        await cas.assertInvisibility(page, "#casFooter");
        await cas.assertInnerText(page, "#securityNotice", "Close your browser");

        response = await cas.loginWith(page, "casweb", "p@ssw0rd");
        assert(response.status() === 401);
        await cas.loginWith(page, "casadmin", "P@ssw0rd");
        break;
    case "moria":
        await cas.assertVisibility(page, "li #CasClient2");
        await cas.assertVisibility(page, "#casFooter");
        await cas.assertInvisibility(page, "li #CasClient1");
        await cas.assertInnerTextStartsWith(page, "#securityNotice", "For security reasons");

        response = await cas.loginWith(page);
        assert(response.status() === 401);
        await cas.loginWith(page, "casweb", "p@ssw0rd");
        break;
    }
    await cas.sleep(1000);
    const cookie = await cas.assertCookie(page);
    assert(cookie.path === `/cas/tenants/${tenantId}`);

    const page2 = await cas.newPage(browser);
    await cas.gotoLoginForTenant(page2, tenantId);
    await cas.sleep(1000);
    await cas.assertCookie(page2);
    await cas.gotoLogoutForTenant(page2, tenantId);
    await cas.sleep(1000);
    await context.close();
}

async function verifySessionStaysInTenant(browser) {
    const service = "https://localhost:9859/anything/cas";
    const page = await cas.newPage(browser);
    await cas.gotoLoginForTenant(page, "shire");
    await cas.sleep(1000);
    await cas.loginWith(page, "casadmin", "P@ssw0rd");
    await cas.sleep(1000);
    const cookie = await cas.assertCookie(page);
    await page.setCookie({...cookie, path: "/cas/tenants/moria"});

    await cas.gotoLoginForTenant(page, "moria", service);
    await cas.sleep(1000);
    await cas.assertTicketParameter(page, false);
    await cas.assertVisibility(page, "#username");

    await cas.log("The refused attempt in Moria leaves the Shire session in place");
    await cas.gotoLoginForTenant(page, "shire", service);
    await cas.sleep(1000);
    await cas.assertTicketParameter(page);

    await cas.doRequest("https://localhost:8443/cas/tenants/shire/login", "GET", {"X-Tenant-Id": "moria"}, 400);
    await cas.doRequest("https://localhost:8443/cas/tenants/shire/login", "GET", {"X-Tenant-Id": "shire"}, 200);
    await cas.gotoLogoutForTenant(page, "shire");
    await page.close();
}

async function verifyLoginFlowStaysInTenant(browser) {
    const context = await browser.createBrowserContext();
    const page = await cas.newPage(context);
    await cas.gotoLoginForTenant(page, "shire");
    await cas.sleep(1000);
    const shireExecution = await page.$eval("input[name=execution]", (el) => el.value);

    await cas.gotoLoginForTenant(page, "moria");
    await cas.sleep(1000);
    await page.$eval("input[name=execution]", (el, value) => el.value = value, shireExecution);
    await cas.loginWith(page, "casweb", "p@ssw0rd");
    await cas.sleep(1000);
    await cas.assertCookie(page, false);
    await context.close();
}

/**
 * Rivendell lists CAS30 as its only protocol (TenantCasAuthenticationProtocolPolicy), so its tickets are refused
 * over CAS v1 and v2 with the code of a failed validation specification. Validation consumes the ticket before
 * the specification is checked, so the refused ticket cannot be validated again over CAS v3.
 */
async function verifyTenantProtocolPolicy(browser) {
    const context = await browser.createBrowserContext();
    const page = await cas.newPage(context);

    await cas.log("Rivendell accepts CAS v3 validation");
    let ticket = await serviceTicket(page, "rivendell");
    let response = await validateJson("tenants/rivendell/p3/serviceValidate", ticket);
    assert.equal(response.authenticationSuccess.user, "casweb");

    await cas.log("Rivendell refuses CAS v2 validation, and the refused ticket is consumed");
    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("tenants/rivendell/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INVALID_TICKET_SPEC");
    assert(response.authenticationSuccess === undefined);
    response = await validateJson("tenants/rivendell/p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INVALID_TICKET");

    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("tenants/rivendell/proxyValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INVALID_TICKET_SPEC");
    assert(response.authenticationSuccess === undefined);

    await cas.log("Rivendell refuses CAS v1 validation");
    ticket = await serviceTicket(page, "rivendell");
    assert.equal(await validateCas1("tenants/rivendell/validate", ticket), CAS_V1_FAILURE);

    await cas.log("The tenant header applies the same policy at the url outside of any tenant");
    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("serviceValidate", ticket, SERVICE, {"X-Tenant-Id": "rivendell"});
    assert.equal(response.authenticationFailure.code, "INVALID_TICKET_SPEC");
    assert(response.authenticationSuccess === undefined);

    await cas.log("Moria lists no protocols and accepts CAS v2 validation");
    ticket = await serviceTicket(page, "moria");
    response = await validateJson("tenants/moria/serviceValidate", ticket);
    assert.equal(response.authenticationSuccess.user, "casweb");
    await context.close();
}

/**
 * A service ticket is only validated in the tenant it was issued in. DefaultCentralAuthenticationService refuses
 * another tenant, or no tenant, with UnknownTenantException, which the validation controllers answer with
 * INTERNAL_ERROR; the failed attempt counts as a use, so the ticket is gone afterwards.
 */
async function verifyTicketsStayInTenant(browser) {
    const context = await browser.createBrowserContext();
    const page = await cas.newPage(context);

    await cas.log("A Rivendell ticket is refused by Moria and cannot be used in Rivendell afterwards");
    let ticket = await serviceTicket(page, "rivendell");
    let response = await validateJson("tenants/moria/p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);
    response = await validateJson("tenants/rivendell/p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INVALID_TICKET");

    await cas.log("A Rivendell ticket is refused outside of any tenant");
    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);

    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);

    ticket = await serviceTicket(page, "rivendell");
    assert.equal(await validateCas1("validate", ticket), CAS_V1_FAILURE);

    await cas.log("A Rivendell ticket is refused when the tenant header names Moria");
    ticket = await serviceTicket(page, "rivendell");
    response = await validateJson("p3/serviceValidate", ticket, SERVICE, {"X-Tenant-Id": "moria"});
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);

    await cas.log("A Moria ticket is refused by Rivendell and by Shire");
    ticket = await serviceTicket(page, "moria");
    response = await validateJson("tenants/rivendell/p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);

    ticket = await serviceTicket(page, "moria");
    response = await validateJson("tenants/shire/p3/serviceValidate", ticket);
    assert.equal(response.authenticationFailure.code, "INTERNAL_ERROR");
    assert(response.authenticationSuccess === undefined);
    await context.close();
}

/**
 * tenants.json keeps {cas-cipher} values (PBEWithMD5AndTripleDES, the configuration-security settings of
 * script.json): Shire's LDAP URL, which its login in verifyTenant needs, and Rivendell's stub attribute apitoken,
 * released here once the tenant settings are bound. The multitenancy endpoint masks the secret-looking property.
 */
async function verifyEncryptedTenantProperties(browser) {
    const context = await browser.createBrowserContext();
    const page = await cas.newPage(context);

    await cas.log("An encrypted tenant property is decrypted when the tenant settings are bound");
    const ticket = await serviceTicket(page, "rivendell", ATTRIBUTES_SERVICE);
    const response = await validateJson("tenants/rivendell/p3/serviceValidate", ticket, ATTRIBUTES_SERVICE);
    assert.equal(response.authenticationSuccess.user, "casweb");
    assert.equal(response.authenticationSuccess.attributes.apitoken[0], API_TOKEN);

    await cas.log("The multitenancy endpoint does not reveal the decrypted value");
    const body = await cas.doRequest("https://localhost:8443/cas/actuator/multitenancy/tenants/rivendell",
        "GET", {"Accept": "application/json"}, 200);
    await cas.log(body);
    const tenant = JSON.parse(body);
    assert.equal(tenant.properties["cas.authn.attribute-repository.stub.attributes.apitoken"], "******");
    assert(!body.includes(API_TOKEN));
    await context.close();
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    await verifyTenant(browser, "shire");
    await cas.separator();
    await verifyTenant(browser, "moria");
    await cas.separator();
    await verifySessionStaysInTenant(browser);
    await cas.separator();
    await verifyLoginFlowStaysInTenant(browser);
    await cas.separator();
    await verifyTenantProtocolPolicy(browser);
    await cas.separator();
    await verifyTicketsStayInTenant(browser);
    await cas.separator();
    await verifyEncryptedTenantProperties(browser);
    await cas.closeBrowser(browser);
})();
