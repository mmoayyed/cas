const assert = require("assert");
const cas = require("../../cas.js");

async function throttleTokenEndpoint() {
    let params = "grant_type=client_credentials&";
    params += "scope=openid";
    const url = `https://localhost:8443/cas/oauth2.0/token?${params}`;

    await cas.log(`Log in attempt: #1 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
    await cas.log(`Log in attempt: #2 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
    await cas.log(`Log in attempt: #3 ${new Date().toISOString()}`);
    await submitRequest(url, 429);
    await cas.sleep(3000);
    await cas.log(`Log in attempt: #4 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
}

async function throttleUserInfoEndpoint() {
    const url = "https://localhost:8443/cas/oauth2.0/profile?access_token=1234567890";
    await cas.log(`Log in attempt: #1 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
    await cas.log(`Log in attempt: #2 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
    await cas.log(`Log in attempt: #3 ${new Date().toISOString()}`);
    await submitRequest(url, 429);
    await cas.sleep(3000);
    await cas.log(`Log in attempt: #4 ${new Date().toISOString()}`);
    await submitRequest(url, 401);
}

async function throttleTokenEndpointByGet() {
    const url = "https://localhost:8443/cas/oauth2.0/token?grant_type=client_credentials&scope=openid";
    await submitGetRequest(url, 401);
    await submitGetRequest(url, 401);
    await submitGetRequest(url, 429);
    await cas.sleep(3000);
    await submitGetRequest(url, 401);
}

async function userInfoEndpointByGetIsNotThrottled() {
    const url = "https://localhost:8443/cas/oauth2.0/profile?access_token=1234567890";
    await submitGetRequest(url, 401);
    await submitGetRequest(url, 401);
    await submitGetRequest(url, 401);
}

(async () => {
    await throttleTokenEndpoint();
    await cas.sleep(3500);
    await throttleUserInfoEndpoint();
    await cas.sleep(3500);
    await throttleTokenEndpointByGet();
    await cas.sleep(3500);
    await userInfoEndpointByGetIsNotThrottled();
})();

async function submitGetRequest(url, status) {
    await cas.log(`Calling ${url} with GET`);
    await cas.doGet(url, (res) => {
        throw `Operation should not have passed: ${res.status}`;
    }, async (error) => {
        await cas.log(`Expecting ${status}, Current status: ${error.response.status}`);
        assert(status === error.response.status);
    }, {
        "Authorization": `Basic ${btoa("unknown:unknown")}`
    });
}

async function submitRequest(url, status) {
    await cas.log(`Calling ${url}`);
    await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("unknown:unknown")}`
    }, (res) => {
        throw `Operation should not have passed: ${res}`;
    }, (error) => {
        cas.log(`Expecting ${status}, Current status: ${error.response.status}`);
        assert(status === error.response.status);
    });
}
