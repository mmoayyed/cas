async function initializeLoggingOperations() {
    const toolbar = document.createElement("div");
    toolbar.innerHTML = `
        <button type="button" id="newLoggerButton" class="mdc-button mdc-button--raised" data-palantir-write="loggers">
            <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-plus" aria-hidden="true"></i>New</span>
        </button>
    `;
    const loggersTable = $("#loggersTable").DataTable({
        deferRender: true,
        layout: {
            topStart: toolbar
        },
        pageLength: 25,
        autoWidth: false,
        columnDefs: [
            {className: "palantir-logger-level-column", targets: 1}
        ],
        drawCallback: () => decoratePalantirTableRows("#loggersTable")
    });

    function loggerLevelClass(level) {
        return `palantir palantir-logger-select is-${String(level ?? "").toLowerCase()}`;
    }

    function handleLoggerLevelSelectionChange() {
        $("select[name=loggerLevelSelect]").each((index, select) => {
            select.dataset.level = select.value;
        }).off().on("change", function () {
            if (CasActuatorEndpoints.loggers()) {
                const select = $(this);
                const logger = select.data("logger");
                const level = select.val();
                $.ajax({
                    url: `${CasActuatorEndpoints.loggers()}/${encodeURIComponent(logger)}`,
                    type: "POST",
                    contentType: "application/json",
                    data: JSON.stringify({configuredLevel: level}),
                    success: () => {
                        this.dataset.level = level;
                        select.attr("class", loggerLevelClass(level));
                    },
                    error: (xhr, status, error) => {
                        console.error("Failed", error);
                        select.val(this.dataset.level);
                        if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                            displayBanner(xhr);
                        }
                    }
                });
            }
        });
    }

    function fetchLoggerData(callback) {
        if (!CasActuatorEndpoints.loggingConfig()) {
            return null;
        }
        return $.get(CasActuatorEndpoints.loggingConfig(), response => callback(response)).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    function updateLoggersTable() {
        if (!isPalantirPollingContextActive(Tabs.LOGGING, "#logconfiguration-tab")) {
            return null;
        }
        return fetchLoggerData(response => {
            function addLoggerToTable(logger) {
                const loggerLevel = `
                    <select data-logger='${escapePalantirMarkup(logger.name)}' data-palantir-write="loggers" name='loggerLevelSelect'
                            class="${loggerLevelClass(logger.level)}" aria-label="Level of ${escapePalantirMarkup(logger.name)}">
                        <option ${logger.level === "TRACE" ? "selected" : ""} value="TRACE">TRACE</option>
                        <option ${logger.level === "DEBUG" ? "selected" : ""} value="DEBUG">DEBUG</option>
                        <option ${logger.level === "INFO" ? "selected" : ""} value="INFO">INFO</option>
                        <option ${logger.level === "WARN" ? "selected" : ""} value="WARN">WARN</option>
                        <option ${logger.level === "ERROR" ? "selected" : ""} value="ERROR">ERROR</option>
                        <option ${logger.level === "OFF" ? "selected" : ""} value="OFF">OFF</option>
                    </select>
                    ${String(logger.name).toLowerCase() === "root" ? "" : `
                    <button type="button" class="palantir-icon-button palantir-logger-reset" data-logger-reset="${escapePalantirMarkup(logger.name)}"
                            data-palantir-write="loggers" title="Use the level this logger inherits from its parent"
                            aria-label="Reset ${escapePalantirMarkup(logger.name)} to Its Inherited Level">
                        <i class="mdi mdi-backup-restore" aria-hidden="true"></i>
                    </button>`}
                    `;

                loggersTable.row.add({
                    0: `${palantirCode(logger.name)}`,
                    1: `<span class="palantir-logger-level">${loggerLevel.trim()}</span>`,
                    name: String(logger.name)
                });
            }

            loggersTable.clear();
            for (const logger of response.loggers) {
                addLoggerToTable(logger);
            }
            loggersTable.draw();

            $("#newLoggerButton").off().on("click", () => createLogger(loggersTable));
            handleLoggerLevelSelectionChange();
        });
    }

    /**
     * Ask for the name and level of a logger, and set that level in CAS at once, so the logger exists in CAS rather than
     * only on this page; the loggers are then read again and the new one shown. A logger CAS already lists gets the
     * level too. The level lasts until CAS restarts.
     *
     * @param loggersTable the loggers table
     */
    async function createLogger(loggersTable) {
        if (!CasActuatorEndpoints.loggers()) {
            return;
        }
        const levels = ["TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF"];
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
                const level = $("<select>", {id: "newLoggerLevel", class: "palantir palantir-new-logger-level", "aria-label": "Level of the new logger"})
                    .append(levels.map(value => $("<option>", {value, text: value, selected: value === "DEBUG"})));
                $(Swal.getInput()).after($("<label>", {class: "palantir-new-logger-level-label", text: "Level"}).append(level));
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
            await $.ajax({
                url: `${CasActuatorEndpoints.loggers()}/${encodeURIComponent(name)}`,
                type: "POST",
                contentType: "application/json",
                data: JSON.stringify({configuredLevel: level})
            });
        } catch (xhr) {
            if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                displayBanner(xhr);
            }
            return;
        }
        notyf.success(`${name} now logs at ${level}.`);
        await readLoggers();
        loggersTable.search(name).draw();
    }

    /**
     * Let a logger use the level it inherits from its parent again, rather than a level set for it.
     *
     * @param logger the name of the logger
     */
    async function resetLogger(logger) {
        if (!CasActuatorEndpoints.loggers()) {
            return;
        }
        try {
            await $.ajax({
                url: `${CasActuatorEndpoints.loggers()}/${encodeURIComponent(logger)}`,
                type: "POST",
                contentType: "application/json",
                data: JSON.stringify({configuredLevel: null})
            });
            notyf.success(`${logger} now uses the level it inherits.`);
            readLoggers();
        } catch (xhr) {
            if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                displayBanner(xhr);
            }
        }
    }

    $("#loggersTable").off("click.loggerReset").on("click.loggerReset", "[data-logger-reset]",
        event => resetLogger(String($(event.currentTarget).attr("data-logger-reset"))));

    initializeDataTableContextMenu({
        table: loggersTable,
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
                resetLogger(context.rowData.name);
            }
        }
    });

    const readLoggers = PalantirReadStatus.track("#logconfiguration-tab", "the loggers", updateLoggersTable);
    window.addEventListener(palantirPollingContextEvent, () => readLoggers());

    const logEndpoints = [CasActuatorEndpoints.cloudWatchLogs(), CasActuatorEndpoints.gcpLogs(), CasActuatorEndpoints.loggingConfig(), CasActuatorEndpoints.logFile()];
    const hasLogEndpoint = logEndpoints.some(element => element !== undefined);

    if (hasLogEndpoint) {
        const scrollSwitch = new mdc.switchControl.MDCSwitch(document.getElementById("scrollLogsButton"));
        scrollSwitch.selected = true;

        if (!CasActuatorEndpoints.logFile()) {
            hideElements($("#logFileStream").parent());
        }

        const logSources = [
            {label: "CloudWatch", endpoint: CasActuatorEndpoints.cloudWatchLogs()},
            {label: "Google Cloud", endpoint: CasActuatorEndpoints.gcpLogs()},
            {label: "CAS", endpoint: CasActuatorEndpoints.loggingConfig()}
        ].filter(source => source.endpoint);

        /**
         * Read the latest entries of one log source, each marked with the source.
         *
         * @param source the log source, with its label and endpoint
         * @param level the lowest level to read
         * @param count how many of the latest entries to read
         * @returns {Promise<object[]|null>} the entries, or null when the source could not be read
         */
        function fetchLogsFrom(source, level, count) {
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
         */
        async function refreshLogData() {
            if (logSources.length === 0 || !isPalantirPollingContextActive(Tabs.LOGGING, "#logdatastream-tab")) {
                return null;
            }
            const level = $("#logLevelFilter").val();
            const count = Number($("#logCountFilter").val()) || 25;
            const answers = await Promise.all(logSources.map(source => fetchLogsFrom(source, level, count)));
            if (answers.every(answer => answer === null)) {
                return false;
            }
            const logEvents = answers.filter(Array.isArray).flat()
                .sort((left, right) => new Date(left.timestamp).getTime() - new Date(right.timestamp).getTime())
                .slice(-count);
            const logDataStream = $("#logDataStream").empty();
            logEvents.forEach(log => {
                const logLevel = String(log.level ?? "");
                const entry = $("<div>").append(document.createTextNode(`${new Date(log.timestamp).toLocaleString()} - `));
                if (logSources.length > 1) {
                    entry.append(document.createTextNode(`${log.source} - `));
                }
                entry.append($("<span>", {class: `log-${logLevel.toLowerCase()}`, text: `[${logLevel}]`}))
                    .append(document.createTextNode(` - ${log.message ?? ""}`));
                logDataStream.append(entry);
            });
            if (scrollSwitch.selected) {
                logDataStream.scrollTop(logDataStream.prop("scrollHeight"));
            }
        }

        const logFile = {offset: null, total: null, text: "", decoder: new TextDecoder()};

        /**
         * Read what was added to the log file since it was last read, the way <code>tail -f</code> does: the first
         * read takes the end of the file, from its first whole line, and later reads ask only for the bytes after it.
         * A file that got shorter, such as after it rolled over, is read from its end again. Only the latest part of
         * the file is kept on the page.
         *
         * @param retry whether the file is read again because it got shorter
         * @returns {Promise<boolean|null>} true once read, false when it could not be, null when not shown
         */
        async function refreshLogFile(retry = true) {
            if (!CasActuatorEndpoints.logFile()
                || !isPalantirPollingContextActive(Tabs.LOGGING, "#logdatastream-tab")) {
                return null;
            }
            let response = null;
            try {
                response = await fetch(CasActuatorEndpoints.logFile(), {
                    credentials: "include",
                    headers: {"Range": logFile.offset === null ? `bytes=-${PALANTIR_LOG_TAIL_BYTES}` : `bytes=${logFile.offset}-`}
                });
            } catch (error) {
                console.error("Streaming logs failed:", error);
                return false;
            }
            const range = palantirContentRange(response.headers.get("Content-Range"));
            const shrunk = range.total !== null && logFile.total !== null && range.total < logFile.total;
            if (shrunk && retry) {
                Object.assign(logFile, {offset: null, total: null});
                return refreshLogFile(false);
            }
            if (response.status === 416) {
                logFile.total = range.total ?? logFile.total;
                return true;
            }
            if (!response.ok) {
                console.error(`Streaming logs failed: ${response.status}`);
                return false;
            }
            const bytes = new Uint8Array(await response.arrayBuffer());
            const partial = response.status === 206 && range.start !== null;
            if (!partial || logFile.offset === null) {
                logFile.decoder = new TextDecoder();
                const text = logFile.decoder.decode(bytes, {stream: true});
                logFile.text = partial && range.start > 0 ? text.slice(text.indexOf("\n") + 1) : text;
            } else {
                logFile.text += logFile.decoder.decode(bytes, {stream: true});
            }
            logFile.offset = (partial ? range.start : 0) + bytes.length;
            logFile.total = range.total ?? logFile.offset;
            if (logFile.text.length > PALANTIR_LOG_SHOWN_CHARACTERS) {
                const kept = logFile.text.slice(-PALANTIR_LOG_SHOWN_CHARACTERS);
                logFile.text = kept.slice(kept.indexOf("\n") + 1);
            }
            if (bytes.length > 0 || !partial) {
                const logFileStream = $("#logFileStream");
                logFileStream.text(logFile.text);
                if (scrollSwitch.selected) {
                    logFileStream.scrollTop(logFileStream.prop("scrollHeight"));
                }
            }
            return true;
        }

        const refreshActiveLogStreams = PalantirPolling.every("log streams",
            () => Promise.all([refreshLogData(), refreshLogFile()])
                .then(answers => answers.includes(false) ? false : answers.every(answer => answer === null) ? null : true),
            {tab: Tabs.LOGGING, panel: "#logdatastream-tab", status: "#logdatastream-tab"});

        refreshActiveLogStreams();

        $("#downloadLogsButton").off().on("click", () => {
            try {
                $("#downloadLogsButton").prop("disabled", true);
                hideBanner();
                const text = $("#logDataStream").children().map((_, entry) => entry.textContent).get().join("\n");
                const blob = new Blob([text], {type: "text/plain"});
                const url = URL.createObjectURL(blob);
                const a = document.createElement("a");
                a.href = url;
                a.download = "cas.log";
                a.click();
                URL.revokeObjectURL(url);
            } catch (e) {
                console.error("Error downloading log file:", e);
                displayBanner(e);
            } finally {
                $("#downloadLogsButton").prop("disabled", false);
            }
        });

    } else {
        hideElements($("#loggingDataStreamOps").parent());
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
