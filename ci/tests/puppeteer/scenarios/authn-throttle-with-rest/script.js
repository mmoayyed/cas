const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const THRESHOLD = 2;
const PARALLEL_ATTEMPTS = 10;

(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);

    await loginWith("BadPassw0rd", 401);
    await loginWith("BadPassw0rd", 401);
    for (let i = 0; i < 3; i++) {
        await loginWith("BadPassw0rd", 429);
    }
    await cas.sleep(3000);
    await cas.log("Fetching throttled submissions");
    await cas.doRequest(THROTTLES);
    await cas.log("Cleaning throttled submissions");
    await cas.doDelete(THROTTLES);
    await cas.doDelete(`${THROTTLES}?clear=true`);
    await loginWith("BadPassw0rd", 401);

    await verifyParallelAttemptsAreCountedUpFront();
})();

/**
 * Attempts sent at the same time are counted before they are made, so they cannot all get through before the first of
 * them fails: of ten bad passwords sent together for one user, at most as many as the threshold are checked (401), and
 * every other one is refused at once (429 with Retry-After).
 */
async function verifyParallelAttemptsAreCountedUpFront() {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    await cas.log(`Sending ${PARALLEL_ATTEMPTS} bad passwords for casuser at once`);
    const results = await Promise.all([...Array(PARALLEL_ATTEMPTS).keys()].map(() => attemptLogin("BadPassw0rd")));
    const statuses = results.map((result) => result.status);
    await cas.log(`Statuses of the parallel attempts: ${statuses}`);
    assert(statuses.every((status) => status === 401 || status === 429), `Unexpected statuses ${statuses}`);
    const checked = statuses.filter((status) => status === 401).length;
    assert(checked >= 1 && checked <= THRESHOLD, `Expected between 1 and ${THRESHOLD} attempts to be checked, but ${checked} were`);
    assert.equal(statuses.filter((status) => status === 429).length, PARALLEL_ATTEMPTS - checked);
    assert(results.filter((result) => result.status === 429).every((result) => Number(result.retryAfter) >= 1),
        "Every refused attempt must carry a Retry-After header");
    await cas.doDelete(`${THROTTLES}?username=casuser`);
}

async function attemptLogin(password) {
    const postData = querystring.stringify({username: "casuser", password: password});
    const result = {};
    await cas.doRequest("https://localhost:8443/cas/v1/users", "POST",
        {
            "Accept": "application/json",
            "Content-Length": Buffer.byteLength(postData),
            "Content-Type": "application/x-www-form-urlencoded"
        }, 0, postData, (res) => {
            result.status = res.statusCode;
            result.retryAfter = res.headers["retry-after"];
        });
    return result;
}

async function loginWith(password, expectedStatus) {
    const formData = {
        username: "casuser",
        password: password
    };
    const postData = querystring.stringify(formData);
    const body = await cas.doRequest("https://localhost:8443/cas/v1/users",
        "POST",
        {
            "Accept": "application/json",
            "Content-Length": Buffer.byteLength(postData),
            "Content-Type": "application/x-www-form-urlencoded"
        },
        expectedStatus,
        postData);
    await cas.log(body);
    return JSON.parse(body);
}
