/**
 * The Access and Sessions tabs of the MCP Server page. Access shows what the MCP endpoint did with the
 * requests it received, as the audit trail records them: tool calls, resource reads and prompt requests with their
 * outcome, and requests refused before they reached the MCP server, counted per hour when the audit storage can count
 * them, and how long the calls of each tool take on this node. Sessions lists the MCP sessions of all CAS nodes, by their
 * reference, and ends one when asked.
 */
class PalantirMcpAccess {
    static RECORDS = "^MCP_(ACCESS|TOOL_CALL|SESSION_END)_";

    static OUTCOMES = Object.freeze({
        all: {label: "All Outcomes", pattern: "^MCP_(ACCESS|TOOL_CALL|SESSION_END)_"},
        refused: {label: "Refused", pattern: "^MCP_(ACCESS_|TOOL_CALL_(DENIED|NOT_CONFIRMED|THROTTLED|FAILED))"},
        success: {label: "Succeeded", pattern: "^MCP_TOOL_CALL_SUCCESS$"},
        denied: {label: "Denied", pattern: "^MCP_(ACCESS|TOOL_CALL)_DENIED$"},
        unauthenticated: {label: "Unauthenticated", pattern: "^MCP_ACCESS_UNAUTHENTICATED$"},
        scope: {label: "Insufficient Scope", pattern: "^MCP_ACCESS_INSUFFICIENT_SCOPE$"},
        throttled: {label: "Throttled", pattern: "^MCP_(ACCESS|TOOL_CALL)_THROTTLED$"},
        unconfirmed: {label: "Not Confirmed", pattern: "^MCP_TOOL_CALL_NOT_CONFIRMED$"},
        failed: {label: "Failed", pattern: "^MCP_TOOL_CALL_FAILED$"},
        ended: {label: "Sessions Ended", pattern: "^MCP_SESSION_END_"}
    });

    static SERIES = Object.freeze([
        {label: "Succeeded", color: alpha => palantirStatusColor("UP", alpha), actions: ["MCP_TOOL_CALL_SUCCESS"]},
        {label: "Failed", color: alpha => palantirStatusColor("DOWN", alpha), actions: ["MCP_TOOL_CALL_FAILED"]},
        {label: "Denied", color: alpha => palantirChartColor(4, alpha),
            actions: ["MCP_TOOL_CALL_DENIED", "MCP_ACCESS_DENIED", "MCP_TOOL_CALL_NOT_CONFIRMED"]},
        {label: "Unauthenticated", color: alpha => palantirChartColor(2, alpha), actions: ["MCP_ACCESS_UNAUTHENTICATED"]},
        {label: "Insufficient Scope", color: alpha => palantirChartColor(1, alpha), actions: ["MCP_ACCESS_INSUFFICIENT_SCOPE"]},
        {label: "Throttled", color: alpha => palantirStatusColor("WARN", alpha), actions: ["MCP_ACCESS_THROTTLED", "MCP_TOOL_CALL_THROTTLED"]}
    ]);

    static HOUR = 3600000;

    static RECORD_LIMIT = 500;

    static ACCESS_REFRESH = 30000;

    static accessTable = null;

    static sessionsTable = null;

    static chart = null;

    static toolsChart = null;

    static SLOWEST_TOOLS = 10;

    static initialized = false;

    static readAccess = () => null;

    static readSessions = () => null;

    /**
     * Set up the tabs the first time the panel is shown, then read the one that is shown.
     */
    static show() {
        if (!PalantirMcpAccess.initialized) {
            PalantirMcpAccess.initialized = true;
            PalantirMcpAccess.initialize();
        }
        const shown = $("#mcp-server-tabs > div:visible").attr("id");
        if (shown === "mcpaccess-tab") {
            PalantirMcpAccess.readAccess();
        } else if (shown === "mcpsessions-tab") {
            PalantirMcpAccess.readSessions();
        }
    }

    static initialize() {
        $("#mcp-server-tabs").on("tabsactivate", (event, ui) => {
            const panel = ui.newPanel.attr("id");
            if (panel === "mcpaccess-tab") {
                PalantirMcpAccess.readAccess();
            } else if (panel === "mcpsessions-tab") {
                PalantirMcpAccess.readSessions();
            }
        });
        const parts = [[CasActuatorEndpoints.auditLog(), "Access", PalantirMcpAccess.initializeAccess],
            [CasActuatorEndpoints.mcpSessions(), "Sessions", PalantirMcpAccess.initializeSessions]];
        for (const [available, name, initialize] of parts) {
            try {
                if (available) {
                    initialize();
                }
            } catch (error) {
                console.error(`The MCP ${name} tab could not be set up`, error);
            }
        }
    }

    static initializeAccess() {
        PalantirMcpAccess.accessTable = palantirDataTable($("#mcpAccessTable"), {
            order: [[0, "desc"]],
            columnDefs: [
                {width: "16%", targets: 0, render: (data, type, row) => type === "sort" || type === "type" ? row.time : data},
                {width: "14%", targets: 1},
                {width: "18%", targets: 2},
                {width: "26%", targets: 3},
                {width: "14%", targets: 4},
                {width: "12%", targets: 5}
            ]
        });
        PalantirMcpAccess.chart = createPalantirChart("mcpAccessChart", {
            type: "bar",
            data: {
                labels: [],
                datasets: PalantirMcpAccess.SERIES.map(series => ({
                    label: series.label,
                    data: [],
                    stack: "requests",
                    backgroundColor: () => series.color(.45),
                    borderColor: () => series.color(1)
                }))
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    x: {stacked: true},
                    y: {stacked: true, beginAtZero: true, ticks: {precision: 0}}
                },
                plugins: {
                    tooltip: {
                        callbacks: {
                            title: items => items.length > 0 ? items[0].chart.data.hours?.[items[0].dataIndex] ?? items[0].label : ""
                        }
                    }
                }
            }
        });
        if (CasActuatorEndpoints.mcpSessions()) {
            PalantirMcpAccess.toolsChart = createPalantirChart("mcpToolsChart", PalantirMcpAccess.slowestToolsChart());
        }
        const read = () => Promise.all([PalantirMcpAccess.fetchRecords(), PalantirMcpAccess.countRecords(),
            PalantirMcpAccess.measureTools()]);
        PalantirMcpAccess.readAccess = PalantirPolling.every("MCP access", read,
            {tab: Tabs.MCP_SERVER, panel: "#mcpaccess-tab", status: "#mcpaccess-tab", every: PalantirMcpAccess.ACCESS_REFRESH});
        $("#mcpAccessInterval, #mcpAccessOutcome").on("selectmenuchange change", () => PalantirMcpAccess.readAccess());
        $("#refreshMcpAccessButton").off("click").on("click", () => PalantirMcpAccess.readAccess());
    }

    /**
     * Read the audit records of the MCP endpoint within the chosen interval and of the chosen outcome, newest first.
     *
     * @returns {*} the request
     */
    static fetchRecords() {
        const outcome = PalantirMcpAccess.OUTCOMES[$("#mcpAccessOutcome").val()] ?? PalantirMcpAccess.OUTCOMES.all;
        const filters = {
            interval: $("#mcpAccessInterval").val() || "PT24H",
            count: PalantirMcpAccess.RECORD_LIMIT,
            actionPerformed: outcome.pattern
        };
        return $.ajax({
            url: `${CasActuatorEndpoints.auditLog()}?${$.param(filters)}`,
            type: "GET",
            headers: {"Content-Type": "application/x-www-form-urlencoded"}
        }).done(response => {
            const records = (typeof response === "string" ? JSON.parse(response) : response) ?? [];
            const tenant = PalantirMcp.tenant?.toLowerCase();
            const rows = (Array.isArray(records) ? records : [])
                .filter(record => new RegExp(PalantirMcpAccess.RECORDS).test(record?.actionPerformed ?? ""))
                .filter(record => !tenant || String(record?.clientInfo?.tenant ?? "").toLowerCase() === tenant)
                .map(PalantirMcpAccess.accessRow);
            replacePalantirTableRows(PalantirMcpAccess.accessTable, rows);
            $("#mcpAccessHint").text(`${rows.length} record${rows.length === 1 ? "" : "s"} of the MCP endpoint in the chosen `
                + `interval${tenant ? ` for tenant ${PalantirMcp.tenant}` : ""}`
                + `${rows.length >= PalantirMcpAccess.RECORD_LIMIT ? `; only the newest ${PalantirMcpAccess.RECORD_LIMIT} are shown` : ""}.`);
        }).fail(xhr => displayBanner(xhr));
    }

    /**
     * A table row for an audit record of the MCP endpoint. The audited resource names the operation, its arguments with
     * their secrets replaced, and the OAuth client of an access token.
     *
     * @param record the audit record
     * @returns {object} the row
     */
    static accessRow(record) {
        const resource = String(record.resourceOperatedUpon ?? record.auditableResource ?? "");
        const operation = resource.match(/^operation=(.*?), arguments=/)?.[1] ?? resource;
        const argumentsText = resource.match(/, arguments=(\{.*\})(?:, client=|$)/)?.[1] ?? "";
        const client = resource.match(/, client=([^,]*)$/)?.[1] ?? "";
        const when = record.whenActionWasPerformed ?? "";
        const time = Date.parse(when);
        return {
            0: escapePalantirMarkup(palantirLocalTime(when) ?? ""),
            1: PalantirEntityLinks.user(record.principal, palantirCode(record.principal)),
            2: PalantirMcpAccess.renderAction(record.actionPerformed),
            3: `${palantirCode(operation)}${argumentsText && argumentsText !== "{}"
                ? `<code class="audit-resource-value">${escapePalantirMarkup(argumentsText)}</code>` : ""}`,
            4: client ? palantirCode(client) : "",
            5: palantirCode(record.clientInfo?.clientIpAddress ?? ""),
            time: Number.isFinite(time) ? time : 0
        };
    }

    static renderAction(action) {
        return palantirAuditAction(action);
    }

    /**
     * Count the requests of the MCP endpoint per hour and outcome for the chart, as the audit storage counts them across
     * the cluster. The chart stays hidden when the audit storage cannot count, or has counted nothing yet.
     *
     * @returns {*} the request
     */
    static countRecords() {
        if (!PalantirMcpAccess.chart) {
            return null;
        }
        const actions = PalantirMcpAccess.SERIES.flatMap(series => series.actions);
        return $.get(`${CasActuatorEndpoints.auditLog()}/summary`, {interval: $("#mcpAccessInterval").val() || "PT24H", actions: actions.join(",")})
            .done(response => {
                const chartArea = $("#mcpAccessChart").closest(".palantir-sign-ins-chart");
                if (!response?.supported) {
                    chartArea.addClass("hide");
                    $("#mcpAccessChartStatus").text("The audit storage of this server cannot count requests per hour. "
                        + "Audit records kept in a database, MongoDB, Redis, DynamoDB or a REST service can be counted.");
                    return;
                }
                const first = palantirAuditHour(response.query.from);
                const hours = Array.from({length: Math.max(0, Math.round((palantirAuditHour(response.query.to) - first) / PalantirMcpAccess.HOUR))},
                    (value, index) => first + index * PalantirMcpAccess.HOUR);
                const series = PalantirMcpAccess.SERIES.map(() => hours.map(() => 0));
                (response.counts ?? []).forEach(count => {
                    const index = Math.round((palantirAuditHour(count.hour) - first) / PalantirMcpAccess.HOUR);
                    const position = PalantirMcpAccess.SERIES.findIndex(entry => entry.actions.includes(count.action));
                    if (position >= 0 && index >= 0 && index < hours.length) {
                        series[position][index] += Number(count.count) || 0;
                    }
                });
                const total = series.flat().reduce((sum, value) => sum + value, 0);
                chartArea.toggleClass("hide", total === 0);
                $("#mcpAccessChartStatus").text(total === 0 ? ""
                    : `${total.toLocaleString()} request${total === 1 ? "" : "s"} · counted at `
                    + `${new Date(palantirGeneratedTime(response.generated)).toLocaleTimeString()}`);
                PalantirMcpAccess.chart.data.labels = hours.map(palantirClockTime);
                PalantirMcpAccess.chart.data.hours = hours.map(palantirHourLabel);
                series.forEach((values, position) => PalantirMcpAccess.chart.data.datasets[position].data = values);
                PalantirMcpAccess.chart.update();
            })
            .fail(() => $("#mcpAccessChartStatus").text("Requests could not be counted just now."));
    }

    /**
     * The Slowest Tools chart: the average and the longest recent time of the slowest tools, resources and prompts of
     * this node, one bar each.
     *
     * @returns {object} the chart configuration
     */
    static slowestToolsChart() {
        return {
            type: "bar",
            data: {
                labels: [],
                datasets: [
                    {label: "Average", data: [], backgroundColor: () => palantirChartColor(1, .45), borderColor: () => palantirChartColor(1)},
                    {label: "Longest Recently", data: [], backgroundColor: () => palantirChartColor(3, .45), borderColor: () => palantirChartColor(3)}
                ]
            },
            options: {
                indexAxis: "y",
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    x: {beginAtZero: true, ticks: {callback: value => `${Number(value).toLocaleString()} ms`}},
                    y: {grid: {display: false}}
                },
                plugins: {
                    title: {display: true, text: "Slowest Tools"},
                    tooltip: {
                        callbacks: {
                            footer: items => {
                                const call = items[0]?.chart.data.calls?.[items[0].dataIndex];
                                return call
                                    ? `${Number(call.calls).toLocaleString()} calls · ${Number(call.failures).toLocaleString()} not succeeded`
                                    : "";
                            },
                            label: context => `${context.dataset.label}: ${Number(context.parsed.x).toLocaleString(undefined, {maximumFractionDigits: 1})} ms`
                        }
                    }
                }
            }
        };
    }

    /**
     * Read the MCP calls this node measured for the Slowest Tools chart: the slowest on average first. The chart stays
     * hidden while nothing was measured, or when CAS keeps no metrics.
     *
     * @returns {*} the request
     */
    static measureTools() {
        if (!PalantirMcpAccess.toolsChart) {
            return null;
        }
        return $.get(`${CasActuatorEndpoints.mcpSessions()}/calls`)
            .done(calls => {
                const slowest = (Array.isArray(calls) ? calls : []).slice(0, PalantirMcpAccess.SLOWEST_TOOLS);
                $("#mcpToolsChart").closest(".palantir-sign-ins-chart").toggleClass("hide", slowest.length === 0);
                $("#mcpToolsChartStatus").text(slowest.length === 0 ? ""
                    : `Slowest ${slowest.length} of ${calls.length} on this node by average, since CAS started`);
                PalantirMcpAccess.toolsChart.data.labels = slowest.map(call => call.kind === "tool" ? call.name : `${call.name} (${call.kind})`);
                PalantirMcpAccess.toolsChart.data.calls = slowest;
                PalantirMcpAccess.toolsChart.data.datasets[0].data = slowest.map(call => call.meanMillis);
                PalantirMcpAccess.toolsChart.data.datasets[1].data = slowest.map(call => call.maxMillis);
                PalantirMcpAccess.toolsChart.update();
            })
            .fail(() => $("#mcpToolsChartStatus").text("The MCP calls could not be measured just now."));
    }

    static initializeSessions() {
        PalantirMcpAccess.sessionsTable = palantirDataTable($("#mcpSessionsTable"), {
            order: [[5, "desc"]],
            columnDefs: [
                {width: "16%", targets: 0},
                {width: "16%", targets: 1},
                {width: "14%", targets: 2},
                {width: "12%", targets: 3},
                {width: "14%", targets: [4, 5, 6], render: (data, type, row, meta) => type === "sort" || type === "type"
                    ? row.times[meta.col - 4] : data}
            ]
        });
        initializeDataTableContextMenu({
            table: PalantirMcpAccess.sessionsTable,
            selector: "#mcpSessionsTable tbody tr",
            items: {
                end: {name: "End Session", write: "mcpSessions", icon: contextMenuIcon("mdi-link-variant-off")},
                copy: {name: "Copy Reference", icon: contextMenuIcon("mdi-content-copy")}
            },
            callback: (key, context) => {
                if (key === "end") {
                    PalantirMcpAccess.endSession(context);
                } else if (key === "copy") {
                    copyToClipboard(context.rowData.reference);
                }
            }
        });
        PalantirMcpAccess.readSessions = PalantirPolling.every("MCP sessions", PalantirMcpAccess.fetchSessions,
            {tab: Tabs.MCP_SERVER, panel: "#mcpsessions-tab", status: "#mcpsessions-tab"});
        $("#refreshMcpSessionsButton").off("click").on("click", () => PalantirMcpAccess.readSessions());
    }

    static fetchSessions() {
        return $.ajax({url: CasActuatorEndpoints.mcpSessions(), type: "GET", headers: PalantirMcp.tenantHeaders()})
            .done(sessions => {
                const rows = (sessions ?? []).map(session => ({
                    0: palantirCode(session.reference),
                    1: PalantirEntityLinks.user(session.user, palantirCode(session.user)),
                    2: session.client ? palantirCode(session.client) : "",
                    3: session.tenant ? palantirCode(session.tenant) : "",
                    4: palantirTimeMarkup(session.started),
                    5: palantirTimeMarkup(session.lastUsed),
                    6: session.expires ? palantirTimeMarkup(session.expires) : "When the client ends it",
                    times: [session.started, session.lastUsed, session.expires].map(value => Date.parse(value ?? "") || 0),
                    reference: session.reference,
                    user: session.user
                }));
                replacePalantirTableRows(PalantirMcpAccess.sessionsTable, rows);
                $("#mcpSessionsHint").text(`${rows.length} MCP session${rows.length === 1 ? "" : "s"} on all CAS nodes`
                    + `${PalantirMcp.tenant ? ` in tenant ${PalantirMcp.tenant}` : ""}. A session's requests are served by the node that started it.`);
            })
            .fail(xhr => displayBanner(xhr));
    }

    /**
     * End an MCP session after the operator confirms it; its client starts a new session with its next request.
     *
     * @param context the row of the session
     */
    static endSession(context) {
        const {reference, user} = context.rowData;
        PalantirDialogs.confirm({
            title: `End the MCP session of ${user}?`,
            text: "The MCP client of this session is refused its next request and has to start a new session."
        }).then(result => {
            if (!result.isConfirmed) {
                return;
            }
            $.ajax({
                url: `${CasActuatorEndpoints.mcpSessions()}/${encodeURIComponent(reference)}`,
                type: "DELETE",
                headers: PalantirMcp.tenantHeaders()
            }).done(() => {
                removePalantirRows(context.row);
                notyf.success(`Ended the MCP session of ${user}.`);
            }).fail(xhr => xhr.status === 404 ? PalantirMcpAccess.readSessions() : displayBanner(xhr));
        });
    }
}
