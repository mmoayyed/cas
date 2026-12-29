/* global $, PalantirLinks, PalantirPages, Tabs, isDashboardTabInitialized, lookUpPalantirUser */
const cas = require("../../cas.js");
const assert = require("assert");
const fs = require("fs");
const path = require("path");
const jwkToPem = require("jwk-to-pem");
const jose = require("jose");
const zlib = require("zlib");
const crypto = require("crypto");

const key = JSON.parse(fs.readFileSync(path.join(__dirname, "/keystore.json"))).keys[0];
const privateKey = jwkToPem(key, {private: true});

async function createPublicKey() {
    const nonce = await cas.doPost("https://localhost:8443/cas/oidc/oidcVcNonce", "", {
        "Content-Type": "application/json"
    }, (res) => {
        cas.log(res.data);
        return res.data.c_nonce;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });

    const publicJwk = {
        kty: key.kty,
        n: key.n,
        e: key.e,
        kid: key.kid,
        use: key.use,
        alg: key.alg
    };

    return cas.createJwt({
        "jti": "THJZGsQDP26OuwQn",
        "iss": "client",
        "nonce": nonce,
        "aud": "https://localhost:8443/cas/oidc"
    }, privateKey, "RS256", {
        header: {
            typ: "openid4vci-proof+jwt",
            jwk: publicJwk
        }
    });
}

(async () => {
    await cas.doGet("https://localhost:8443/cas/oidc/.well-known/openid-credential-issuer",
        (res) => {
            assert(res.status === 200);
            assert(res.data.credential_issuer !== undefined);
            assert(res.data.authorization_servers !== undefined);
            assert(res.data.credential_endpoint !== undefined);
            assert(res.data.notification_endpoint === "https://localhost:8443/cas/oidc/oidcVcNotification");
        }, (error) => {
            throw `Operation failed ${error}`;
        });

    const cNonce = await cas.doPost("https://localhost:8443/cas/oidc/oidcVcNonce", "",
        {
            "Content-Type": "application/json"
        }, (res) => {
            assert(res.data.c_nonce !== undefined);
            assert(res.data.c_nonce_expires_in === undefined, "OpenID4VCI 1.0 nonce responses carry only c_nonce");
            return res.data.c_nonce;
        }, (error) => {
            throw `Operation failed: ${error}`;
        });
    await cas.log(`Fetched nonce ${cNonce}. Now fetching credential offer`);

    const body = JSON.stringify({
        "principal": "casuser",
        "credentialConfigurationIds": ["myorg", "deferredorg"]
    });
    const payload = JSON.parse(
        await cas.doRequest("https://localhost:8443/cas/oidc/oidcVcCredentialOfferTransactions?scope=openid", "POST", {
            "Authorization": `Basic ${btoa("client:secret")}`,
            "Content-Length": body.length,
            "Content-Type": "application/json"
        }, 200, body)
    );
    assert(payload.transactionId !== undefined);
    assert(payload.credentialOfferUri !== undefined);
    assert(payload.txCode !== undefined);
    assert(payload.txCode !== payload.transactionId,
        "The transaction code must never be the transaction identifier");

    await cas.log(`Fetched credential offer URI ${payload.credentialOfferUri}`);
    await cas.log("Now fetching credential offer...");

    const offer = await cas.doGet(payload.credentialOfferUri,
        (res) => {
            assert(res.status === 200);
            assert(res.data.credential_issuer === "https://localhost:8443/cas/oidc");
            assert(res.data.credential_configuration_ids[0] === "myorg");
            assert(res.data.grants["urn:ietf:params:oauth:grant-type:pre-authorized_code"]["pre-authorized_code"] !== undefined);
            const txCode = res.data.grants["urn:ietf:params:oauth:grant-type:pre-authorized_code"]["tx_code"];
            assert(txCode !== undefined);
            assert(txCode.value === undefined, "The credential offer must never disclose the transaction code");
            assert(txCode.length === payload.txCode.length);
            assert(txCode.input_mode !== undefined);
            assert(res.data.grants["urn:ietf:params:oauth:grant-type:pre-authorized_code"]["issuer_state"] !== undefined);
            return {
                preAuthorizedCode: res.data.grants["urn:ietf:params:oauth:grant-type:pre-authorized_code"]["pre-authorized_code"]
            };
        }, (error) => {
            throw `Operation failed ${error}`;
        });

    await cas.log("Now fetching access token for pre-authorized code...");
    
    const baseParams = "grant_type=urn:ietf:params:oauth:grant-type:pre-authorized_code&&scope=openid"
        + `&pre-authorized_code=${offer.preAuthorizedCode}`;

    await cas.log("Verifying the transaction identifier is rejected as a transaction code...");
    const rejected = await cas.doRequest(
        `https://localhost:8443/cas/oidc/token?${baseParams}&tx_code=${payload.transactionId}`, "POST", {
            "Content-Type": "application/json",
            "Authorization": `Basic ${btoa("client:secret")}`
        }, 0, "");
    assert(!rejected.includes("access_token"),
        "The transaction identifier must not be accepted as the transaction code");

    await cas.log("Verifying a missing transaction code is rejected...");
    const missing = await cas.doRequest(`https://localhost:8443/cas/oidc/token?${baseParams}`, "POST", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, 0, "");
    assert(!missing.includes("access_token"), "A missing transaction code must not be accepted");

    let url = `https://localhost:8443/cas/oidc/token?${baseParams}&tx_code=${payload.txCode}`;
    await cas.log(`Calling ${url}`);

    const accessToken = await cas.doPost(url, "", {
        "Content-Type": "application/json",
        "Authorization": `Basic ${btoa("client:secret")}`
    }, (res) => {
        assert(res.data.access_token !== undefined);
        assert(res.data.c_nonce === undefined, "OpenID4VCI 1.0 moved the proof challenge to the nonce endpoint");
        return res.data.access_token;
    }, (error) => {
        throw `Operation failed: ${error}`;
    });
    await cas.log(`Fetched access token for pre-authorized code ${accessToken}`);
    
    url = "https://localhost:8443/cas/oidc/oidcVcCredential";
    await cas.log(`Calling ${url}`);

    const proof = await createPublicKey();
    const credentialRequest = JSON.stringify({
        credential_configuration_id: "myorg",
        proofs: {
            jwt: [proof]
        }
    });
    const result = JSON.parse(await cas.doRequest(url, "POST", {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${accessToken}`
    }, 200, credentialRequest));
    await cas.log(result);
    assert(result.credentials.length === 1);
    assert(result.credential === undefined, "OpenID4VCI 1.0 replaced credential with the credentials array");
    assert(result.format === undefined, "OpenID4VCI 1.0 carries no format in the credential response");

    const parts = result.credentials[0].credential.split("~");
    const issuerJwt = parts[0];
    const decoded = await cas.decodeJwt(issuerJwt);
    assert(decoded !== undefined && decoded !== null);
    assert(decoded.sub === "casuser");
    assert(decoded.email === "casuser@example.org");
    assert(decoded.given_name === "CAS");
    assert(decoded.family_name === "User");
    assert(decoded.score === 95.5);
    assert(decoded.roles.length === 2);
    assert(decoded.roles.includes("user"));
    assert(decoded.roles.includes("admin"));
    assert(decoded.student_id === undefined);

    await cas.log(`Credential issued at ${decoded.iat} and expires at ${decoded.exp}`);
    assert(decoded.exp - decoded.iat === 30 * 24 * 60 * 60);

    assert(decoded.status.status_list.uri.startsWith("https://localhost:8443/cas/oidc/oidcVcStatusList/"));
    assert(Number.isInteger(decoded.status.status_list.idx));
    const statusListToken = await cas.doRequest(decoded.status.status_list.uri, "GET", {
        "Accept": "application/statuslist+jwt"
    }, 200);
    const statusList = await cas.decodeJwt(statusListToken, true);
    assert(statusList.header.typ === "statuslist+jwt");
    assert(statusList.payload.sub === decoded.status.status_list.uri);
    assert(statusList.payload.ttl > 0);
    assert(statusList.payload.status_list.bits === 2);
    assert(statusList.payload.status_list.lst !== undefined);
    assert(statusList.payload.status_list.aggregation_uri === "https://localhost:8443/cas/oidc/oidcVcStatusListAggregation");
    const aggregation = JSON.parse(await cas.doRequest(statusList.payload.status_list.aggregation_uri, "GET", {}, 200));
    assert(aggregation.status_lists.includes(decoded.status.status_list.uri));

    const signedMetadata = await cas.doRequest("https://localhost:8443/cas/oidc/.well-known/openid-credential-issuer", "GET", {
        "Accept": "application/jwt"
    }, 200);
    const metadataJwt = await cas.decodeJwt(signedMetadata, true);
    assert(metadataJwt.header.typ === "openidvci-issuer-metadata+jwt");
    assert(metadataJwt.payload.sub === "https://localhost:8443/cas/oidc");
    assert(metadataJwt.payload.credential_endpoint === "https://localhost:8443/cas/oidc/oidcVcCredential");
    assert(metadataJwt.payload.exp > metadataJwt.payload.iat);

    assert(result.notification_id !== undefined);
    const notification = JSON.stringify({
        notification_id: result.notification_id,
        event: "credential_accepted"
    });
    const notificationHeaders = {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${accessToken}`
    };
    await cas.doRequest("https://localhost:8443/cas/oidc/oidcVcNotification", "POST", notificationHeaders, 204, notification);
    await cas.doRequest("https://localhost:8443/cas/oidc/oidcVcNotification", "POST", notificationHeaders, 400,
        JSON.stringify({notification_id: "unknown", event: "credential_accepted"}));

    await verifyEncryptedIssuance(url, accessToken);
    await verifyDeferredIssuance(url, accessToken);
    await verifyPalantirDeferredIssuance(url, accessToken);
    await verifyPalantirCredentials(decoded);
    await verifyStatusManagement(decoded);
    if (process.env.SCENARIO_VARIATION === "redis") {
        await verifyStoredInRedis(decoded, accessToken);
    }
})();

/**
 * With the Redis ticket registry, the status list entry of the credential and the access token are Redis hashes under
 * CAS_TICKET:<prefix>:<URL-safe Base64 SHA-256 of the ticket id> (RedisKeyGenerator.digest), so a variation that fell
 * back to the default registry fails here. The entry is the transient session ticket TST-vcstatus-<list>-<index>, which
 * expires from Redis with the credential, 30 days after issuance, by its HardTimeoutExpirationPolicy, and keeps that
 * expiration when its status changes. The variation runs without the local ticket cache, so every step above read the
 * tickets back from Redis.
 */
async function verifyStoredInRedis(decoded, accessToken) {
    const redisKey = (prefix, id) => `CAS_TICKET:${prefix}:${crypto.createHash("sha256").update(id, "utf8").digest("base64url")}`;
    const redis = async (...args) => cas.dockerExec("redis_server_master", ["redis-cli", ...args]);

    const uri = decoded.status.status_list.uri;
    const entryKey = redisKey("TST", `TST-vcstatus-${uri.substring(uri.lastIndexOf("/") + 1)}-${decoded.status.status_list.idx}`);
    assert.equal(await redis("EXISTS", entryKey), "1", "The status list entry must be kept in Redis");
    const validity = (decoded.exp - decoded.iat) * 1000;
    const timeToLive = parseInt(await redis("PTTL", entryKey), 10);
    assert(timeToLive > validity - 10 * 60 * 1000 && timeToLive <= validity,
        `The status list entry must expire from Redis with the credential, yet expires in ${timeToLive} ms`);

    if (accessToken.startsWith("AT-")) {
        assert.equal(await redis("EXISTS", redisKey("AT", accessToken)), "1", "The access token must be kept in Redis");
    }
}

/**
 * Reads the status of a credential from its published status list: two bits per entry, least significant first,
 * zlib-compressed and base64url-encoded.
 */
async function publishedStatusOf(uri, index) {
    const token = await cas.doRequest(uri, "GET", {"Accept": "application/statuslist+jwt"}, 200);
    const list = await cas.decodeJwt(token, true);
    const bytes = zlib.inflateSync(Buffer.from(list.payload.status_list.lst, "base64url"));
    return (bytes[Math.floor(index / 4)] >> ((index % 4) * 2)) & 0x03;
}

/**
 * Palantir's Verifiable Credentials panel lists the credential for casuser, suspends it and reinstates it, and the
 * published status list follows each change; the credential is valid again afterwards for the steps that follow.
 */
async function verifyPalantirCredentials(decoded) {
    const uri = decoded.status.status_list.uri;
    const index = decoded.status.status_list.idx;
    const key = `${uri.substring(uri.lastIndexOf("/") + 1)}/${index}`;
    const dashboard = "https://localhost:8443/cas/palantir/dashboard";
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.goto(page, dashboard);
        if (await cas.isVisible(page, "#username")) {
            await cas.loginWith(page, "casadmin", "password");
            await cas.goto(page, dashboard);
        }
        await page.waitForFunction(() => {
            const dashboard = document.querySelector("#dashboard");
            return dashboard !== null && !dashboard.classList.contains("d-none") && typeof PalantirLinks === "function"
                && isDashboardTabInitialized(PalantirPages.active) && PalantirPages.available(Tabs.AUTHENTICATION);
        }, {timeout: 60000});
        assert(await page.evaluate(() => PalantirLinks.follow("#authentication/credentials")), "Palantir offers the Authentication page");
        await page.waitForFunction(() => $("#credentialstatus-tab").is(":visible"), {timeout: 30000});
        await cas.type(page, "#credentialStatusUsername", "casuser");
        await page.click("#credentialStatusLookupButton");
        const card = `#credentialStatusList [data-credential-key="${key}"]`;
        await page.waitForSelector(card, {timeout: 30000});
        const shown = await page.evaluate((selector) => ({
            status: $(selector).find(".palantir-credentials__status").text().trim(),
            actions: $(selector).find("[data-credential-status]").map((_, button) => button.dataset.credentialStatus).get(),
            summary: $("#credentialStatusSummary").text()
        }), card);
        await cas.log(`Palantir credential: ${JSON.stringify(shown)}`);
        assert(shown.status === "Valid" && JSON.stringify(shown.actions) === JSON.stringify(["SUSPENDED", "INVALID"]));
        assert(shown.summary.includes("issued to casuser"));

        await page.$eval(`${card} [data-credential-status="SUSPENDED"]`, (button) => button.click());
        await page.waitForFunction((selector) => $(selector).find(".palantir-credentials__status").text().trim() === "Suspended",
            {timeout: 30000}, card);
        assert(await publishedStatusOf(uri, index) === 2);

        await page.$eval(`${card} [data-credential-status="VALID"]`, (button) => button.click());
        await page.waitForFunction((selector) => $(selector).find(".palantir-credentials__status").text().trim() === "Valid",
            {timeout: 30000}, card);
        assert(await publishedStatusOf(uri, index) === 0);
        await cas.logg("Palantir suspends and reinstates a verifiable credential");
    } finally {
        await cas.closeBrowser(browser);
    }
}

/**
 * Suspends and then revokes the credential through the oidcVcStatus endpoint, checking that the published status list
 * follows each change. This revokes the credential, so it runs last.
 */
async function verifyStatusManagement(decoded) {
    const uri = decoded.status.status_list.uri;
    const index = decoded.status.status_list.idx;
    const statusListId = uri.substring(uri.lastIndexOf("/") + 1);
    const endpoint = "https://localhost:8443/cas/actuator/oidcVcStatus";
    const headers = {"Content-Type": "application/json", "Accept": "application/json"};

    const entries = JSON.parse(await cas.doRequest(`${endpoint}/casuser`, "GET", headers, 200));
    const entry = entries.find((e) => e.uri === uri && e.index === index);
    assert(entry !== undefined && entry.status === "VALID");
    assert(entry.principal === "casuser" && entry.statusListId === statusListId);
    assert(await publishedStatusOf(uri, index) === 0);

    const suspended = JSON.parse(await cas.doRequest(`${endpoint}/${statusListId}/${index}`, "POST", headers, 200,
        JSON.stringify({status: "SUSPENDED"})));
    assert(suspended.status === "SUSPENDED");
    assert(await publishedStatusOf(uri, index) === 2);

    const revoked = JSON.parse(await cas.doRequest(`${endpoint}/${statusListId}/${index}`, "POST", headers, 200,
        JSON.stringify({status: "invalid"})));
    assert(revoked.status === "INVALID");
    assert(await publishedStatusOf(uri, index) === 1);

    await cas.doRequest(`${endpoint}/${statusListId}/${index}`, "POST", headers, 400, JSON.stringify({status: "bogus"}));
    await cas.doRequest(`${endpoint}/999999/0`, "POST", headers, 404, JSON.stringify({status: "VALID"}));
    assert(JSON.parse(await cas.doRequest(`${endpoint}/unknown-user`, "GET", headers, 200)).length === 0);
}

async function verifyDeferredIssuance(url, accessToken) {
    const metadata = await cas.doGet("https://localhost:8443/cas/oidc/.well-known/openid-credential-issuer",
        (res) => res.data, (error) => {
            throw `Operation failed ${error}`;
        });
    const deferredUrl = "https://localhost:8443/cas/oidc/oidcVcDeferredCredential";
    assert(metadata.deferred_credential_endpoint === deferredUrl);

    const headers = {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${accessToken}`
    };
    const pending = JSON.parse(await cas.doRequest(url, "POST", headers, 202, JSON.stringify({
        credential_configuration_id: "deferredorg",
        proofs: {
            jwt: [await createPublicKey()]
        }
    })));
    await cas.log(pending);
    assert(pending.transaction_id !== undefined);
    assert(pending.interval > 0);
    assert(pending.credentials === undefined && pending.notification_id === undefined);

    const deferredRequest = JSON.stringify({transaction_id: pending.transaction_id});
    const waiting = JSON.parse(await cas.doRequest(deferredUrl, "POST", headers, 202, deferredRequest));
    assert(waiting.transaction_id === pending.transaction_id);

    const transactions = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/oidcVcDeferred", "GET", {}, 200));
    assert(transactions.some((transaction) => transaction.transactionId === pending.transaction_id && transaction.status === "PENDING"));
    await cas.doRequest(`https://localhost:8443/cas/actuator/oidcVcDeferred/${pending.transaction_id}`, "POST", {
        "Content-Type": "application/json"
    }, 200, JSON.stringify({status: "APPROVED"}));

    const result = JSON.parse(await cas.doRequest(deferredUrl, "POST", headers, 200, deferredRequest));
    await cas.log(result);
    assert(result.credentials.length === 1);
    assert(result.notification_id !== undefined);
    await cas.doRequest(deferredUrl, "POST", headers, 400, deferredRequest);
}

/**
 * Ask for a deferred credential and return the pending transaction id.
 */
async function requestDeferredCredential(url, accessToken) {
    const headers = {"Content-Type": "application/json", "Authorization": `Bearer ${accessToken}`};
    const pending = JSON.parse(await cas.doRequest(url, "POST", headers, 202, JSON.stringify({
        credential_configuration_id: "deferredorg",
        proofs: {
            jwt: [await createPublicKey()]
        }
    })));
    assert(pending.transaction_id !== undefined);
    return pending.transaction_id;
}

/**
 * Palantir's Users page shows the user's two pending requests on the Verifiable Credentials card, whose button opens
 * Deferred Issuance narrowed to that user. The Deferred Issuance tab lists both; one is approved and the other denied
 * from the row menu, and the wallet then collects the approved credential and is told the other will not be issued.
 */
async function verifyPalantirDeferredIssuance(url, accessToken) {
    const approved = await requestDeferredCredential(url, accessToken);
    const denied = await requestDeferredCredential(url, accessToken);
    const transactions = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/oidcVcDeferred", "GET", {}, 200));
    const principal = transactions.find((transaction) => transaction.transactionId === approved).principal;
    const forPrincipal = JSON.parse(await cas.doRequest(
        `https://localhost:8443/cas/actuator/oidcVcDeferred?principal=${encodeURIComponent(principal)}`, "GET", {}, 200));
    assert(forPrincipal.every((transaction) => transaction.principal === principal));
    assert([approved, denied].every((id) => forPrincipal.some((transaction) => transaction.transactionId === id)));
    const dashboard = "https://localhost:8443/cas/palantir/dashboard";
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.goto(page, dashboard);
        if (await cas.isVisible(page, "#username")) {
            await cas.loginWith(page, "casadmin", "password");
            await cas.goto(page, dashboard);
        }
        await page.waitForFunction(() => {
            const dashboard = document.querySelector("#dashboard");
            return dashboard !== null && !dashboard.classList.contains("d-none") && typeof PalantirLinks === "function"
                && isDashboardTabInitialized(PalantirPages.active) && PalantirPages.available(Tabs.AUTHENTICATION);
        }, {timeout: 60000});
        await page.evaluate((username) => lookUpPalantirUser(username), principal);
        const card = "#userLookupResults [data-user-source='credentials']";
        await page.waitForFunction((selector) => $(selector).hasClass("is-loaded")
            && $(selector).find(".palantir-user-card__secondary").filter((index, row) => row.textContent.startsWith("Pending request")).length >= 2,
        {timeout: 30000}, card);
        await page.evaluate((selector) => $(selector).prop("open", true), card);
        await page.click(`${card} [data-user-navigate='deferred-issuance']`);
        await page.waitForFunction((username) => $("#credentialdeferred-tab").is(":visible")
            && $("#deferredIssuanceHint").text().includes(`of ${username} waiting`)
            && $("#deferredIssuanceTable tbody tr td:nth-child(2)").toArray().every((cell) => cell.textContent.trim() === username),
        {timeout: 30000}, principal);
        await cas.log(`Palantir's Users page opens Deferred Issuance for ${principal}`);
        await page.click("#deferredIssuanceHint [data-deferred-show-all]");
        await page.waitForFunction(() => $("#deferredIssuanceHint [data-deferred-show-all]").length === 0, {timeout: 30000});

        assert(await page.evaluate(() => PalantirLinks.follow("#authentication/credentials/deferred-issuance")), "Palantir offers Deferred Issuance");
        await page.waitForFunction(() => $("#credentialdeferred-tab").is(":visible"), {timeout: 30000});
        await page.waitForFunction((ids) => ids.every((id) => $("#deferredIssuanceTable tbody").text().includes(id)),
            {timeout: 30000}, [approved, denied]);
        const shown = await page.evaluate(() => ({
            headers: $("#deferredIssuanceTable thead th").toArray().map((cell) => cell.textContent.trim()),
            hint: $("#deferredIssuanceHint").text(),
            requested: $("#deferredIssuanceTable tbody td:nth-child(7) span[title]").toArray().map((cell) => cell.getAttribute("title"))
        }));
        await cas.log(`Palantir deferred issuance: ${JSON.stringify(shown)}`);
        assert.deepStrictEqual(shown.headers, ["Transaction", "User", "Application", "Credential", "Credentials", "Status", "Requested"]);
        assert(shown.requested.length > 0 && shown.requested.every((when) => Math.abs(Date.parse(when) - Date.now()) < 3600000),
            `Requests are dated now: ${shown.requested}`);

        const decide = async (transactionId, action) => {
            const row = await page.evaluate((id) => $("#deferredIssuanceTable tbody tr").toArray()
                .findIndex((element) => element.textContent.includes(id)) + 1, transactionId);
            await page.click(`#deferredIssuanceTable tbody tr:nth-child(${row}) td:first-child`, {button: "right"});
            await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
            await page.evaluate((name) => $(".context-menu-list:visible .context-menu-item")
                .filter((index, item) => item.textContent.trim() === name).attr("data-scenario-action", "true"), action);
            await page.click("[data-scenario-action]");
            if (action === "Deny") {
                await page.waitForSelector(".swal2-confirm", {visible: true, timeout: 10000});
                await page.click(".swal2-confirm");
            }
            const expected = action === "Approve" ? "Approved" : "Denied";
            await page.waitForFunction((id, status) => $("#deferredIssuanceTable tbody tr").toArray()
                .some((element) => element.textContent.includes(id) && $(element).find("td:nth-child(6)").text().trim() === status),
            {timeout: 30000}, transactionId, expected);
        };
        await decide(approved, "Approve");
        await decide(denied, "Deny");
        await cas.screenshot(page);
    } finally {
        await cas.closeBrowser(browser);
    }

    const deferredUrl = "https://localhost:8443/cas/oidc/oidcVcDeferredCredential";
    const headers = {"Content-Type": "application/json", "Authorization": `Bearer ${accessToken}`};
    const collected = JSON.parse(await cas.doRequest(deferredUrl, "POST", headers, 200, JSON.stringify({transaction_id: approved})));
    assert(collected.credentials.length === 1);
    const refused = JSON.parse(await cas.doRequest(deferredUrl, "POST", headers, 400, JSON.stringify({transaction_id: denied})));
    assert(refused.error === "credential_request_denied");
    await cas.logg("Palantir approves and denies deferred credential requests, and the wallet sees each decision");
}

async function verifyEncryptedIssuance(url, accessToken) {
    const metadata = await cas.doGet("https://localhost:8443/cas/oidc/.well-known/openid-credential-issuer",
        (res) => res.data, (error) => {
            throw `Operation failed ${error}`;
        });
    assert(metadata.credential_request_encryption.jwks.keys.length > 0);
    assert(metadata.credential_request_encryption.encryption_required === false);
    assert(metadata.credential_response_encryption.alg_values_supported.includes("ECDH-ES"));
    assert(metadata.credential_response_encryption.enc_values_supported.includes("A256GCM"));
    const issuerKey = metadata.credential_request_encryption.jwks.keys[0];
    assert(issuerKey.kid !== undefined && issuerKey.alg !== undefined && issuerKey.d === undefined);

    const walletKeys = await jose.generateKeyPair("ECDH-ES", {crv: "P-256", extractable: true});
    const walletJwk = {...await jose.exportJWK(walletKeys.publicKey), alg: "ECDH-ES", kid: "wallet"};
    const credentialRequest = {
        credential_configuration_id: "myorg",
        proofs: {
            jwt: [await createPublicKey()]
        },
        credential_response_encryption: {
            jwk: walletJwk,
            enc: "A256GCM"
        }
    };
    await cas.doRequest(url, "POST", {
        "Content-Type": "application/json",
        "Authorization": `Bearer ${accessToken}`
    }, 400, JSON.stringify(credentialRequest));

    const encryptedRequest = await new jose.CompactEncrypt(new TextEncoder().encode(JSON.stringify(credentialRequest)))
        .setProtectedHeader({alg: issuerKey.alg, enc: "A128GCM", kid: issuerKey.kid})
        .encrypt(await jose.importJWK(issuerKey, issuerKey.alg));
    const encryptedResponse = await cas.doRequest(url, "POST", {
        "Content-Type": "application/jwt",
        "Authorization": `Bearer ${accessToken}`
    }, 200, encryptedRequest);
    const {plaintext, protectedHeader} = await jose.compactDecrypt(encryptedResponse, walletKeys.privateKey);
    assert(protectedHeader.kid === "wallet");
    assert(protectedHeader.enc === "A256GCM");
    const result = JSON.parse(new TextDecoder().decode(plaintext));
    await cas.log(result);
    assert(result.credentials.length === 1);
    assert(result.notification_id !== undefined);
}
