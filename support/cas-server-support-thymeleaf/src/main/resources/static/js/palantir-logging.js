/**
 * The Logging page: the loggers and their levels, read once or when asked, and the log streams, polled while they show.
 */
async function initializeLoggingOperations() {
    PalantirLoggers.initialize();
    if (PalantirLogStreams.available()) {
        PalantirLogStreams.initialize();
    } else {
        hideElements($("#loggingDataStreamOps").parent());
    }
}

/**
 * The loggers CAS knows, each with a level that can be changed at once, set back to the level it inherits, or given to a
 * new logger. Levels last until CAS restarts.
 */
class PalantirLoggers {
    static LEVELS = Object.freeze(["TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF"]);

    static table = null;

    static refresh = () => Promise.resolve(null);

    /**
     * Build the table, its New button, its reset buttons and row menu, and read the loggers.
     */
    static initialize() {
        const toolbar = document.createElement("div");
        toolbar.innerHTML = palantirHtml`
            <button type="button" id="newLoggerButton" class="mdc-button mdc-button--raised" data-palantir-write="loggers">
                <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-plus" aria-hidden="true"></i>New</span>
            </button>`;
        PalantirLoggers.table = palantirDataTable($("#loggersTable"), {
            deferRender: true,
            layout: {
                topStart: toolbar
            },
            pageLength: 25,
            columnDefs: [
                {className: "palantir-logger-level-column", targets: 1}
            ]
        });
        $("#loggersTable").off("click.loggerReset").on("click.loggerReset", "[data-logger-reset]",
            event => PalantirLoggers.reset(String($(event.currentTarget).attr("data-logger-reset"))));
        initializeDataTableContextMenu({
            table: PalantirLoggers.table,
            selector: "#loggersTable tbody tr",
            items: context => ({
                copy: {name: "Copy Logger Name", icon: contextMenuIcon("mdi-content-copy")},
                reset: {
                    name: "Use the Inherited Level",
                    write: "loggers",
                    icon: contextMenuIcon("mdi-backup-restore"),
                    visible: context.rowData.name.toLowerCase() !== "root" && Boolean(CasActuatorEndpoints.loggers())
                }
            }),
            callback: (key, context) => {
                if (key === "copy") {
                    copyToClipboard(context.rowData.name);
                } else if (key === "reset") {
                    PalantirLoggers.reset(context.rowData.name);
                }
            }
        });
        PalantirLoggers.refresh = PalantirReadStatus.track("#logconfiguration-tab", "the loggers", () => PalantirLoggers.read());
        window.addEventListener(palantirPollingContextEvent, () => PalantirLoggers.refresh());
    }

    /**
     * Read the loggers and show them, while their panel shows.
     *
     * @returns {*} the request, or nothing when the panel is not shown or there is no endpoint
     */
    static read() {
        if (!isPalantirPollingContextActive(Tabs.LOGGING, "#logconfiguration-tab") || !CasActuatorEndpoints.loggingConfig()) {
            return null;
        }
        return $.get(CasActuatorEndpoints.loggingConfig(), response => {
            PalantirLoggers.table.clear();
            for (const logger of response.loggers) {
                PalantirLoggers.table.row.add({
                    0: palantirCode(logger.name),
                    1: PalantirLoggers.levelCell(logger),
                    name: String(logger.name)
                });
            }
            PalantirLoggers.table.draw();
            $("#newLoggerButton").off().on("click", () => PalantirLoggers.create());
            PalantirLoggers.bindLevels();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    static levelClass(level) {
        return `palantir palantir-logger-select is-${String(level ?? "").toLowerCase()}`;
    }

    static levelCell(logger) {
        const name = logger.name;
        return palantirHtml`<span class="palantir-logger-level"><select data-logger="${name}" data-palantir-write="loggers" name="loggerLevelSelect"
                            class="${PalantirLoggers.levelClass(logger.level)}" aria-label="Level of ${name}">
                        ${PalantirLoggers.LEVELS.map(level => palantirHtml`<option ${logger.level === level ? "selected" : ""} value="${level}">${level}</option>`)}
                    </select>
                    ${String(name).toLowerCase() !== "root" && palantirHtml`<button type="button" class="palantir-icon-button palantir-logger-reset" data-logger-reset="${name}"
                            data-palantir-write="loggers" title="Use the level this logger inherits from its parent"
                            aria-label="Reset ${name} to Its Inherited Level">
                        <i class="mdi mdi-backup-restore" aria-hidden="true"></i>
                    </button>`}</span>`;
    }

    /**
     * Set a logger's level in CAS when its select changes, and put the select back when CAS refuses.
     */
    static bindLevels() {
        $("select[name=loggerLevelSelect]").each((index, select) => {
            select.dataset.level = select.value;
        }).off().on("change", function () {
            if (!CasActuatorEndpoints.loggers()) {
                return;
            }
            const select = $(this);
            const level = select.val();
            PalantirLoggers.setLevel(select.data("logger"), level)
                .then(() => {
                    this.dataset.level = level;
                    select.attr("class", PalantirLoggers.levelClass(level));
                }, xhr => {
                    console.error("Failed", xhr);
                    select.val(this.dataset.level);
                    PalantirLoggers.refused(xhr);
                });
        });
    }

    static setLevel(logger, level) {
        return Promise.resolve($.ajax({
            url: `${CasActuatorEndpoints.loggers()}/${encodeURIComponent(logger)}`,
            type: "POST",
            contentType: "application/json",
            data: JSON.stringify({configuredLevel: level})
        }));
    }

    static refused(xhr) {
        if (xhr?.statusText !== PALANTIR_READ_ONLY) {
            displayBanner(xhr);
        }
    }

    /**
     * Ask for the name and level of a logger, and set that level in CAS at once, so the logger exists in CAS rather than
     * only on this page; the loggers are then read again and the new one shown. A logger CAS already lists gets the
     * level too. The level lasts until CAS restarts.
     */
    static async create() {
        if (!CasActuatorEndpoints.loggers()) {
            return;
        }
        const result = await PalantirDialogs.confirm({
            input: "text",
            inputAttributes: {
                autocapitalize: "off",
                "aria-label": "Logger name"
            },
            confirmButtonText: "Create Logger",
            denyButtonText: "Cancel",
            title: "What's the Name of the New Logger?",
            text: "Pick one of the loggers CAS knows, or type any name. CAS uses the level at once, until it restarts.",
            didOpen: popup => {
                const style = value => `${PalantirLoggers.levelClass(value)} palantir-new-logger-level`;
                const level = $("<select>", {id: "newLoggerLevel", class: style("DEBUG"), title: "Level", "aria-label": "Level of the new logger"})
                    .append(PalantirLoggers.LEVELS.map(value => $("<option>", {value, text: value, selected: value === "DEBUG"})))
                    .on("change", event => {
                        event.currentTarget.className = style(event.currentTarget.value);
                    });
                popup.classList.add("palantir-new-logger");
                $(Swal.getInput()).after(level);
                suggestPalantirLoggerNames(Swal.getInput(), popup);
            },
            preConfirm: name => {
                const trimmed = String(name ?? "").trim();
                if (trimmed === "") {
                    Swal.showValidationMessage("Enter the name of a logger.");
                    return false;
                }
                return {name: trimmed, level: String($("#newLoggerLevel").val() ?? "DEBUG")};
            }
        });
        if (!result.isConfirmed || !result.value) {
            return;
        }
        const {name, level} = result.value;
        try {
            await PalantirLoggers.setLevel(name, level);
        } catch (xhr) {
            PalantirLoggers.refused(xhr);
            return;
        }
        notyf.success(`${name} now logs at ${level}.`);
        await PalantirLoggers.refresh();
        PalantirLoggers.table.search(name).draw();
    }

    /**
     * Let a logger use the level it inherits from its parent again, rather than a level set for it.
     *
     * @param logger the name of the logger
     */
    static async reset(logger) {
        if (!CasActuatorEndpoints.loggers()) {
            return;
        }
        try {
            await PalantirLoggers.setLevel(logger, null);
            notyf.success(`${logger} now uses the level it inherits.`);
            PalantirLoggers.refresh();
        } catch (xhr) {
            PalantirLoggers.refused(xhr);
        }
    }
}

/**
 * The log streams: the latest entries of every log source CAS offers (CloudWatch, Google Cloud, CAS), merged by time, and
 * the log file, followed the way <code>tail -f</code> does. Both are polled while the panel shows.
 */
class PalantirLogStreams {
    static sources = [];

    static scroll = null;

    static file = {offset: null, total: null, text: "", decoder: new TextDecoder()};

    static available() {
        return [CasActuatorEndpoints.cloudWatchLogs(), CasActuatorEndpoints.gcpLogs(), CasActuatorEndpoints.loggingConfig(), CasActuatorEndpoints.logFile()]
            .some(endpoint => endpoint !== undefined);
    }

    /**
     * Find the log sources, start polling them and the log file, and bind the download.
     */
    static initialize() {
        PalantirLogStreams.scroll = new mdc.switchControl.MDCSwitch(document.getElementById("scrollLogsButton"));
        PalantirLogStreams.scroll.selected = true;
        if (!CasActuatorEndpoints.logFile()) {
            hideElements($("#logFileStream").parent());
        }
        PalantirLogStreams.sources = [
            {label: "CloudWatch", endpoint: CasActuatorEndpoints.cloudWatchLogs()},
            {label: "Google Cloud", endpoint: CasActuatorEndpoints.gcpLogs()},
            {label: "CAS", endpoint: CasActuatorEndpoints.loggingConfig()}
        ].filter(source => source.endpoint);
        const refresh = PalantirPolling.every("log streams",
            () => Promise.all([PalantirLogStreams.readEntries(), PalantirLogStreams.readFile()])
                .then(answers => answers.includes(false) ? false : answers.every(answer => answer === null) ? null : true),
            {tab: Tabs.LOGGING, panel: "#logdatastream-tab", status: "#logdatastream-tab"});
        refresh();
        $("#downloadLogsButton").off().on("click", () => PalantirLogStreams.download());
    }

    /**
     * Read the latest entries of one log source, each marked with the source.
     *
     * @param source the log source, with its label and endpoint
     * @param level the lowest level to read
     * @param count how many of the latest entries to read
     * @returns {Promise<object[]|null>} the entries, or null when the source could not be read
     */
    static readSource(source, level, count) {
        return new Promise(resolve => $.ajax({
            url: `${source.endpoint}/stream?level=${encodeURIComponent(level)}&count=${encodeURIComponent(count)}`,
            type: "GET",
            dataType: "json",
            success: logEvents => resolve((Array.isArray(logEvents) ? logEvents : []).map(log => ({...log, source: source.label}))),
            error: (xhr, status, error) => {
                console.error(`Streaming logs from ${source.label} failed:`, error);
                resolve(null);
            }
        }));
    }

    /**
     * Show the latest entries of every log source, merged by time and, when there are several sources, marked with
     * the source each came from. What is shown is what the download saves.
     *
     * @returns {Promise<boolean|null>} true once read, false when no source could be read, null when not shown
     */
    static async readEntries() {
        const sources = PalantirLogStreams.sources;
        if (sources.length === 0 || !isPalantirPollingContextActive(Tabs.LOGGING, "#logdatastream-tab")) {
            return null;
        }
        const level = $("#logLevelFilter").val();
        const count = Number($("#logCountFilter").val()) || 25;
        const answers = await Promise.all(sources.map(source => PalantirLogStreams.readSource(source, level, count)));
        if (answers.every(answer => answer === null)) {
            return false;
        }
        const logEvents = answers.filter(Array.isArray).flat()
            .sort((left, right) => new Date(left.timestamp).getTime() - new Date(right.timestamp).getTime())
            .slice(-count);
        const stream = $("#logDataStream").empty();
        logEvents.forEach(log => stream.append(PalantirLogStreams.entry(log, sources.length > 1)));
        if (PalantirLogStreams.scroll.selected) {
            stream.scrollTop(stream.prop("scrollHeight"));
        }
        return true;
    }

    static entry(log, marked) {
        const level = String(log.level ?? "");
        const entry = $("<div>").append(document.createTextNode(`${palantirLocalTime(log.timestamp) ?? ""} - `));
        if (marked) {
            entry.append(document.createTextNode(`${log.source} - `));
        }
        return entry.append($("<span>", {class: `log-${level.toLowerCase()}`, text: `[${level}]`}))
            .append(document.createTextNode(` - ${log.message ?? ""}`));
    }

    /**
     * Read what was added to the log file since it was last read, the way <code>tail -f</code> does: the first
     * read takes the end of the file, from its first whole line, and later reads ask only for the bytes after it.
     * A file that got shorter, such as after it rolled over, is read from its end again. Only the latest part of
     * the file is kept on the page.
     *
     * @param retry whether the file is read again because it got shorter
     * @returns {Promise<boolean|null>} true once read, false when it could not be, null when not shown
     */
    static async readFile(retry = true) {
        if (!CasActuatorEndpoints.logFile()
            || !isPalantirPollingContextActive(Tabs.LOGGING, "#logdatastream-tab")) {
            return null;
        }
        const file = PalantirLogStreams.file;
        let response = null;
        try {
            response = await fetch(CasActuatorEndpoints.logFile(), {
                credentials: "include",
                headers: {"Range": file.offset === null ? `bytes=-${PALANTIR_LOG_TAIL_BYTES}` : `bytes=${file.offset}-`}
            });
        } catch (error) {
            console.error("Streaming logs failed:", error);
            return false;
        }
        const range = palantirContentRange(response.headers.get("Content-Range"));
        const shrunk = range.total !== null && file.total !== null && range.total < file.total;
        if (shrunk && retry) {
            Object.assign(file, {offset: null, total: null});
            return PalantirLogStreams.readFile(false);
        }
        if (response.status === 416) {
            file.total = range.total ?? file.total;
            return true;
        }
        if (!response.ok) {
            console.error(`Streaming logs failed: ${response.status}`);
            return false;
        }
        const bytes = new Uint8Array(await response.arrayBuffer());
        const partial = response.status === 206 && range.start !== null;
        PalantirLogStreams.append(bytes, partial, range);
        if (bytes.length > 0 || !partial) {
            const stream = $("#logFileStream");
            stream.text(file.text);
            if (PalantirLogStreams.scroll.selected) {
                stream.scrollTop(stream.prop("scrollHeight"));
            }
        }
        return true;
    }

    static append(bytes, partial, range) {
        const file = PalantirLogStreams.file;
        if (!partial || file.offset === null) {
            file.decoder = new TextDecoder();
            const text = file.decoder.decode(bytes, {stream: true});
            file.text = partial && range.start > 0 ? text.slice(text.indexOf("\n") + 1) : text;
        } else {
            file.text += file.decoder.decode(bytes, {stream: true});
        }
        file.offset = (partial ? range.start : 0) + bytes.length;
        file.total = range.total ?? file.offset;
        if (file.text.length > PALANTIR_LOG_SHOWN_CHARACTERS) {
            const kept = file.text.slice(-PALANTIR_LOG_SHOWN_CHARACTERS);
            file.text = kept.slice(kept.indexOf("\n") + 1);
        }
    }

    /**
     * Save the log entries shown as text.
     */
    static download() {
        const button = $("#downloadLogsButton");
        try {
            button.prop("disabled", true);
            hideBanner();
            const text = $("#logDataStream").children().map((_, entry) => entry.textContent).get().join("\n");
            const url = URL.createObjectURL(new Blob([text], {type: "text/plain"}));
            const link = document.createElement("a");
            link.href = url;
            link.download = "cas.log";
            link.click();
            URL.revokeObjectURL(url);
        } catch (e) {
            console.error("Error downloading log file:", e);
            displayBanner(e);
        } finally {
            button.prop("disabled", false);
        }
    }
}

let palantirKnownLoggers = null;

/**
 * The loggers CAS knows, with their levels, as the loggers endpoint lists them, read once.
 *
 * @returns {Promise<Array<{value: string, description: string}>>} the loggers, sorted by name; none when they cannot be read
 */
function palantirLoggerNames() {
    if (palantirKnownLoggers === null) {
        palantirKnownLoggers = CasActuatorEndpoints.loggers()
            ? Promise.resolve($.get(CasActuatorEndpoints.loggers()))
                .then(response => Object.entries(response?.loggers ?? {})
                    .filter(([name]) => name !== "ROOT")
                    .map(([name, levels]) => ({
                        value: name,
                        description: levels?.configuredLevel ? `Set to ${levels.configuredLevel}` : `Inherits ${levels?.effectiveLevel ?? "its parent's level"}`
                    }))
                    .sort((first, second) => first.value.localeCompare(second.value)))
                .catch(error => {
                    console.debug("The loggers CAS knows could not be read", error);
                    palantirKnownLoggers = null;
                    return [];
                })
            : Promise.resolve([]);
    }
    return palantirKnownLoggers;
}

/**
 * Suggest the loggers CAS knows as a logger name is typed, those starting with the text first; any other name can
 * still be typed.
 *
 * @param input the name field
 * @param popup the dialog the suggestions show in
 */
function suggestPalantirLoggerNames(input, popup) {
    if (!input) {
        return;
    }
    $(input).attr("autocomplete", "off").autocomplete({
        delay: 0,
        minLength: 1,
        appendTo: popup,
        source: async (request, respond) => {
            const term = String(request.term ?? "").trim().toLowerCase();
            const loggers = await palantirLoggerNames();
            const starting = loggers.filter(logger => logger.value.toLowerCase().startsWith(term));
            const containing = loggers.filter(logger => !logger.value.toLowerCase().startsWith(term) && logger.value.toLowerCase().includes(term));
            respond([...starting, ...containing].slice(0, 50));
        },
        focus: () => false,
        select: (event, ui) => {
            input.value = ui.item.value;
            return false;
        }
    });
    $(input).autocomplete("instance")._renderItem = (list, item) => $("<li>")
        .addClass("palantir-suggestion")
        .append($("<div>")
            .append($("<code>").text(item.value))
            .append($("<span>").text(item.description)))
        .appendTo(list);
}

const PALANTIR_LOG_TAIL_BYTES = 64 * 1024;

const PALANTIR_LOG_SHOWN_CHARACTERS = 512 * 1024;

/**
 * The parts of a <code>Content-Range</code> header, such as <code>bytes 100-199/1000</code> for a part of a file or
 * <code>bytes *&#47;1000</code> for a range past its end.
 *
 * @param header the header, if any
 * @returns {{start: number|null, total: number|null}} where the part starts and how long the whole is, as far as known
 */
function palantirContentRange(header) {
    const match = /^bytes\s+(?:(\d+)-\d+|\*)\/(\d+|\*)$/i.exec(String(header ?? "").trim());
    return {
        start: match?.[1] === undefined ? null : Number(match[1]),
        total: match && match[2] !== "*" ? Number(match[2]) : null
    };
}
