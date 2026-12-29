/* The charts of the System page: status, HTTP requests and the Prometheus metrics. */

// Prometheus charts - dynamic storage
const prometheusCharts = {};

/**
 * The Prometheus metrics of the System page: the metrics offered, the endpoint, the refresh timer and the state of
 * their initialization.
 */
class PalantirPrometheus {
    static availableMetrics = [];

    static endpointUrl = null;

    static refreshTimer = null;

    static initialization = null;

    static initialized = false;
}

/**
 * Charts owned by the System tab: built empty here, filled by the System page as it reads CAS. Each status chart opens
 * larger in a dialog when clicked.
 */
async function initializeSystemCharts() {
    PalantirStatusCharts.memoryChart = createPalantirChart("memoryChart", PalantirStatusCharts.memory());
    PalantirStatusCharts.statisticsChart = createPalantirChart("statisticsChart", PalantirStatusCharts.statistics());
    PalantirStatusCharts.auditEventsChart = createPalantirChart("auditEventsChart", PalantirStatusCharts.counts("Audit Events"));
    PalantirStatusCharts.httpRequestResponsesChart = createPalantirChart("httpRequestResponsesChart", PalantirStatusCharts.httpRequests("HTTP Requests/Responses (Date)"));
    PalantirStatusCharts.httpRequestsByUrlChart = createPalantirChart("httpRequestsByUrlChart", PalantirStatusCharts.httpRequests("HTTP Requests/Responses (URL)"));
    PalantirStatusCharts.systemHealthChart = createPalantirChart("systemHealthChart", PalantirStatusCharts.systemHealth());
    PalantirStatusCharts.signInsChart = createPalantirChart("signInsChart", PalantirStatusCharts.signIns());
    PalantirStatusCharts.multifactorProvidersChart = createPalantirCountsByTargetChart("multifactorProvidersChart", "Multifactor by Provider · last 2 hours", "Triggered");
    PalantirStatusCharts.slowestEndpointsChart = createPalantirChart("slowestEndpointsChart", PalantirStatusCharts.slowestEndpoints());
    const shown = (id, chart) => () => $(`#${id}`).is(":visible") ? chart() : null;
    [
        ["memoryChart", () => PalantirStatusCharts.memoryChart, "Memory"],
        ["statisticsChart", () => PalantirStatusCharts.statisticsChart, "Ticket Registry"],
        ["systemHealthChart", () => PalantirStatusCharts.systemHealthChart, "System Health"],
        ["multifactorProvidersChart", shown("multifactorProvidersChart", () => PalantirStatusCharts.multifactorProvidersChart), "Multifactor by Provider"],
        ["slowestEndpointsChart", shown("slowestEndpointsChart", () => PalantirStatusCharts.slowestEndpointsChart), "Slowest Endpoints"],
        ["signInsChart", shown("signInsChart", () => PalantirStatusCharts.signInsChart), "Sign-ins"],
        ["httpRequestResponsesChart", () => PalantirStatusCharts.httpRequestResponsesChart, "HTTP Requests/Responses (Date)"],
        ["httpRequestsByUrlChart", () => PalantirStatusCharts.httpRequestsByUrlChart, "HTTP Requests/Responses (URL)"],
        ["auditEventsChart", () => PalantirStatusCharts.auditEventsChart, "Audit Events"]
    ].forEach(([canvasId, chart, title]) => PalantirStatusCharts.clickable(canvasId, chart, title));
}

/**
 * The configurations of the System page's status charts, built fresh on every call because Chart.js takes ownership of
 * the object it is handed, and the dialog that shows one of them larger.
 */
class PalantirStatusCharts {
    static memoryChart = null;

    static statisticsChart = null;

    static systemHealthChart = null;

    static signInsChart = null;

    static slowestEndpointsChart = null;

    static multifactorProvidersChart = null;

    static httpRequestResponsesChart = null;

    static httpRequestsByUrlChart = null;

    static auditEventsChart = null;

    static fill(index, ...alpha) {
        return context => palantirChartColor(index(context), ...alpha);
    }

    static status(status) {
        return {backgroundColor: () => palantirStatusColor(status, .45), borderColor: () => palantirStatusColor(status)};
    }

    static paint(index) {
        return {backgroundColor: () => palantirChartColor(index, .45), borderColor: () => palantirChartColor(index)};
    }

    static memory() {
        const index = context => [0, 1, 5][context.dataIndex] ?? context.dataIndex;
        return {
            type: "bar",
            data: {
                labels: ["Used", "Allocated", "Maximum"],
                datasets: [{
                    label: "Heap Memory",
                    data: [0, 0, 0],
                    backgroundColor: PalantirStatusCharts.fill(index, .45),
                    borderColor: PalantirStatusCharts.fill(index),
                    borderWidth: 2,
                    borderRadius: 4
                }]
            },
            options: {
                indexAxis: "y",
                scales: {
                    x: {beginAtZero: true, ticks: {callback: value => `${Number(value).toLocaleString()} GB`}},
                    y: {grid: {display: false}}
                },
                plugins: {
                    tooltip: {callbacks: {label: context => `${Number(context.parsed.x).toFixed(2)} GB`}}
                }
            }
        };
    }

    static statistics() {
        const index = context => context.dataIndex;
        return {
            type: "bar",
            data: {
                labels: ["All Tickets"],
                datasets: [{
                    label: "Ticket Registry",
                    data: [0],
                    backgroundColor: PalantirStatusCharts.fill(index, .45),
                    borderColor: PalantirStatusCharts.fill(index),
                    borderWidth: 2,
                    borderRadius: 4
                }]
            },
            options: {
                indexAxis: "y",
                scales: {
                    x: {beginAtZero: true, ticks: {precision: 0}},
                    y: {grid: {display: false}}
                },
                plugins: {
                    tooltip: {callbacks: {title: items => items[0]?.chart.data.ticketTypes?.[items[0].dataIndex] ?? items[0]?.label}}
                }
            }
        };
    }

    static countOptions(title) {
        return {
            scales: {
                x: {grid: {display: false}},
                y: {beginAtZero: true, ticks: {precision: 0}}
            },
            plugins: {
                title: {display: true, text: title}
            }
        };
    }

    static counts(title) {
        return {type: "bar", options: PalantirStatusCharts.countOptions(title)};
    }

    static httpRequests(title) {
        const empty = () => [{x: "N/A", y: 0}, {x: "N/A", y: 0}];
        return {
            type: "bar",
            data: {
                datasets: [
                    {data: empty(), label: "Success", ...PalantirStatusCharts.status("UP")},
                    {data: empty(), label: "Failure", ...PalantirStatusCharts.status("DOWN")}
                ]
            },
            options: PalantirStatusCharts.countOptions(title)
        };
    }

    static systemHealth() {
        return {
            type: "bar",
            data: {
                datasets: [{label: "System Health", borderWidth: 2, borderRadius: 4}]
            },
            options: {
                indexAxis: "y",
                scales: palantirHealthScales(false),
                plugins: {
                    legend: {display: false},
                    title: {display: true, text: "System Health · Time Each Check Took"}
                }
            }
        };
    }

    static signIns() {
        const stacked = (label, status) => ({label, data: [], stack: "sign-ins", ...PalantirStatusCharts.status(status)});
        return {
            type: "bar",
            data: {
                labels: [],
                datasets: [
                    stacked("Succeeded", "UP"),
                    stacked("Failed", "DOWN"),
                    stacked("Throttled", "WARN"),
                    {
                        type: "line",
                        label: "Multifactor Triggered",
                        data: [],
                        stack: "multifactor",
                        order: -1,
                        tension: .3,
                        pointRadius: 0,
                        pointHoverRadius: 4,
                        backgroundColor: () => palantirChartColor(2, .15),
                        borderColor: () => palantirChartColor(2)
                    }
                ]
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                interaction: {mode: "index", intersect: false},
                scales: {
                    x: {stacked: true, grid: {display: false}, ticks: {maxRotation: 0, autoSkip: true}},
                    y: {stacked: true, beginAtZero: true, ticks: {precision: 0}}
                },
                plugins: {
                    title: {display: true, text: "Sign-Ins · Last 2 Hours"},
                    legend: {labels: {sort: (first, second) => first.datasetIndex - second.datasetIndex}},
                    tooltip: {callbacks: {title: items => items[0]?.chart.data.hours?.[items[0].dataIndex] ?? items[0]?.label}}
                }
            }
        };
    }

    static slowestEndpoints() {
        return {
            type: "bar",
            data: {
                labels: [],
                datasets: [
                    {label: "Average", data: [], ...PalantirStatusCharts.paint(1)},
                    {label: "Longest Recently", data: [], ...PalantirStatusCharts.paint(3)}
                ]
            },
            options: {
                indexAxis: "y",
                responsive: true,
                maintainAspectRatio: false,
                scales: {
                    x: {beginAtZero: true, ticks: {callback: value => `${Number(value).toLocaleString()} ms`}},
                    y: {
                        grid: {display: false},
                        ticks: {
                            callback(value) {
                                const label = String(this.getLabelForValue(value));
                                return label.length > 40 ? `${label.slice(0, 39)}…` : label;
                            }
                        }
                    }
                },
                plugins: {
                    title: {display: true, text: "Slowest Endpoints"},
                    tooltip: {
                        callbacks: {
                            footer: items => {
                                const endpoint = items[0]?.chart.data.endpoints?.[items[0].dataIndex];
                                return endpoint
                                    ? `${Number(endpoint.count).toLocaleString()} requests · ${Number(endpoint.errors).toLocaleString()} server errors`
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
     * Let the grid cell of a chart open it larger in a dialog, by click or by Enter and Space.
     *
     * @param canvasId the chart's canvas
     * @param chart answers the chart, or nothing while it is not shown
     * @param title the dialog's title
     */
    static clickable(canvasId, chart, title) {
        const cell = document.getElementById(canvasId)?.closest(".mdc-layout-grid__cell");
        if (!cell) {
            return;
        }
        cell.classList.add("system-status-chart-cell");
        cell.setAttribute("role", "button");
        cell.setAttribute("tabindex", "0");
        cell.setAttribute("aria-label", `Open ${title} chart`);
        const open = () => PalantirStatusCharts.openDialog(chart(), title);
        cell.addEventListener("click", open);
        cell.addEventListener("keydown", event => {
            if (event.key === "Enter" || event.key === " ") {
                event.preventDefault();
                open();
            }
        });
    }

    /**
     * Show a copy of a chart in a large dialog, kept in step with the chart while it is open.
     *
     * @param chart the chart
     * @param title the dialog's title
     */
    static openDialog(chart, title) {
        if (!chart) {
            return;
        }
        $("#systemStatusChartDialog").remove();
        $("body").append(palantirHtml`
            <div id="systemStatusChartDialog" class="system-status-chart-dialog" title="${title}">
                <canvas id="systemStatusChartDialogCanvas"></canvas>
            </div>`);
        $("#systemStatusChartDialog").dialog({
            modal: true,
            width: Math.min($(window).width() * 0.9, 1400),
            height: Math.min($(window).height() * 0.85, 820),
            resizable: true,
            close: function () {
                if (window.systemStatusDialogChart) {
                    unfollowPalantirChart(chart, window.systemStatusDialogChart);
                    window.systemStatusDialogChart.destroy();
                    window.systemStatusDialogChart = null;
                }
                $(this).dialog("destroy").remove();
            },
            open: () => {
                const canvas = document.getElementById("systemStatusChartDialogCanvas");
                if (!canvas) {
                    return;
                }
                window.systemStatusDialogChart = new Chart(canvas.getContext("2d"), {
                    type: chart.config.type,
                    data: cloneChartValue(chart.data),
                    options: PalantirStatusCharts.dialogOptions(chart, title),
                    plugins: chart.config.plugins ?? []
                });
                followPalantirChart(chart, window.systemStatusDialogChart);
            }
        });
    }

    static dialogOptions(chart, title) {
        const options = cloneChartValue(chart.config.options ?? chart.options ?? {});
        options.responsive = true;
        options.maintainAspectRatio = false;
        options.plugins = options.plugins ?? {};
        options.plugins.title = {
            ...(options.plugins.title ?? {}),
            display: true,
            text: options.plugins.title?.text || title,
            font: {size: 18}
        };
        return options;
    }
}

async function initializePrometheusCharts() {
    PalantirPrometheus.endpointUrl = CasActuatorEndpoints.prometheus();

    if (!PalantirPrometheus.endpointUrl) {
        return;
    }
    startPrometheusRefresh();
    await PalantirPrometheus.refreshTimer();
}

async function initializePrometheusChartData() {
    if (PalantirPrometheus.initialized) {
        return;
    }
    if (PalantirPrometheus.initialization) {
        return PalantirPrometheus.initialization;
    }

    PalantirPrometheus.initialization = (async () => {
        try {
            const response = await fetch(PalantirPrometheus.endpointUrl);
            if (!response.ok) {
                displayBanner(response);
                return;
            }
            const metricsText = await response.text();
            const parsedMetrics = parsePrometheusMetrics(metricsText);
            PalantirPrometheus.availableMetrics = Object.keys(parsedMetrics).sort();

            for (const metricName of PalantirPrometheus.availableMetrics) {
                createPrometheusChart(metricName, parsedMetrics[metricName]);
            }
            PalantirPrometheus.initialized = true;
        } catch (error) {
            displayBanner(error);
        }
    })();
    try {
        await PalantirPrometheus.initialization;
    } finally {
        PalantirPrometheus.initialization = null;
    }
}

function startPrometheusRefresh() {
    PalantirPrometheus.refreshTimer ??= PalantirPolling.every("Prometheus charts", refreshPrometheusCharts,
        {tab: Tabs.SYSTEM, panel: "#prometheusmetrics-tab", status: "#prometheusmetrics-tab"});
}

async function refreshPrometheusCharts() {
    if (!isPalantirPollingContextActive(Tabs.SYSTEM, "#prometheusmetrics-tab")) {
        return null;
    }
    if (!PalantirPrometheus.initialized) {
        await initializePrometheusChartData();
        return PalantirPrometheus.initialized;
    }
    return fetchAndUpdateAllCharts();
}

async function fetchAndUpdateAllCharts() {
    if (!isPalantirPollingContextActive(Tabs.SYSTEM, "#prometheusmetrics-tab")
        || Object.keys(prometheusCharts).length === 0) {
        return null;
    }

    try {
        const response = await fetch(PalantirPrometheus.endpointUrl);
        if (!response.ok) {
            console.error(`Prometheus metrics could not be read: ${response.status}`);
            return false;
        }

        const metricsText = await response.text();
        const parsedMetrics = parsePrometheusMetrics(metricsText);

        for (const metricName of Object.keys(prometheusCharts)) {
            updatePrometheusChart(metricName, parsedMetrics[metricName]);
        }
    } catch (error) {
        console.error(error);
        return false;
    }
    await updateNavigationSidebar();
    return true;
}

function parsePrometheusMetrics(text) {
    const metrics = {};
    const lines = text.split("\n");

    for (const line of lines) {
        if (line.startsWith("#") || line.trim() === "") {
            continue;
        }

        // Parse: metric_name{labels} value
        const match = line.match(/^([a-zA-Z_:][a-zA-Z0-9_:]*)(\{[^}]*\})?\s+([0-9.eE+-]+|NaN|Inf|-Inf)$/);
        if (match) {
            const metricName = match[1];
            const labels = match[2] || "";
            const value = parseFloat(match[3]);

            if (!metrics[metricName]) {
                metrics[metricName] = [];
            }
            metrics[metricName].push({ labels, value });
        }
    }

    return metrics;
}

function determinePrometheusChartType(metricName) {
    const name = metricName.toLowerCase();
    if (name.endsWith("_count") || name.endsWith("_total") || name.endsWith("_sum") || name.endsWith("_max")) {
        return "bar";
    }
    return "line";
}

function createPrometheusChart(metricName, metricData) {
    const chartsRow = document.getElementById("prometheusChartsRow");
    if (!chartsRow || !metricData || metricData.length === 0) return;

    const chartId = `prometheusChart_${metricName.replace(/[^a-zA-Z0-9]/g, "_")}`;

    const chartCell = document.createElement("div");
    chartCell.className = "mdc-layout-grid__cell mdc-layout-grid__cell--span-4";
    chartCell.id = `${chartId}_container`;
    chartCell.style.cursor = "pointer";
    chartCell.title = "Click to enlarge";

    const header = document.createElement("div");
    header.className = "mb-1";
    header.innerHTML = palantirHtml`<h6 class="mb-0 palantir-prometheus-chart-title" title="${metricName}">${metricName}</h6>`;

    const canvas = document.createElement("canvas");
    canvas.id = chartId;
    canvas.style.maxHeight = "150px";

    chartCell.appendChild(header);
    chartCell.appendChild(canvas);
    chartsRow.appendChild(chartCell);

    const labels = metricData.map(item => formatSeriesLabel(item.labels));
    const values = metricData.map(item => item.value);
    const colors = generateColors(metricData.length);

    const chartType = determinePrometheusChartType(metricName);
    const chartConfig = {
        labels: labels,
        values: values,
        colors: colors,
        metricName: metricName,
        chartType: chartType
    };

    const chart = new Chart(canvas.getContext("2d"), {
        type: chartType,
        data: {
            labels: labels,
            datasets: [{
                label: metricName,
                data: values,
                backgroundColor: metricData.map((item, index) => palantirChartColor(index, chartType === "line" ? .15 : .45)),
                borderColor: chartType === "line" ? colors[0] : colors,
                borderWidth: 2,
                fill: true,
                tension: 0.3,
                pointRadius: 2,
                pointHoverRadius: 4
            }]
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            animation: false,
            plugins: {
                legend: {
                    display: false
                },
                title: {
                    display: false
                }
            },
            scales: {
                x: {
                    display: metricData.length <= 5,
                    ticks: {
                        font: { size: 8 },
                        maxRotation: 45
                    }
                },
                y: {
                    beginAtZero: true,
                    ticks: {
                        font: { size: 9 }
                    }
                }
            }
        }
    });

    chartCell.addEventListener("click", () => {
        showMaximizedChart(chartConfig);
    });

    prometheusCharts[metricName] = chart;
}

function showMaximizedChart(chartConfig) {
    $("#prometheusChartDialog").remove();

    const dialogHtml = palantirHtml`
        <div id="prometheusChartDialog" title="${chartConfig.metricName}">
            <canvas id="prometheusChartDialogCanvas" class="palantir-prometheus-dialog-canvas"></canvas>
        </div>
    `;
    $("body").append(dialogHtml);

    $("#prometheusChartDialog").dialog({
        modal: true,
        width: Math.min($(window).width() * 0.85, 1200),
        height: Math.min($(window).height() * 0.8, 700),
        resizable: true,
        close: function() {
            if (window.prometheusDialogChart) {
                unfollowPalantirChart(prometheusCharts[chartConfig.metricName], window.prometheusDialogChart);
                window.prometheusDialogChart.destroy();
                window.prometheusDialogChart = null;
            }
            $(this).dialog("destroy").remove();
        },
        open: function() {
            const canvas = document.getElementById("prometheusChartDialogCanvas");
            if (canvas) {
                window.prometheusDialogChart = new Chart(canvas.getContext("2d"), {
                    type: chartConfig.chartType,
                    data: {
                        labels: chartConfig.labels,
                        datasets: [{
                            label: chartConfig.metricName,
                            data: chartConfig.values,
                            backgroundColor: chartConfig.colors.map((color, index) => palantirChartColor(index, chartConfig.chartType === "line" ? .15 : .45)),
                            borderColor: chartConfig.chartType === "line" ? chartConfig.colors[0] : chartConfig.colors,
                            borderWidth: 2,
                            fill: true,
                            tension: 0.3,
                            pointRadius: 4,
                            pointHoverRadius: 6
                        }]
                    },
                    options: {
                        responsive: true,
                        maintainAspectRatio: false,
                        plugins: {
                            legend: {
                                display: true,
                                position: "top"
                            },
                            title: {
                                display: true,
                                text: chartConfig.metricName,
                                font: { size: 16 }
                            }
                        },
                        scales: {
                            x: {
                                display: true,
                                ticks: {
                                    font: { size: 11 },
                                    maxRotation: 45
                                }
                            },
                            y: {
                                beginAtZero: true,
                                ticks: {
                                    font: { size: 11 }
                                }
                            }
                        }
                    }
                });
                followPalantirChart(prometheusCharts[chartConfig.metricName], window.prometheusDialogChart, true);
            }
        }
    });
}

function updatePrometheusChart(metricName, metricData) {
    const chart = prometheusCharts[metricName];
    if (!chart || !metricData) return;

    const labels = metricData.map(item => formatSeriesLabel(item.labels));
    const values = metricData.map(item => item.value);

    chart.data.labels = labels;
    chart.data.datasets[0].data = values;
    chart.update("none");
}

function formatSeriesLabel(labelsString) {
    if (!labelsString || labelsString === "") {
        return "value";
    }

    const parts = [];
    const matches = labelsString.matchAll(/(\w+)="([^"]+)"/g);
    for (const match of matches) {
        parts.push(match[2]);
    }

    if (parts.length === 0) {
        return labelsString;
    }

    const label = parts.join("/");
    return label.length > 20 ? `${label.substring(0, 17)}...` : label;
}

function generateColors(count) {
    return Array.from({length: count}, (value, index) => palantirChartColor(index));
}
