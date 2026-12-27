const assert = require("assert");
const cas = require("../../cas.js");

const LOGOUT = "https://localhost:8443/cas/logout";
const THEME_COOKIE = "org.apereo.cas.web.support.CookieThemeResolver.THEME";
const THEMED_SERVICE = "https://localhost:9859/anything/themed-logout";
const UNKNOWN_THEME_SERVICE = "https://localhost:9859/anything/unknown-theme-logout";

/**
 * What a theme shows on a page: the stylesheets of cas.standard.css.file, the logo of cas.logo.file and its alternative
 * text from cas.theme.name, served with a content hash in the file name.
 */
const THEMES = {
    "default": {
        css: /^\/cas\/css\/cas-[0-9a-f]+\.css$/,
        logo: /^\/cas\/images\/cas-logo-[0-9a-f]+\.png$/,
        name: "CAS",
        footer: false
    },
    "example": {
        css: /^\/cas\/themes\/example\/css\/cas-[0-9a-f]+\.css$/,
        logo: /^\/cas\/themes\/example\/images\/logo-[0-9a-f]+\.png$/,
        name: "Example Theme",
        footer: true
    },
    "twbs": {
        css: /^\/cas\/themes\/twbs\/css\/cas-[0-9a-f]+\.css$/,
        logo: /^\/cas\/images\/cas-logo-[0-9a-f]+\.png$/,
        name: "CAS Bootstrap Theme",
        footer: false
    }
};

async function themeCookie(page) {
    const cookies = await page.cookies("https://localhost:8443/cas/logout");
    return cookies.find((cookie) => cookie.name === THEME_COOKIE)?.value;
}

/**
 * Forget any theme an earlier attempt remembered: an empty theme parameter resets the cookie and the HTTP session, and
 * both are deleted as well, as in-process retries share the browser profile.
 */
async function forgetTheme(page) {
    await cas.goto(page, "https://localhost:8443/cas/login?theme=");
    for (const name of [THEME_COOKIE, "JSESSIONID"]) {
        await page.deleteCookie({name: name, url: "https://localhost:8443/cas/"});
    }
    assert.equal(await themeCookie(page), undefined);
}

/**
 * Open the logout endpoint and check that the logout page is rendered with the resources of the expected theme: only
 * its stylesheets among the theme stylesheets, its logo and name, and the footer of its own templates when it has one.
 * The theme cookie must hold the theme the request remembers, if any.
 */
async function assertLogoutTheme(page, query, theme, rememberedTheme) {
    const response = await cas.goto(page, `${LOGOUT}${query}`);
    await cas.log(`Logout with [${query}] answered ${response.status()}`);
    assert.equal(response.status(), 200);
    await cas.assertPageUrlStartsWith(page, LOGOUT);
    await cas.assertVisibility(page, "#logoutBody");

    const expected = THEMES[theme];
    const stylesheets = await page.$$eval("link[rel=stylesheet]", (links) => links.map((link) => link.getAttribute("href")));
    await cas.log(`Stylesheets: ${stylesheets}`);
    const themeStylesheets = stylesheets.filter((href) => Object.values(THEMES).some((each) => each.css.test(href)));
    assert.equal(themeStylesheets.length, 1, `One theme stylesheet must be linked: ${themeStylesheets}`);
    assert.match(themeStylesheets[0], expected.css);

    const logo = await page.$eval("#cas-logo", (img) => ({src: img.getAttribute("src"), alt: img.getAttribute("alt")}));
    await cas.log(`Logo: ${JSON.stringify(logo)}`);
    assert.match(logo.src, expected.logo);
    assert.equal(logo.alt, expected.name);

    if (expected.footer) {
        await cas.assertVisibility(page, "#twitter-link");
    } else {
        await cas.assertElementDoesNotExist(page, "#twitter-link");
    }
    assert.equal(await themeCookie(page), rememberedTheme, `Remembered theme for [${query}]`);
    await cas.assertCookie(page, false);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);
    await forgetTheme(page);

    await cas.separator();
    await cas.log("Signing in, then logging out with a theme parameter");
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertCookie(page);
    await assertLogoutTheme(page, "?theme=example", "example", "example");

    await cas.log("The theme chosen on logout is remembered for the next logout");
    await assertLogoutTheme(page, "", "example", "example");

    await cas.log("An unknown theme is ignored and the remembered theme stays");
    await assertLogoutTheme(page, "?theme=nosuchtheme", "example", "example");

    await cas.log("Another theme replaces the remembered one");
    await assertLogoutTheme(page, "?theme=twbs", "twbs", "twbs");

    await cas.log("An empty theme parameter forgets the remembered theme");
    await assertLogoutTheme(page, "?theme=", "default", undefined);

    await cas.separator();
    await cas.log("Without a remembered theme, an unknown theme falls back to the default theme and is not remembered");
    await forgetTheme(page);
    await assertLogoutTheme(page, "?theme=nosuchtheme", "default", undefined);
    await assertLogoutTheme(page, "?theme=..%2Fexample", "default", undefined);

    await cas.separator();
    await cas.log("The theme of the service is used on logout and is not remembered");
    await assertLogoutTheme(page, `?service=${THEMED_SERVICE}`, "example", undefined);
    await assertLogoutTheme(page, "", "default", undefined);

    await cas.log("A service whose theme is not defined gets the default theme");
    await assertLogoutTheme(page, `?service=${UNKNOWN_THEME_SERVICE}`, "default", undefined);

    await cas.log("A theme parameter wins over the theme of the service");
    await assertLogoutTheme(page, `?service=${THEMED_SERVICE}&theme=twbs`, "twbs", "twbs");
    await assertLogoutTheme(page, `?service=${THEMED_SERVICE}`, "twbs", "twbs");
    await assertLogoutTheme(page, `?service=${THEMED_SERVICE}&theme=`, "example", undefined);

    await forgetTheme(page);
    await cas.closeBrowser(browser);
})();
