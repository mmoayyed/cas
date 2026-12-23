
const assert = require("assert");
const cas = require("../../cas.js");

const THEME_COOKIE = "org.apereo.cas.web.support.CookieThemeResolver.THEME";
const CAS_URL = "https://localhost:8443/cas/";

async function assertLoginPageTheme(page, fancy) {
    const stylesheets = await page.$$eval("link[rel=stylesheet]", (links) => links.map((link) => link.getAttribute("href") ?? ""));
    const themed = stylesheets.some((href) => href.includes("/themes/fancy/"));
    await cas.log(`Login page uses the fancy theme stylesheet: ${themed}`);
    assert.equal(themed, fancy);
    if (fancy) {
        await cas.assertInvisibility(page, "#username");
    } else {
        await cas.assertVisibility(page, "#username");
    }
}

async function themeCookieValue(page) {
    const cookie = (await page.cookies(CAS_URL)).find((candidate) => candidate.name === THEME_COOKIE);
    const value = cookie === undefined ? undefined : cookie.value;
    await cas.log(`Theme cookie: ${value}`);
    return value;
}

/*
 * A theme chosen with the theme parameter is remembered in the theme cookie and in the HTTP session, and in-process
 * retries share the browser profile: an empty theme parameter forgets both, and the cookies go too.
 */
async function forgetRememberedTheme(page) {
    await cas.goto(page, `${CAS_URL}login?theme=`);
    await page.deleteCookie({name: THEME_COOKIE, url: CAS_URL});
    await page.deleteCookie({name: "JSESSIONID", url: CAS_URL});
}

async function postedToApplication(page, application) {
    for (let attempt = 0; attempt < 30; attempt++) {
        if (page.url().startsWith(`https://localhost:9859/anything/${application}`)) {
            try {
                const payload = JSON.parse(await cas.textContent(page, "body"));
                await cas.log(`Application received: ${JSON.stringify(payload.form)}`);
                return payload;
            } catch (e) {
                await cas.log(`Response from the application is not ready yet: ${e.message}`);
            }
        }
        await cas.sleep(500);
    }
    throw new Error(`The POST response never reached ${application}; the page is at ${page.url()}`);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);
    await forgetRememberedTheme(page);

    await cas.log("Trying first app with a fancy theme");
    await cas.gotoLogin(page, "https://localhost:9859/anything/cas");
    await cas.sleep(2000);
    await cas.screenshot(page);

    await cas.log("Listing all stylesheet links for first app");
    await page.evaluate(() => {
        const links = document.querySelectorAll("link[rel=stylesheet]");
        links.forEach((lnk) => lnk.getAttribute("href") !== null);
    });

    await cas.assertInvisibility(page, "#username");
    await cas.assertInvisibility(page, "#password");

    await cas.log("Trying second app with a fancy theme");
    await cas.gotoLogin(page, "https://localhost:9859/anything/fancy");
    await cas.sleep(2000);
    await cas.screenshot(page);

    await cas.log("Listing all stylesheet links for second app");
    await page.evaluate(() => {
        const links = document.querySelectorAll("link[rel=stylesheet]");
        links.forEach((lnk) => lnk.getAttribute("href") !== null);
    });
    await cas.assertInvisibility(page, "#username");
    await cas.assertInvisibility(page, "#password");

    await cas.log("Trying third app with a default theme");
    await cas.gotoLogin(page, "https://localhost:9859/anything/default");
    await cas.sleep(2000);
    await cas.screenshot(page);
    await cas.log("Listing all stylesheet links for third app");
    await page.evaluate(() => {
        const links = document.querySelectorAll("link[rel=stylesheet]");
        links.forEach((lnk) => lnk.getAttribute("href") !== null);
    });
    await cas.assertVisibility(page, "#username");
    await cas.assertVisibility(page, "#password");

    await cas.log("A theme named in the request header applies when it is a defined theme");
    await page.setExtraHTTPHeaders({"theme": "fancy"});
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, true);

    await cas.log("A theme name with path segments in the request header is ignored");
    await page.setExtraHTTPHeaders({"theme": "themes/../fancy"});
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, false);
    await page.setExtraHTTPHeaders({});

    await cas.log("A theme named in the theme cookie applies when it is a defined theme");
    await page.setCookie({name: THEME_COOKIE, value: "fancy", url: "https://localhost:8443/cas/"});
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, true);

    await cas.log("A theme name with path segments in the theme cookie is ignored");
    await page.setCookie({name: THEME_COOKIE, value: "themes/../fancy", url: "https://localhost:8443/cas/"});
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, false);
    await page.deleteCookie({name: THEME_COOKIE, url: CAS_URL});

    await cas.log("A theme name with path segments in the theme parameter is ignored");
    await cas.goto(page, `${CAS_URL}login?theme=${encodeURIComponent("themes/../fancy")}`);
    await assertLoginPageTheme(page, false);
    assert.equal(await themeCookieValue(page), undefined);

    await cas.log("A theme chosen with the theme parameter applies to the page and is remembered in the theme cookie");
    await cas.goto(page, `${CAS_URL}login?theme=fancy`);
    await assertLoginPageTheme(page, true);
    assert.equal(await themeCookieValue(page), "fancy");

    await cas.log("The remembered theme applies to the next request, which names no theme");
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, true);

    await cas.log("A theme name with path segments in the theme parameter leaves the remembered theme as it was");
    await cas.goto(page, `${CAS_URL}login?theme=${encodeURIComponent("themes/../fancy")}`);
    await assertLoginPageTheme(page, true);
    assert.equal(await themeCookieValue(page), "fancy");

    await cas.log("An empty theme parameter forgets the remembered theme");
    await cas.goto(page, `${CAS_URL}login?theme=`);
    await assertLoginPageTheme(page, false);
    assert.equal(await themeCookieValue(page), undefined);
    await cas.gotoLogin(page);
    await assertLoginPageTheme(page, false);
    await forgetRememberedTheme(page);

    await cas.log("Signing in for the default application to start a single sign-on session");
    await cas.gotoLogin(page, "https://localhost:9859/anything/default");
    await cas.loginWith(page);

    /*
     * Thymeleaf caches templates by name only, so CAS lets only requests of the default theme read and fill the template
     * cache. The steps below cover the theme-specific copy, that it never leaks into the default one, and that a cached
     * default copy never reaches the themed application either.
     */
    await cas.log("The themed application gets the fancy theme's copy of the POST response view");
    await cas.gotoLogin(page, "https://localhost:9859/anything/postthemed");
    let payload = await postedToApplication(page, "postthemed");
    assert.equal(payload.method, "POST");
    assert(payload.form.ticket.startsWith("ST-"));
    assert.equal(payload.form.casThemeMarker, "fancy");

    await cas.log("The application without a theme then gets the default POST response view, with no trace of the fancy theme");
    await cas.gotoLogin(page, "https://localhost:9859/anything/postplain");
    payload = await postedToApplication(page, "postplain");
    assert.equal(payload.method, "POST");
    assert(payload.form.ticket.startsWith("ST-"));
    assert.equal(payload.form.casThemeMarker, undefined);

    await cas.log("The themed application still gets the fancy theme's copy once the default copy has been cached");
    await cas.gotoLogin(page, "https://localhost:9859/anything/postthemed");
    payload = await postedToApplication(page, "postthemed");
    assert.equal(payload.method, "POST");
    assert(payload.form.ticket.startsWith("ST-"));
    assert.equal(payload.form.casThemeMarker, "fancy");

    await cas.closeBrowser(browser);
})();
