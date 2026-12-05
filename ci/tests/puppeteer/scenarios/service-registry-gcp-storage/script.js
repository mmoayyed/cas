const assert = require("assert");
const cas = require("../../cas.js");

const STORAGE = "http://localhost:8100";
const PROJECT = "apereo-cas-gcp";
const BUCKET_PREFIX = "cas-scenario-";
const REGISTRY_BUCKET = `${BUCKET_PREFIX}cas-client`;
const DEFAULT_PREFIX_BUCKET = "cas-cas-client";
const UNREADABLE_OBJECTS = {
    "Broken-1.json": "{ \"@class\": \"org.apereo.cas.services.CasRegisteredService\", \"serviceId\": ",
    "Unknown-2.json": JSON.stringify({"@class": "org.example.UnknownRegisteredService", "id": 2}),
    "README.txt": "Service definitions of the CAS puppeteer scenario"
};

/*
 * Reads and writes the Cloud Storage emulator (fake-gcs-server) through its JSON API, bypassing CAS.
 * CAS names each object <name without spaces>-<id>.json, in a bucket named after the bucket prefix and the service type.
 */
async function storage(path, method = "GET", body = undefined) {
    const response = await fetch(`${STORAGE}${path}`, {
        method: method,
        headers: {"Content-Type": "application/json"},
        body: body
    });
    const text = await response.text();
    await cas.log(`Cloud Storage ${method} ${path}: ${response.status}`);
    return {status: response.status, json: text.startsWith("{") ? JSON.parse(text) : undefined};
}

async function upload(bucket, name, content) {
    const created = await storage(`/storage/v1/b?project=${PROJECT}`, "POST", JSON.stringify({name: bucket}));
    assert([200, 409].includes(created.status), `Bucket ${bucket} could not be created: ${created.status}`);
    const uploaded = await storage(`/upload/storage/v1/b/${bucket}/o?uploadType=media&name=${encodeURIComponent(name)}`, "POST", content);
    assert.equal(uploaded.status, 200);
}

async function bucketNames() {
    const result = await storage(`/storage/v1/b?project=${PROJECT}`);
    assert.equal(result.status, 200);
    return (result.json.items ?? []).map((item) => item.name);
}

async function objectNames(bucket) {
    const result = await storage(`/storage/v1/b/${bucket}/o`);
    assert.equal(result.status, 200);
    return (result.json.items ?? []).map((item) => item.name);
}

const serviceRegistry = {
    insert: async (definition) =>
        upload(REGISTRY_BUCKET, `${definition.name.replace(/\s/g, "")}-${definition.id}.json`, JSON.stringify(definition)),
    contains: async (id) => {
        for (const bucket of (await bucketNames()).filter((name) => name.startsWith(BUCKET_PREFIX))) {
            if ((await objectNames(bucket)).some((name) => name.endsWith(`-${id}.json`))) {
                return true;
            }
        }
        return false;
    }
};

(async () => {
    await cas.logg(`Objects that are not service definitions sit next to the definitions in ${REGISTRY_BUCKET}`);
    for (const [name, content] of Object.entries(UNREADABLE_OBJECTS)) {
        await upload(REGISTRY_BUCKET, name, content);
    }

    await cas.logg(`A definition in ${DEFAULT_PREFIX_BUCKET}, outside the configured bucket prefix, is never loaded`);
    await upload(DEFAULT_PREFIX_BUCKET, "OutsideService-1003.json", JSON.stringify({
        "@class": "org.apereo.cas.services.CasRegisteredService",
        "serviceId": "^https://localhost:9859/anything/outside.*",
        "name": "Outside Service",
        "id": 1003,
        "evaluationOrder": 1003
    }));

    await cas.verifyServiceRegistry(serviceRegistry);

    await cas.logg("Unreadable objects did not keep other definitions from loading and were left in place");
    const names = await objectNames(REGISTRY_BUCKET);
    for (const name of Object.keys(UNREADABLE_OBJECTS)) {
        assert(names.includes(name), `${name} must be left in ${REGISTRY_BUCKET}`);
    }
    const services = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/registeredServices", "GET",
        {"Accept": "application/json"}, 200))[1];
    const ids = services.map((service) => service.id);
    assert(ids.includes(1001), "The definition written into the registry bucket must be loaded");
    assert(!ids.includes(1) && !ids.includes(2), "Unreadable objects must not turn into services");
    assert(!ids.includes(1003), `The definition in ${DEFAULT_PREFIX_BUCKET} must not be loaded`);

    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.gotoLogin(page, "https://localhost:9859/anything/outside");
        await cas.sleep(1000);
        await cas.assertInnerText(page, "#content h2", "Application Not Authorized to Use CAS");
    } finally {
        await cas.closeBrowser(browser);
    }
})();
