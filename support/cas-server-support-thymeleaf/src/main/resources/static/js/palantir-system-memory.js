/* Memory, memory pools and heap dump analysis, as the System page shows them. */

function formatMemoryBytes(value) {
    if (!Number.isFinite(value)) {
        return "N/A";
    }
    if (value < 0) {
        return "Unlimited";
    }
    const units = ["B", "KB", "MB", "GB", "TB"];
    let unitIndex = 0;
    let result = value;
    while (result >= 1024 && unitIndex < units.length - 1) {
        result /= 1024;
        unitIndex++;
    }
    const precision = unitIndex === 0 ? 0 : 1;
    return `${result.toFixed(precision)} ${units[unitIndex]}`;
}

function formatMemoryPercent(value) {
    if (!Number.isFinite(value)) {
        return "N/A";
    }
    return `${Math.round(value)}%`;
}

function memoryUsagePercent(used, max) {
    if (!Number.isFinite(used) || !Number.isFinite(max) || max <= 0) {
        return null;
    }
    return Math.min(100, Math.max(0, (used / max) * 100));
}

function memoryMetricUrl(metricName, tags = []) {
    const params = new URLSearchParams();
    tags.forEach(tag => params.append("tag", tag));
    const query = params.toString();
    return `${CasActuatorEndpoints.metrics()}/${encodeURIComponent(metricName)}${query ? `?${query}` : ""}`;
}

async function getMemoryMetricValue(metricName, tags = []) {
    return new Promise(resolve => {
        $.get(memoryMetricUrl(metricName, tags), response => {
            const measurement = response.measurements?.find(entry => entry.statistic === "VALUE")
                ?? response.measurements?.[0];
            const value = Number(measurement?.value);
            resolve(Number.isFinite(value) ? value : null);
        }).fail((xhr, status, error) => {
            console.debug(`Unable to fetch ${metricName}`, error);
            resolve(null);
        });
    });
}

/**
 * Read the untagged jvm.memory.used metric, which carries both the aggregate measurement and
 * the list of memory pool ids in its availableTags. One request answers both questions.
 *
 * @returns {Promise<{names: string[]}>} the memory pool ids, empty when unavailable
 */
async function getMemoryPoolNames() {
    return new Promise(resolve => {
        $.get(memoryMetricUrl("jvm.memory.used"), response => {
            const idTag = response.availableTags?.find(entry => entry.tag === "id");
            resolve(idTag?.values ?? []);
        }).fail((xhr, status, error) => {
            console.debug("Unable to fetch memory pool names", error);
            resolve([]);
        });
    });
}

function getHeapDumpAnalysisEntries(response) {
    const entries = response?.classesByRetainedSize
        ?? response?.classesByShallowSize
        ?? response?.classes
        ?? response?.topClasses
        ?? response?.histogram
        ?? response?.entries
        ?? response?.data
        ?? [];
    return Array.isArray(entries) ? entries : [];
}

function normalizeHeapDumpEntry(entry) {
    const retainedSize = Number(entry.retainedSizeBytes ?? entry.retainedSize ?? entry.retainedBytes);
    const shallowSize = Number(entry.shallowSizeBytes ?? entry.shallowSize ?? entry.bytes ?? entry.size);
    const instances = Number(entry.instanceCount ?? entry.instances ?? entry.objects ?? entry.count ?? 0);
    const averageShallowSize = Number(entry.averageShallowSizeBytes ?? entry.averageShallowSize ?? entry.avgShallowSize);
    const averageRetainedSize = Number(entry.averageRetainedSizeBytes ?? entry.averageRetainedSize ?? entry.avgRetainedSize);
    const retainedToShallowRatio = Number(entry.retainedToShallowRatio ?? entry.retainedShallowRatio ?? entry.retainedRatio);
    return {
        className: entry.className ?? entry.class ?? entry.name ?? "",
        instances: Number.isFinite(instances) ? instances : 0,
        retained: Number.isFinite(retainedSize) && retainedSize > 0
            ? retainedSize
            : (Number.isFinite(shallowSize) ? shallowSize : 0),
        averageShallowSize: Number.isFinite(averageShallowSize) && averageShallowSize >= 0 ? averageShallowSize : null,
        averageRetainedSize: Number.isFinite(averageRetainedSize) && averageRetainedSize >= 0 ? averageRetainedSize : null,
        retainedToShallowRatio: Number.isFinite(retainedToShallowRatio) && retainedToShallowRatio >= 0 ? retainedToShallowRatio : null
    };
}

function formatNumber(value) {
    return Number(value || 0).toLocaleString();
}

function formatHeapDumpRatio(value) {
    return Number.isFinite(value) ? `${value.toFixed(2)}x` : "N/A";
}

function getHeapDumpTotalObjects(response, entries) {
    const total = Number(response?.totalObjects ?? response?.objects ?? response?.objectCount);
    return Number.isFinite(total)
        ? total
        : entries.reduce((sum, entry) => sum + entry.instances, 0);
}

function getHeapDumpTotalBytes(response, entries) {
    const total = Number(response?.totalRetainedSize ?? response?.totalBytes ?? response?.retainedSize ?? response?.bytes);
    return Number.isFinite(total)
        ? total
        : entries.reduce((sum, entry) => sum + entry.retained, 0);
}

function renderHeapDumpRetainedCell(entry) {
    const width = Math.max(0, Math.min(100, Number(entry.retainedWidth ?? 0)));
    return `
        <div class="heap-dump-retained-cell">
            <span class="heap-dump-retained-bar">
                <span data-palantir-style="width:${width}%"></span>
            </span>
            <span>${formatMemoryBytes(entry.retained)}</span>
        </div>`;
}

/**
 * Have CAS analyze its heap on the server: its class histogram, read in seconds, or with retained sizes a heap dump it
 * takes and analyzes, so the dump never travels to the browser.
 *
 * @param retained whether to work out retained sizes, which takes a heap dump and can take minutes
 * @returns {Promise<object>} the analysis
 */
async function analyzeCurrentHeap(retained) {
    const endpoint = new URL(`${CasActuatorEndpoints.heapDumpAnalysis()}/current`, window.location.href);
    endpoint.searchParams.set("retained", String(retained));
    const response = await fetch(endpoint.toString(), {
        method: "POST",
        credentials: "include",
        headers: {
            Accept: "application/json"
        }
    });
    if (response.status === 409) {
        throw {status: 409, message: "CAS is analyzing another heap dump. Try again once it is done."};
    }
    if (!response.ok) {
        throw {status: response.status, message: "CAS could not take and analyze a heap dump."};
    }
    return response.json();
}

/**
 * Have CAS analyze a heap dump file chosen from this computer.
 *
 * @param heapDump the file
 * @param retained whether to work out retained sizes, which can take minutes
 * @returns {Promise<object>} the analysis
 */
async function analyzeHeapDumpFile(heapDump, retained) {
    const formData = new FormData();
    formData.append("file", heapDump, heapDump.name || "heapdump.hprof");
    const endpoint = new URL(CasActuatorEndpoints.heapDumpAnalysis(), window.location.href);
    endpoint.searchParams.set("retained", String(retained));
    const response = await fetch(endpoint.toString(), {
        method: "POST",
        credentials: "include",
        headers: {
            Accept: "application/json"
        },
        body: formData
    });
    if (response.status === 409) {
        throw {status: 409, message: "CAS is analyzing another heap dump. Try again once it is done."};
    }
    if (!response.ok) {
        throw {status: response.status, message: "Unable to analyze heap dump."};
    }
    return response.json();
}

/**
 * Show that CAS is analyzing its heap, with what it is doing and how long it has been at it, since CAS reports no
 * progress of its own.
 *
 * @param message what CAS is doing
 * @param hint what to expect, such as how long it may take
 */
function showHeapDumpAnalysisProgress(message, hint) {
    const started = Date.now();
    let timer = null;
    Swal.fire({
        title: "Heap Dump Analysis",
        html: palantirHtml`
            <div class="heap-dump-swal-progress">
                <div class="heap-dump-swal-progress-message">${message}</div>
                <div class="heap-dump-swal-progress-elapsed">Elapsed <strong id="heapDumpAnalysisElapsed">0 s</strong></div>
                <small class="heap-dump-swal-progress-hint">${hint}</small>
            </div>`,
        allowOutsideClick: false,
        allowEscapeKey: false,
        showConfirmButton: false,
        didOpen: () => {
            Swal.showLoading();
            timer = setInterval(() => {
                const elapsed = document.getElementById("heapDumpAnalysisElapsed");
                if (elapsed) {
                    const seconds = Math.floor((Date.now() - started) / 1000);
                    elapsed.textContent = seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min ${seconds % 60} s`;
                }
            }, 1000);
        },
        didDestroy: () => clearInterval(timer)
    });
}

function getHeapDumpAnalysisErrorMessage(error) {
    if (error?.message) {
        return error.message;
    }
    if (error?.status) {
        return `HTTP error: ${error.status}`;
    }
    return "Unable to analyze heap dump.";
}

function renderLiveMemoryCard(title, icon, colorClass, values, caption) {
    if (!Number.isFinite(values.used) && !Number.isFinite(values.committed)) {
        return "";
    }

    const max = Number.isFinite(values.max) && values.max >= 0 ? values.max : null;
    const barLimit = max ?? values.committed;
    const usage = memoryUsagePercent(values.used, barLimit);
    const width = usage === null ? 0 : usage;
    const footer = max !== null && usage !== null
        ? `${formatMemoryPercent(usage)} of max used`
        : caption;

    return `
        <div class="live-memory-card">
            <div class="live-memory-card-title">
                <i class="mdi ${icon} ${colorClass}" aria-hidden="true"></i>
                ${title}
            </div>
            <div class="live-memory-primary">
                <span>Used</span>
                <strong>${formatMemoryBytes(values.used)}</strong>
            </div>
            <div class="live-memory-progress">
                <span class="live-memory-progress-fill ${colorClass}" data-palantir-style="width:${width}%"></span>
            </div>
            <div class="live-memory-stats">
                <div><span>Used</span><strong>${formatMemoryBytes(values.used)}</strong></div>
                <div><span>Committed</span><strong>${formatMemoryBytes(values.committed)}</strong></div>
                <div><span>Max</span><strong>${formatMemoryBytes(values.max)}</strong></div>
            </div>
            <div class="live-memory-caption">${footer}</div>
        </div>`;
}

function renderLiveMemoryPoolRow(pool) {
    const usage = memoryUsagePercent(pool.used, pool.max);
    const usageClass = usage !== null && usage >= 80 ? "warning" : "heap";
    const width = usage === null ? 0 : usage;
    const usageLabel = usage === null ? "N/A" : formatMemoryPercent(usage);

    return {
        0: `${palantirCode(pool.name)}`,
        1: formatMemoryBytes(pool.used),
        2: formatMemoryBytes(pool.committed),
        3: formatMemoryBytes(pool.max),
        4: `
            <div class="live-memory-pool-usage">
                <span class="live-memory-pool-bar">
                    <span class="live-memory-pool-fill ${usageClass}" data-palantir-style="width:${width}%"></span>
                </span>
                <span>${usageLabel}</span>
            </div>`
    };
}

/**
 * The heap dump panel: download a heap dump, or have CAS analyze one it takes now or one uploaded from a file, and
 * list the classes that retain the most memory.
 */
class PalantirHeapDump {
    static heapDumpAnalysisEntries = [];

    static retainedSizes = true;

    static heapDumpClassesTable = null;

    /**
     * Build the tables of this part of the System page.
     */
    static initialize() {
        PalantirHeapDump.heapDumpClassesTable = palantirDataTable($("#heapDumpClassesTable"), {
            deferRender: true,
            order: [[0, "asc"]],
            columns: [
                {data: "rank", width: "3rem", className: "text-end text-muted"},
                {
                    data: "className",
                    render: (data, type) => type === "display"
                        ? `${palantirCode(data)}`
                        : data
                },
                {
                    data: "instances",
                    className: "text-end",
                    render: (data, type) => type === "display"
                        ? formatNumber(data)
                        : data
                },
                {
                    data: "retained",
                    width: "22rem",
                    render: (data, type, row) => type === "display"
                        ? renderHeapDumpRetainedCell(row)
                        : data
                },
                {
                    data: "averageShallowSize",
                    className: "text-end",
                    render: (data, type) => type === "display"
                        ? formatMemoryBytes(data)
                        : data
                },
                {
                    data: "averageRetainedSize",
                    className: "text-end",
                    render: (data, type) => type === "display"
                        ? formatMemoryBytes(data)
                        : data
                },
                {
                    data: "retainedToShallowRatio",
                    className: "text-end",
                    render: (data, type) => type === "display"
                        ? formatHeapDumpRatio(data)
                        : data
                }
            ]
        });
    }

    static renderHeapDumpClasses(entries) {
        const filtered = entries.slice(0, 50);
        const maxRetained = Math.max(...filtered.map(entry => entry.retained), 0);

        PalantirHeapDump.heapDumpClassesTable.clear();
        filtered.forEach((entry, index) => {
            const width = maxRetained > 0 ? Math.max(2, (entry.retained / maxRetained) * 100) : 0;
            PalantirHeapDump.heapDumpClassesTable.row.add({
                rank: index + 1,
                className: entry.className,
                instances: entry.instances,
                retained: entry.retained,
                retainedWidth: width,
                averageShallowSize: entry.averageShallowSize,
                averageRetainedSize: entry.averageRetainedSize,
                retainedToShallowRatio: entry.retainedToShallowRatio
            });
        });
        PalantirHeapDump.heapDumpClassesTable.draw();
        PalantirHeapDump.heapDumpClassesTable.columns.adjust();
    }

    static async refreshHeapDumpAnalysis(file = null) {
        if (!CasActuatorEndpoints.heapDumpAnalysis()) {
            hideElements($("#heapDumpAnalysisContainer"));
            return;
        }
        PalantirHeapDump.heapDumpClassesTable.clear();
        const refreshButton = $("#refreshHeapDumpAnalysisButton, #analyzeHeapDumpFileButton");
        refreshButton.prop("disabled", true);
        const retained = $("#heapDumpRetainedSizes").is(":checked");
        const hint = retained
            ? "Working out retained sizes can take minutes on a large heap."
            : "Without retained sizes this takes seconds.";
        if (file === null) {
            showHeapDumpAnalysisProgress(retained ? "CAS is taking a heap dump and analyzing it…" : "CAS is counting the instances of each class…", hint);
        } else {
            showHeapDumpAnalysisProgress(`CAS is analyzing ${file.name}…`, hint);
        }

        try {
            const response = file === null ? await analyzeCurrentHeap(retained) : await analyzeHeapDumpFile(file, retained);
            PalantirHeapDump.retainedSizes = response?.retainedSizes !== false;
            $("#heapDumpSizeColumn").text(PalantirHeapDump.retainedSizes ? "Retained" : "Shallow");
            PalantirHeapDump.heapDumpAnalysisEntries = getHeapDumpAnalysisEntries(response)
                .map(normalizeHeapDumpEntry)
                .filter(entry => entry.className && entry.retained > 0)
                .sort((a, b) => b.retained - a.retained);

            if (PalantirHeapDump.heapDumpAnalysisEntries.length === 0) {
                $("#heapDumpAnalysisStatus").text("Heap dump analysis returned no class histogram data.");
                PalantirHeapDump.renderHeapDumpClasses(PalantirHeapDump.heapDumpAnalysisEntries);
                PalantirDialogs.info("No Results", "Heap dump analysis returned no class histogram data.");
                return;
            }

            const totalObjects = getHeapDumpTotalObjects(response, PalantirHeapDump.heapDumpAnalysisEntries);
            const totalBytes = getHeapDumpTotalBytes(response, PalantirHeapDump.heapDumpAnalysisEntries);
            $("#heapDumpClassesSummary").text(`${formatNumber(totalObjects)} objects · ${formatMemoryBytes(totalBytes)}`);
            response.bigObjects === true
                ? showElements($("#heapDumpBigObjectsBadge"))
                : hideElements($("#heapDumpBigObjectsBadge"));
            response.collectionBloat === true
                ? showElements($("#heapDumpCollectionBloatBadge"))
                : hideElements($("#heapDumpCollectionBloatBadge"));
            PalantirHeapDump.renderHeapDumpClasses(PalantirHeapDump.heapDumpAnalysisEntries);
            $("#heapDumpAnalysisStatus").text(`Updated ${new Date().toLocaleTimeString()}`);
            showElements($("#heapDumpAnalysisContainer"));
            Swal.close();
        } catch (error) {
            console.debug("Unable to fetch heap dump analysis data", error);
            $("#heapDumpAnalysisStatus").text("Unable to analyze heap dump.");
            PalantirDialogs.error("The Heap Dump Could Not Be Analyzed", getHeapDumpAnalysisErrorMessage(error));
        } finally {
            refreshButton.prop("disabled", false);
        }
    }

    /**
     * Save a heap dump CAS takes now as a file.
     */
    static configureHeapDumpDownload() {
        $("#downloadHeapDumpButton").off("click").on("click", async () => {
            const button = $("#downloadHeapDumpButton").prop("disabled", true);
            try {
                const response = await fetch(CasActuatorEndpoints.heapDump(), {credentials: "include"});
                if (!response.ok) {
                    throw new Error(`The heap dump endpoint answered ${response.status}`);
                }
                savePalantirFile(await response.blob(), "heapdump");
            } catch (error) {
                console.error("The heap dump could not be downloaded:", error);
                notyf.error("The heap dump could not be downloaded.");
            } finally {
                button.prop("disabled", false);
            }
        });
    }

    static async configureHeapDumpAnalysis() {
        PalantirHeapDump.configureHeapDumpDownload();
        if (!CasActuatorEndpoints.heapDumpAnalysis()) {
            hideElements($("#heapDumpAnalysisContainer"));
            return;
        }

        showElements($("#heapDumpAnalysisContainer"));
        $("#refreshHeapDumpAnalysisButton").off("click").on("click", () => PalantirHeapDump.refreshHeapDumpAnalysis());
        $("#analyzeHeapDumpFileButton").off("click").on("click", () => $("#analyzeHeapDumpFileInput").val("").trigger("click"));
        $("#analyzeHeapDumpFileInput").off("change").on("change", event => {
            const file = event.target.files?.[0];
            if (file) {
                PalantirHeapDump.refreshHeapDumpAnalysis(file);
            }
        });

        if (PalantirHeapDump.heapDumpAnalysisEntries.length === 0) {
            PalantirHeapDump.heapDumpClassesTable.clear().draw();
        }
    }
}

/**
 * Live memory: the heap and non-heap use and the memory pools, from the metrics endpoint.
 */
class PalantirLiveMemory {
    static liveMemoryPoolsTable = null;

    /**
     * Build the tables of this part of the System page.
     */
    static initialize() {
        PalantirLiveMemory.liveMemoryPoolsTable = palantirDataTable($("#systemLiveMemoryPoolsTable"));
    }

    static async configureLiveMemory() {
        if (!CasActuatorEndpoints.metrics()) {
            PalantirLiveMemory.liveMemoryPoolsTable.clear().draw();
            hideElements($("#systemLiveMemoryContainer"));
            return;
        }
        if (!$("#systemLiveMemoryContainer").is(":visible") && PalantirLiveMemory.liveMemoryPoolsTable.data().count() > 0) {
            return;
        }

        const [heapUsed, heapCommitted, heapMax, nonHeapUsed, nonHeapCommitted, nonHeapMax, poolNames] = await Promise.all([
            getMemoryMetricValue("jvm.memory.used", ["area:heap"]),
            getMemoryMetricValue("jvm.memory.committed", ["area:heap"]),
            getMemoryMetricValue("jvm.memory.max", ["area:heap"]),
            getMemoryMetricValue("jvm.memory.used", ["area:nonheap"]),
            getMemoryMetricValue("jvm.memory.committed", ["area:nonheap"]),
            getMemoryMetricValue("jvm.memory.max", ["area:nonheap"]),
            getMemoryPoolNames()
        ]);

        const summaryCards = [
            renderLiveMemoryCard("Heap Memory", "mdi-database", "heap", {
                used: heapUsed,
                committed: heapCommitted,
                max: heapMax
            }, "Heap usage"),
            renderLiveMemoryCard("Non-Heap Memory", "mdi-memory", "nonheap", {
                used: nonHeapUsed,
                committed: nonHeapCommitted,
                max: nonHeapMax
            }, "Metaspace, code cache, and JIT buffers")
        ].filter(card => card.length > 0);

        const poolMetrics = await Promise.all(poolNames.map(async name => {
            const [used, committed, max] = await Promise.all([
                getMemoryMetricValue("jvm.memory.used", [`id:${name}`]),
                getMemoryMetricValue("jvm.memory.committed", [`id:${name}`]),
                getMemoryMetricValue("jvm.memory.max", [`id:${name}`])
            ]);
            return {name, used, committed, max};
        }));
        const pools = poolMetrics.filter(pool => Number.isFinite(pool.used));

        if (summaryCards.length === 0 && pools.length === 0) {
            PalantirLiveMemory.liveMemoryPoolsTable.clear().draw();
            hideElements($("#systemLiveMemoryContainer"));
            return;
        }

        $("#systemLiveMemorySummary").html(summaryCards.join(""));
        showElements($("#systemLiveMemoryContainer"));
        if (pools.length > 0) {
            showElements($("#systemLiveMemoryPoolsSection"));
            PalantirLiveMemory.liveMemoryPoolsTable.clear();
            pools.forEach(pool => PalantirLiveMemory.liveMemoryPoolsTable.row.add(renderLiveMemoryPoolRow(pool)));
            PalantirLiveMemory.liveMemoryPoolsTable.draw();
            PalantirLiveMemory.liveMemoryPoolsTable.columns.adjust();
        } else {
            PalantirLiveMemory.liveMemoryPoolsTable.clear().draw();
            hideElements($("#systemLiveMemoryPoolsSection"));
        }
    }
}
