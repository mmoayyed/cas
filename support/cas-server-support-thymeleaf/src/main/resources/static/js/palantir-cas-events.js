async function initializeCasEventsOperations() {
    if (CasActuatorEndpoints.events()) {
        const casEventsTable = $("#casEventsTable").DataTable({
        deferRender: true,
            pageLength: 10,
            autoWidth: false,
            drawCallback: () => decoratePalantirTableRows("#casEventsTable")
        });

        const casEvents = new PalantirCasEvents();
        const updateCasEventsTable = PalantirPolling.every("CAS events", () => {
            if (!isPalantirPollingContextActive(Tabs.LOGGING, "#casEvents-tab")) {
                return null;
            }
            return $.ajax({
                url: CasActuatorEndpoints.events(),
                type: "GET",
                data: casEvents.query(),
                dataType: "json",
                success: response => {
                    const events = casEvents.merge(typeof response === "string" ? JSON.parse(response) : response);
                    replacePalantirTableRows(casEventsTable, events.map(entry => {
                        const geoLocation = `${entry?.properties?.geoLatitude ?? ""} ${entry?.properties?.geoLongitude ?? ""} ${entry?.properties?.geoAccuracy ?? ""}`.trim();
                        return {
                            0: `${palantirCode(entry?.creationTime ?? "N/A")}`,
                            1: `${palantirCode(getLastWord(entry?.type) ?? "N/A")}`,
                            2: `${palantirCode(entry?.properties?.eventId ?? "N/A")}`,
                            3: PalantirEntityLinks.user(entry?.principalId, palantirCode(entry?.principalId ?? "N/A")),
                            4: `${palantirCode(entry?.properties?.clientip ?? "N/A")}`,
                            5: `${palantirCode(entry?.properties?.serverip ?? "N/A")}`,
                            6: `${palantirCode(entry?.properties?.agent ?? "N/A")}`,
                            7: PalantirEntityLinks.tenant(entry?.properties?.tenant, palantirCode(entry?.properties?.tenant ?? "N/A")),
                            8: `${palantirCode(entry?.properties?.deviceFingerprint ?? "N/A")}`,
                            9: `${palantirCode(geoLocation.length === 0 ? "N/A" : geoLocation)}`
                        };
                    }));
                },
                error: (xhr, textStatus, errorThrown) => console.error("Error fetching data:", errorThrown)
            });
        }, {tab: Tabs.LOGGING, panel: "#casEvents-tab", status: "#casEvents-tab"});
        updateCasEventsTable();
    }
}

/**
 * The CAS events shown, read a little at a time: the first read asks for the newest events, and each later one only
 * for the events created since the newest one shown, a minute back in case an event was stored late. Events read
 * twice are shown once, and only the newest ones are kept.
 */
class PalantirCasEvents {
    static SHOWN = 1000;

    static OVERLAP = 60 * 1000;

    events = [];

    newest = null;

    /**
     * The parameters of the next read.
     *
     * @returns {object} the limit, and where to start once events were read
     */
    query() {
        return this.newest === null
            ? {limit: PalantirCasEvents.SHOWN}
            : {limit: PalantirCasEvents.SHOWN, since: new Date(this.newest - PalantirCasEvents.OVERLAP).toISOString()};
    }

    /**
     * Add the events just read to those shown.
     *
     * @param read the events CAS answered with
     * @returns {object[]} the events to show, newest first
     */
    merge(read) {
        const key = event => JSON.stringify([event?.id, event?.type, event?.principalId, event?.creationTime, event?.properties?.eventId]);
        const known = new Set(this.events.map(key));
        const fresh = (Array.isArray(read) ? read : []).filter(event => !known.has(key(event)));
        this.events = [...fresh, ...this.events]
            .sort((first, second) => PalantirCasEvents.time(second) - PalantirCasEvents.time(first))
            .slice(0, PalantirCasEvents.SHOWN);
        const times = this.events.map(PalantirCasEvents.time).filter(time => time > 0);
        this.newest = times.length > 0 ? Math.max(...times) : this.newest;
        return this.events;
    }

    /**
     * When an event happened, in milliseconds: its timestamp, or its creation time, written as an ISO-8601 instant
     * or as seconds since the epoch.
     *
     * @param event the event
     * @returns {number} the time, or 0 when unknown
     */
    static time(event) {
        const timestamp = Number(event?.properties?.timestamp);
        if (Number.isFinite(timestamp) && timestamp > 0) {
            return timestamp;
        }
        const created = event?.creationTime;
        if (typeof created === "number") {
            return created > 1e12 ? created : created * 1000;
        }
        const parsed = Date.parse(String(created ?? ""));
        return Number.isFinite(parsed) ? parsed : 0;
    }
}

/**
 * Audit records as Palantir shows them: the resource of a record read from the way CAS writes it (a map, a list, a
 * value or JSON), the kind of action, success or failure, by its name, and the markup of each column.
 */
class PalantirAuditRecords {
    static splitAuditResourceParts(value, separator) {
        const parts = [];
        let depth = 0;
        let start = 0;
        for (let i = 0; i < value.length; i++) {
            const ch = value[i];
            if (ch === "{" || ch === "[" || ch === "(") {
                depth++;
            }
            if (ch === "}" || ch === "]" || ch === ")") {
                depth = Math.max(0, depth - 1);
            }
            if (ch === separator && depth === 0) {
                parts.push(value.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.push(value.substring(start).trim());
        return parts.filter(part => part.length > 0);
    }

    static findAuditResourceAssignment(value) {
        let depth = 0;
        for (let i = 0; i < value.length; i++) {
            const ch = value[i];
            if (ch === "{" || ch === "[" || ch === "(") {
                depth++;
            }
            if (ch === "}" || ch === "]" || ch === ")") {
                depth = Math.max(0, depth - 1);
            }
            if (ch === "=" && depth === 0) {
                return i;
            }
        }
        return -1;
    }

    static parseAuditResourceScalar(value) {
        const trimmed = String(value ?? "").trim();
        if (trimmed === "null") {
            return null;
        }
        if (trimmed === "true") {
            return true;
        }
        if (trimmed === "false") {
            return false;
        }
        if (/^-?\d+(?:\.\d+)?$/.test(trimmed)) {
            return Number(trimmed);
        }
        return trimmed;
    }

    static parseAuditResourceMap(value) {
        const trimmed = String(value ?? "").trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}") || !trimmed.includes("=")) {
            return null;
        }
        const body = trimmed.substring(1, trimmed.length - 1).trim();
        if (body.length === 0) {
            return {};
        }
        return PalantirAuditRecords.splitAuditResourceParts(body, ",").reduce((resource, part) => {
            const index = PalantirAuditRecords.findAuditResourceAssignment(part);
            if (index <= 0) {
                return resource;
            }
            const key = part.substring(0, index).trim();
            const rawValue = part.substring(index + 1).trim();
            resource[key] = PalantirAuditRecords.parseAuditResourceValue(rawValue);
            return resource;
        }, {});
    }

    static parseAuditResourceList(value) {
        const trimmed = String(value ?? "").trim();
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return null;
        }
        const body = trimmed.substring(1, trimmed.length - 1).trim();
        if (body.length === 0) {
            return [];
        }
        return PalantirAuditRecords.splitAuditResourceParts(body, ",").map(PalantirAuditRecords.parseAuditResourceValue);
    }

    static parseAuditResourceValue(value) {
        const asMap = PalantirAuditRecords.parseAuditResourceMap(value);
        if (asMap !== null) {
            return asMap;
        }
        const asList = PalantirAuditRecords.parseAuditResourceList(value);
        if (asList !== null) {
            return asList;
        }
        return PalantirAuditRecords.parseAuditResourceScalar(value);
    }

    static parseAuditResource(value) {
        if (typeof value !== "string") {
            return null;
        }
        const trimmed = value.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                return JSON.parse(trimmed);
            } catch (e) {
                const parsed = PalantirAuditRecords.parseAuditResourceValue(trimmed);
                return typeof parsed === "object" ? parsed : null;
            }
        }
        return null;
    }

    static parseJsonAuditResource(value) {
        if (value && typeof value === "object") {
            return value;
        }
        if (typeof value !== "string") {
            return null;
        }
        const trimmed = value.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return null;
        }
        try {
            const parsed = JSON.parse(trimmed);
            return parsed && typeof parsed === "object" ? parsed : null;
        } catch (e) {
            return null;
        }
    }

    static AUDIT_FAILURE = "fail|deny|denied|error|exception|unauthori[sz]ed|invalid";

    static AUDIT_SUCCESS = "success|succeed|grant|allow|valid";

    static AUDIT_ACTION_PATTERNS = {
        failure: `(${PalantirAuditRecords.AUDIT_FAILURE})`,
        success: `^(?!.*(${PalantirAuditRecords.AUDIT_FAILURE})).*(${PalantirAuditRecords.AUDIT_SUCCESS})`,
        unknown: `^(?!.*(${PalantirAuditRecords.AUDIT_FAILURE}|${PalantirAuditRecords.AUDIT_SUCCESS}))`
    };

    static auditActionType(action) {
        const value = String(action ?? "").toLowerCase();
        if (new RegExp(PalantirAuditRecords.AUDIT_FAILURE, "i").test(value)) {
            return "failure";
        }
        if (new RegExp(PalantirAuditRecords.AUDIT_SUCCESS, "i").test(value)) {
            return "success";
        }
        return "unknown";
    }

    static renderAuditAction(action) {
        const type = PalantirAuditRecords.auditActionType(action);
        const text = action || "N/A";
        return `<span class="audit-action-tag audit-action-${type}" title="${escapePalantirMarkup(text)}">`
            + `${escapePalantirMarkup(text).replaceAll("_", "_<wbr>")}</span>`;
    }

    static renderAuditPrincipal(principal) {
        const parts = String(principal).split(/(?<=[:@.\\/])/).map(part => escapePalantirMarkup(part));
        return `<span class="audit-principal-value" title="${escapePalantirMarkup(principal)}">
                    <i class="mdi mdi-account" aria-hidden="true"></i>
                    ${PalantirEntityLinks.user(principal, `<code>${parts.join("<wbr>")}</code>`)}
                </span>`;
    }

    static renderAuditResourceSummary(data, row) {
        if (row.resourceDetails && typeof row.resourceDetails === "object") {
            return `
                <div class="audit-resource-json-summary">
                    ${PalantirAuditRecords.renderAuditJsonValue(row.resourceDetails)}
                </div>`;
        }
        return `<code class="audit-resource-value">${escapePalantirMarkup(data)}</code>`;
    }

    static normalizeAuditEvent(entry, index) {
        const resource = entry?.auditableResource ?? entry?.resourceOperatedUpon ?? "";
        const jsonResource = PalantirAuditRecords.parseJsonAuditResource(resource);
        const resourceText = typeof resource === "string" ? resource : JSON.stringify(resource);
        const resourceDetails = jsonResource ?? PalantirAuditRecords.parseAuditResource(resourceText);
        const action = entry?.actionPerformed ?? "N/A";
        return {
            id: `audit-event-${index}`,
            principal: entry?.principal ?? "N/A",
            resource: resourceText || "N/A",
            resourceDetails,
            action,
            actionType: PalantirAuditRecords.auditActionType(action),
            target: entry?.target ? String(entry.target) : "",
            date: entry?.whenActionWasPerformed ?? "N/A",
            clientIpAddress: entry?.clientInfo?.clientIpAddress ?? "N/A",
            userAgent: entry?.clientInfo?.userAgent ?? "N/A"
        };
    }

    static renderAuditJsonValue(value) {
        if (value && typeof value === "object") {
            const isArray = Array.isArray(value);
            const entries = isArray
                ? value.map((entry, index) => [index, entry])
                : Object.entries(value);
            if (entries.length === 0) {
                return `<code class="audit-resource-json-value audit-resource-json-value-empty">${isArray ? "[]" : "{}"}</code>`;
            }
            return `<dl class="audit-resource-fields">${entries.map(([key, entry]) => `
                <div class="audit-resource-field">
                    <dt class="audit-resource-json-key">${escapePalantirMarkup(isArray ? `[${key}]` : key)}</dt>
                    <dd class="audit-resource-field-value">${PalantirAuditRecords.renderAuditJsonValue(entry)}</dd>
                </div>`).join("")}</dl>`;
        }
        const displayValue = value === null ? "null" : String(value);
        const valueType = value === null ? "null" : typeof value;
        return `<code class="audit-resource-json-value audit-resource-json-value-${valueType}">${escapePalantirMarkup(displayValue)}</code>`;
    }

    static auditActionChartColors(action) {
        const type = PalantirAuditRecords.auditActionType(action);
        if (type === "success" || type === "failure") {
            const status = type === "success" ? "UP" : "DOWN";
            return {
                background: palantirStatusColor(status, .45),
                border: palantirStatusColor(status)
            };
        }
        return {
            background: palantirChartColor(1, .45),
            border: palantirChartColor(1)
        };
    }

    static auditPrincipalPattern(username) {
        return `^${username.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}$`;
    }
}

async function initializeAuditEventsOperations() {
    if (CasActuatorEndpoints.auditLog()) {

        let auditEventsTable;
        let auditActionsChart;

        function initializeAuditActionsChart() {
            if (auditActionsChart) {
                return auditActionsChart;
            }
            const canvas = document.getElementById("auditActionsChart");
            if (!canvas || !$("#auditevents-tab").is(":visible")) {
                return null;
            }
            auditActionsChart = new Chart(canvas.getContext("2d"), {
                type: "bar",
                data: {
                    labels: [],
                    datasets: [{
                        label: "Audit Events",
                        data: [],
                        borderSkipped: false,
                        maxBarThickness: 54
                    }]
                },
                options: {
                    responsive: true,
                    maintainAspectRatio: false,
                    animation: {
                        duration: 250
                    },
                    plugins: {
                        legend: {
                            display: false
                        },
                        tooltip: {
                            callbacks: {
                                label: context => `${context.raw} ${context.raw === 1 ? "event" : "events"}`
                            }
                        }
                    },
                    scales: {
                        x: {
                            grid: {
                                display: false
                            },
                            ticks: {
                                maxRotation: 35,
                                minRotation: 0
                            }
                        },
                        y: {
                            beginAtZero: true,
                            title: {
                                display: true,
                                text: "Event Count"
                            },
                            ticks: {
                                precision: 0
                            }
                        }
                    }
                }
            });
            return auditActionsChart;
        }

        function updateAuditActionsChart() {
            if (!auditEventsTable) {
                return;
            }
            const chart = initializeAuditActionsChart();
            if (!chart) {
                return;
            }

            const actionCounts = new Map();
            auditEventsTable.rows({search: "applied"}).data().each(entry => {
                const action = String(entry?.action ?? "N/A");
                actionCounts.set(action, (actionCounts.get(action) ?? 0) + 1);
            });
            const groupedActions = [...actionCounts.entries()]
                .sort(([firstAction, firstCount], [secondAction, secondCount]) =>
                    secondCount - firstCount || firstAction.localeCompare(secondAction));
            const colors = groupedActions.map(([action]) => PalantirAuditRecords.auditActionChartColors(action));
            const eventCount = groupedActions.reduce((total, [, count]) => total + count, 0);
            const actionCount = groupedActions.length;

            chart.data.labels = groupedActions.map(([action]) => action);
            chart.data.datasets[0].data = groupedActions.map(([, count]) => count);
            chart.data.datasets[0].backgroundColor = colors.map(color => color.background);
            chart.data.datasets[0].borderColor = colors.map(color => color.border);
            chart.update();

            $("#auditActionsChartCount").text(
                `${eventCount} ${eventCount === 1 ? "event" : "events"} across `
                + `${actionCount} ${actionCount === 1 ? "action" : "actions"}`
            );
        }

        auditEventsTable = $("#auditEventsTable").DataTable({
        deferRender: true,
            pageLength: 10,
            autoWidth: false,
            columns: [
                {
                    data: "principal",
                    width: "10rem",
                    render: (data, type) => type === "display" ? PalantirAuditRecords.renderAuditPrincipal(data) : data
                },
                {
                    data: "resource",
                    width: "30rem",
                    render: (data, type, row) => type === "display" ? PalantirAuditRecords.renderAuditResourceSummary(data, row) : data
                },
                {
                    data: "action",
                    width: "15rem",
                    render: (data, type) => type === "display" ? PalantirAuditRecords.renderAuditAction(data) : data
                },
                {
                    data: "target",
                    width: "11rem",
                    render: (data, type) => type === "display" ? palantirAuditTarget(data) : data
                },
                {
                    data: "date",
                    width: "10rem",
                    render: (data, type) => type === "display" ? `${palantirCode(data)}` : data
                },
                {
                    data: "clientIpAddress",
                    width: "6.5rem",
                    render: (data, type) => type === "display" ? `${palantirCode(data)}` : data
                },
                {
                    data: "userAgent",
                    width: "14rem",
                    render: (data, type) => type === "display" ? `<span class="audit-user-agent">${escapePalantirMarkup(data)}</span>` : data
                }
            ],
            drawCallback: settings => {
                decoratePalantirTableRows("#auditEventsTable");
                namePalantirAuditTargetApplications("#auditEventsTable");
                updateAuditActionsChart();
            }
        });
        $("#auditEventsTable").off("click.auditTarget").on("click.auditTarget", "[data-audit-application]", openPalantirAuditTargetApplication);
        updateAuditActionsChart();

        let auditEventsRequestInFlight = false;
        let auditEventsRefreshWanted = false;
        let auditEventsUsername = "";
        const auditEventsRefreshButton = $("#refreshAuditEventsButton");

        function showAuditEventsUsername(count) {
            $("#showAllAuditEventsButton").prop("hidden", auditEventsUsername === "");
            $("#auditEventsUsernameHint").text(auditEventsUsername === ""
                ? "The audit records of every username are shown; enter a username to see only that username's records, matched regardless of case."
                : `${count} audit record${count === 1 ? "" : "s"} for ${auditEventsUsername} in the chosen interval and action.`);
        }

        function updateAuditEventsTable() {
            if (!isPalantirPollingContextActive(Tabs.LOGGING, "#auditevents-tab")) {
                return null;
            }
            if (auditEventsRequestInFlight) {
                auditEventsRefreshWanted = true;
                return null;
            }

            const interval = $("#auditEventsIntervalFilter").val();
            const count = $("#auditEventsCountFilter").val();
            const actionFilter = $("#auditEventsActionFilter").val();
            const username = auditEventsUsername;
            const filters = {interval, count};
            if (username !== "") {
                filters.principal = PalantirAuditRecords.auditPrincipalPattern(username);
            }
            if (PalantirAuditRecords.AUDIT_ACTION_PATTERNS[actionFilter]) {
                filters.actionPerformed = PalantirAuditRecords.AUDIT_ACTION_PATTERNS[actionFilter];
            }

            auditEventsRequestInFlight = true;
            auditEventsRefreshButton.prop("disabled", true);
            return $.ajax({
                url: `${CasActuatorEndpoints.auditLog()}?${$.param(filters)}`,
                type: "GET",
                headers: {
                    "Content-Type": "application/x-www-form-urlencoded"
                },
                success: (response, textStatus, xhr) => {
                    let auditEvents;
                    try {
                        const parsedResponse = typeof response === "string" ? JSON.parse(response) : response;
                        auditEvents = Array.isArray(parsedResponse) ? parsedResponse : [];
                    } catch (e) {
                        console.error("Unable to parse audit events:", e);
                        return;
                    }
                    if (username !== auditEventsUsername) {
                        return;
                    }
                    const shown = auditEvents
                        .map(PalantirAuditRecords.normalizeAuditEvent)
                        .filter(entry => actionFilter === "all" || entry.actionType === actionFilter);
                    replacePalantirTableRows(auditEventsTable, shown);
                    showAuditEventsUsername(shown.length);
                },
                error: (xhr, textStatus, errorThrown) => console.error("Error fetching data:", errorThrown),
                complete: () => {
                    auditEventsRequestInFlight = false;
                    auditEventsRefreshButton.prop("disabled", false);
                    if (auditEventsRefreshWanted) {
                        auditEventsRefreshWanted = false;
                        updateAuditEventsTable();
                    }
                }
            });
        }

        $("#fmAuditEventsUsername").off("submit").on("submit", event => {
            event.preventDefault();
            auditEventsUsername = String($("#auditEventsUsername").val() ?? "").trim();
            updateAuditEventsTable();
        });
        $("#showAllAuditEventsButton").off("click").on("click", () => {
            $("#auditEventsUsername").val("").trigger("input");
            auditEventsUsername = "";
            updateAuditEventsTable();
            $("#auditEventsUsername").trigger("focus");
        });

        $("#auditEventsIntervalFilter, #auditEventsCountFilter, #auditEventsActionFilter").selectmenu({
            change: updateAuditEventsTable
        });
        auditEventsRefreshButton.off("click").on("click", updateAuditEventsTable);

        const refreshAuditEvents = PalantirPolling.every("audit events", updateAuditEventsTable,
            {tab: Tabs.LOGGING, panel: "#auditevents-tab", status: "#auditevents-tab"});
        refreshAuditEvents();
    }
}
