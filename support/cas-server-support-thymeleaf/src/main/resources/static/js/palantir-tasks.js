/**
 * The Tasks page: the scheduled tasks, read once or when asked, and the thread dump with the JVM thread metrics, polled
 * while the page shows.
 */
async function initializeScheduledTasksOperations() {
    PalantirThreadDump.initialize();
    PalantirScheduledTasks.initialize();
    if (CasActuatorEndpoints.scheduledTasks()) {
        PalantirReadStatus.track("#scheduledtasks-tab", "the scheduled tasks", () => PalantirScheduledTasks.read());
    }
    if (CasActuatorEndpoints.metrics() || CasActuatorEndpoints.threadDump()) {
        const refreshTasks = PalantirPolling.every("tasks", () => PalantirTasksPage.refresh(), {tab: Tabs.TASKS, status: "#threaddump-tab"});
        await refreshTasks();
    }
}

/**
 * What the Tasks page polls: the JVM thread metrics and the thread dump, read together, with one banner while either
 * keeps failing.
 */
class PalantirTasksPage {
    static failing = false;

    /**
     * Read the thread metrics and the thread dump.
     *
     * @returns {Promise<boolean>} whether both were read
     */
    static async refresh() {
        const failures = (await Promise.all([initializeJvmMetrics().then(() => null, xhr => xhr), PalantirThreadDump.read()]))
            .filter(failure => failure !== null);
        if (failures.length > 0 && !PalantirTasksPage.failing) {
            displayBanner(failures[0]);
        }
        PalantirTasksPage.failing = failures.length > 0;
        return !PalantirTasksPage.failing;
    }
}

/**
 * The thread dump: its table, the stack of a thread in a dialog, and the thread-state chart. One read feeds the table
 * and the chart.
 */
class PalantirThreadDump {
    static jvmThreadsChart = null;

    static threadDumpChart = null;

    static stacks = new Map();

    static table = null;

    static dialog = null;

    static STATES = Object.freeze({
        RUNNABLE: "thread-state-runnable",
        BLOCKED: "thread-state-blocked",
        WAITING: "thread-state-waiting",
        TIMED_WAITING: "thread-state-waiting",
        TERMINATED: "thread-state-terminated"
    });

    /**
     * Build the table, its Download button and its row menu, and the stack dialog.
     */
    static initialize() {
        const dialog = document.getElementById("threadDumpStackDialog");
        PalantirThreadDump.dialog = dialog ? window.mdc.dialog.MDCDialog.attachTo(dialog) : null;
        PalantirThreadDump.table = palantirDataTable($("#threadDumpTable"), {
            layout: {
                topStart: PalantirThreadDump.toolbar()
            },
            deferRender: true,
            order: [],
            columns: PalantirThreadDump.columns(),
            initComplete: () => applyMdcDataTableControls("#threadDumpTable"),
            drawCallback: () => applyMdcDataTableControls("#threadDumpTable")
        });
        initializeDataTableContextMenu({
            table: PalantirThreadDump.table,
            selector: "#threadDumpTable tbody tr",
            items: {
                stack: {
                    name: "View Stack Trace",
                    icon: contextMenuIcon("mdi-cog-outline"),
                    visible: context => PalantirThreadDump.frames(context.rowData).length > 0
                }
            },
            callback: (key, context) => {
                if (key === "stack") {
                    PalantirThreadDump.showStack(PalantirThreadDump.key(context.rowData));
                }
            }
        });
    }

    static toolbar() {
        const toolbar = document.createElement("div");
        toolbar.innerHTML = palantirHtml`
            <button type="button" id="downloadThreadDumpButton" class="mdc-button mdc-button--raised" title="Save the thread dump as text">
                <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-download" aria-hidden="true"></i>Download</span>
            </button>`;
        $(toolbar).find("button").on("click", () => downloadPalantirThreadDump());
        return toolbar;
    }

    static columns() {
        const display = renderer => (data, type, row) => type === "display" ? renderer(data, row) : data;
        return [
            {data: "threadName", width: "31%", render: display((data, row) => PalantirThreadDump.nameCell(row))},
            {data: "threadId", width: "8%", render: display(data => palantirCode(data))},
            {data: "threadState", width: "15%", render: display(data => PalantirThreadDump.stateBadge(data))},
            {data: "priority", width: "8%", render: display(data => palantirCode(data))},
            {data: "daemon", width: "8%", render: display(data => PalantirThreadDump.flag(data))},
            {
                data: null,
                width: "12%",
                render: (data, type, row) => type === "sort" || type === "type"
                    ? PalantirThreadDump.cpuTime(row) ?? -1
                    : PalantirThreadDump.cpuText(row)
            }
        ];
    }

    /**
     * Read the thread dump and show it in the table and the chart.
     *
     * @returns {Promise<*>} nothing when it was read or there is no thread dump endpoint, otherwise the failed request
     */
    static async read() {
        if (!CasActuatorEndpoints.threadDump()) {
            return null;
        }
        try {
            const response = await $.get(CasActuatorEndpoints.threadDump());
            PalantirThreadDump.stacks.clear();
            const states = {};
            for (const thread of response.threads) {
                PalantirThreadDump.stacks.set(PalantirThreadDump.key(thread), thread);
                states[thread.threadState] = (states[thread.threadState] ?? 0) + 1;
            }
            replacePalantirTableRows(PalantirThreadDump.table, response.threads);
            updateThreadDumpChart(states);
            return null;
        } catch (xhr) {
            console.error("Error fetching thread dump:", xhr);
            return xhr;
        }
    }

    static key(thread) {
        return String(thread.threadId ?? thread.id ?? thread.threadName ?? "");
    }

    static frames(thread) {
        return Array.isArray(thread.stackTrace) ? thread.stackTrace : [];
    }

    static isVirtual(thread) {
        return thread.virtual === true || thread.virtualThread === true || String(thread.threadName ?? "").startsWith("VirtualThread[");
    }

    static nameCell(thread) {
        const name = thread.threadName ?? "N/A";
        return palantirHtml`<div class="thread-dump-name-cell">
                    <code title="${name}">${name}</code>
                    ${PalantirThreadDump.isVirtual(thread) && palantirHtml`<span class="thread-dump-virtual-badge">virtual</span>`}
                </div>`;
    }

    static stateBadge(state) {
        const style = Object.hasOwn(PalantirThreadDump.STATES, state) ? PalantirThreadDump.STATES[state] : "thread-state-other";
        return palantirHtml`<span class="thread-state-badge ${style}">${state ?? "UNKNOWN"}</span>`;
    }

    static flag(value) {
        return value === true
            ? palantirHtml`<i class="mdc-tab__icon mdi mdi-check" aria-label="true"></i>`
            : palantirHtml`<span aria-label="false">-</span>`;
    }

    static cpuTime(thread) {
        const cpuTime = thread.cpuTime ?? thread.cpuTimeNanos ?? thread.threadCpuTime ?? thread.threadCpuTimeNanos ?? thread.cpu;
        return cpuTime === undefined || cpuTime === null || cpuTime < 0 ? null : cpuTime;
    }

    static cpuText(thread) {
        const cpuTime = PalantirThreadDump.cpuTime(thread);
        if (cpuTime === null) {
            return "-";
        }
        if (typeof cpuTime === "string") {
            return escapePalantirMarkup(cpuTime);
        }
        const milliseconds = cpuTime > 1_000_000 ? cpuTime / 1_000_000 : cpuTime;
        return `${Math.round(milliseconds)} ms`;
    }

    static frame(frame) {
        if (typeof frame === "string") {
            return frame;
        }
        const lineNumber = Number.isFinite(frame.lineNumber) && frame.lineNumber >= 0 ? `:${frame.lineNumber}` : "";
        const location = frame.nativeMethod === true ? "Native Method" : `${frame.fileName ?? "Unknown Source"}${lineNumber}`;
        return `at ${frame.className ?? ""}.${frame.methodName ?? ""}(${location})`;
    }

    /**
     * Show the stack of a thread of the last read in the stack dialog.
     *
     * @param key the thread's key
     */
    static showStack(key) {
        const thread = PalantirThreadDump.stacks.get(key);
        if (!thread) {
            return;
        }
        const frames = PalantirThreadDump.frames(thread);
        $("#threadDumpStackDialog-title").text(`Thread Stack: ${thread.threadName ?? "N/A"}`);
        $("#threadDumpStackSummary").html(palantirHtml`
            <span><strong>ID:</strong> ${thread.threadId ?? "N/A"}</span>
            <span><strong>State:</strong> ${thread.threadState ?? "UNKNOWN"}</span>
            <span><strong>Frames:</strong> ${frames.length}</span>
        `);
        $("#threadDumpStackTrace").text(frames.map(PalantirThreadDump.frame).join("\n"));
        PalantirThreadDump.dialog?.open();
    }
}

/**
 * The scheduled tasks: one row per task of each kind CAS reports, with its last run, its next run and its last failure.
 */
class PalantirScheduledTasks {
    static table = null;

    static STATUSES = Object.freeze({
        SUCCESS: "scheduled-task-status-success",
        ERROR: "scheduled-task-status-error",
        FAILURE: "scheduled-task-status-error",
        FAILED: "scheduled-task-status-error",
        STARTED: "scheduled-task-status-running",
        RUNNING: "scheduled-task-status-running"
    });

    /**
     * Build the table and its row menu.
     */
    static initialize() {
        const display = renderer => (data, type, row) => type === "display" ? renderer(data, row) : data;
        PalantirScheduledTasks.table = palantirDataTable($("#scheduledTasksTable"), {
            deferRender: true,
            pageLength: 25,
            order: [[0, "asc"], [1, "asc"]],
            columns: [
                {data: "type", width: "8%", render: display(data => PalantirScheduledTasks.typeChip(data))},
                {data: "task", width: "14%", render: display(data => palantirCode(data))},
                {data: "target", width: "20%", render: display(data => PalantirScheduledTasks.target(data))},
                {data: "initialDelay", width: "8%", render: display(data => PalantirScheduledTasks.duration(data))},
                {data: "interval", width: "8%", render: display(data => PalantirScheduledTasks.duration(data))},
                {data: "lastStatus", width: "9%", render: display((data, row) => PalantirScheduledTasks.status(data, row.exception))},
                {data: "lastExecution", width: "10%", render: display(data => escapePalantirMarkup(palantirLocalTime(data) ?? "-"))},
                {data: "nextExecution", width: "10%", render: display(data => escapePalantirMarkup(palantirLocalTime(data) ?? "-"))}
            ],
            drawCallback: () => applyMdcDataTableControls("#scheduledTasksTable")
        });
        initializeDataTableContextMenu({
            table: PalantirScheduledTasks.table,
            selector: "#scheduledTasksTable tbody tr",
            items: context => ({
                copy: {name: "Copy Task Target", icon: contextMenuIcon("mdi-content-copy"), visible: String(context.rowData.target ?? "") !== ""},
                failure: {
                    name: "Show Last Failure",
                    icon: contextMenuIcon("mdi-alert-circle-outline"),
                    visible: Boolean(context.rowData.exception)
                }
            }),
            callback: (key, context) => {
                if (key === "copy") {
                    copyToClipboard(context.rowData.target);
                } else if (key === "failure") {
                    const exception = context.rowData.exception;
                    PalantirDialogs.error(`${context.rowData.task} Failed`, [exception?.type, exception?.message].filter(Boolean).join(": "));
                }
            }
        });
    }

    /**
     * Read the scheduled tasks and show them.
     *
     * @returns {*} the request
     */
    static read() {
        return $.get(CasActuatorEndpoints.scheduledTasks(), response => {
            PalantirScheduledTasks.table.clear();
            for (const [kind, tasks] of Object.entries(response)) {
                if (Array.isArray(tasks)) {
                    tasks.forEach(task => PalantirScheduledTasks.table.row.add(PalantirScheduledTasks.row(kind, task)));
                }
            }
            PalantirScheduledTasks.table.draw();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    static row(kind, task) {
        const target = task.runnable?.target ?? "";
        const lastExecution = task.lastExecution ?? {};
        return {
            type: kind,
            task: target ? getLastTwoWords(target) : camelcaseToTitleCase(kind ?? "Scheduled Task"),
            target,
            expression: task.expression ?? null,
            trigger: task.trigger ?? null,
            initialDelay: task.initialDelay ?? null,
            interval: task.interval ?? null,
            lastStatus: lastExecution.status ?? "NONE",
            lastExecution: lastExecution.time ?? null,
            nextExecution: task.nextExecution?.time ?? null,
            exception: lastExecution.exception ?? null
        };
    }

    static typeChip(value) {
        return palantirHtml`<span class="scheduled-task-type">${camelcaseToTitleCase(value ?? "Unknown")}</span>`;
    }

    static target(value) {
        return value
            ? palantirHtml`<code class="scheduled-task-target" title="${value}">${value}</code>`
            : "-";
    }

    static duration(value) {
        const millis = PalantirDurations.millis(value);
        if (millis !== null) {
            return PalantirDurations.exact(millis);
        }
        return value === undefined || value === null || value === "" ? "-" : escapePalantirMarkup(value);
    }

    static status(status, exception) {
        const value = status ?? "NONE";
        const style = Object.hasOwn(PalantirScheduledTasks.STATUSES, value) ? PalantirScheduledTasks.STATUSES[value] : "scheduled-task-status-none";
        return palantirHtml`<span class="scheduled-task-status ${style}" title="${exception?.message ?? exception?.type ?? value}">
                    ${value}
                </span>`;
    }
}

/**
 * Render thread-state counts onto the thread dump chart.
 *
 * @param threadStates counts keyed by thread state
 */
function updateThreadDumpChart(threadStates) {
    if (!PalantirThreadDump.threadDumpChart) {
        return;
    }
    PalantirThreadDump.threadDumpChart.data.labels = Object.keys(threadStates);
    const values = Object.values(threadStates);
    PalantirThreadDump.threadDumpChart.data.datasets[0] = {
        label: `${values.reduce((sum, value) => sum + value, 0)} Threads`,
        data: values
    };
    PalantirThreadDump.threadDumpChart.resize();
    PalantirThreadDump.threadDumpChart.update();
}

async function initializeJvmMetrics() {
    function fetchJvmThreadMetric(metricName) {
        return new Promise((resolve, reject) =>
            $.get(`${CasActuatorEndpoints.metrics()}/${encodeURIComponent(metricName)}`, response => resolve(response.measurements[0].value)).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                reject(xhr);
            })
        );
    }

    async function fetchJvmThreadsMetrics() {
        const promises = [
            "jvm.threads.daemon",
            "jvm.threads.live",
            "jvm.threads.peak",
            "jvm.threads.started",
            "jvm.threads.states"
        ].map(metric => fetchJvmThreadMetric(metric));
        const results = await Promise.all(promises);
        return results.map(result => Number(result));
    }

    if (!CasActuatorEndpoints.metrics() || !PalantirThreadDump.jvmThreadsChart) {
        return;
    }
    const payload = await fetchJvmThreadsMetrics();
    PalantirThreadDump.jvmThreadsChart.data.datasets[0].data = payload;
    PalantirThreadDump.jvmThreadsChart.resize();
    PalantirThreadDump.jvmThreadsChart.update();
}

/**
 * Save a thread dump taken now as text, the way the JVM prints one, to read it with the usual tools.
 *
 * @returns {Promise<void>} resolved once it is saved, or said that it could not be
 */
async function downloadPalantirThreadDump() {
    try {
        const response = await fetch(CasActuatorEndpoints.threadDump(), {
            credentials: "include",
            redirect: "manual",
            headers: {"Accept": "text/plain"}
        });
        if (!response.ok) {
            throw new Error(response.type === "opaqueredirect"
                ? "CAS did not answer with a thread dump, and your session may have expired."
                : `CAS answered ${response.status} ${response.statusText}`.trim());
        }
        const stamp = new Date().toISOString().replace(/\.\d+Z$/, "Z").replace(/:/g, "-");
        savePalantirFile(await response.blob(), `threaddump-${stamp}.txt`);
    } catch (error) {
        console.debug("The thread dump could not be downloaded", error);
        await PalantirDialogs.error("The Thread Dump Could Not Be Downloaded", error);
    }
}

/**
 * The JVM threads chart configuration.
 *
 * Built fresh on every call because Chart.js takes ownership of the object it is handed.
 *
 * @returns {object} a new Chart.js configuration for the JVM threads chart
 */
function jvmThreadsChartConfiguration() {
    return {
        type: "bar",
        data: {
            labels: ["Daemon", "Live", "Peak", "Started", "States"],
            datasets: [{
                label: "JVM Thread Types",
                data: [0, 0, 0, 0, 0],
                fill: true,
                borderWidth: 2
            }]
        },
        options: {
            responsive: true,
            maintainAspectRatio: false,
            scales: {
                y: {
                    beginAtZero: true,
                    stacked: true,
                    ticks: {
                        precision: 0
                    }
                },
                x: {
                    stacked: true,
                    grid: {
                        display: false
                    }
                }
            }
        }
    };
}

/**
 * Charts owned by the Tasks tab.
 */
async function initializeTasksCharts() {
    PalantirThreadDump.threadDumpChart = createPalantirChart("threadDumpChart", {
        type: "bar",
        options: {
            responsive: true,
            maintainAspectRatio: false,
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

    PalantirThreadDump.jvmThreadsChart = createPalantirChart("jvmThreadsChart", jvmThreadsChartConfiguration());
}
