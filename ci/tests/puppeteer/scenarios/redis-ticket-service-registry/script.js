const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");
const crypto = require("crypto");
const https = require("https");

const CAS_URL = "https://localhost:8443/cas";
const BULK_USER = "redisbulk";
const OTHER_USER = "redisother";

/*
 * More tickets than one batch of RedisTicketRegistry.READ_BATCH_SIZE (1000), so that listing the user's sessions,
 * the user's ticket index and the search cursor, and removing the user's tickets, each take more than one batch.
 */
const BULK_TOTAL = 1100;
const OTHER_TOTAL = 3;
const REST_CONCURRENCY = 16;

/*
 * Key layout of RedisTicketRegistry with tickets not encrypted, as in this scenario: a ticket hash is
 * CAS_TICKET:<prefix>:<digest of the ticket id> (RedisKeyGenerator.forPrefixAndId and RedisKeyGenerator.digest, the
 * URL-safe Base64 of the SHA-256 digest without padding); the user's sessions are the sorted set CAS_PRINCIPAL:<user>
 * (the principal key generator's forId) and the keys of all of the user's tickets the sorted set
 * CAS_PRINCIPAL_TICKETS:<user> (RedisKeyGenerator.forPrincipalTickets), <user> being the user id in lower case
 * (RedisTicketRegistry.toPrincipalKey).
 */
function ticketGrantingTicketKey(ticketId) {
    return `CAS_TICKET:TGT:${crypto.createHash("sha256").update(ticketId, "utf8").digest("base64url")}`;
}

function sessionsKey(user) {
    return `CAS_PRINCIPAL:${user.toLowerCase()}`;
}

function ticketIndexKey(user) {
    return `CAS_PRINCIPAL_TICKETS:${user.toLowerCase()}`;
}

async function redis(...args) {
    return cas.dockerExec("redis_server_master", ["redis-cli", ...args]);
}

/*
 * EXISTS of many keys, 200 keys per command, sent to redis-cli on its standard input so that the log does not list
 * every key; redis-cli answers each command on its own line.
 */
async function countExistingKeys(keys) {
    const commands = [];
    for (let i = 0; i < keys.length; i += 200) {
        commands.push(`EXISTS ${keys.slice(i, i + 200).join(" ")}\n`);
    }
    const output = await cas.dockerExec("redis_server_master", ["redis-cli"], commands.join(""));
    return output.split("\n").reduce((total, line) => total + parseInt(line, 10), 0);
}

async function actuator(path, method = "GET") {
    const body = await cas.doRequest(`${CAS_URL}/actuator/${path}`, method, {"Accept": "application/json"}, 200);
    return JSON.parse(body);
}

function assertSameIds(actual, expected) {
    assert.equal(actual.length, expected.length);
    const expectedIds = new Set(expected);
    assert.equal(new Set(actual).size, actual.length, "Ticket ids are listed more than once");
    assert(actual.every((id) => expectedIds.has(id)), "Listed ticket ids differ from the ones created");
}

function createTicketGrantingTicket(agent, username) {
    const body = querystring.stringify({username: username, password: "Mellon"});
    return new Promise((resolve, reject) => {
        const request = https.request(`${CAS_URL}/v1/tickets`, {
            method: "POST",
            agent: agent,
            headers: {
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded",
                "Content-Length": Buffer.byteLength(body)
            }
        }, (response) => {
            const chunks = [];
            response.setEncoding("utf8");
            response.on("data", (chunk) => chunks.push(chunk));
            response.on("end", () => {
                const ticketId = chunks.join("").replace(/"/g, "").trim();
                if (response.statusCode === 201 && ticketId.startsWith("TGT-")) {
                    resolve(ticketId);
                } else {
                    reject(new Error(`Creating a ticket-granting ticket for ${username} answered ${response.statusCode}: ${ticketId}`));
                }
            });
        });
        request.on("error", reject);
        request.end(body);
    });
}

/*
 * Creates the ticket-granting tickets through the REST protocol, at most REST_CONCURRENCY requests at a time.
 */
async function createTicketGrantingTickets(username, total) {
    await cas.logg(`Creating ${total} ticket-granting tickets for ${username}`);
    const agent = new https.Agent({keepAlive: true, maxSockets: REST_CONCURRENCY, rejectUnauthorized: false});
    const ticketIds = [];
    let requested = 0;
    const worker = async () => {
        while (requested < total) {
            requested++;
            ticketIds.push(await createTicketGrantingTicket(agent, username));
            if (ticketIds.length % 250 === 0) {
                await cas.log(`Created ${ticketIds.length} ticket-granting tickets for ${username}`);
            }
        }
    };
    try {
        await Promise.all(Array.from({length: Math.min(REST_CONCURRENCY, total)}, () => worker()));
    } finally {
        agent.destroy();
    }
    assert.equal(new Set(ticketIds).size, total);
    return ticketIds;
}

async function assertUserTicketsInRedis(user, keys, expected) {
    assert.equal(await countExistingKeys(keys), expected);
    assert.equal(await redis("ZCARD", sessionsKey(user)), `${expected}`);
    assert.equal(await redis("ZCARD", ticketIndexKey(user)), `${expected}`);
    if (expected === 0) {
        assert.equal(await redis("EXISTS", sessionsKey(user), ticketIndexKey(user)), "0");
    }
}

/*
 * Lists and removes more tickets of one user than the Redis ticket registry reads in one batch, and checks that nothing
 * of that user is left behind in Redis while the tickets of another user stay.
 */
async function verifyMoreThanOneReadBatch() {
    await cas.logg(`Removing sessions of ${BULK_USER} and ${OTHER_USER} left by an earlier attempt`);
    await actuator(`ssoSessions/users/${BULK_USER}`, "DELETE");
    await actuator(`ssoSessions/users/${OTHER_USER}`, "DELETE");
    const keysBefore = await actuator("ticketRegistry/query?type=TGT&decode=false&count=0");
    await cas.log(`Ticket-granting tickets in the registry: ${keysBefore.length}`);

    const bulkTickets = await createTicketGrantingTickets(BULK_USER, BULK_TOTAL);
    const otherTickets = await createTicketGrantingTickets(OTHER_USER, OTHER_TOTAL);
    const bulkKeys = bulkTickets.map(ticketGrantingTicketKey);
    const otherKeys = otherTickets.map(ticketGrantingTicketKey);
    await assertUserTicketsInRedis(BULK_USER, bulkKeys, BULK_TOTAL);
    await assertUserTicketsInRedis(OTHER_USER, otherKeys, OTHER_TOTAL);

    await cas.logg("Listing every ticket-granting ticket key through the search index");
    const keysOfType = await actuator("ticketRegistry/query?type=TGT&decode=false&count=0");
    assert.equal(keysOfType.length, keysBefore.length + BULK_TOTAL + OTHER_TOTAL);
    const listedKeys = new Set(keysOfType);
    assert([...bulkKeys, ...otherKeys].every((key) => listedKeys.has(key)), "Some ticket-granting tickets are not listed");

    await cas.logg(`Listing the ticket-granting tickets of ${BULK_USER} through the user's ticket index`);
    const ticketsOfUser = await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER}&decode=true&count=0`);
    assertSameIds(ticketsOfUser.map((ticket) => ticket.id), bulkTickets);

    /*
     * Undecoded, the query answers with the Redis keys of the user's ticket-granting tickets, taken from the user's
     * ticket index (CAS_PRINCIPAL_TICKETS:<user>) and matched regardless of case, as decoded tickets are: exactly the
     * keys of that user, never those of another user, and at most count of them.
     */
    await cas.logg(`Listing the ticket-granting ticket keys of ${BULK_USER} through the user's ticket index`);
    assertSameIds(await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER}&decode=false&count=0`), bulkKeys);
    assertSameIds(await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER.toUpperCase()}&decode=false&count=0`), bulkKeys);
    assertSameIds(await actuator(`ticketRegistry/query?type=TGT&principal=${OTHER_USER}&decode=false&count=0`), otherKeys);
    const someKeysOfUser = await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER}&decode=false&count=10`);
    assert.equal(someKeysOfUser.length, 10);
    assert(someKeysOfUser.every((key) => bulkKeys.includes(key)), `Keys of another user are listed for ${BULK_USER}`);

    await cas.logg(`Listing the sessions of ${BULK_USER} through the user's sessions`);
    const sessionsOfUser = await actuator(`ssoSessions/users/${BULK_USER}`);
    assertSameIds(sessionsOfUser.activeSsoSessions.map((session) => session.ticket_granting_ticket), bulkTickets);

    await cas.logg(`Listing the sessions of ${BULK_USER} with a page larger than all of them`);
    const sessionsPage = await actuator(`ssoSessions?type=ALL&username=${BULK_USER}&from=0&count=${2 * BULK_TOTAL}`);
    assertSameIds(sessionsPage.activeSsoSessions.map((session) => session.ticket_granting_ticket), bulkTickets);
    assert.equal(sessionsPage.totalSsoSessions, keysBefore.length + BULK_TOTAL + OTHER_TOTAL);

    /*
     * Sessions are listed for the user id exactly, while the ticket registry query above matches it regardless of
     * case: RedisTicketRegistry.getSessionsFor keeps the sessions under the lower-cased id but hands out those of the
     * exact id only, and SingleSignOnSessionsEndpoint keeps only sessions whose user id equals the one asked for.
     */
    const otherSpelling = BULK_USER.toUpperCase();
    await cas.logg(`Listing no sessions for ${otherSpelling}, which differs from ${BULK_USER} only in case`);
    assert.equal((await actuator(`ssoSessions/users/${otherSpelling}`)).activeSsoSessions.length, 0);
    const pageOfOtherSpelling = await actuator(`ssoSessions?type=ALL&username=${otherSpelling}&from=0&count=${2 * BULK_TOTAL}`);
    assert.equal(pageOfOtherSpelling.activeSsoSessions.length, 0);
    assert.equal(pageOfOtherSpelling.totalSsoSessions, keysBefore.length + BULK_TOTAL + OTHER_TOTAL);

    /*
     * The sessions of a user are all read and then paged, so pages past the first read batch of 1000 hold what they
     * ask for, and the last page what is left.
     */
    await cas.logg(`Paging through the sessions of ${BULK_USER} past one read batch`);
    for (const [from, count, expected] of [[5, 5, 5], [995, 10, 10], [BULK_TOTAL - 5, 10, 5], [BULK_TOTAL, 10, 0]]) {
        const page = await actuator(`ssoSessions?type=ALL&username=${BULK_USER}&from=${from}&count=${count}`);
        assert.equal(page.activeSsoSessions.length, expected, `Page from ${from} of ${count} sessions`);
        assert(page.activeSsoSessions.every((session) => bulkTickets.includes(session.ticket_granting_ticket)));
        assert.equal(page.totalSsoSessions, keysBefore.length + BULK_TOTAL + OTHER_TOTAL);
    }

    /*
     * One session is logged out on its own (count=1); the endpoint then removes every other ticket of the user with
     * deleteTicketsFor, which reads the user's ticket index a batch at a time: 1099 tickets take two batches.
     */
    await cas.logg(`Removing every session and ticket of ${BULK_USER}`);
    const removed = await actuator(`ssoSessions?type=ALL&username=${BULK_USER}&from=0&count=1`, "DELETE");
    assert.equal(removed.deleted, BULK_TOTAL);
    await assertUserTicketsInRedis(BULK_USER, bulkKeys, 0);
    assert.equal((await actuator(`ssoSessions/users/${BULK_USER}`)).activeSsoSessions.length, 0);
    assert.equal((await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER}&decode=true&count=0`)).length, 0);
    assert.equal((await actuator(`ticketRegistry/query?type=TGT&principal=${BULK_USER}&decode=false&count=0`)).length, 0);
    const keysAfter = await actuator("ticketRegistry/query?type=TGT&decode=false&count=0");
    assert.equal(keysAfter.length, keysBefore.length + OTHER_TOTAL);
    assert(!keysAfter.some((key) => bulkKeys.includes(key)), `Tickets of ${BULK_USER} are still listed`);

    await cas.logg(`Checking that the tickets of ${OTHER_USER} are untouched`);
    await assertUserTicketsInRedis(OTHER_USER, otherKeys, OTHER_TOTAL);
    const otherSessions = await actuator(`ssoSessions/users/${OTHER_USER}`);
    assertSameIds(otherSessions.activeSsoSessions.map((session) => session.ticket_granting_ticket), otherTickets);

    await cas.logg(`Logging out every session of ${OTHER_USER}`);
    const removedOther = await actuator(`ssoSessions/users/${OTHER_USER}`, "DELETE");
    assert.equal(removedOther.deleted, OTHER_TOTAL);
    await assertUserTicketsInRedis(OTHER_USER, otherKeys, 0);
}

/*
 * Pages through the single sign-on sessions while the registry holds the sessions of casuser created above and nothing
 * else. SingleSignOnSessionsEndpoint asks the registry for the first from + count ticket-granting tickets, skips the first
 * from of them (0-based), keeps count and sorts the page by ticket id; totalSsoSessions is the registry's sessionCount(),
 * the number of ticket-granting tickets whatever the page asks for. The sessions of one user are all read, then paged
 * the same way.
 *
 * Pages follow the order in which the registry returns the tickets: the search index for all sessions, the user's
 * sessions sorted set for one user. RedisTicketRegistry.readTicketBatch keeps the order of the keys whether a ticket
 * comes from its local cache, which keeps a ticket for 30 seconds after it is written, or from Redis; every other
 * session is evicted from the cache first, so that each page mixes both and consecutive pages must still be disjoint.
 */
async function verifySessionPaging(ticketIds) {
    await cas.logg("Evicting every other session from the local ticket cache");
    for (const id of ticketIds.filter((_, index) => index % 2 === 0)) {
        await cas.doRequest(`${CAS_URL}/actuator/redisTicketsCache/${id}`, "DELETE", {"Accept": "application/json"}, 0);
    }
    const sessionKeys = await actuator("ticketRegistry/query?type=TGT&decode=false&count=0");
    assert.equal(sessionKeys.length, ticketIds.length, "The registry must hold the sessions of casuser only");

    await cas.logg("Paging through all sessions, ten at a time");
    const pages = [];
    for (const from of [0, 10, 20]) {
        const page = await actuator(`ssoSessions?type=ALL&from=${from}&count=10`);
        assert.equal(page.totalSsoSessions, ticketIds.length);
        pages.push(page.activeSsoSessions.map((session) => session.ticket_granting_ticket));
    }
    assert.equal(pages[0].length, 10);
    assert.equal(pages[1].length, 10);
    assert.equal(pages[2].length, 0);
    assertSameIds([...pages[0], ...pages[1]], ticketIds);

    await cas.logg("Paging through the sessions of casuser, five at a time");
    const userPages = [];
    for (const from of [0, 5, 15]) {
        const page = await actuator(`ssoSessions?type=ALL&username=casuser&from=${from}&count=5`);
        assert.equal(page.totalSsoSessions, ticketIds.length);
        assert.equal(page.activeSsoSessions.length, 5, `Page of casuser sessions from ${from}`);
        assert(page.activeSsoSessions.every((session) => session.authenticated_principal === "casuser"));
        userPages.push(page.activeSsoSessions.map((session) => session.ticket_granting_ticket));
    }
    assert(userPages.flat().every((id) => ticketIds.includes(id)), "Sessions of casuser that were not created are listed");
    assert.equal(new Set([...userPages[0], ...userPages[1]]).size, 10, "Consecutive pages of casuser sessions overlap");
    assert.equal((await actuator("ssoSessions?type=ALL&username=casuser&from=20&count=5")).activeSsoSessions.length, 0);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.goto(page, "https://localhost:8443/cas/actuator/health");
    await cas.sleep(1000);
    await cas.doGet("https://localhost:8443/cas/actuator/health",
        (res) => {
            assert(res.data.components.redis !== undefined);
            assert(res.data.components.memory !== undefined);
            assert(res.data.components.ping !== undefined);

            assert(res.data.components.redis.status !== undefined);
            assert(res.data.components.redis.details !== undefined);
        }, (error) => {
            throw error;
        }, {"Content-Type": "application/json"});
    await cas.closeBrowser(browser);

    const baseUrl = "https://localhost:8443/cas/actuator";
    await cas.logg("Removing all SSO Sessions");
    await cas.doDelete(`${baseUrl}/ssoSessions?type=ALL&from=0&count=100000`);

    const formData = {
        username: "casuser",
        password: "Mellon"
    };
    const postData = querystring.stringify(formData);
    const total = 20;
    for (let i = 0; i < total; i++) {
        await cas.doRequest("https://localhost:8443/cas/v1/tickets", "POST",
            {
                "Accept": "application/json",
                "Content-Length": Buffer.byteLength(postData),
                "Content-Type": "application/x-www-form-urlencoded"
            },
            201, postData);
    }

    await cas.logg("Checking for SSO sessions for all users");
    await cas.doGet(`${baseUrl}/ssoSessions?type=ALL`, async (res) => assert(res.status === 200), (err) => {
        throw err;
    });

    await cas.logg("Querying registry for all ticket-granting tickets");
    await cas.doGet(`${baseUrl}/ticketRegistry/query?type=TGT&count=${total}`, async (res) => {
        assert(res.status === 200);
        assert(res.data.length === total);
    }, async (err) => {
        throw err;
    }, {
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded"
    });
    const ticketIds = [];
    await cas.logg("Querying registry for all decoded ticket-granting tickets");
    await cas.doGet(`${baseUrl}/ticketRegistry/query?type=TGT&count=${total}&decode=true`, async (res) => {
        await cas.log(res.data);
        assert(res.status === 200);
        assert(res.data.length === total);
        res.data.forEach((doc) => ticketIds.push(doc.id));
    }, async (err) => {
        throw err;
    }, {
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded"
    });

    await cas.log(`Found ticket IDs: ${ticketIds.length}`);
    for (let i = 0; i < ticketIds.length; i++) {
        const id = ticketIds[i];
        await cas.log(`Querying ticket: ${id}`);
        await cas.doGet(`${baseUrl}/ticketRegistry/query?type=TGT&id=${id}&decode=false`,
            async (res) => assert(res.status === 200),
            async (err) => {
                throw err;
            }, {
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded"
            });
    }

    await verifySessionPaging(ticketIds);
    await verifyMoreThanOneReadBatch();
})();

