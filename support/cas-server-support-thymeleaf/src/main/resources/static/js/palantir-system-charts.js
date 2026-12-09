/* The charts of the System page: status, HTTP requests and the Prometheus metrics. */

let memoryChart = null;

let statisticsChart = null;

let systemHealthChart = null;

let signInsChart = null;

let slowestEndpointsChart = null;

let multifactorProvidersChart = null;

let httpRequestResponsesChart = null;

let httpRequestsByUrlChart = null;

let auditEventsChart = null;

// Prometheus charts - dynamic storage
const prometheusCharts = {};

let prometheusAvailableMetrics = [];

let prometheusEndpointUrl = null;

let prometheusRefreshTimer = null;

let prometheusInitializationPromise = null;

let prometheusInitialized = false;

function showSystemStatusChartDialog(chart, title) {
    if (!chart) {
        return;
    }
    $("#systemStatusChartDialog").remove();

    const dialogHtml = `
        <div id="systemStatusChartDialog" class="system-status-chart-dialog" title="${title}">
            <canvas id="systemStatusChartDialogCanvas"></canvas>
        </div>`;
    $("body").append(dialogHtml);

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
        open: function () {
            const canvas = document.getElementById("systemStatusChartDialogCanvas");
            if (!canvas) {
                return;
            }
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
            window.systemStatusDialogChart = new Chart(canvas.getContext("2d"), {
                type: chart.config.type,
                data: cloneChartValue(chart.data),
                options,
                plugins: chart.config.plugins ?? []
            });
            followPalantirChart(chart, window.systemStatusDialogChart);
        }
    });
}

function makeSystemStatusChartClickable(canvasId, chartAccessor, title) {
    const canvas = document.getElementById(canvasId);
    const cell = canvas?.closest(".mdc-layout-grid__cell");
    if (!cell) {
        return;
    }
    cell.classList.add("system-status-chart-cell");
    cell.setAttribute("role", "button");
    cell.setAttribute("tabindex", "0");
    cell.setAttribute("aria-label", `Open ${title} chart`);
    const open = () => showSystemStatusChartDialog(chartAccessor(), title);
    cell.addEventListener("click", open);
    cell.addEventListener("keydown", event => {
        if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            open();
        }
    });
}

/**
 * Charts owned by the System tab.
 */
async function initializeSystemCharts() {
    memoryChart = createPalantirChart("memoryChart", {
        type: "bar",
        data: {
            labels: ["Used", "Allocated", "Maximum"],
            datasets: [{
                label: "Heap Memory",
                data: [0, 0, 0],
                backgroundColor: context => palantirChartColor([0, 1, 5][context.dataIndex] ?? context.dataIndex, .45),
                borderColor: context => palantirChartColor([0, 1, 5][context.dataIndex] ?? context.dataIndex),
                borderWidth: 2,
                borderRadius: 4
            }]
        },
        options: {
            indexAxis: "y",
            scales: {
                x: {
                    beginAtZero: true,
                    ticks: {
                        callback: value => `${Number(value).toLocaleString()} GB`
                    }
                },
                y: {
                    grid: {
                        display: false
                    }
                }
            },
            plugins: {
                tooltip: {
                    callbacks: {
                        label: context => `${Number(context.parsed.x).toFixed(2)} GB`
                    }
                }
            }
        }
    });

    statisticsChart = createPalantirChart("statisticsChart", {
        type: "bar",
        data: {
            labels: ["All Tickets"],
            datasets: [{
                label: "Ticket Registry",
                data: [0],
                backgroundColor: context => palantirChartColor(context.dataIndex, .45),
                borderColor: context => palantirChartColor(context.dataIndex),
                borderWidth: 2,
                borderRadius: 4
            }]
        },
        options: {
            indexAxis: "y",
            scales: {
                x: {
                    beginAtZero: true,
                    ticks: {
                        precision: 0
                    }
                },
                y: {
                    grid: {
                        display: false
                    }
                }
            },
            plugins: {
                tooltip: {
                    callbacks: {
                        title: items => items[0]?.chart.data.ticketTypes?.[items[0].dataIndex] ?? items[0]?.label
                    }
                }
            }
        }
    });
    auditEventsChart = createPalantirChart("auditEventsChart", {
        type: "bar",
        options: {
            scales: {
                x: {grid: {display: false}},
                y: {beginAtZero: true, ticks: {precision: 0}}
            },
            plugins: {
                title: {
                    display: true,
                    text: "Audit Events"
                }
            }
        }
    });

    httpRequestResponsesChart = createPalantirChart("httpRequestResponsesChart", {
        type: "bar",
        data: {
            datasets: [
                {
                    data: [{x: "N/A", y: 0}, {x: "N/A", y: 0}],
                    label: "Success",
                    backgroundColor: () => palantirStatusColor("UP", .45),
                    borderColor: () => palantirStatusColor("UP")
                },
                {
                    data: [{x: "N/A", y: 0}, {x: "N/A", y: 0}],
                    label: "Failure",
                    backgroundColor: () => palantirStatusColor("DOWN", .45),
                    borderColor: () => palantirStatusColor("DOWN")
                }
            ]
        },
        options: {
            scales: {
                x: {grid: {display: false}},
                y: {beginAtZero: true, ticks: {precision: 0}}
            },
            plugins: {
                title: {
                    display: true,
                    text: "HTTP Requests/Responses (Date)"
                }
            }
        }
    });

    httpRequestsByUrlChart = createPalantirChart("httpRequestsByUrlChart", {
        type: "bar",
        data: {
            datasets: [
                {
                    data: [{x: "N/A", y: 0}, {x: "N/A", y: 0}],
                    label: "Success",
                    backgroundColor: () => palantirStatusColor("UP", .45),
                    borderColor: () => palantirStatusColor("UP")
                },
                {
                    data: [{x: "N/A", y: 0}, {x: "N/A", y: 0}],
                    label: "Failure",
                    backgroundColor: () => palantirStatusColor("DOWN", .45),
                    borderColor: () => palantirStatusColor("DOWN")
                }
            ]
        },
        options: {
            scales: {
                x: {grid: {display: false}},
                y: {beginAtZero: true, ticks: {precision: 0}}
            },
            plugins: {
                title: {
                    display: true,
                    text: "HTTP Requests/Responses (URL)"
                }
            }
        }
    });

    systemHealthChart = createPalantirChart("systemHealthChart", {
        type: "bar",
        data: {
            datasets: [{
                label: "System Health",
                borderWidth: 2,
                borderRadius: 4
            }]
        },
        options: {
            indexAxis: "y",
            scales: palantirHealthScales(false),
            plugins: {
                legend: {
                    display: false
                },
                title: {
                    display: true,
                    text: "System Health · Time Each Check Took"
                }
            }
        }
    });

    signInsChart = createPalantirChart("signInsChart", {
        type: "bar",
        data: {
            labels: [],
            datasets: [
                {
                    label: "Succeeded",
                    data: [],
                    stack: "sign-ins",
                    backgroundColor: () => palantirStatusColor("UP", .45),
                    borderColor: () => palantirStatusColor("UP")
                },
                {
                    label: "Failed",
                    data: [],
                    stack: "sign-ins",
                    backgroundColor: () => palantirStatusColor("DOWN", .45),
                    borderColor: () => palantirStatusColor("DOWN")
                },
                {
                    label: "Throttled",
                    data: [],
                    stack: "sign-ins",
                    backgroundColor: () => palantirStatusColor("WARN", .45),
                    borderColor: () => palantirStatusColor("WARN")
                },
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
            interaction: {
                mode: "index",
                intersect: false
            },
            scales: {
                x: {
                    stacked: true,
                    grid: {
                        display: false
                    },
                    ticks: {
                        maxRotation: 0,
                        autoSkip: true
                    }
                },
                y: {
                    stacked: true,
                    beginAtZero: true,
                    ticks: {
                        precision: 0
                    }
                }
            },
            plugins: {
                title: {
                    display: true,
                    text: "Sign-Ins · Last 2 Hours"
                },
                legend: {
                    labels: {
                        sort: (first, second) => first.datasetIndex - second.datasetIndex
                    }
                },
                tooltip: {
                    callbacks: {
                        title: items => items[0]?.chart.data.hours?.[items[0].dataIndex] ?? items[0]?.label
                    }
                }
            }
        }
    });

    multifactorProvidersChart = createPalantirCountsByTargetChart("multifactorProvidersChart", "Multifactor by Provider · last 2 hours", "Triggered");

    slowestEndpointsChart = createPalantirChart("slowestEndpointsChart", {
        type: "bar",
        data: {
            labels: [],
            datasets: [
                {
                    label: "Average",
                    data: [],
                    backgroundColor: () => palantirChartColor(1, .45),
                    borderColor: () => palantirChartColor(1)
                },
                {
                    label: "Longest Recently",
                    data: [],
                    backgroundColor: () => palantirChartColor(3, .45),
                    borderColor: () => palantirChartColor(3)
                }
            ]
        },
        options: {
            indexAxis: "y",
            responsive: true,
            maintainAspectRatio: false,
            scales: {
                x: {
                    beginAtZero: true,
                    ticks: {
                        callback: value => `${Number(value).toLocaleString()} ms`
                    }
                },
                y: {
                    grid: {
                        display: false
                    },
                    ticks: {
                        callback(value) {
                            const label = String(this.getLabelForValue(value));
                            return label.length > 40 ? `${label.slice(0, 39)}…` : label;
                        }
                    }
                }
            },
            plugins: {
                title: {
                    display: true,
                    text: "Slowest Endpoints"
                },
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
    });

    makeSystemStatusChartClickable("memoryChart", () => memoryChart, "Memory");
    makeSystemStatusChartClickable("statisticsChart", () => statisticsChart, "Ticket Registry");
    makeSystemStatusChartClickable("systemHealthChart", () => systemHealthChart, "System Health");
    makeSystemStatusChartClickable("multifactorProvidersChart", () => $("#multifactorProvidersChart").is(":visible") ? multifactorProvidersChart : null, "Multifactor by Provider");
    makeSystemStatusChartClickable("slowestEndpointsChart", () => $("#slowestEndpointsChart").is(":visible") ? slowestEndpointsChart : null, "Slowest Endpoints");
    makeSystemStatusChartClickable("signInsChart", () => $("#signInsChart").is(":visible") ? signInsChart : null, "Sign-ins");
    makeSystemStatusChartClickable("httpRequestResponsesChart", () => httpRequestResponsesChart, "HTTP Requests/Responses (Date)");
    makeSystemStatusChartClickable("httpRequestsByUrlChart", () => httpRequestsByUrlChart, "HTTP Requests/Responses (URL)");
    makeSystemStatusChartClickable("auditEventsChart", () => auditEventsChart, "Audit Events");

}

async function initializePrometheusCharts() {
    prometheusEndpointUrl = CasActuatorEndpoints.prometheus();

    if (!prometheusEndpointUrl) {
        return;
    }
    startPrometheusRefresh();
    await prometheusRefreshTimer();
}

async function initializePrometheusChartData() {
    if (prometheusInitialized) {
        return;
    }
    if (prometheusInitializationPromise) {
        return prometheusInitializationPromise;
    }

    prometheusInitializationPromise = (async () => {
        try {
            const response = await fetch(prometheusEndpointUrl);
            if (!response.ok) {
                displayBanner(response);
                return;
            }
            const metricsText = await response.text();
            const parsedMetrics = parsePrometheusMetrics(metricsText);
            prometheusAvailableMetrics = Object.keys(parsedMetrics).sort();

            for (const metricName of prometheusAvailableMetrics) {
                createPrometheusChart(metricName, parsedMetrics[metricName]);
            }
            prometheusInitialized = true;
        } catch (error) {
            displayBanner(error);
        }
    })();
    try {
        await prometheusInitializationPromise;
    } finally {
        prometheusInitializationPromise = null;
    }
}

function startPrometheusRefresh() {
    prometheusRefreshTimer ??= PalantirPolling.every("Prometheus charts", refreshPrometheusCharts,
        {tab: Tabs.SYSTEM, panel: "#prometheusmetrics-tab", status: "#prometheusmetrics-tab"});
}

async function refreshPrometheusCharts() {
    if (!isPalantirPollingContextActive(Tabs.SYSTEM, "#prometheusmetrics-tab")) {
        return null;
    }
    if (!prometheusInitialized) {
        await initializePrometheusChartData();
        return prometheusInitialized;
    }
    return fetchAndUpdateAllCharts();
}

async function fetchAndUpdateAllCharts() {
    if (!isPalantirPollingContextActive(Tabs.SYSTEM, "#prometheusmetrics-tab")
        || Object.keys(prometheusCharts).length === 0) {
        return null;
    }

    try {
        const response = await fetch(prometheusEndpointUrl);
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
    header.innerHTML = `<h6 class="mb-0" title="${escapePalantirMarkup(metricName)}" style="font-size: 11px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;">${escapePalantirMarkup(metricName)}</h6>`;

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

    const dialogHtml = `
        <div id="prometheusChartDialog" title="${chartConfig.metricName}">
            <canvas id="prometheusChartDialogCanvas" style="width: 100%; height: 100%;"></canvas>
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
