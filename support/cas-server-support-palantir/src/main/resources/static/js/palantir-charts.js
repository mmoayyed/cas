function cloneChartValue(value, seen = new WeakSet()) {
    if (typeof value === "function" || value === null || typeof value !== "object") {
        return value;
    }
    if (seen.has(value)) {
        return undefined;
    }
    seen.add(value);
    let copy;
    if (Array.isArray(value)) {
        copy = value.map(entry => cloneChartValue(entry, seen));
    } else {
        copy = {};
        for (const [key, entry] of Object.entries(value)) {
            const cloned = cloneChartValue(entry, seen);
            if (cloned !== undefined) {
                copy[key] = cloned;
            }
        }
    }
    seen.delete(value);
    return copy;
}

/**
 * Keeps an enlarged copy of a chart current: each time the chart is updated, the copy takes its data, until the copy
 * is let go. A full copy also takes the colors and scales; a data-only copy keeps its own look and takes the labels and
 * values.
 *
 * @param source the chart on the page
 * @param copy the enlarged copy
 * @param dataOnly whether the copy keeps its own look
 */
function followPalantirChart(source, copy, dataOnly = false) {
    if (!source || !copy) {
        return;
    }
    source.$palantirCopies = source.$palantirCopies ?? new Map();
    source.$palantirCopies.set(copy, dataOnly);
}

function unfollowPalantirChart(source, copy) {
    source?.$palantirCopies?.delete(copy);
}

function updatePalantirChartCopy(source, copy, dataOnly) {
    if (dataOnly) {
        copy.data.labels = cloneChartValue(source.data.labels ?? []);
        source.data.datasets.forEach((dataset, index) => {
            if (copy.data.datasets[index]) {
                copy.data.datasets[index].data = cloneChartValue(dataset.data);
                copy.data.datasets[index].label = dataset.label;
            }
        });
    } else {
        copy.data = cloneChartValue(source.data);
        copy.config.options.scales = cloneChartValue(source.config.options?.scales ?? {});
    }
    copy.update("none");
}

const palantirChartCopyPlugin = {
    id: "palantirChartCopy",
    afterUpdate(chart) {
        chart.$palantirCopies?.forEach((dataOnly, copy) => {
            try {
                updatePalantirChartCopy(chart, copy, dataOnly);
            } catch (error) {
                console.debug("Palantir could not update an enlarged chart", error);
                chart.$palantirCopies.delete(copy);
            }
        });
    }
};

/**
 * Build a chart only when its canvas is present on the page.
 *
 * Tab fragments are rendered conditionally -- a non-admin never receives the system or tasks
 * panels -- and tabs are now initialized on first activation, so a chart's canvas may legitimately
 * be missing. Returning null keeps the caller's assignment harmless instead of throwing on
 * getContext of a null element.
 *
 * @param canvasId the canvas element id backing the chart
 * @param configuration the Chart.js configuration
 * @returns {Chart|null} the chart, or null when the canvas is absent
 */
/**
 * A color of the chart palette, taken from the theme so charts match Palantir in light and dark mode. Meant to be
 * used as a scriptable color, so a chart picks up the theme in force each time it is drawn.
 *
 * @param {number} index the position in the palette; it wraps around
 * @param {number} alpha the opacity, from 0 to 1
 * @returns {string} the color
 */
function palantirChartColor(index, alpha = 1) {
    const fallbacks = ["#2a9d8f", "#3a86d8", "#8a63d2", "#e08a2c", "#d1495b", "#6c7a89"];
    const step = Number.isInteger(index) ? index : 0;
    const position = ((step % fallbacks.length) + fallbacks.length) % fallbacks.length;
    const color = typeof PalantirTheme !== "undefined"
        ? PalantirTheme.color(`--palantir-chart-${position + 1}`, fallbacks[position])
        : fallbacks[position];
    if (alpha >= 1) {
        return color;
    }
    const hex = color.match(/^#([0-9a-f]{6})$/i);
    if (hex) {
        const value = parseInt(hex[1], 16);
        return `rgba(${(value >> 16) & 255}, ${(value >> 8) & 255}, ${value & 255}, ${alpha})`;
    }
    const rgb = color.match(/^rgba?\((\d+),\s*(\d+),\s*(\d+)/i);
    return rgb ? `rgba(${rgb[1]}, ${rgb[2]}, ${rgb[3]}, ${alpha})` : color;
}

/**
 * A health color, translucent when asked, for charts whose bars mean success or failure.
 *
 * @param {string} status the health status the color stands for
 * @param {number} alpha the opacity, from 0 to 1
 * @returns {string} the color
 */
function palantirStatusColor(status, alpha = 1) {
    const color = palantirHealthColor(status);
    if (alpha >= 1) {
        return color;
    }
    const rgb = color.match(/^rgba?\((\d+),\s*(\d+),\s*(\d+)/i);
    return rgb ? `rgba(${rgb[1]}, ${rgb[2]}, ${rgb[3]}, ${alpha})` : color;
}

/**
 * A chart that shows one series names it in a title rather than in a legend with a single entry; a chart with several
 * series keeps its legend. Charts that set their own legend or title are left as they are.
 */
const palantirSingleSeriesPlugin = {
    id: "palantirSingleSeries",
    beforeUpdate(chart) {
        if (chart.$palantirSingleSeries === undefined) {
            const configured = chart.config.options?.plugins ?? {};
            chart.$palantirSingleSeries = configured.legend?.display === undefined && configured.title?.display === undefined;
        }
        if (!chart.$palantirSingleSeries) {
            return;
        }
        const datasets = chart.data.datasets ?? [];
        const single = datasets.length === 1 && Boolean(datasets[0].label);
        chart.options.plugins.legend.display = !single;
        chart.options.plugins.title.display = single;
        chart.options.plugins.title.text = single ? datasets[0].label : "";
    }
};

/**
 * The time of an hour in an audit summary, which the server sends as a local date and time in UTC, either as text or as
 * an array of its fields.
 *
 * @param value the hour
 * @returns {number} its time, in milliseconds since the epoch
 */
function palantirAuditHour(value) {
    if (Array.isArray(value)) {
        return Date.UTC(value[0], value[1] - 1, value[2], value[3] ?? 0, value[4] ?? 0);
    }
    return Date.parse(`${String(value).replace(/Z$/, "")}Z`);
}

/**
 * When an audit summary was counted, sent in seconds or milliseconds since the epoch, or as text.
 *
 * @param value when it was counted
 * @returns {number} its time, in milliseconds since the epoch
 */
function palantirGeneratedTime(value) {
    if (typeof value === "number") {
        return value < 1e11 ? value * 1000 : value;
    }
    const parsed = Date.parse(value);
    return Number.isFinite(parsed) ? parsed : Date.now();
}

function createPalantirChart(canvasId, configuration) {
    const canvas = document.getElementById(canvasId);
    if (!canvas) {
        return null;
    }
    configuration.plugins = [...(configuration.plugins ?? []), palantirSingleSeriesPlugin];
    const chart = new Chart(canvas.getContext("2d"), configuration);
    chart.update();
    return chart;
}

/**
 * Charts owned by the Applications tab.
 */
/**
 * A horizontal bar chart of counts per target, such as sign-ins per application or multifactor authentication per
 * provider, longest bar first; the tooltip names the target in full. When a bar can be selected, clicking it calls
 * back with the target, in the chart on the page and in its enlarged copy alike, the pointer shows it can be clicked,
 * and the tooltip says what a click does.
 *
 * @param canvasId the canvas
 * @param title the title drawn above the bars, or nothing when the page shows its own heading
 * @param label what the bars count
 * @param onSelect called with the target of a clicked bar; bars cannot be clicked without it
 * @returns {Chart|null} the chart, or null when the canvas is not on the page
 */
function createPalantirCountsByTargetChart(canvasId, title, label, onSelect = null) {
    const selection = typeof onSelect === "function"
        ? {
            onClick: (event, elements, chart) => {
                const target = elements.length > 0 ? chart.data.targetIds?.[elements[0].index] : undefined;
                if (target !== undefined) {
                    onSelect(target);
                }
            },
            onHover: (event, elements) => {
                if (event.native?.target) {
                    event.native.target.style.cursor = elements.length > 0 ? "pointer" : "";
                }
            }
        }
        : {};
    return createPalantirChart(canvasId, {
        type: "bar",
        data: {
            labels: [],
            datasets: [{
                label,
                data: []
            }]
        },
        options: {
            ...selection,
            indexAxis: "y",
            responsive: true,
            maintainAspectRatio: false,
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
                    },
                    ticks: {
                        callback(value) {
                            const text = String(this.getLabelForValue(value));
                            return text.length > 32 ? `${text.slice(0, 31)}…` : text;
                        }
                    }
                }
            },
            plugins: {
                legend: {
                    display: false
                },
                title: {
                    display: Boolean(title),
                    text: title ?? ""
                },
                tooltip: {
                    callbacks: {
                        title: items => items[0]?.chart.data.targets?.[items[0].dataIndex] ?? items[0]?.label,
                        footer: items => typeof onSelect === "function" && items.length > 0
                            ? items[0].chart.data.hints?.[items[0].dataIndex] ?? ""
                            : ""
                    }
                }
            }
        }
    });
}

/**
 * Draw counts per target, the ten largest, with the names given for them.
 *
 * @param chart the chart
 * @param counts the counts, each with a target and a count
 * @param names the names of the targets, in the order drawn; the target itself when missing
 * @returns {Array} the targets drawn and their totals
 */
function drawPalantirCountsByTarget(chart, counts, names = []) {
    const totals = new Map();
    counts.forEach(count => totals.set(count.target, (totals.get(count.target) ?? 0) + (Number(count.count) || 0)));
    const top = [...totals.entries()].sort((first, second) => second[1] - first[1]).slice(0, 10);
    chart.data.labels = top.map(([target], index) => names[index] ?? target);
    chart.data.targetIds = top.map(([target]) => target);
    chart.data.targets = top.map(([target], index) => names[index] && names[index] !== target ? `${names[index]} (${target})` : target);
    chart.data.datasets[0].data = top.map(([, total]) => total);
    chart.update();
    top.measured = totals.size;
    return top;
}

/**
 * The applications of the chart as a list of buttons under it, so they can be opened from the keyboard too, and the
 * hint the chart's tooltips give for each bar.
 *
 * @param {Array} top the applications drawn and their sign-ins
 * @param {string[]} names their names, in the same order; empty while they are being read
 */
function showTopApplications(top, names) {
    PalantirApplicationCharts.topApplicationsChart.data.hints = top.map(([target]) => palantirApplicationIsGone(target)
        ? "This application no longer exists"
        : "Click to open the application");
    const list = $("#topApplicationsList").empty();
    top.forEach(([target, total], index) => {
        const gone = palantirApplicationIsGone(target);
        list.append($("<li>").append($("<button>", {
            type: "button",
            class: `palantir-top-applications__item${gone ? " is-gone" : ""}`,
            "data-top-application": target,
            title: gone ? "This application no longer exists" : "Open the application"
        })
            .append($("<span>", {text: names[index] ?? `Application ${target}`}))
            .append($("<b>", {text: Number(total).toLocaleString()}))));
    });
}

/**
 * The charts of the applications: applications by type and the top applications, with the state of the read of
 * the top applications.
 */
class PalantirApplicationCharts {
    static servicesChart = null;

    static topApplicationsChart = null;

    static topApplicationsPending = false;

    static topApplicationsCounted = 0;
}

/**
 * Read sign-ins per application over the last two hours for the Top Applications chart on the applications page,
 * counted by the audit storage from the application each sign-in names, and show the applications by name. Refreshed
 * once a minute while the page is shown; hidden when the audit storage cannot count.
 */
function refreshTopApplications() {
    const card = $("#topApplicationsChartTitle").closest(".palantir-chart-card");
    if (!CasActuatorEndpoints.auditLog() || !PalantirApplicationCharts.topApplicationsChart) {
        card.prop("hidden", true);
        return;
    }
    if (PalantirApplicationCharts.topApplicationsPending) {
        return;
    }
    PalantirApplicationCharts.topApplicationsPending = true;
    $.get(`${CasActuatorEndpoints.auditLog()}/summary`, {interval: "PT2H", actions: "AUTHENTICATION_SUCCESS", groupBy: "target"}, response => {
        PalantirApplicationCharts.topApplicationsCounted = Date.now();
        if (!response?.supported) {
            card.prop("hidden", true);
            return;
        }
        card.prop("hidden", false);
        const counts = (response.counts ?? []).filter(count => count.target && count.action === "AUTHENTICATION_SUCCESS");
        const top = drawPalantirCountsByTarget(PalantirApplicationCharts.topApplicationsChart, counts);
        $("#topApplicationsChartStatus").text(top.length === 0
            ? "No sign-ins to a known application in the last 2 hours."
            : `Sign-ins over the last 2 hours, top ${top.length} of ${top.measured} applications · every minute`);
        showTopApplications(top, []);
        Promise.all(top.map(([target]) => palantirApplicationName(target))).then(names => {
            drawPalantirCountsByTarget(PalantirApplicationCharts.topApplicationsChart, counts, names);
            showTopApplications(top, names);
        });
    }).fail(() => {
        PalantirApplicationCharts.topApplicationsCounted = Date.now();
        $("#topApplicationsChartStatus").text("Sign-ins could not be counted just now; trying again in a minute.");
    }).always(() => PalantirApplicationCharts.topApplicationsPending = false);
}

async function initializeApplicationsCharts() {
    PalantirApplicationCharts.servicesChart = createPalantirChart("servicesChart", {
        type: "bar",
        data: {
            labels: [
                "CAS",
                "SAML2",
                "OAuth",
                "OpenID Connect",
                "Ws-Federation"
            ],
            datasets: [{
                label: "Registered Services",
                data: [0, 0, 0, 0, 0]
            }]
        },
        options: {
            responsive: true,
            scales: {
                y: {
                    beginAtZero: true,
                    ticks: {
                        precision: 0
                    }
                },
                x: {
                    grid: {
                        display: false
                    }
                }
            }
        }
    });

    PalantirApplicationCharts.topApplicationsChart = createPalantirCountsByTargetChart("topApplicationsChart", null, "Sign-ins", openTopApplication);
    $("#topApplicationsList").off("click").on("click", "[data-top-application]", event =>
        openTopApplication(String(event.currentTarget.dataset.topApplication)));
    refreshTopApplications();
    PalantirPolling.every("top applications", refreshTopApplications,
        {tab: Tabs.APPLICATIONS, panel: "#applications-tab", when: () => Date.now() - PalantirApplicationCharts.topApplicationsCounted >= 60000});
}

/**
 * The value axis of a health chart. With timings, bars are as long as each check took, on a logarithmic scale that
 * starts below a millisecond so a check of a millisecond still shows beside one of seconds; without them every bar is full length and only its
 * color tells the status.
 *
 * @param {boolean} timed whether the checks come with how long they took
 * @returns {object} the scales of the chart
 */
const PALANTIR_HEALTH_MARKS = [1, 10, 100, 1000, 10000, 100000];

function palantirHealthScales(timed) {
    return timed
        ? {
            x: {
                type: "logarithmic",
                min: 0.5,
                grid: {
                    color: context => PALANTIR_HEALTH_MARKS.includes(Number(context.tick?.value)) ? PalantirTheme.chartColors.grid : "transparent"
                },
                ticks: {
                    maxRotation: 0,
                    autoSkip: false,
                    callback: value => PALANTIR_HEALTH_MARKS.includes(Number(value)) ? `${Number(value).toLocaleString()} ms` : ""
                }
            },
            y: {grid: {display: false}}
        }
        : {
            x: {min: 0, max: 1, ticks: {display: false}},
            y: {grid: {display: false}}
        };
}

/**
 * Builds a sentence describing what a chart currently shows.
 *
 * Chart.js paints into a canvas, which assistive technology can only report as
 * an unlabelled image. This reads the chart's own configuration and data, so
 * the description always matches what is on screen, including after a refresh.
 *
 * @param chart the Chart.js instance to describe
 * @param maxPoints how many data points to name per dataset before summarising
 * @returns {string} a description suitable for use as the canvas aria-label
 */
/**
 * The canvas label as the template authored it.
 *
 * The description this module writes ends up in aria-label, so reading aria-label back as the
 * heading on the next refresh would prepend the previous description to the new one and grow the
 * attribute without bound. The template's own label is captured once and reused instead.
 *
 * The cache is tested for presence rather than truthiness: a canvas built at runtime has no
 * aria-label, and an empty cached value read back as falsy would re-capture the description this
 * module had meanwhile written into the attribute.
 *
 * @param canvas the chart's canvas element
 * @returns {string} the original aria-label, or an empty string when the canvas had none
 */
function chartOriginalLabel(canvas) {
    if (!("chartOriginalLabel" in canvas.dataset)) {
        canvas.dataset.chartOriginalLabel = canvas.getAttribute("aria-label") ?? "";
    }
    return canvas.dataset.chartOriginalLabel;
}

function buildChartAccessibleDescription(chart, maxPoints = 8) {
    const canvas = chart?.canvas;
    if (!canvas) {
        return "";
    }
    const title = chart.options?.plugins?.title?.text
        || canvas.getAttribute("data-chart-title")
        || chartOriginalLabel(canvas)
        || "Chart";
    const heading = Array.isArray(title) ? title.join(" ") : String(title);
    const labels = chart.data?.labels ?? [];
    const datasets = chart.data?.datasets ?? [];
    if (datasets.length === 0) {
        return `${heading}. No data.`;
    }
    const parts = datasets.map(dataset => {
        const values = (dataset.data ?? []).map((value, index) => {
            const name = labels[index] ?? `point ${index + 1}`;
            const raw = value && typeof value === "object"
                ? (value.y ?? value.v ?? JSON.stringify(value))
                : value;
            return `${name} ${raw}`;
        });
        const shown = values.slice(0, maxPoints).join(", ");
        const rest = values.length > maxPoints ? `, and ${values.length - maxPoints} more` : "";
        const name = dataset.label ? `${dataset.label}: ` : "";
        return `${name}${shown}${rest}`;
    });
    return `${heading}. ${parts.join(". ")}.`;
}

/**
 * Keeps every canvas chart described for assistive technology.
 *
 * Registered once as a Chart.js plugin so it covers charts created anywhere,
 * including the Prometheus charts built at runtime and the maximised dialog
 * copies, without any call site having to remember to do it.
 *
 * @param chart the Chart.js instance that has just rendered or updated
 */
function applyChartAccessibleDescription(chart) {
    const canvas = chart?.canvas;
    if (!canvas) {
        return;
    }
    const description = buildChartAccessibleDescription(chart);
    if (description && canvas.getAttribute("aria-label") !== description) {
        canvas.setAttribute("role", "img");
        canvas.setAttribute("aria-label", description);
    }
}

/**
 * Gives every chart the look of the System Status charts: a series without its own colors takes the theme's chart
 * palette, translucent with a solid border, one color per bar when the chart shows a single series of bars and one per
 * series otherwise. Charts that pick their colors, such as health or success and failure, keep them.
 */
const palantirChartStylePlugin = {
    id: "palantirChartStyle",
    beforeUpdate(chart) {
        const datasets = chart.data.datasets ?? [];
        const line = chart.config.type === "line";
        const perItem = datasets.length === 1 && !line;
        datasets.forEach((dataset, position) => {
            if (dataset.backgroundColor !== undefined || dataset.borderColor !== undefined) {
                return;
            }
            const alpha = line ? .15 : .45;
            dataset.backgroundColor = perItem
                ? context => palantirChartColor(context.dataIndex, alpha)
                : () => palantirChartColor(position, alpha);
            dataset.borderColor = perItem
                ? context => palantirChartColor(context.dataIndex)
                : () => palantirChartColor(position);
        });
    }
};

/**
 * Whether a chart has anything to show: a value other than zero in any series. Points may be numbers or objects with
 * an x and a y.
 *
 * @param chart the chart
 * @returns {boolean} true when there is something to draw
 */
function palantirChartHasData(chart) {
    return (chart.data.datasets ?? []).some(dataset => (dataset.data ?? []).some(point => {
        const value = point !== null && typeof point === "object" ? point.y ?? point.x : point;
        return Number.isFinite(Number(value)) && Number(value) !== 0;
    }));
}

/**
 * A chart on a page is shown only once it has data: until then the card or cell that holds it is hidden, and it
 * comes back as soon as an update brings data. Enlarged copies, Prometheus charts, which are created from data, and
 * the metric explorer and the cards of the home page, which decide for themselves, are left alone.
 */
const palantirChartVisibilityPlugin = {
    id: "palantirChartVisibility",
    afterUpdate(chart) {
        const canvas = chart.canvas;
        if (!canvas || canvas.closest("#prometheusChartsRow, .ui-dialog, [class*='palantir-magnifier'], [class*='palantir-metrics'], .palantir-home__widget")) {
            return;
        }
        const holder = canvas.closest(".palantir-chart-card, .audit-actions-chart-card, .task-chart-cell, .mdc-layout-grid__cell");
        holder?.classList.toggle("palantir-chart-empty", !palantirChartHasData(chart));
    }
};

if (typeof Chart !== "undefined" && typeof Chart.register === "function") {
    Chart.defaults.elements.bar.borderWidth = 2;
    Chart.defaults.elements.bar.borderRadius = 4;
    Chart.register({
        id: "palantirChartAccessibility",
        afterUpdate: applyChartAccessibleDescription,
        afterRender: applyChartAccessibleDescription
    }, palantirChartStylePlugin, palantirChartCopyPlugin, palantirChartVisibilityPlugin);
}

