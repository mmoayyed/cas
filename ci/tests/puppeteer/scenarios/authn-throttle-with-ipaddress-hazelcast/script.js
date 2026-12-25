
const assert = require("assert");
const cas = require("../../cas.js");

const MAP_NAME = "casThrottledLogins";

(async () => {
    await cas.updateLogLevel([{
        "package": "org.apereo.cas.throttle",
        "level": "DEBUG"
    }, {
        "package": "org.apereo.cas.web.support",
        "level": "DEBUG"
    }, {
        "package": "com.hazelcast",
        "level": "DEBUG"
    }]);
    await cas.doDelete("https://localhost:8443/cas/actuator/throttles?clear=true");
    
    let browser = await cas.newBrowser(cas.browserOptions());
    let page = await cas.newPage(browser);

    await cas.log("Log in attempt: #1");
    await submitLoginFailure(page);
    await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");

    await cas.log("Log in attempt: #2");
    await submitLoginFailure(page);
    await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");

    await cas.log("Log in attempt: #3 reaches the threshold of two failures");
    await submitLoginFailure(page);

    await cas.assertInnerText(page, "#content h2", "Access Denied");
    await cas.assertInnerText(page, "#content p", "You've entered the wrong password for the user too many times. You've been throttled.");

    await cas.log("Closing page and trying again with bad credentials...");
    await cas.closeBrowser(browser);

    browser = await cas.newBrowser(cas.browserOptions());
    page = await cas.newPage(browser);
    await cas.log("Log in attempt: #4");
    await submitLoginFailure(page);
    await cas.assertInnerText(page, "#content p", "You've entered the wrong password for the user too many times. You've been throttled.");
    await cas.closeBrowser(browser);

    await verifyThrottleMapName();
})();

/**
 * Failed logins are kept in the Hazelcast map that cas.authn.throttle.hazelcast.map-name names, which the Hazelcast
 * health check lists with its size, and not in the default map.
 */
async function verifyThrottleMapName() {
    const body = await cas.doRequest("https://localhost:8443/cas/actuator/health/hazelcast", "GET",
        {"Accept": "application/json"}, 0);
    const details = JSON.parse(body).details;
    await cas.log(`Hazelcast maps: ${Object.keys(details)}`);
    assert(details[MAP_NAME] !== undefined, `The Hazelcast map ${MAP_NAME} is not listed`);
    assert(details[MAP_NAME].size >= 1, `The Hazelcast map ${MAP_NAME} keeps no failed logins`);
    assert(details.ipMap === undefined, "The default throttle map ipMap must not be used");

    const records = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/throttles?username=casuser", "GET",
        {"Accept": "application/json"}));
    assert(records.length >= 1 && records.every((record) => record.username === "casuser"), JSON.stringify(records));
}

async function submitLoginFailure(page) {
    await cas.gotoLogin(page);
    await cas.loginWith(page, "casuser", "BadPassword1");
}

