/**
 * Start the System page: build its tables, follow its tabs, show the panel shown last, read what the status panel
 * shows and keep it current, and offer to shut the server down or restart it.
 */
async function initializeSystemOperations() {
    PalantirSystemInfo.initialize();
    PalantirLiveMemory.initialize();
    PalantirHttpActivity.initialize();
    PalantirHeapDump.initialize();
    if (!CasActuatorEndpoints.casModules()) {
        setSystemJqueryTabAvailable("#casmodulestab", "#casmodules-tab", false);
    }
    initializeSystemTabs();
    await showRememberedSystemTab();

    const refreshSystem = PalantirPolling.every("system", () => PalantirSystemCharts.due(),
        {tab: Tabs.SYSTEM, status: "#systemstatus-tab, #httprequests-tab", focus: true});
    if ($("#systeminfo-tab").is(":visible")) {
        await PalantirSystemInfo.refreshActiveSystemInfoTab();
    }
    await PalantirHeapDump.configureHeapDumpAnalysis();
    PalantirMetrics.initialize();
    await PalantirPolling.counts(refreshSystem, palantirAllRead([
        PalantirSystemCharts.configureSystemData(),
        PalantirSystemCharts.configureStatistics(),
        PalantirSystemCharts.configureSignIns(),
        PalantirSystemCharts.configureSlowestEndpoints(),
        PalantirSystemCharts.configureMultifactorProviders(),
        PalantirSystemCharts.configureHealthChart(),
        PalantirSystemInfo.configureSystemInfo()
    ]));
    initializeServerLifecycleButtons();
}

/**
 * Load what a panel of the System page shows when it is shown.
 */
function initializeSystemTabs() {
    dashboardTabBar().listen("MDCTabBar:activated", event => {
        if (event.detail.index === Tabs.SYSTEM.index) {
            PalantirSystemInfo.configureSystemInfo();
        }
    });
    $("#system-tabs").on("tabsactivate", (event, ui) => {
        const panel = ui.newPanel.attr("id");
        if (panel === "casstartup-tab") {
            PalantirStartupTimeline.show();
        } else if (panel === "httptraces-tab") {
            PalantirHttpActivity.configureHttpTraces();
        } else if (panel === "httprequestmappings-tab") {
            PalantirHttpActivity.loadHttpRequestMappings();
        } else if (panel === "systemstatus-tab") {
            PalantirLiveMemory.configureLiveMemory();
        } else if (panel === "systeminfo-tab") {
            PalantirSystemInfo.refreshActiveSystemInfoTab();
        }
    });
    $("#system-info-tabs").on("tabsactivate", (event, ui) => {
        const panel = ui.newPanel.attr("id");
        if (panel === "casmodules-tab") {
            PalantirModules.load();
        } else if (panel === "casdependencies-tab") {
            PalantirSystemInfo.refreshDependencies();
        } else if (panel === "casvulnerabilities-tab") {
            PalantirSystemInfo.refreshVulnerabilities();
        }
    });
}

/**
 * Load what the panel of the System page shown last lists, since opening the page shows it again.
 *
 * @returns {Promise<void>} resolved once it is loaded
 */
async function showRememberedSystemTab() {
    let remembered = null;
    try {
        const stored = JSON.parse(localStorage.getItem("ActiveTabs") ?? "{}")?.["system-tabs"];
        const index = stored === undefined ? 0 : palantirInnerTabIndex($("#system-tabs"), stored);
        remembered = index >= 0 ? $("#system-tabs > ul > li").eq(index).attr("aria-controls") ?? null : null;
    } catch (error) {
        console.debug("The System page shown last is not known", error);
    }
    if (remembered === "casstartup-tab") {
        await PalantirStartupTimeline.show();
    } else if (remembered === "httptraces-tab") {
        await PalantirHttpActivity.configureHttpTraces();
    } else if (remembered === "httprequestmappings-tab") {
        await PalantirHttpActivity.loadHttpRequestMappings();
    } else if (remembered === "systeminfo-tab") {
        PalantirSystemInfo.refreshActiveSystemInfoTab();
    }
}

/**
 * Offer to shut the server down or restart it, once confirmed.
 */
function initializeServerLifecycleButtons() {
    $("button[name=shutdownServerButton]").off().on("click", () => {
        PalantirDialogs.confirm({
            title: "Are you sure you want to shut the server down?",
            text: "Once confirmed, the server will begin shutdown procedures. Note that this operation does not support clustered deployments."
        }).then(result => {
            if (result.isConfirmed) {
                $.ajax({
                    url: CasActuatorEndpoints.shutdown(),
                    type: "POST",
                    headers: {"Content-Type": "application/json"},
                    success: () => PalantirDialogs.info("Shutting Down", "CAS will shut down shortly. You may close this window."),
                    error: (xhr, status, error) => {
                        console.error("The server could not be shut down:", error);
                        displayBanner(xhr);
                    }
                });
            }
        });
    });
    $("button[name=restartServerButton]").off().on("click", () => {
        PalantirDialogs.confirm({
            title: "Are you sure you want to restart the server?",
            text: "Once confirmed, the server will begin restarting. Note that this operation does not support clustered deployments."
        }).then(result => {
            if (result.isConfirmed) {
                PalantirRestart.start();
            }
        });
    });
}

/**
 * The charts of the System page's status panel: audit events, health checks, ticket counts, the slowest endpoints,
 * multifactor providers, sign-ins per hour and memory. Each chart reads on its own, a read waits for the one before
 * it, and the counted charts refresh once a minute.
 */
class PalantirSystemCharts {
    static healthRequestPending = false;

    static statisticsRequestPending = false;

    static statisticsCounted = 0;

    static STATISTICS_REFRESH = 60000;

    static slowestRequestPending = false;

    static slowestMeasured = 0;

    static providersRequestPending = false;

    static providersCounted = 0;

    static signInsRequestPending = false;

    static signInsCounted = 0;

    static SIGN_IN_SERIES = ["AUTHENTICATION_SUCCESS", "AUTHENTICATION_FAILED", "THROTTLED_LOGIN_ATTEMPT", "AUTHENTICATION_EVENT_TRIGGERED"];

    static HOUR = 3600000;

    static METRIC_NAMES_REFRESH = 600000;

    static metricNames = null;

    static metricNamesRead = 0;

    static auditEventsRequestPending = false;

    static auditEventsCounted = 0;

    /**
     * Count the audit events per day and type for the Audit Events chart. The audit events endpoint answers every event
     * it keeps, so the chart is read once a minute, one read at a time, rather than at every refresh.
     *
     * @returns {Promise|null} the read, or null when there is nothing to read now
     */
    static configureAuditEventsChart() {
        if (!CasActuatorEndpoints.auditEvents() || PalantirSystemCharts.auditEventsRequestPending
            || Date.now() - PalantirSystemCharts.auditEventsCounted < PalantirSystemCharts.STATISTICS_REFRESH) {
            return null;
        }
        PalantirSystemCharts.auditEventsRequestPending = true;
        return $.get(CasActuatorEndpoints.auditEvents(), response => {
            PalantirSystemCharts.auditEventsCounted = Date.now();
            const results = response.events.reduce((accumulator, event) => {
                const timestamp = formatDateYearMonthDay(event.timestamp);
                const type = event.type;

                if (!accumulator[timestamp]) {
                    accumulator[timestamp] = {};
                }

                if (!accumulator[timestamp][type]) {
                    accumulator[timestamp][type] = 0;
                }
                accumulator[timestamp][type]++;
                return accumulator;
            }, {});

            const auditData = Object.entries(results)
                .sort(([firstTimestamp], [secondTimestamp]) => firstTimestamp.localeCompare(secondTimestamp))
                .map(([timestamp, eventCounts]) => ({timestamp, ...eventCounts}));
            const eventTypes = [...new Set(auditData.flatMap(entry => Object.keys(entry)))]
                .filter(type => type !== "timestamp" && type !== "AUTHORIZATION_FAILURE")
                .sort();

            if (!PalantirStatusCharts.auditEventsChart) {
                return;
            }
            PalantirStatusCharts.auditEventsChart.data.labels = auditData.map(d => d.timestamp);
            PalantirStatusCharts.auditEventsChart.data.datasets = eventTypes.map(type => ({
                borderWidth: 2,
                data: auditData.map(entry => entry[type] ?? 0),
                label: type
            }));
            PalantirStatusCharts.auditEventsChart.update();
        }).fail(xhr => {
            PalantirSystemCharts.auditEventsCounted = Date.now();
            console.error("The audit events could not be read for their chart", xhr);
            displayBanner(xhr);
        }).always(() => PalantirSystemCharts.auditEventsRequestPending = false);
    }

    /**
     * Read the health checks from the summary behind Palantir's home page, which runs each check on its own, waits a
     * bounded time for it, shows a check still running as slow, and keeps the answer for a while. The answer is
     * shaped like the health endpoint's, with a check still running reported as SLOW. Older servers without the
     * summary answer null, and the health endpoint is read instead.
     *
     * @returns {Promise<object|null>} the health, or null when the summary cannot be read
     */
    static async fetchHealthFromOverview() {
        try {
            const response = await fetch(`${retrieveDashboardUrl()}/overview?sections=health`, {credentials: "include", headers: {"Accept": "application/json"}});
            if (!response.ok) {
                return null;
            }
            const health = (await response.json()).sections?.health;
            if (!health || !Array.isArray(health.components)) {
                return null;
            }
            return {
                status: health.status,
                components: Object.fromEntries(health.components.map(component => [component.name,
                    {status: component.status, millis: component.millis}]))
            };
        } catch (error) {
            console.debug("The health checks are read from the health endpoint:", error);
            return null;
        }
    }

    static async configureHealthChart() {
        function updateHealthChart(response) {
            if (response.components !== undefined && PalantirStatusCharts.systemHealthChart) {
                const payload = {
                    labels: [],
                    data: [],
                    colors: [],
                    descriptions: []
                };
                const timed = Object.values(response.components).some(component => Number.isFinite(Number(component.millis)));
                Object.keys(response.components).forEach(key => {
                    const component = response.components[key];
                    payload.labels.push(camelcaseToTitleCase(key));
                    payload.data.push(timed ? Math.max(1, Number(component.millis) || 1) : 1);
                    payload.colors.push(palantirHealthColor(component.status));
                    payload.descriptions.push(palantirHealthDescription(component.status, component.millis));
                });
                PalantirStatusCharts.systemHealthChart.options.scales = palantirHealthScales(timed);
                PalantirStatusCharts.systemHealthChart.options.plugins.title.text = timed ? "System Health · time each check took" : "System Health";
                PalantirStatusCharts.systemHealthChart.data.labels = payload.labels;
                PalantirStatusCharts.systemHealthChart.data.datasets[0].data = payload.data;
                PalantirStatusCharts.systemHealthChart.data.datasets[0].backgroundColor = [...payload.colors];
                PalantirStatusCharts.systemHealthChart.data.datasets[0].borderColor = [...payload.colors];
                PalantirStatusCharts.systemHealthChart.options.plugins.legend.labels.generateLabels = (chart => {
                    const originalLabels = Chart.defaults.plugins.legend.labels.generateLabels(chart);
                    originalLabels.forEach(label => {
                        label.fillStyle = palantirHealthColor(response.status);
                        label.lineWidth = 0;
                    });
                    return originalLabels;
                });
                PalantirStatusCharts.systemHealthChart.options.plugins.tooltip = {
                    ...PalantirStatusCharts.systemHealthChart.options.plugins.tooltip,
                    callbacks: {label: context => payload.descriptions[context.dataIndex]}
                };
                PalantirStatusCharts.systemHealthChart.update();
            }
        }

        if (!CasActuatorEndpoints.health() || PalantirSystemCharts.healthRequestPending) {
            return;
        }
        PalantirSystemCharts.healthRequestPending = true;
        return PalantirSystemCharts.fetchHealthFromOverview().then(overview => {
            if (overview !== null) {
                updateHealthChart(overview);
                PalantirSystemCharts.healthRequestPending = false;
                return true;
            }
            return Promise.resolve($.ajax({
                url: CasActuatorEndpoints.health(),
                method: "GET",
                success: function (response) {
                    updateHealthChart(response);
                },
                error: function (xhr, textStatus, errorThrown) {
                    if (xhr.status === 503) {
                        const response = xhr.responseJSON;
                        updateHealthChart(response);
                    } else if (xhr.status === 0) {
                        console.warn("Health data is not available at the moment:", textStatus);
                    } else {
                        console.error("Error fetching health data:", errorThrown);
                        displayBanner(xhr);
                    }
                },
                complete: function () {
                    PalantirSystemCharts.healthRequestPending = false;
                }
            })).catch(xhr => {
                if (xhr?.status === 503) {
                    return true;
                }
                throw xhr;
            });
        });
    }

    /**
     * Read the ticket counts for the Ticket Registry chart: all tickets, then a bar for every kind of ticket the
     * registry holds, largest first, named the way CAS names it. Counting can take a moment in a registry that holds
     * many tickets, so the chart says so until the first answer, refreshes once a minute, and a refresh waits for the
     * one before it.
     */
    static async configureStatistics() {
        if (!CasActuatorEndpoints.statistics()) {
            $("#statisticsChartStatus").addClass("hide");
            return;
        }
        if (PalantirSystemCharts.statisticsRequestPending) {
            return null;
        }
        PalantirSystemCharts.statisticsRequestPending = true;
        return $.get(CasActuatorEndpoints.statistics(), response => {
            PalantirSystemCharts.statisticsCounted = Date.now();
            const total = Number(response.tickets);
            const types = (Array.isArray(response.ticketsByType) ? response.ticketsByType : [])
                .filter(type => Number(type.count) > 0);
            const unknown = !Number.isFinite(total) || total < 0;
            $("#statisticsChartStatus").text(unknown
                ? "This ticket registry could not count its tickets just now."
                : `Counted at ${new Date(response.counted ?? Date.now()).toLocaleTimeString()} · every minute`);
            if (PalantirStatusCharts.statisticsChart) {
                PalantirStatusCharts.statisticsChart.data.labels = ["All Tickets", ...types.map(type => type.name)];
                PalantirStatusCharts.statisticsChart.data.ticketTypes = ["All Tickets", ...types.map(type => `${type.name} (${type.prefix})`)];
                PalantirStatusCharts.statisticsChart.data.datasets[0].data = [unknown ? 0 : total, ...types.map(type => Number(type.count))];
                PalantirStatusCharts.statisticsChart.update();
            }
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            $("#statisticsChartStatus").text("The ticket counts could not be read just now; trying again in a minute.");
        }).always(() => PalantirSystemCharts.statisticsRequestPending = false);
    }

    /**
     * Read the slowest URLs for the Slowest Endpoints chart from the summary behind Palantir's home page, which the
     * server builds from the HTTP request timers it already keeps: one request, refreshed once a minute. The chart is
     * hidden on servers whose summary has no such section.
     */
    static async configureSlowestEndpoints() {
        if (!PalantirStatusCharts.slowestEndpointsChart || PalantirSystemCharts.slowestRequestPending) {
            return null;
        }
        PalantirSystemCharts.slowestRequestPending = true;
        return $.get(`${retrieveDashboardUrl()}/overview`, {sections: "endpoints"}, response => {
            PalantirSystemCharts.slowestMeasured = Date.now();
            const endpoints = response?.sections?.endpoints;
            if (!endpoints || endpoints.unavailable) {
                $("#slowestEndpointsChartCell").addClass("hide");
                return;
            }
            $("#slowestEndpointsChartCell").removeClass("hide");
            if (endpoints.pending) {
                $("#slowestEndpointsChartStatus").text("Measuring the slowest endpoints…");
                return;
            }
            const slowest = endpoints.slowest ?? [];
            $("#slowestEndpointsChartStatus").text(slowest.length === 0
                ? "No requests to measure yet, apart from Palantir's own, actuator endpoints and static files."
                : `Slowest ${slowest.length} of ${endpoints.measured} URLs by average, since CAS started · every minute`);
            PalantirStatusCharts.slowestEndpointsChart.data.labels = slowest.map(endpoint => endpoint.uri);
            PalantirStatusCharts.slowestEndpointsChart.data.endpoints = slowest;
            PalantirStatusCharts.slowestEndpointsChart.data.datasets[0].data = slowest.map(endpoint => endpoint.meanSeconds * 1000);
            PalantirStatusCharts.slowestEndpointsChart.data.datasets[1].data = slowest.map(endpoint => endpoint.maxSeconds * 1000);
            PalantirStatusCharts.slowestEndpointsChart.update();
        }).fail(() => {
            PalantirSystemCharts.slowestMeasured = Date.now();
            $("#slowestEndpointsChartStatus").text("The slowest endpoints could not be read just now; trying again in a minute.");
        }).always(() => PalantirSystemCharts.slowestRequestPending = false);
    }

    /**
     * Read multifactor authentication per provider over the last two hours, counted by the audit storage from the
     * provider each triggered event names, refreshed once a minute. An audit storage that cannot count hides the chart;
     * the sign-ins chart says why.
     */
    static async configureMultifactorProviders() {
        if (!CasActuatorEndpoints.auditLog() || !PalantirStatusCharts.multifactorProvidersChart) {
            $("#multifactorProvidersChartCell").addClass("hide");
            return;
        }
        if (PalantirSystemCharts.providersRequestPending) {
            return null;
        }
        PalantirSystemCharts.providersRequestPending = true;
        return $.get(`${CasActuatorEndpoints.auditLog()}/summary`, {
            interval: "PT2H",
            actions: "AUTHENTICATION_EVENT_TRIGGERED",
            groupBy: "target"
        }, response => {
            PalantirSystemCharts.providersCounted = Date.now();
            if (!response?.supported) {
                $("#multifactorProvidersChartCell").addClass("hide");
                return;
            }
            $("#multifactorProvidersChartCell").removeClass("hide");
            const counts = (response.counts ?? []).filter(count => count.target && count.action === "AUTHENTICATION_EVENT_TRIGGERED");
            const top = drawPalantirCountsByTarget(PalantirStatusCharts.multifactorProvidersChart, counts);
            $("#multifactorProvidersChartStatus").text(top.length === 0
                ? "No multifactor authentication in the last 2 hours."
                : `Top ${top.length} of ${top.measured} · every minute`);
        }).fail(() => {
            PalantirSystemCharts.providersCounted = Date.now();
            $("#multifactorProvidersChartStatus").text("This could not be counted just now; trying again in a minute.");
        }).always(() => PalantirSystemCharts.providersRequestPending = false);
    }

    /**
     * Read sign-ins per hour over the last two hours for the Sign-ins chart, as the audit storage counts them across the
     * cluster: succeeded, failed and throttled sign-ins stacked, and multifactor authentication triggered as a line.
     * Refreshed once a minute, which is as long as the server keeps a count. An audit storage that cannot count its
     * records says so in place of the chart.
     */
    static async configureSignIns() {
        if (!CasActuatorEndpoints.auditLog() || !PalantirStatusCharts.signInsChart) {
            $("#signInsChartCell").addClass("hide");
            return;
        }
        if (PalantirSystemCharts.signInsRequestPending) {
            return null;
        }
        PalantirSystemCharts.signInsRequestPending = true;
        return $.get(`${CasActuatorEndpoints.auditLog()}/summary`, {interval: "PT2H", actions: PalantirSystemCharts.SIGN_IN_SERIES.join(",")}, response => {
            PalantirSystemCharts.signInsCounted = Date.now();
            const chartArea = $("#signInsChart").closest(".palantir-sign-ins-chart");
            if (!response?.supported) {
                chartArea.addClass("hide");
                $("#signInsChartStatus").text("The audit storage of this server cannot count sign-ins per hour. "
                    + "Audit records kept in a database, MongoDB, Redis, DynamoDB or a REST service can be counted.");
                return;
            }
            chartArea.removeClass("hide");
            const first = palantirAuditHour(response.query.from);
            const hours = Array.from({length: Math.max(0, Math.round((palantirAuditHour(response.query.to) - first) / PalantirSystemCharts.HOUR))},
                (value, index) => first + index * PalantirSystemCharts.HOUR);
            const series = PalantirSystemCharts.SIGN_IN_SERIES.map(() => hours.map(() => 0));
            (response.counts ?? []).forEach(count => {
                const index = Math.round((palantirAuditHour(count.hour) - first) / PalantirSystemCharts.HOUR);
                const position = PalantirSystemCharts.SIGN_IN_SERIES.indexOf(count.action);
                if (position >= 0 && index >= 0 && index < hours.length) {
                    series[position][index] += Number(count.count) || 0;
                }
            });
            const signIns = series.slice(0, 3).flat().reduce((total, value) => total + value, 0);
            $("#signInsChartStatus").text(`${signIns.toLocaleString()} sign-ins · counted at `
                + `${new Date(palantirGeneratedTime(response.generated)).toLocaleTimeString()} · every minute`);
            PalantirStatusCharts.signInsChart.data.labels = hours.map(palantirClockTime);
            PalantirStatusCharts.signInsChart.data.hours = hours.map(palantirHourLabel);
            series.forEach((values, position) => PalantirStatusCharts.signInsChart.data.datasets[position].data = values);
            PalantirStatusCharts.signInsChart.update();
        }).fail(() => {
            $("#signInsChartStatus").text("Sign-ins could not be counted just now; trying again in a minute.");
        }).always(() => PalantirSystemCharts.signInsRequestPending = false);
    }

    /**
     * The names of the metrics this server keeps. They hardly change while it runs, so they are read once and again
     * only every ten minutes; a failed read is tried again at the next refresh.
     *
     * @returns {Promise<Set<string>>} the metric names
     */
    static async fetchAvailableMetricNames() {
        if (!CasActuatorEndpoints.metrics()) {
            return new Set();
        }
        if (PalantirSystemCharts.metricNames !== null
            && Date.now() - PalantirSystemCharts.metricNamesRead < PalantirSystemCharts.METRIC_NAMES_REFRESH) {
            return PalantirSystemCharts.metricNames;
        }
        return new Promise(resolve => {
            $.get(CasActuatorEndpoints.metrics(), response => {
                PalantirSystemCharts.metricNames = new Set(response.names ?? []);
                PalantirSystemCharts.metricNamesRead = Date.now();
                resolve(PalantirSystemCharts.metricNames);
            }).fail((xhr, status, error) => {
                console.debug("Unable to fetch metric names", error);
                resolve(new Set());
            });
        });
    }

    static async configureSystemData() {
        await PalantirSystemInfo.fetchSystemData(response => {

            const maximum = convertMemoryToGB(response.systemInfo["JVM Maximum Memory"]);
            const free = convertMemoryToGB(response.systemInfo["JVM Free Memory"]);
            const total = convertMemoryToGB(response.systemInfo["JVM Total Memory"]);

            const used = Math.max(0, total - free);
            $("#memoryChartStatus").text(Number.isFinite(maximum) && maximum > 0
                ? `${used.toFixed(1)} GB in use of ${maximum.toFixed(1)} GB · ${Math.round(used / maximum * 100)}%`
                : `${used.toFixed(1)} GB in use`);
            if (!PalantirStatusCharts.memoryChart) {
                return;
            }
            PalantirStatusCharts.memoryChart.data.datasets[0].data = [used, total, maximum];
            PalantirStatusCharts.memoryChart.update();
        });

        const availableMetrics = await PalantirSystemCharts.fetchAvailableMetricNames();
        const reads = [];
        if (availableMetrics.has("http.server.requests")) {
            reads.push($.get(`${CasActuatorEndpoints.metrics()}/http.server.requests`, response => {
                let count = response.measurements[0].value;
                let totalTime = response.measurements[1].value.toFixed(2);
                let maxTime = response.measurements[2].value.toFixed(2);
                $("#httpRequestsCount").text(count);
                $("#httpRequestsTotalTime").text(`${totalTime}s`);
                $("#httpRequestsMaxTime").text(`${maxTime}s`);
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            }));
        }
        if (availableMetrics.has("http.server.requests.active")) {
            reads.push($.get(`${CasActuatorEndpoints.metrics()}/http.server.requests.active`, response => {
                let active = response.measurements[0].value;
                let duration = response.measurements[1].value.toFixed(2);
                $("#httpRequestsActive").text(active);
                $("#httpRequestsDuration").text(`${duration}s`);
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            }));
        }
        await PalantirLiveMemory.configureLiveMemory();
        await PalantirHttpActivity.configureHttpRequestResponses();
        const auditEvents = PalantirSystemCharts.configureAuditEventsChart();
        if (auditEvents !== null) {
            reads.push(auditEvents);
        }
        return palantirAllRead(reads);
    }

    /**
     * Read what the shown panels chart and what is due: memory and requests at every poll, health at every poll of the
     * status panel, and the counted charts once a minute.
     *
     * @returns {Promise|null} the reads, or null when nothing is shown
     */
    static due() {
        const work = [];
        if (isPalantirPollingContextActive(Tabs.SYSTEM, "#systemstatus-tab, #httprequests-tab")) {
            work.push(PalantirSystemCharts.configureSystemData());
        }
        if (isPalantirPollingContextActive(Tabs.SYSTEM, "#systemstatus-tab")) {
            const stale = counted => Date.now() - counted >= PalantirSystemCharts.STATISTICS_REFRESH;
            work.push(PalantirSystemCharts.configureHealthChart());
            if (stale(PalantirSystemCharts.statisticsCounted)) {
                work.push(PalantirSystemCharts.configureStatistics());
            }
            if (stale(PalantirSystemCharts.signInsCounted)) {
                work.push(PalantirSystemCharts.configureSignIns());
            }
            if (stale(PalantirSystemCharts.slowestMeasured)) {
                work.push(PalantirSystemCharts.configureSlowestEndpoints());
            }
            if (stale(PalantirSystemCharts.providersCounted)) {
                work.push(PalantirSystemCharts.configureMultifactorProviders());
            }
        }
        return work.length > 0 ? palantirAllRead(work) : null;
    }
}

/**
 * Restart CAS and follow it going down and coming back, with the time it takes, so the operator knows when Palantir
 * can be used again. Palantir's own polls wait meanwhile, since every read would fail. CAS counts as down while its
 * requests fail or a proxy in front of it answers that it is unavailable, and as up once it answers anything else. A
 * restart CAS finishes between two looks is recognized by the start time of its application context, which the
 * overview gives and which changes with every restart, or else after a while; one that takes longer than usual is
 * reported too.
 */
class PalantirRestart {
    static POLL = 1000;

    static TIMEOUT = 3000;

    static QUICK = 90000;

    static PATIENCE = 300000;

    static running = false;

    /**
     * Ask CAS to restart.
     *
     * @returns {Promise<*>} null once CAS accepted, or the failed request
     */
    static request() {
        return new Promise(resolve => $.ajax({
            url: CasActuatorEndpoints.restart(),
            type: "POST",
            headers: {"Content-Type": "application/json"}
        }).done(() => resolve(null)).fail(xhr => resolve(xhr.status === 0 ? null : xhr)));
    }

    /**
     * Look whether CAS answers, and when its application context started, when the session still lets Palantir read it.
     *
     * @returns {Promise<{state: string, started: string|null}>} up or down, and the start time, if read
     */
    static async probe() {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), PalantirRestart.TIMEOUT);
        try {
            const response = await fetch(`${retrieveDashboardUrl()}/overview?sections=server`, {
                credentials: "include",
                redirect: "manual",
                cache: "no-store",
                headers: {"Accept": "application/json"},
                signal: controller.signal
            });
            if ([502, 503, 504].includes(response.status)) {
                return {state: "down", started: null};
            }
            const overview = response.ok ? await response.json().catch(() => null) : null;
            return {state: "up", started: overview?.sections?.server?.contextStarted ?? null};
        } catch (error) {
            return {state: "down", started: null};
        } finally {
            clearTimeout(timer);
        }
    }

    /**
     * Restart CAS and follow it until it is back.
     *
     * @returns {Promise<boolean>} true once CAS is back, false when it did not accept the restart
     */
    static async start() {
        if (PalantirRestart.running) {
            return false;
        }
        PalantirRestart.running = true;
        PalantirPolling.suspended = true;
        const started = Date.now();
        PalantirProgress.open("Restarting CAS", "Asking CAS to restart…");
        const before = (await PalantirRestart.probe()).started;
        const refused = await PalantirRestart.request();
        if (refused) {
            PalantirProgress.close();
            PalantirRestart.done();
            displayBanner(refused);
            return false;
        }
        PalantirProgress.update("Waiting for CAS to stop…");
        let stopped = false;
        let patient = true;
        for (;;) {
            await new Promise(resolve => setTimeout(resolve, PalantirRestart.POLL));
            const {state, started: now} = await PalantirRestart.probe();
            const elapsed = Date.now() - started;
            const replaced = before !== null && now !== null && now !== before;
            if (state === "down" && !stopped) {
                stopped = true;
                PalantirProgress.update("CAS has stopped; waiting for it to start again…");
            } else if (state === "up" && (stopped || replaced || elapsed >= PalantirRestart.QUICK)) {
                await PalantirRestart.finish(started, stopped || replaced);
                return true;
            }
            if (patient && stopped && elapsed >= PalantirRestart.PATIENCE) {
                patient = false;
                PalantirProgress.update("CAS is taking longer than usual to start; its logs may say why. Reload this page to stop waiting.");
            }
        }
    }

    /**
     * Say that CAS is back and how long it took, and offer to reload Palantir.
     *
     * @param started when the restart was asked for
     * @param stopped whether CAS was seen down, or seen started again
     */
    static async finish(started, stopped) {
        PalantirProgress.close();
        const took = PalantirRestart.duration(Date.now() - started);
        const result = await PalantirDialogs.confirm({
            icon: stopped ? "success" : "info",
            title: "CAS Is Back",
            text: stopped
                ? `CAS restarted in ${took}. Reload Palantir to see it as it is now; you may have to sign in again.`
                : `CAS answered every time within ${took}; it may have restarted too quickly to notice. Reload Palantir to be sure you see it as it is now.`,
            showCancelButton: true,
            confirmButtonText: "Reload",
            cancelButtonText: "Stay"
        });
        PalantirRestart.done();
        if (result.isConfirmed) {
            PalantirRestart.reload();
        }
    }

    static done() {
        PalantirRestart.running = false;
        PalantirPolling.suspended = false;
        PalantirPolling.beat(true);
    }

    static reload() {
        location.reload();
    }

    /**
     * Write a duration the way people read it.
     *
     * @param milliseconds the duration
     * @returns {string} the duration, such as 45 seconds or 1 minute 5 seconds
     */
    static duration(milliseconds) {
        const seconds = Math.max(1, Math.round(milliseconds / 1000));
        const minutes = Math.floor(seconds / 60);
        const parts = [];
        if (minutes > 0) {
            parts.push(`${minutes} ${minutes === 1 ? "minute" : "minutes"}`);
        }
        if (seconds % 60 > 0) {
            parts.push(`${seconds % 60} ${seconds % 60 === 1 ? "second" : "seconds"}`);
        }
        return parts.join(" ");
    }
}
