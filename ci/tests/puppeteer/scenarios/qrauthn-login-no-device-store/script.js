const assert = require("assert");
const cas = require("../../cas.js");
const SockJS = require("sockjs-client");
const querystring = require("querystring");

const DEVICES = "https://localhost:8443/cas/actuator/qrDevices";
const JSON_HEADERS = {"Accept": "application/json", "Content-Type": "application/json"};
const TOKEN_DEVICE = "QRDeviceNeverRegistered";
const OTHER_DEVICE = "QRDeviceOther";

/**
 * Without cas.authn.qr.json.location, CAS has no device store: every device is authorized and nothing is stored, so
 * registering a device through the qrDevices endpoint is accepted and forgotten, and no user has devices.
 */
async function verifyNothingIsStored() {
    assert.deepEqual(JSON.parse(await cas.doRequest(`${DEVICES}/casuser`, "GET", JSON_HEADERS, 200)), []);
    await cas.doRequest(`${DEVICES}/casuser/${TOKEN_DEVICE}`, "POST", JSON_HEADERS, 204);
    assert.deepEqual(JSON.parse(await cas.doRequest(`${DEVICES}/casuser`, "GET", JSON_HEADERS, 200)), []);
    await cas.doRequest(`${DEVICES}/${TOKEN_DEVICE}`, "DELETE", JSON_HEADERS, 204);
    assert.deepEqual(JSON.parse(await cas.doRequest(`${DEVICES}/casuser`, "GET", JSON_HEADERS, 200)), []);
}

async function requestToken(deviceId) {
    const body = querystring.stringify({
        username: "casuser",
        password: "Mellon",
        token: true,
        QR_AUTHENTICATION_DEVICE_ID: deviceId
    });
    return cas.doRequest("https://localhost:8443/cas/v1/tickets", "POST", {
        "Accept": "application/json",
        "Content-Length": Buffer.byteLength(body),
        "Content-Type": "application/x-www-form-urlencoded"
    }, 201, body);
}

async function waitForNotifications(notified, count) {
    for (let attempt = 0; attempt < 30 && notified.length < count; attempt++) {
        await cas.sleep(500);
    }
    assert.equal(notified.length, count, `Notifications on the channel: ${notified}`);
    return JSON.parse(notified[count - 1]);
}

/**
 * Connect to the QR channel of the login page and resolve with the STOMP client once connected, along with the
 * notifications CAS sends on the channel.
 */
async function connect(channelId) {
    const {Client} = await import("@stomp/stompjs");
    const notified = [];
    const client = new Client({
        brokerURL: "ws://localhost:8443/cas/qr-websocket",
        debug: (str) => cas.log(str),
        reconnectDelay: 0,
        heartbeatIncoming: 4000,
        heartbeatOutgoing: 4000
    });
    if (typeof WebSocket !== "function") {
        client.webSocketFactory = () => new SockJS("https://localhost:8443/cas/qr-websocket");
    }
    client.onStompError = (frame) => cas.logr(`Broker reported error: ${frame.headers["message"]} ${frame.body}`);
    const connected = new Promise((resolve) => {
        client.onConnect = () => {
            client.subscribe(`/qrtopic/${channelId}/verify`, (message) => notified.push(message.body));
            resolve();
        };
    });
    client.activate();
    await connected;
    return {client, notified};
}

function publish(client, channelId, deviceId, token) {
    client.publish({
        destination: "/qr/accept",
        headers: {
            "QR_AUTHENTICATION_CHANNEL_ID": channelId,
            "QR_AUTHENTICATION_DEVICE_ID": deviceId
        },
        body: JSON.stringify({"token": token})
    });
}

(async () => {
    await verifyNothingIsStored();

    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);
    await cas.gotoLogin(page);
    await cas.assertVisibility(page, "#qrlogin .cas-qr-login__code img");
    const channelId = (await cas.parseQRCode(page, "#qrcode")).data;
    await cas.logg(`QR channel code is ${channelId}`);

    const {client, notified} = await connect(channelId);
    await cas.sleep(2000);
    try {
        const token = await requestToken(TOKEN_DEVICE);
        await cas.log(`Received token for ${TOKEN_DEVICE}`);

        await cas.separator();
        await cas.log("Every device is authorized, but the device must still be the one the token was issued for");
        publish(client, channelId, OTHER_DEVICE, token);
        let notification = await waitForNotifications(notified, 1);
        assert.deepEqual(notification, {"error": "cas.authn.qr.fail"});
        await cas.sleep(2000);
        await cas.assertCookie(page, false);
        await cas.assertVisibility(page, "#qrerror");
        await cas.assertInnerTextStartsWith(page, "#qrerror p", "Unable to accept authentication request based on QR code");

        await cas.separator();
        await cas.log(`A device that was never registered logs in with its own token: ${TOKEN_DEVICE}`);
        publish(client, channelId, TOKEN_DEVICE, token);
        notification = await waitForNotifications(notified, 2);
        assert.equal(notification.success, "true");
        assert(notification.token.startsWith("TST-"), `Notification: ${JSON.stringify(notification)}`);
        assert(!notified[1].includes(token) && !notified[1].includes(TOKEN_DEVICE));
        await cas.sleep(3000);
        await cas.assertInnerText(page, "#content div h2", "Log In Successful");
        await cas.assertCookie(page);

        assert.deepEqual(JSON.parse(await cas.doRequest(`${DEVICES}/casuser`, "GET", JSON_HEADERS, 200)), [],
            "Logging in stores no device");
    } finally {
        client.forceDisconnect();
        await client.deactivate();
        await cas.closeBrowser(browser);
    }
    process.exit(0);
})();
