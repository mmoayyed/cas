/**
 * The summary of authentication throttling above the throttled attempts: the health of the throttle store, with
 * whether failure and capacity throttling are on, and tiles for the records the store keeps and for the failures,
 * refused requests, locks and released records this node counted since it started, each with its breakdown.
 */
class PalantirThrottlingSummary {
    static METERS = Object.freeze({
        failures: {name: "cas.authn.throttle.failures", tag: "kind"},
        refused: {name: "cas.authn.throttle.refused", tag: "cause"},
        locks: {name: "cas.authn.throttle.locks", tag: null},
        released: {name: "cas.authn.throttle.released", tag: "source"},
        records: {name: "cas.authn.throttle.records", tag: "state", gauge: true}
    });

    static LABELS = Object.freeze({
        user: "User",
        account: "Account",
        address: "Address",
        unconfirmed: "Unconfirmed",
        mcp: "MCP",
        admin: "Admin",
        failures: "Failures",
        locked: "Locked",
        in_progress: "In Progress",
        capacity: "Capacity",
        cleanup: "Cleanup",
        all: "All"
    });

    static NAMES_REFRESH = 300000;

    static MISSING_NAMES_REFRESH = 60000;

    static reading = false;

    static breakdowns = new Map();

    static meterNames = null;

    static meterNamesRead = 0;

    static meterNamesRecords = null;

    static records = null;

    /**
     * The names of the meters CAS has, so that meters nothing was recorded on yet are not asked for. CAS lists every
     * meter it has, so the names are read again only every few minutes; while a throttling meter is missing from them,
     * they are read again as soon as the records of the throttle store changed since, as they do when attempts fail,
     * and at least every minute, so that a meter recorded for the first time soon shows.
     *
     * @param records how many records the throttle store keeps, as last known, if known
     * @returns {Promise<Set<string>|null>} the names, or nothing when they cannot be read
     */
    static async names(records = null) {
        const known = PalantirThrottlingSummary.meterNames;
        const age = Date.now() - PalantirThrottlingSummary.meterNamesRead;
        const missing = known !== null && Object.values(PalantirThrottlingSummary.METERS).some(meter => !known.has(meter.name));
        const stale = age >= PalantirThrottlingSummary.NAMES_REFRESH
            || (missing && (age >= PalantirThrottlingSummary.MISSING_NAMES_REFRESH || records !== PalantirThrottlingSummary.meterNamesRecords));
        if (known !== null && !stale) {
            return known;
        }
        try {
            const response = await $.ajax({url: CasActuatorEndpoints.metrics(), type: "GET", dataType: "json", global: false});
            PalantirThrottlingSummary.meterNames = new Set(response?.names ?? []);
            PalantirThrottlingSummary.meterNamesRead = Date.now();
            PalantirThrottlingSummary.meterNamesRecords = records;
            return PalantirThrottlingSummary.meterNames;
        } catch {
            return null;
        }
    }

    /**
     * Read a meter, and its value for each value of its tag that it was recorded with. A meter nothing was recorded on
     * yet does not exist, and counts as zero without being asked for when it is not among the names CAS lists. The
     * breakdown is read again only when the total or the tag values changed since the last read, so an idle node costs
     * one request per counter; a gauge is always read in full, since its parts can change while their sum stays the same.
     *
     * @param meter the meter, with its name and the tag it is broken down by
     * @param names the names of the meters CAS has, or nothing when they are not known
     * @returns {Promise<{total: number, parts: Array<{value: string, count: number}>}>} the meter
     */
    static async meter(meter, names = null) {
        if (names && !names.has(meter.name)) {
            PalantirThrottlingSummary.breakdowns.delete(meter.name);
            return {total: 0, parts: []};
        }
        const read = async tag => {
            try {
                const response = await $.ajax({
                    url: `${CasActuatorEndpoints.metrics()}/${meter.name}${tag ? `?tag=${encodeURIComponent(tag)}` : ""}`,
                    type: "GET",
                    dataType: "json",
                    global: false
                });
                return response;
            } catch (xhr) {
                if (xhr?.status === 404) {
                    return null;
                }
                throw xhr;
            }
        };
        const value = response => (response?.measurements ?? [])
            .filter(measurement => ["COUNT", "VALUE"].includes(measurement.statistic))
            .reduce((sum, measurement) => sum + Number(measurement.value ?? 0), 0);
        const response = await read(null);
        if (response === null) {
            PalantirThrottlingSummary.breakdowns.delete(meter.name);
            return {total: 0, parts: []};
        }
        const values = meter.tag === null ? [] : response.availableTags?.find(entry => entry.tag === meter.tag)?.values ?? [];
        const total = value(response);
        const signature = `${total}|${[...values].sort().join(",")}`;
        const known = PalantirThrottlingSummary.breakdowns.get(meter.name);
        if (!meter.gauge && known?.signature === signature) {
            return {total, parts: known.parts};
        }
        const parts = (await Promise.all(values.map(async tagValue => ({
            value: tagValue,
            count: value(await read(`${meter.tag}:${tagValue}`))
        })))).sort((first, second) => second.count - first.count);
        PalantirThrottlingSummary.breakdowns.set(meter.name, {signature, parts});
        return {total, parts};
    }

    /**
     * Read the health of authentication throttling, when CAS has the health check: it is off unless turned on, and the
     * health endpoint answers 404 for a check it does not have. The endpoint answers 503 while it is down, with the same
     * body.
     *
     * @returns {Promise<object|null>} the health, or nothing when CAS has no such check; rejected when it cannot be read
     */
    static async health() {
        if (!(PalantirDashboardConfiguration.all()?.healthContributors ?? []).includes("authenticationThrottling")) {
            return null;
        }
        try {
            return await $.ajax({url: `${CasActuatorEndpoints.health()}/authenticationThrottling`, type: "GET", dataType: "json", global: false});
        } catch (xhr) {
            if (xhr?.status === 503 && xhr.responseJSON) {
                return xhr.responseJSON;
            }
            throw xhr;
        }
    }

    /**
     * Read the health and the meters and show them, once at a time; the section stays hidden when neither can be read.
     * The health is read first, since how many records the store keeps tells whether the meter names are worth reading
     * again.
     *
     * @returns {Promise<boolean|null>} false when a meter or the health could not be read, true once the summary is
     *     shown, and nothing when there was nothing to read or another read was under way
     */
    static async read() {
        if (PalantirThrottlingSummary.reading || (!CasActuatorEndpoints.metrics() && !CasActuatorEndpoints.health())) {
            return null;
        }
        PalantirThrottlingSummary.reading = true;
        try {
            const meters = PalantirThrottlingSummary.METERS;
            let failed = false;
            const health = CasActuatorEndpoints.health()
                ? await PalantirThrottlingSummary.health().catch(() => {
                    failed = true;
                    return null;
                })
                : null;
            const details = PalantirThrottlingSummary.details(health);
            const known = Number.isFinite(details.records) ? details.records : PalantirThrottlingSummary.records;
            const names = CasActuatorEndpoints.metrics() ? await PalantirThrottlingSummary.names(known) : null;
            const [failures, refused, locks, released, records] = await Promise.all(
                [meters.failures, meters.refused, meters.locks, meters.released, meters.records]
                    .map(meter => CasActuatorEndpoints.metrics()
                        ? PalantirThrottlingSummary.meter(meter, names).catch(() => {
                            failed = true;
                            return null;
                        })
                        : null));
            PalantirThrottlingSummary.render(health, {failures, refused, locks, released, records});
            return !failed;
        } finally {
            PalantirThrottlingSummary.reading = false;
        }
    }

    /**
     * The details of the health of authentication throttling, as the health endpoint answers for the check itself or
     * for every check.
     *
     * @param health the health, if read
     * @returns {object} the details
     */
    static details(health) {
        return health?.details ?? health?.components?.authenticationThrottling?.details ?? {};
    }

    /**
     * The breakdown of a meter, as a line of labelled counts.
     *
     * @param meter the meter as read
     * @returns {string[]} the markup of each count
     */
    static parts(meter) {
        return (meter?.parts ?? []).filter(part => part.count > 0)
            .map(part => palantirHtml`<span>${PalantirThrottlingSummary.LABELS[part.value] ?? part.value} <strong>${formatThrottlingCount(part.count)}</strong></span>`);
    }

    /**
     * Show the health and the tiles.
     *
     * @param health the health of authentication throttling, if read
     * @param meters the meters as read, each null when it could not be read
     */
    static render(health, meters) {
        const details = PalantirThrottlingSummary.details(health);
        const pill = $("#throttlesHealth");
        if (health?.status) {
            const up = health.status === "UP";
            pill.prop("hidden", false)
                .toggleClass("is-up", up)
                .toggleClass("is-down", !up)
                .attr("title", details.error ? `The throttle store cannot be read: ${details.error}` : "")
                .html(palantirHtml`<i class="mdi ${up ? "mdi-check-circle-outline" : "mdi-alert-circle-outline"}" aria-hidden="true"></i>${
                    up ? "Store OK" : "Store Unreadable"}${details.store ? ` · ${details.store}` : ""}`);
        } else {
            pill.prop("hidden", true);
        }
        const modes = [["failureThrottling", "Failure Throttling"], ["capacityThrottling", "Capacity Throttling"]]
            .filter(([key]) => typeof details[key] === "boolean")
            .map(([key, label]) => `${label} ${details[key] ? "On" : "Off"}`);
        $("#throttlesModes").text(modes.join(" · "));

        const recordsByState = Object.fromEntries((meters.records?.parts ?? []).map(part => [part.value, part.count]));
        const records = Number.isFinite(details.records) ? details.records : recordsByState.all;
        const locked = Number.isFinite(details.locked) ? details.locked : recordsByState.locked;
        PalantirThrottlingSummary.records = Number.isFinite(records) ? records : null;
        const tiles = [];
        if (Number.isFinite(records)) {
            tiles.push(PalantirThrottlingSummary.tile("records", "mdi-database-lock-outline", "Records", records,
                Number.isFinite(locked) ? palantirHtml`<span>Locked <strong>${formatThrottlingCount(locked)}</strong></span>` : "", "In the throttle store"));
        }
        if (meters.failures) {
            tiles.push(PalantirThrottlingSummary.tile("failures", "mdi-account-alert-outline", "Failures", meters.failures.total,
                PalantirThrottlingSummary.parts(meters.failures), "Failed attempts counted"));
        }
        if (meters.refused) {
            tiles.push(PalantirThrottlingSummary.tile("refused", "mdi-hand-back-left-outline", "Refused", meters.refused.total,
                PalantirThrottlingSummary.parts(meters.refused), "Requests turned away"));
        }
        if (meters.locks || meters.released) {
            const released = meters.released?.total ?? 0;
            tiles.push(PalantirThrottlingSummary.tile("locks", "mdi-lock-outline", "Locks & Released", meters.locks?.total ?? 0,
                palantirHtml`<span>Released <strong>${formatThrottlingCount(released)}</strong></span>${PalantirThrottlingSummary.parts(meters.released)}`,
                "Keys locked, and records released"));
        }
        $("#throttlesSummaryTiles").html(tiles.join(""));
        $("#throttlesSummary").prop("hidden", tiles.length === 0 && !health?.status);
    }

    /**
     * One tile of the summary.
     *
     * @param key the tile's key
     * @param icon its icon
     * @param title its title
     * @param number its number
     * @param parts the markup of its breakdown, made with palantirHtml
     * @param note what the number counts
     * @returns {string} the markup
     */
    static tile(key, icon, title, number, parts, note) {
        return palantirHtml`
            <div class="palantir-throttles-summary__tile" data-throttles-summary="${key}">
                <span class="palantir-throttles-summary__title"><i class="mdi ${icon}" aria-hidden="true"></i>${title}</span>
                <strong class="palantir-throttles-summary__number">${formatThrottlingCount(number)}</strong>
                <span class="palantir-throttles-summary__parts">${parts}</span>
                <small class="palantir-throttles-summary__note">${note}</small>
            </div>`;
    }
}

/**
 * A count as the summary shows it, grouped by thousands.
 *
 * @param value the count
 * @returns {string} the count
 */
function formatThrottlingCount(value) {
    return Math.round(Number(value ?? 0)).toLocaleString();
}

async function initializeThrottlesOperations() {
    const throttlesTable = palantirDataTable($("#throttlesTable"), {
        columnDefs: [
            {width: "15%", targets: 0},
            {width: "10%", targets: [1, 2, 8]},
            {className: "text-end", targets: [3, 4]}
        ]
    });

    function removeThrottledAttempt(context) {
        const key = context.rowData.key;
        PalantirDialogs.confirm({
            title: "Are you sure you want to delete this entry?",
            text: "Once deleted, you may not be able to recover this entry."
        })
            .then((result) => {
                if (result.isConfirmed) {
                    $.ajax({
                        url: `${CasActuatorEndpoints.throttles()}?key=${encodeURIComponent(key)}`,
                        type: "DELETE",
                        contentType: "application/x-www-form-urlencoded",
                        success: (response, status, xhr) => removePalantirRows(context.row),
                        error: (xhr, status, error) => {
                            console.error("Error fetching data:", error);
                            displayBanner(xhr);
                        }
                    });
                }
            });
    }

    initializeDataTableContextMenu({
        table: throttlesTable,
        selector: "#throttlesTable tbody tr",
        items: {
            remove: {name: "Remove Throttled Attempt", write: "throttles", icon: contextMenuIcon("mdi-delete")},
            unlock: {
                name: "Unlock This User",
                write: "throttles",
                icon: contextMenuIcon("mdi-lock-open-variant"),
                visible: context => Boolean(context.rowData?.username)
            },
            unlockAddress: {
                name: "Unlock This Address",
                write: "throttles",
                icon: contextMenuIcon("mdi-lan-disconnect"),
                visible: context => Boolean(context.rowData?.clientIpAddress)
            }
        },
        callback: (key, context) => {
            if (key === "remove") {
                removeThrottledAttempt(context);
            } else if (key === "unlock") {
                unlockThrottled("username", context.rowData.username);
            } else if (key === "unlockAddress") {
                unlockThrottled("address", context.rowData.clientIpAddress);
            }
        }
    });

    let throttlesUsername = "";

    let throttlesAddress = "";

    function throttledValue(value) {
        return `${palantirCode(value ?? "")}`;
    }

    /**
     * The user of a throttled record: its username, linked to the user's page, or, for a record of a client address
     * alone such as a failed administrative or MCP login, the username the failure named, as text only, since the
     * record throttles the address and unlocking that user leaves it in place.
     *
     * @param record the throttled record
     * @returns {string} the markup
     */
    function throttledUser(record) {
        if (!record.username && record.attemptedUsername) {
            return palantirHtml`<span class="palantir-throttle-attempted-user"
                title="The username a failed login from this address named; the record throttles the address, not this user">tried: ${palantirCode(record.attemptedUsername)}</span>`;
        }
        return PalantirEntityLinks.user(record.username, throttledValue(record.username));
    }

    /**
     * Show the tenant column only while a listed attempt was made in a tenant, so that deployments without tenants
     * see no empty column.
     *
     * @param records the listed records
     */
    function showThrottlesTenantColumn(records) {
        const column = throttlesTable.column(10);
        const visible = records.some(record => Boolean(record.tenant));
        if (column.visible() !== visible) {
            column.visible(visible);
        }
    }

    /**
     * Show what the listed attempts are filtered by, and offer to unlock the username or the address they are filtered by.
     * CAS lists at most a limited number of attempts and tells how many there are, so the hint says when only some of
     * them are shown.
     *
     * @param count how many attempts are listed
     * @param total how many attempts there are, as CAS tells, if it does
     */
    function showThrottlesUsername(count, total = count) {
        const filtered = throttlesUsername !== "" || throttlesAddress !== "";
        const criteria = [
            throttlesUsername === "" ? "" : `for ${throttlesUsername}`,
            throttlesAddress === "" ? "" : `from ${throttlesAddress}`
        ].filter(Boolean).join(" ");
        const limited = Number.isFinite(total) && total > count;
        const all = Number.isFinite(total) ? Math.max(total, count) : count;
        $("#showAllThrottlesButton").prop("hidden", !filtered);
        $("#unlockThrottledUserButton").prop("hidden", throttlesUsername === "" || count === 0);
        $("#unlockThrottledAddressButton").prop("hidden", throttlesAddress === "" || count === 0);
        const hint = "enter a username, an IP address or both to see only their attempts, the username matched regardless of case, accents and spacing.";
        if (filtered) {
            $("#throttlesUsernameHint").text(`${limited ? `${formatThrottlingCount(count)} of ` : ""}${formatThrottlingCount(all)} throttled attempt${all === 1 ? "" : "s"} ${criteria}${
                limited ? " are shown" : ""}. Clear and Release still apply to every attempt.`);
        } else {
            $("#throttlesUsernameHint").text(limited
                ? `Showing ${formatThrottlingCount(count)} of ${formatThrottlingCount(all)} throttled attempts; ${hint}`
                : `Every throttled attempt is shown; ${hint}`);
        }
    }

    let throttlesLookup = 0;

    let readThrottledAttempts = () => null;

    /**
     * Unlock a user or a client address after the operator confirms it: every throttled attempt of the username, or
     * from the address, is removed, so the user, or whoever signs in from the address, can sign in again at once, and the
     * attempts are read again. The count of a username from every address is removed with the username only. When CAS
     * removed nothing, such as when the attempts expired after they were shown, the operator is told that there was
     * nothing to unlock.
     *
     * @param parameter what to unlock: {@code username} or {@code address}
     * @param value     the username or the address to unlock
     */
    function unlockThrottled(parameter, value) {
        if (!value) {
            return;
        }
        const address = parameter === "address";
        PalantirDialogs.confirm({
            title: `Unlock ${value}?`,
            text: address
                ? `Every throttled attempt from ${value} is removed, so sign-ins from ${value} are no longer held back.`
                : `Every throttled attempt of ${value} is removed, so ${value} can sign in again at once.`
        }).then(result => {
            if (!result.isConfirmed) {
                return;
            }
            $.ajax({
                url: `${CasActuatorEndpoints.throttles()}?${parameter}=${encodeURIComponent(value)}`,
                type: "DELETE"
            }).done(response => {
                const removed = Number(response?.removed ?? 0);
                if (removed === 0) {
                    PalantirDialogs.info("Nothing to Unlock", address
                        ? `There are no throttled attempts from ${value}, so nothing was removed.`
                        : `${value} has no throttled attempts, so nothing was removed.`);
                } else {
                    notyf.success(`Unlocked ${value}: ${removed} throttled attempt${removed === 1 ? "" : "s"} removed.`);
                }
                readThrottledAttempts();
            }).fail(xhr => displayBanner(xhr));
        });
    }

    /**
     * Read the summary and the throttled attempts, filtered as asked, and show them; the read is done once both are.
     *
     * @returns {Promise<boolean>} whether both could be read
     */
    function fetchThrottledAttempts() {
        return palantirAllRead([PalantirThrottlingSummary.read(), readThrottledAttemptsList()]);
    }

    /**
     * Read the throttled attempts, filtered as asked, and list them, unless another read was started since.
     *
     * @returns {jqXHR} the request
     */
    function readThrottledAttemptsList() {
        const lookup = ++throttlesLookup;
        const query = new URLSearchParams();
        if (throttlesUsername !== "") {
            query.set("username", throttlesUsername);
        }
        if (throttlesAddress !== "") {
            query.set("address", throttlesAddress);
        }
        const url = query.toString() === "" ? CasActuatorEndpoints.throttles() : `${CasActuatorEndpoints.throttles()}?${query}`;
        return $.get(url, (response, status, xhr) => {
            if (lookup !== throttlesLookup) {
                return;
            }
            replacePalantirTableRows(throttlesTable, response.map(record => ({
                0: throttledValue(record.key),
                1: throttledUser(record),
                2: throttledValue(record.clientIpAddress),
                3: String(record.failures ?? 0),
                4: String(record.locks ?? 0),
                5: throttledValue(record.firstFailure),
                6: throttledValue(record.value),
                7: throttledValue(record.expiration),
                8: throttledValue(record.endpoint),
                9: throttledValue(record.node),
                10: throttledValue(record.tenant),
                key: record.key,
                username: record.username ?? "",
                clientIpAddress: record.clientIpAddress ?? ""
            })));
            showThrottlesTenantColumn(response);
            const total = Number.parseInt(xhr.getResponseHeader("X-Total-Count") ?? "", 10);
            showThrottlesUsername(response.length, Number.isFinite(total) ? total : response.length);
        }).fail((xhr, status, error) => {
            if (lookup !== throttlesLookup) {
                return;
            }
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    if (CasActuatorEndpoints.throttles()) {
        readThrottledAttempts = PalantirPolling.every("throttled attempts", fetchThrottledAttempts,
            {tab: Tabs.THROTTLES, status: `#attribute-tab-${Tabs.THROTTLES.index}`});
        readThrottledAttempts();
        $("#unlockThrottledUserButton").off("click").on("click", () => unlockThrottled("username", throttlesUsername));
        $("#unlockThrottledAddressButton").off("click").on("click", () => unlockThrottled("address", throttlesAddress));

        $("#fmThrottlesUsername").off("submit").on("submit", event => {
            event.preventDefault();
            throttlesUsername = String($("#throttlesUsername").val() ?? "").trim();
            throttlesAddress = String($("#throttlesAddress").val() ?? "").trim();
            readThrottledAttempts();
        });
        $("#showAllThrottlesButton").off("click").on("click", () => {
            $("#throttlesUsername").val("").trigger("input");
            $("#throttlesAddress").val("").trigger("input");
            throttlesUsername = "";
            throttlesAddress = "";
            readThrottledAttempts();
            $("#throttlesUsername").trigger("focus");
        });

        $("button[name=releaseThrottlesButton]").off().on("click", () =>
            PalantirDialogs.confirm({
                title: "Are you sure you want to release throttled entries?",
                text: "Released entries, when eligible, will be removed from the authentication throttling store."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.throttles()}`,
                            type: "DELETE",
                            data: {
                                clear: false
                            },
                            success: (response, textStatus, jqXHR) => readThrottledAttempts(),
                            error: (jqXHR, textStatus, errorThrown) => displayBanner(jqXHR)
                        });
                    }
                }));

        $("button[name=clearThrottlesButton]").off().on("click", () =>
            PalantirDialogs.confirm({
                title: "Are you sure you want to clear throttled entries?",
                text: "All entries will be removed from the authentication throttling store."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.throttles()}`,
                            type: "DELETE",
                            data: {
                                clear: true
                            },
                            success: (response, textStatus, jqXHR) => readThrottledAttempts(),
                            error: (jqXHR, textStatus, errorThrown) => displayBanner(jqXHR)
                        });
                    }
                }));
    }
}
