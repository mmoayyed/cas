/**
 * Build the group header row a DataTables draw callback inserts before the first row of each group.
 *
 * @param {string} label the group name, set as text
 * @param {number} columns the number of columns the row spans
 * @returns {jQuery} the row
 */
/**
 * The color of a health check by its status: green when up; amber when it reports a warning, is still running
 * (SLOW, as Palantir's overview reports a check that has not answered in time) or is unknown; red only when it is
 * down or out of service.
 *
 * @param {string} status the status of the check
 * @returns {string} the color
 */
function palantirHealthColor(status) {
    const value = String(status ?? "").toUpperCase();
    if (value === "UP") {
        return "rgb(5, 166, 31)";
    }
    if (value === "DOWN" || value === "OUT_OF_SERVICE") {
        return "rgba(166, 45, 15)";
    }
    return value === "UNKNOWN" ? "rgb(128, 140, 152)" : "rgb(201, 154, 6)";
}

/**
 * How a health check's status reads in a tooltip.
 *
 * @param {string} status the status of the check
 * @param {number|undefined} millis how long the check took, when known
 * @returns {string} the description
 */
function palantirHealthDescription(status, millis) {
    const value = String(status ?? "").toUpperCase();
    const took = Number.isFinite(Number(millis)) ? ` · ${Number(millis).toLocaleString()} ms` : "";
    if (value === "SLOW") {
        return `still running, no answer yet${took}`;
    }
    if (value === "WARN") {
        return `warning${took}`;
    }
    return `${value.toLowerCase().replace(/_/g, " ")}${took}`;
}

function palantirTableGroupRow(label, columns) {
    return $("<tr>", {class: "palantir-table-group-row"})
        .append($("<td>", {colspan: columns}).text(label));
}

function hideElements(elements) {
    $(elements)
        .css("display", "none")
        .addClass("hide")
        .addClass("d-none");
}

function showElements(elements) {
    $(elements)
        .css("display", "")
        .removeClass("hide")
        .removeClass("d-none");
}

/**
 * The code editors of Palantir: the sequence that names them, and whether the Groovy completer is registered.
 */
class PalantirCodeEditors {
    static sequence = 0;

    static groovyCompleterRegistered = false;
}

function unwrapPalantirGroovyScript(value) {
    const script = String(value ?? "").trim();
    const match = script.match(/^groovy\s*\{([\s\S]*)\}\s*$/);
    return match ? match[1].trim() : script;
}

function formatPalantirGroovyScript(value) {
    const script = String(value ?? "").trim();
    return script ? `groovy { ${script} }` : "";
}

/**
 * Validate Groovy source through the Groovy script-cache actuator endpoint.
 * The endpoint returns an empty successful response when the script compiles
 * and a non-successful status when parsing or compilation fails.
 */
function validatePalantirGroovyScript(value) {
    const endpoint = CasActuatorEndpoints.groovyCache();
    if (!endpoint) {
        return Promise.reject(new Error("The Groovy script validation endpoint is not available."));
    }

    const url = `${String(endpoint).replace(/\/$/, "")}/resources/validate`;
    return new Promise((resolve, reject) => {
        $.ajax({
            url: url,
            method: "POST",
            contentType: "text/plain; charset=UTF-8",
            processData: false,
            data: String(value ?? "")
        }).done(() => resolve({
            valid: true,
            message: "Groovy script validation succeeded."
        })).fail(xhr => {
            const responseMessage = xhr.responseJSON?.message
                ?? xhr.responseJSON?.error
                ?? String(xhr.responseText ?? "").trim();
            const message = responseMessage
                || (xhr.status === 400
                    ? "Groovy script validation failed. Check the script syntax."
                    : `Unable to validate the Groovy script${xhr.status ? ` (HTTP ${xhr.status})` : ""}.`);
            reject(new Error(message));
        });
    });
}

function registerPalantirGroovyCompleter() {
    if (PalantirCodeEditors.groovyCompleterRegistered) {
        return;
    }
    const languageTools = ace.require("ace/ext/language_tools");
    const completions = [
        {caption: "def", value: "def ", meta: "Groovy keyword"},
        {caption: "println", snippet: "println(${1:value})", meta: "Groovy method"},
        {caption: "each", snippet: "each { item ->\n    ${1}\n}", meta: "Groovy closure"},
        {caption: "eachWithIndex", snippet: "eachWithIndex { item, index ->\n    ${1}\n}", meta: "Groovy closure"},
        {caption: "collect", snippet: "collect { item ->\n    ${1:item}\n}", meta: "Groovy collection"},
        {caption: "find", snippet: "find { item -> ${1:condition} }", meta: "Groovy collection"},
        {caption: "findAll", snippet: "findAll { item -> ${1:condition} }", meta: "Groovy collection"},
        {caption: "any", snippet: "any { item -> ${1:condition} }", meta: "Groovy collection"},
        {caption: "every", snippet: "every { item -> ${1:condition} }", meta: "Groovy collection"},
        {caption: "inject", snippet: "inject(${1:initial}) { result, item ->\n    ${2:result}\n}", meta: "Groovy collection"},
        {caption: "if", snippet: "if (${1:condition}) {\n    ${2}\n}", meta: "Groovy statement"},
        {caption: "try/catch", snippet: "try {\n    ${1}\n} catch (${2:Exception} e) {\n    ${3}\n}", meta: "Groovy statement"},
        {caption: "return", value: "return ", meta: "Groovy keyword"},
        {caption: "true", value: "true", meta: "Groovy constant"},
        {caption: "false", value: "false", meta: "Groovy constant"},
        {caption: "null", value: "null", meta: "Groovy constant"},
        {caption: "Map", value: "Map", meta: "Groovy type"},
        {caption: "List", value: "List", meta: "Groovy type"},
        {caption: "Set", value: "Set", meta: "Groovy type"},
        {caption: "String", value: "String", meta: "Groovy type"}
    ].map(completion => ({score: 1000, ...completion}));
    languageTools.addCompleter({
        identifierRegexps: [/[a-zA-Z_0-9.$-]/],
        getCompletions: (_editor, session, _position, _prefix, callback) => {
            const modeId = session.$modeId ?? session.getMode()?.$id;
            callback(null, modeId === "ace/mode/groovy" ? completions : []);
        }
    });
    PalantirCodeEditors.groovyCompleterRegistered = true;
}

/**
 * Open a reusable, editable Ace code-editor dialog.
 * Callers may supply prepareValue/formatValue, onAccept, and an asynchronous onValidate callback.
 * No validation request is attempted when onValidate is absent.
 */
function openPalantirCodeEditorDialog(options = {}) {
    const target = $(options.target);
    const mode = options.mode ?? "text";
    const dialogId = `palantirCodeEditorDialog${++PalantirCodeEditors.sequence}`;
    const editorId = `${dialogId}Editor`;
    const statusId = `${dialogId}Status`;
    const initialValue = options.initialValue !== undefined
        ? options.initialValue
        : target.val() ?? "";
    const preparedValue = typeof options.prepareValue === "function"
        ? options.prepareValue(initialValue)
        : initialValue;
    const infoMessage = options.infoMessage ?? (mode === "groovy"
        ? "Groovy is a dynamic language. Validate Syntax only parses the script; it does not execute it. "
            + "Runtime behavior requires an active CAS context and depends on the binding variables and services available when the script runs."
        : "");
    const dialog = $(
        palantirHtml`<div id="${dialogId}" class="palantir-code-editor-dialog">
            <div id="${statusId}" class="palantir-code-editor-status d-none" role="status" aria-live="polite"></div>
            <pre id="${editorId}" class="ace-editor ace-relative palantir-code-editor"></pre>
        </div>`);
    if (infoMessage) {
        const infoPanel = $("<div>", {class: "banner banner-info mb-0", role: "note"});
        infoPanel.append($("<i>", {class: "mdi mdi-information-outline", "aria-hidden": "true"}));
        infoPanel.append($("<span>").text(infoMessage));
        dialog.append(infoPanel);
    }
    $("body").append(dialog);

    let editor;
    const setStatus = (message, status = "info") => {
        const statusPanel = $(`#${statusId}`);
        statusPanel.removeClass("d-none palantir-code-editor-status-info palantir-code-editor-status-success palantir-code-editor-status-error")
            .addClass(`palantir-code-editor-status-${status}`)
            .text(message);
    };
    const content = () => editor?.getValue() ?? String(preparedValue ?? "");

    dialog.dialog({
        title: options.title ?? "Code Editor",
        modal: true,
        autoOpen: true,
        width: Math.min($(window).width() - 60, options.width ?? 1200),
        height: Math.min($(window).height() - 80, options.height ?? 760),
        position: {my: "center top", at: "center top+40", of: window},
        buttons: {
            "Validate Syntax": function () {
                const script = content();
                if (typeof options.onValidate !== "function") {
                    setStatus(options.validationUnavailableMessage
                        ?? "Script validation is not configured yet. No request was sent.", "info");
                    return;
                }
                setStatus("Validating script...", "info");
                Promise.resolve(options.onValidate(script, {editor: editor, dialog: dialog, target: target}))
                    .then(result => {
                        const message = typeof result === "string" ? result : result?.message ?? "Script validation succeeded.";
                        setStatus(message, result?.valid === false ? "error" : "success");
                    })
                    .catch(error => setStatus(error?.message ?? "Script validation failed.", "error"));
            },
            OK: function () {
                const value = typeof options.formatValue === "function"
                    ? options.formatValue(content())
                    : content();
                if (target.length > 0) {
                    target.val(value).trigger("input").trigger("change");
                }
                options.onAccept?.(value, {editor: editor, dialog: dialog, target: target});
                dialog.dialog("close");
            },
            Cancel: function () {
                dialog.dialog("close");
            }
        },
        open: function () {
            editor = initializeAceEditor(editorId, mode);
            editor.setReadOnly(false);
            editor.setValue(String(preparedValue ?? ""), -1);
            if (mode === "groovy") {
                registerPalantirGroovyCompleter();
            }
            cas.init(`#${dialogId}`);
            dialog.closest(".ui-dialog").addClass("palantir-code-editor-shell");
            cas.init(".palantir-code-editor-shell .ui-dialog-buttonpane");
            setTimeout(() => {
                editor.resize(true);
                editor.focus();
                editor.gotoLine(1);
            }, 50);
        },
        close: function () {
            editor?.destroy();
            dialog.dialog("destroy").remove();
            target.trigger("focus");
        }
    });
    return dialog;
}

/**
 * Attach an MDC-themed editor button to a Palantir outlined input field.
 * All dialog options are forwarded to openPalantirCodeEditorDialog.
 */
function attachPalantirCodeEditorButton(options = {}) {
    const target = $(options.target);
    if (target.length === 0) {
        return $();
    }
    const attachedButton = target.data("palantir-code-editor-button");
    if (attachedButton) {
        return attachedButton;
    }
    const textField = target.closest(".mdc-text-field");
    if (textField.parent().is("span")) {
        textField.parent().addClass("palantir-code-field-container");
    }
    const inputGroup = $("<div>", {class: "mdc-input-group d-flex mb-2 palantir-code-input-group"});
    const structuralInputClasses = new Set([
        "mdc-text-field__input", "form-control", "hide", "d-none", "d-block", "d-flex"
    ]);
    const visibilityClasses = String(target.attr("class") ?? "")
        .split(/\s+/)
        .filter(className => className && !structuralInputClasses.has(className));
    inputGroup.addClass(visibilityClasses.join(" "));
    const inputField = $("<div>", {class: "mdc-input-group-field mdc-input-group-field-append flex-grow-1"});
    const button = $(
        palantirHtml`<button type="button" class="mdc-button mdc-button--raised mdc-input-group-append palantir-code-editor-button"
                 title="${options.buttonTitle ?? "Open code editor"}">
            <span class="mdc-button__label"><i class="mdi mdi-code-braces" aria-hidden="true"></i>${options.buttonLabel ?? "Edit"}</span>
        </button>`);
    textField.removeClass("mb-2").before(inputGroup);
    inputField.append(textField);
    inputGroup.append(inputField, button);
    button.on("click", () => {
        if (!target[0]?.isConnected || !target.is(":visible") || target.prop("disabled")) {
            return;
        }
        openPalantirCodeEditorDialog({...options, target: target});
    });
    target.data("palantir-code-editor-button", button);
    return button;
}

/**
 * Attach the standard editable and syntax-validating Groovy editor to an input.
 */
function attachPalantirGroovyEditorButton(options = {}) {
    return attachPalantirCodeEditorButton({
        title: "Groovy Script",
        mode: "groovy",
        buttonTitle: "Open Groovy script editor",
        buttonLabel: "",
        prepareValue: unwrapPalantirGroovyScript,
        formatValue: formatPalantirGroovyScript,
        onValidate: validatePalantirGroovyScript,
        ...options
    });
}

const palantirLoadedScripts = new Map();

/**
 * Load a script once, on demand.
 *
 * Large libraries that only one panel needs -- the webflow diagram renderer above all -- are kept
 * off the dashboard's critical path and fetched the first time that panel is used. Repeat callers
 * share the first call's promise, so a rapid sequence of clicks loads the file once.
 *
 * @param url the script URL to load
 * @returns {Promise<void>} resolved once the script has executed
 */
function loadPalantirScriptOnce(url) {
    if (!url) {
        return Promise.reject(new Error("No script URL was provided."));
    }
    const loaded = palantirLoadedScripts.get(url);
    if (loaded) {
        return loaded;
    }
    const loading = new Promise((resolve, reject) => {
        const script = document.createElement("script");
        script.src = url;
        script.async = true;
        script.addEventListener("load", () => resolve());
        script.addEventListener("error", () => {
            palantirLoadedScripts.delete(url);
            reject(new Error(`Unable to load ${url}`));
        });
        document.head.append(script);
    });
    palantirLoadedScripts.set(url, loading);
    return loading;
}

/**
 * The scripts of each page, fetched the first time the page is opened rather than on every visit, so a visit fetches
 * only what it shows. The scripts every page uses, such as the rail, the endpoints, the dialogs and the command
 * palette, come with the dashboard; Chart.js and the shared chart code are the charts bundle, which the pages with
 * charts need; the rest are grouped into bundles that the dashboard's configuration
 * lists, and each page names the bundles it is built with. A bundle can need others, and those are fetched along with
 * it: the applications' wizard needs the editor, the diff library, the fields other pages build their dialogs with,
 * and the SAML2 metadata tools of the Protocols page, and a page with code fields needs the editor. An action that
 * opens what another page shows, such as the release preview from the applications' menu, fetches that page's bundle
 * first. Home fetches the applications once the browser is idle, so opening the wizard from it does not wait. The
 * scripts of a bundle are fetched together but run in the order they are listed, after the bundles it needs. A script
 * that ran is never fetched again, so trying again after a failed fetch only fetches what failed.
 */
class PalantirScripts {
    static NEEDS = Object.freeze({
        applications: ["ace", "diff", "fields", "protocols", "charts"],
        fields: ["ace", "tomselect"],
        configuration: ["ace", "tomselect", "highlight"],
        protocols: ["ace", "highlight"],
        tickets: ["ace"],
        access: ["fields"],
        attributes: ["fields"],
        authentication: ["fields"],
        tenants: ["fields"],
        home: ["metrics", "charts"],
        system: ["metrics", "charts", "highlight"],
        tasks: ["charts"],
        logging: ["charts", "highlight"],
        metrics: ["charts"],
        mcp: ["charts", "ace"],
        users: ["access"]
    });

    /**
     * What to do once a bundle has loaded: Chart.js takes the theme's colors as soon as it is there, and drafts of
     * applications older than their time are dropped once the code that keeps them is there.
     */
    static LOADED = Object.freeze({
        charts: () => PalantirTheme.updateCharts(),
        applications: () => PalantirServiceEditGuard.removeExpiredDrafts()
    });

    static PAGES = Object.freeze({
        applications: ["applications"],
        system: ["system"],
        tickets: ["tickets"],
        tasks: ["tasks"],
        access: ["access"],
        logging: ["logging"],
        sessions: ["sso"],
        configuration: ["configuration"],
        attributes: ["attributes"],
        authentication: ["authentication"],
        consent: ["consent"],
        protocols: ["protocols"],
        throttles: ["throttles"],
        mfa: ["mfa"],
        tenants: ["tenants"],
        cluster: ["cluster"],
        mcp: ["mcp"],
        users: ["users"],
        home: ["home"]
    });

    static loading = new Map();

    static scripts = new Map();

    static load(...names) {
        return Promise.all(PalantirScripts.withNeeds(names).map(name => PalantirScripts.bundle(name))).then(() => undefined);
    }

    /**
     * The bundles to fetch for the given ones: the ones they need, and the ones those need, first.
     *
     * @param names the bundles
     * @returns {string[]} every bundle to fetch, each once, a bundle after the ones it needs
     */
    static withNeeds(names) {
        const ordered = [];
        const visited = new Set();
        const visit = name => {
            if (visited.has(name)) {
                return;
            }
            visited.add(name);
            (PalantirScripts.NEEDS[name] ?? []).forEach(visit);
            ordered.push(name);
        };
        names.forEach(visit);
        return ordered;
    }

    static bundle(name) {
        const existing = PalantirScripts.loading.get(name);
        if (existing) {
            return existing;
        }
        const urls = PalantirDashboardConfiguration.all().scripts?.[name] ?? [];
        const loading = Promise.all(urls.map(url => PalantirScripts.script(url)))
            .then(() => PalantirScripts.LOADED[name]?.())
            .then(() => undefined)
            .catch(error => {
                PalantirScripts.loading.delete(name);
                throw error;
            });
        PalantirScripts.loading.set(name, loading);
        return loading;
    }

    static script(url) {
        const existing = PalantirScripts.scripts.get(url);
        if (existing) {
            return existing;
        }
        if (/\.css(\?|$)/.test(url)) {
            return PalantirScripts.stylesheet(url);
        }
        const loading = new Promise((resolve, reject) => {
            const script = document.createElement("script");
            script.src = url;
            script.async = false;
            script.addEventListener("load", () => resolve());
            script.addEventListener("error", () => {
                script.remove();
                PalantirScripts.scripts.delete(url);
                reject(new Error(`Unable to load ${url}`));
            });
            document.head.append(script);
        });
        PalantirScripts.scripts.set(url, loading);
        return loading;
    }

    /**
     * Load a stylesheet of a bundle, before Palantir's own stylesheets, so those still style what it styles.
     *
     * @param url the stylesheet
     * @returns {Promise<void>} resolved once it is loaded
     */
    static stylesheet(url) {
        const loading = new Promise((resolve, reject) => {
            const link = document.createElement("link");
            link.rel = "stylesheet";
            link.type = "text/css";
            link.href = url;
            link.addEventListener("load", () => resolve());
            link.addEventListener("error", () => {
                link.remove();
                PalantirScripts.scripts.delete(url);
                reject(new Error(`Unable to load ${url}`));
            });
            const palantir = document.querySelector("link[rel='stylesheet'][href*='/css/palantir']");
            if (palantir) {
                palantir.before(link);
            } else {
                document.head.append(link);
            }
        });
        PalantirScripts.scripts.set(url, loading);
        return loading;
    }

    static forPage(tabIndex) {
        const tab = Tabs.byIndex(tabIndex);
        return PalantirScripts.load(...(PalantirScripts.PAGES[tab?.key] ?? []));
    }

    /**
     * Fetch bundles before an action that uses what they define, telling the operator when they could not be fetched.
     *
     * @param names the bundles
     * @returns {Promise<boolean>} true once they are loaded, false when they could not be fetched
     */
    static async ready(...names) {
        try {
            await PalantirScripts.load(...names);
            return true;
        } catch (error) {
            PalantirScripts.failed(error);
            return false;
        }
    }

    static whenIdle() {
        return new Promise(resolve => {
            if (typeof requestIdleCallback === "function") {
                requestIdleCallback(() => resolve(), {timeout: 3000});
            } else {
                setTimeout(resolve, 500);
            }
        }).then(() => PalantirScripts.load("applications"));
    }

    static failed(error) {
        console.error("Unable to load the page's scripts:", error);
        displayBanner("Part of the dashboard could not be loaded. Reload the page to try again.");
    }
}

/**
 * Open the application wizard, fetching it first when it has not been used yet.
 *
 * @param args what openRegisteredServiceWizardDialog takes
 * @returns {Promise<boolean>} true once the wizard is open, false when it could not be fetched
 */
async function openPalantirWizard(...args) {
    try {
        await PalantirScripts.load("applications");
    } catch (error) {
        PalantirScripts.failed(error);
        return false;
    }
    await openRegisteredServiceWizardDialog(...args);
    return true;
}

function hideBanner() {
    notyf.dismissAll();
}

function closeAllDialogs() {
    $(".ui-dialog-content:visible").dialog("close");
}

const PALANTIR_READ_ONLY = "palantir-read-only";

$(document).on("submit", "form[data-palantir-no-submit]", event => event.preventDefault());

/**
 * Apply the computed layout that markup carries in <code>data-palantir-style</code>, such as the width of a progress
 * bar, through the element's style object: a content security policy without 'unsafe-inline' styles refuses
 * <code>style</code> attributes in markup, but not styles set from script.
 *
 * @param root the element, or document, whose marked elements to style
 */
function applyPalantirStyles(root) {
    const marked = root.nodeType === Node.ELEMENT_NODE && root.hasAttribute("data-palantir-style") ? [root] : [];
    for (const element of [...marked, ...root.querySelectorAll("[data-palantir-style]")]) {
        element.style.cssText = element.getAttribute("data-palantir-style");
        element.removeAttribute("data-palantir-style");
    }
}

new MutationObserver(records => records.forEach(record => record.addedNodes.forEach(node => {
    if (node.nodeType === Node.ELEMENT_NODE) {
        applyPalantirStyles(node);
    }
}))).observe(document.documentElement, {childList: true, subtree: true});
applyPalantirStyles(document);

/**
 * The pop-ups Palantir shows again and again, so they look and behave the same everywhere: one that asks the operator
 * to wait, one that asks before a change, and ones that report an error or a change done. Titles are text, never
 * markup, so names and other values can go in them as they are.
 */
class PalantirDialogs {
    /**
     * Ask the operator to wait while something is fetched or done; close it with <code>Swal.close()</code>.
     *
     * @param title what is happening
     * @param text more about it, if anything
     */
    static wait(title, text = "") {
        Swal.fire({
            icon: "info",
            titleText: title,
            text: text,
            allowOutsideClick: false,
            showConfirmButton: false,
            didOpen: () => Swal.showLoading()
        });
    }

    /**
     * Ask the operator before a change, with a button to go ahead and one to decline: a deny button, unless the pop-up
     * asks for a cancel button instead. Any other option of the pop-up, such as html, an input, the labels of the
     * buttons or the icon, can be given as well; <code>title</code> is shown as text.
     *
     * @param options the options of the pop-up, with its title
     * @returns {Promise<object>} the answer, whose <code>isConfirmed</code> says whether to go ahead
     */
    static confirm(options) {
        const {title, ...rest} = options;
        return Swal.fire({
            icon: "question",
            showConfirmButton: true,
            showDenyButton: rest.showCancelButton !== true,
            ...rest,
            ...(title === undefined ? {} : {titleText: title})
        });
    }

    /**
     * Report that something could not be done.
     *
     * @param title what could not be done
     * @param text why, if known; an error or a failed request is shown by its message
     * @returns {Promise<object>} resolved once the pop-up is closed
     */
    static error(title, text = "") {
        const reason = typeof text === "string" ? text : String(text?.message ?? text?.responseText ?? text ?? "");
        return Swal.fire({icon: "error", titleText: title, text: reason});
    }

    /**
     * Report that something was done.
     *
     * @param title what was done
     * @param text more about it, if anything
     * @returns {Promise<object>} resolved once the pop-up is closed
     */
    static done(title, text = "") {
        return Swal.fire({icon: "success", titleText: title, text: text});
    }

    /**
     * Say something worth knowing that is neither a success nor a failure, such as that there is nothing to do.
     *
     * @param title what it is about
     * @param text more about it, if anything
     * @returns {Promise<object>} resolved once the pop-up is closed
     */
    static info(title, text = "") {
        return Swal.fire({icon: "info", titleText: title, text: text});
    }

    /**
     * Warn about something that was only partly done, or that needs the operator's attention before going on.
     *
     * @param title what it is about
     * @param text more about it, if anything
     * @returns {Promise<object>} resolved once the pop-up is closed
     */
    static warning(title, text = "") {
        return Swal.fire({icon: "warning", titleText: title, text: text});
    }

    /**
     * Report an outcome whose kind is known only when it happens, such as a batch that may have partly failed.
     *
     * @param icon success, warning, info or error
     * @param title what happened
     * @param text more about it, if anything
     * @returns {Promise<object>} resolved once the pop-up is closed
     */
    static say(icon, title, text = "") {
        return Swal.fire({icon: icon, titleText: title, text: text});
    }
}

/**
 * Let a poll run one at a time: while what it started is still on its way, such as a request to a slow endpoint, a
 * later call waits for it rather than starting another, so polling never piles up requests.
 *
 * @param poll the poll, returning what it started (a promise or a jQuery request) when it starts something
 * @returns {function(...*): *} the poll, run one at a time
 */
function palantirOneAtATime(poll) {
    let running = null;
    return function (...args) {
        if (running !== null) {
            return running;
        }
        const started = poll.apply(this, args);
        if (started && typeof started.then === "function") {
            running = Promise.resolve(started)
                .catch(error => console.debug("A poll did not finish", error))
                .finally(() => {
                    running = null;
                });
            return running;
        }
        return started;
    };
}

/**
 * Show that a lookup is on its way inside the panel it fills, rather than in a pop-up that blocks the whole dashboard
 * until the server answers. The panel is marked busy at once; if the answer takes longer than a moment, a line above
 * the results, or under the form that asked, shows a moving bar, what is being looked up and a Cancel link, the button
 * that started it shows a spinner, and the tables and cards already shown are dimmed but stay until the answer
 * replaces them. Clicking the button again
 * while the lookup runs does nothing. A lookup that fails says so on the same line, which stays until the next one,
 * and names what the results still shown are of, so they are not taken for the answer.
 */
class PalantirBusy {
    static DELAY = 200;

    static running = new WeakSet();

    /**
     * Run a lookup that fills a panel.
     *
     * @param options <code>region</code>: the results the lookup fills; <code>after</code>: what the line goes under,
     *        such as the form that asked, when not right above the results; <code>button</code>: the button that started
     *        it, if any, and <code>busy</code>: what the button says meanwhile; <code>label</code>: what is being looked
     *        up, such as "Looking up casuser"; <code>failure</code>: what could not be done, such as "The sessions could
     *        not be read", or null when the caller reports a failure itself, which is then thrown; <code>showing</code>:
     *        says what the results still shown after a failure are of, such as "the sessions of alice", if anything;
     *        <code>request</code>: starts the lookup and returns the jQuery request, or a promise
     * @returns {Promise<{answered: boolean, value: *}>} whether the server answered, and its answer; false when the
     *        lookup was already running, was cancelled or failed
     */
    static async during({region, after = null, button = null, busy = "Looking Up", label, failure = null, showing = () => null, request}) {
        const panel = $(region).first();
        const element = panel[0];
        if (!element || PalantirBusy.running.has(element)) {
            return {answered: false, value: undefined};
        }
        PalantirBusy.running.add(element);
        const line = PalantirBusy.line(panel, after);
        const started = {request: null, cancelled: false};
        panel.attr("aria-busy", "true");
        const shown = setTimeout(() => PalantirBusy.show(panel, line, {button, busy, label}, started), PalantirBusy.DELAY);
        try {
            started.request = request();
            const value = await started.request;
            line.prop("hidden", true).removeClass("is-error").empty();
            return {answered: true, value};
        } catch (error) {
            if (started.cancelled || error?.statusText === "abort" || failure === null) {
                line.prop("hidden", true).removeClass("is-error").empty();
                if (!started.cancelled && error?.statusText !== "abort") {
                    throw error;
                }
            } else {
                console.error(failure, error);
                PalantirBusy.fail(line, failure, error, showing());
            }
            return {answered: false, value: undefined};
        } finally {
            clearTimeout(shown);
            PalantirBusy.running.delete(element);
            panel.removeAttr("aria-busy").removeClass("is-loading");
            PalantirBusy.restore(button);
        }
    }

    /**
     * The line that tells how a panel's lookup is going, made the first time it is needed.
     *
     * @param panel the panel
     * @param after what the line goes under, if not right above the panel
     * @returns {jQuery} the line
     */
    static line(panel, after) {
        const anchor = after === null ? null : $(after).first();
        const existing = anchor === null ? panel.prev(".palantir-busy") : anchor.next(".palantir-busy");
        if (existing.length > 0) {
            return existing;
        }
        const line = $("<div>", {class: "palantir-busy", role: "status", "aria-live": "polite", hidden: true});
        if (anchor === null) {
            panel.before(line);
        } else {
            anchor.after(line);
        }
        return line;
    }

    static show(panel, line, {button, busy, label}, started) {
        panel.addClass("palantir-busy-region is-loading");
        const cancel = $("<button>", {type: "button", class: "palantir-busy__cancel", text: "Cancel"})
            .on("click", () => {
                started.cancelled = true;
                started.request?.abort?.();
            });
        line.removeClass("is-error").empty().prop("hidden", false).append(
            $("<span>", {class: "palantir-progress__track palantir-busy__track is-busy", "aria-hidden": "true"})
                .append($("<span>", {class: "palantir-progress__bar"})),
            $("<span>", {class: "palantir-busy__text", text: `${label}…`}),
            typeof started.request?.abort === "function" ? cancel : "");
        const target = $(button).first();
        const text = target.find(".mdc-button__label");
        if (text.length > 0 && target.data("palantirBusyLabel") === undefined) {
            target.data("palantirBusyLabel", text.html()).addClass("is-busy");
            text.empty().append($("<i>", {class: "mdc-tab__icon mdi mdi-loading mdi-spin", "aria-hidden": "true"}), busy);
        }
    }

    static restore(button) {
        const target = $(button).first();
        const original = target.data("palantirBusyLabel");
        if (original !== undefined) {
            target.find(".mdc-button__label").html(original);
            target.removeData("palantirBusyLabel").removeClass("is-busy");
        }
    }

    static fail(line, failure, error, shown) {
        const reason = error?.responseJSON?.message ?? error?.responseJSON?.error
            ?? (error?.status === 0 ? "CAS did not answer." : null)
            ?? (error?.status ? `CAS answered ${error.status}${error.statusText ? ` ${error.statusText}` : ""}.` : null)
            ?? String(error?.message ?? error ?? "");
        line.addClass("is-error").empty().prop("hidden", false).append(
            $("<i>", {class: "mdi mdi-alert-circle-outline", "aria-hidden": "true"}),
            $("<span>", {class: "palantir-busy__text", text: `${reason ? `${failure}: ${reason}` : `${failure}.`}${shown ? ` Still showing ${shown}.` : ""}`}));
    }
}

/**
 * Wait for every read of a poll that makes several, so none is still on its way when the poll counts as done, and tell
 * whether they all answered; a read that failed is logged.
 *
 * @param reads what each read started
 * @returns {Promise<boolean>} true when every read answered, false when any failed
 */
async function palantirAllRead(reads) {
    const results = await Promise.allSettled(reads);
    const failed = results.filter(result => result.status === "rejected");
    failed.forEach(result => console.debug("A read did not answer", result.reason));
    return failed.length === 0 && !results.some(result => result.value === false);
}

/**
 * The one scheduler of everything Palantir reads again on its own, such as a table of events or the charts of a page.
 * Each poll says when it applies, such as only while its page or panel is shown; a single clock then runs the polls
 * that apply as often as the refresh interval in the settings says, so a change of the interval applies at once.
 * A poll is counted as run when it is registered, since its page reads it then, and whenever it is run by hand, so the
 * clock never reads the same thing twice in a row.
 * The clock asks whether a poll applies only once the poll is due, since asking whether a panel is shown lays the page
 * out. Nothing runs while the browser tab is hidden; a poll runs one request at a time; and a poll that was due while
 * it did not apply, such as when its page was hidden, is asked again when the page, panel or window shown changes, and
 * runs as soon as it applies, or else at its next time. A poll can show how it is going in the panels it fills (see
 * {@link PalantirPollStatus}), where it can also be paused; a paused poll is not run by the clock, and a poll whose
 * panel has a menu open or text selected waits until they are gone, so a redraw never takes them away.
 */
class PalantirPolling {
    static BEAT = 1000;

    static polls = [];

    static clock = null;

    static suspended = false;

    /**
     * Read something again and again.
     *
     * @param name what the poll reads, for the log
     * @param run reads it, returning what it started (a promise or a jQuery request), if anything
     * @param options <code>tab</code> and <code>panel</code>: the page, and the panel on it, that must be shown;
     *        <code>when</code>: any other condition; <code>every</code>: how often, in milliseconds, when not as often as
     *        the refresh interval; <code>status</code>: the panels that show how the poll is going, if any;
     *        <code>focus</code>: whether the poll reads only while the window has focus, as a poll of a panel does
     * @returns {function(): *} the poll, to run it at once, one request at a time, such as after a change
     */
    static every(name, run, {tab = null, panel = null, when = null, every = null, status = null, focus = panel !== null} = {}) {
        const poll = {
            name, last: Date.now(), missed: false, asked: 0, status, focus,
            paused: false, held: false, refreshing: false, succeeded: null, failed: null
        };
        poll.run = palantirOneAtATime(() => {
            poll.last = Date.now();
            poll.missed = false;
            return PalantirPollStatus.track(poll, run());
        });
        poll.applies = () => {
            if (tab !== null) {
                const index = typeof tab === "number" ? tab : tab.index;
                const shown = panel === null ? PalantirPages.active === index : isPalantirPollingContextActive(tab, panel);
                if (!shown) {
                    return false;
                }
            }
            return when === null || when() === true;
        };
        poll.period = () => every ?? palantirSettings().refreshInterval;
        PalantirPolling.polls.push(poll);
        PalantirPolling.start();
        return poll.run;
    }

    /**
     * Count a read a page made itself, such as its first one, as a run of its poll, so the poll's panels show it.
     *
     * @param run the poll, as {@link PalantirPolling.every} returned it
     * @param started what the read started
     * @returns {*} what the read started
     */
    static counts(run, started) {
        const poll = PalantirPolling.polls.find(entry => entry.run === run);
        if (!poll) {
            return started;
        }
        poll.last = Date.now();
        poll.missed = false;
        return PalantirPollStatus.track(poll, started);
    }

    static start() {
        if (PalantirPolling.clock !== null) {
            return;
        }
        PalantirPolling.clock = setInterval(() => PalantirPolling.beat(), PalantirPolling.BEAT);
        document.addEventListener("visibilitychange", () => PalantirPolling.beat(true));
        window.addEventListener(palantirPollingContextEvent, () => PalantirPolling.beat(true));
        window.addEventListener("storage", event => {
            if (event.key === null || event.key === PALANTIR_SETTINGS_KEY) {
                forgetPalantirSettings();
            }
        });
    }

    /**
     * Run the polls that are due and apply.
     *
     * @param changed whether the page, panel or window shown changed, so the polls that were due while they did not
     *        apply are asked again
     */
    static beat(changed = false) {
        if (document.visibilityState !== "visible" || PalantirPolling.suspended) {
            return;
        }
        const now = Date.now();
        for (const poll of PalantirPolling.polls) {
            PalantirPolling.consider(poll, now, changed);
            PalantirPollStatus.render(poll, now);
        }
    }

    static consider(poll, now, changed) {
        const period = poll.period();
        const due = poll.missed ? changed || now - poll.asked >= period : now - poll.last >= period;
        if (!due || poll.paused) {
            return;
        }
        poll.held = poll.status !== null && PalantirPollStatus.holding(poll);
        if (poll.held) {
            return;
        }
        let applies = false;
        poll.asked = now;
        try {
            applies = poll.applies();
        } catch (error) {
            console.debug(`Palantir could not tell whether to read ${poll.name} again`, error);
        }
        if (!applies) {
            poll.missed = true;
            return;
        }
        try {
            poll.run();
        } catch (error) {
            console.debug(`Palantir could not read ${poll.name} again`, error);
        }
    }
}

/**
 * How a poll is going, shown at the top of each panel it fills: when it last read, whether a read is on its way,
 * whether the operator paused it, whether it waits because the window is in the background or because a menu is open
 * or text is selected in the panel, and whether the last read failed. The time since the last read is updated by the
 * clock, as text only. The pill offers Pause, so a table can be read or copied from without rows moving under it.
 */
class PalantirPollStatus {
    /**
     * Follow a read the clock or the page started: on its way until it settles, then read or failed. A request CAS
     * answered counts as read, whatever its body says, even <code>false</code> or <code>null</code>. Any other read that
     * answers <code>false</code> failed, and one that answers <code>null</code> read nothing, such as when its panel was
     * not shown.
     *
     * @param poll the poll
     * @param started what the read started, if anything
     * @returns {*} what the read started
     */
    static track(poll, started) {
        if (!started || typeof started.then !== "function") {
            return started;
        }
        const request = typeof started.abort === "function" && typeof started.getAllResponseHeaders === "function";
        poll.refreshing = true;
        PalantirPollStatus.render(poll, Date.now());
        return Promise.resolve(started)
            .then(result => {
                if (request) {
                    poll.succeeded = Date.now();
                    poll.failed = null;
                } else if (result === false) {
                    poll.failed = Date.now();
                } else if (result !== null) {
                    poll.succeeded = Date.now();
                    poll.failed = null;
                }
                return result;
            }, error => {
                poll.failed = Date.now();
                throw error;
            })
            .finally(() => {
                poll.refreshing = false;
                PalantirPollStatus.render(poll, Date.now());
            });
    }

    /**
     * Whether a poll should wait: a menu is open, which only the page shown can have, or text is selected in one of the
     * poll's panels; a redraw would lose them.
     *
     * @param poll the poll
     * @returns {boolean} true while it should wait
     */
    static holding(poll) {
        const selection = document.getSelection();
        if (selection && !selection.isCollapsed && selection.anchorNode
            && PalantirPollStatus.panels(poll).some(panel => panel.contains(selection.anchorNode))) {
            return true;
        }
        return Array.from(document.querySelectorAll(".context-menu-list.context-menu-root"))
            .some(menu => menu.style.display !== "none" && menu.isConnected);
    }

    static panels(poll) {
        return poll.status === null ? [] : Array.from(document.querySelectorAll(poll.status));
    }

    static describe(poll, now) {
        if (poll.paused) {
            return {state: "paused", text: "Paused by you", action: "Resume"};
        }
        if (poll.refreshing) {
            return {state: "refreshing", text: "Refreshing…", action: "Pause"};
        }
        if (poll.focus && (document.visibilityState !== "visible" || !document.hasFocus())) {
            return {state: "background", text: "Paused while the window is in the background", action: null};
        }
        if (poll.held) {
            return {state: "held", text: "Waiting while a menu is open or text is selected", action: "Pause"};
        }
        if (poll.failed !== null) {
            const time = palantirClockTime(poll.failed);
            return {state: "failed", text: `Refresh failed ${time} · retrying`, action: "Pause"};
        }
        const period = Math.round(poll.period() / 1000);
        const every = period < 60 ? `every ${period}s` : `every ${Math.round(period / 60)} min`;
        if (poll.succeeded === null) {
            return {state: "waiting", text: `Waiting for the first read · ${every}`, action: "Pause"};
        }
        const seconds = Math.max(0, Math.round((now - poll.succeeded) / 1000));
        const ago = seconds < 5 ? "just now" : seconds < 60 ? `${seconds}s ago` : `${Math.floor(seconds / 60)} min ago`;
        return {state: "live", text: `Updated ${ago} · ${every}`, action: "Pause"};
    }

    /**
     * Show how a poll is going in its panels, changing only what changed.
     *
     * @param poll the poll
     * @param now the time
     */
    static render(poll, now) {
        if (poll.status === null) {
            return;
        }
        const {state, text, action} = PalantirPollStatus.describe(poll, now);
        for (const panel of PalantirPollStatus.panels(poll)) {
            const pill = PalantirStatusPill.in(panel, {
                data: {poll: poll.name},
                title: `Pause or resume reading ${poll.name} again`,
                icon: "mdi-pause",
                label: "Pause",
                click: () => PalantirPollStatus.toggle(poll)
            });
            PalantirStatusPill.show(pill, state, text);
            const toggle = pill.querySelector(".palantir-poll-status__toggle");
            toggle.hidden = action === null;
            if (action !== null && toggle.dataset.action !== action) {
                toggle.dataset.action = action;
                toggle.setAttribute("aria-pressed", String(action === "Resume"));
                toggle.querySelector(".mdi").className = `mdi ${action === "Resume" ? "mdi-play" : "mdi-pause"}`;
                toggle.querySelector(".palantir-poll-status__action").textContent = action;
            }
        }
    }

    /**
     * Pause a poll, or resume it, reading at once if it is due.
     *
     * @param poll the poll
     */
    static toggle(poll) {
        poll.paused = !poll.paused;
        if (!poll.paused) {
            poll.missed = true;
            PalantirPolling.beat(true);
        }
        PalantirPollStatus.render(poll, Date.now());
    }
}

/**
 * How a panel that is read once, or when asked, is going, in the look of a poll's pill: when it was read, whether a read
 * is on its way, and whether the last one failed, with Refresh to read it again. The time since the read is updated
 * by a slow clock while the panel shows.
 */
class PalantirReadStatus {
    static readers = [];

    static clock = null;

    static CLOCK = 15000;

    /**
     * Show how the reads of a panel go, and read it once now.
     *
     * @param panel the panel, or its selector
     * @param name what the panel reads, for the Refresh button
     * @param read reads it, returning what it started (a promise or a jQuery request); a read that answers
     *        <code>false</code> failed, and one that starts nothing, such as while its panel is not shown, read nothing
     * @returns {function(): Promise<*>} reads it again, as Refresh does
     */
    static track(panel, name, read) {
        const reader = {panel, name, read, reading: false, succeeded: null, failed: null};
        reader.refresh = () => PalantirReadStatus.run(reader);
        PalantirReadStatus.readers.push(reader);
        if (PalantirReadStatus.clock === null) {
            PalantirReadStatus.clock = setInterval(() => PalantirReadStatus.readers
                .filter(entry => $(entry.panel).is(":visible"))
                .forEach(entry => PalantirReadStatus.render(entry)), PalantirReadStatus.CLOCK);
        }
        reader.refresh();
        return reader.refresh;
    }

    /**
     * Read a panel, as asked: a read asked while another is on its way, such as for another username, takes over, and
     * only the newest one is shown.
     *
     * @param reader the panel's reads
     * @returns {Promise<*>} what the read answered, or false when it failed
     */
    static run(reader) {
        let started = null;
        try {
            started = reader.read();
        } catch (error) {
            started = Promise.reject(error);
        }
        if (started === null || started === undefined) {
            return Promise.resolve(null);
        }
        const sequence = (reader.sequence ?? 0) + 1;
        reader.sequence = sequence;
        reader.reading = true;
        PalantirReadStatus.render(reader);
        const settle = (failed, result) => {
            if (sequence === reader.sequence) {
                reader.reading = false;
                if (failed) {
                    reader.failed = Date.now();
                } else {
                    reader.succeeded = Date.now();
                    reader.failed = null;
                }
                PalantirReadStatus.render(reader);
            }
            return result;
        };
        return Promise.resolve(started).then(result => settle(result === false, result), error => {
            console.debug(`Palantir could not read ${reader.name}`, error);
            return settle(true, false);
        });
    }

    static describe(reader) {
        if (reader.reading) {
            return {state: "refreshing", text: "Reading…"};
        }
        if (reader.failed !== null) {
            const time = palantirClockTime(reader.failed);
            return {state: "failed", text: `Reading failed ${time}`};
        }
        if (reader.succeeded === null) {
            return {state: "waiting", text: "Not read yet"};
        }
        const seconds = Math.max(0, Math.round((Date.now() - reader.succeeded) / 1000));
        const ago = seconds < 60 ? "just now" : seconds < 3600 ? `${Math.floor(seconds / 60)} min ago` : `${Math.floor(seconds / 3600)} h ago`;
        return {state: "live", text: `Read ${ago}`};
    }

    static render(reader) {
        const {state, text} = PalantirReadStatus.describe(reader);
        $(reader.panel).each((index, panel) => PalantirStatusPill.show(PalantirStatusPill.in(panel, {
            data: {read: reader.name},
            title: `Read ${reader.name} again`,
            icon: "mdi-refresh",
            label: "Refresh",
            click: () => reader.refresh()
        }), state, text));
    }
}

/**
 * The status pill that polled panels and read-once panels share: a state icon, a line of text and one button, in the
 * panel's place for it, marked <code>data-palantir-poll-status</code>, such as a toolbar, or else at the top of the panel.
 */
class PalantirStatusPill {
    static STATES = Object.freeze({
        live: "mdi-check-circle-outline",
        waiting: "mdi-timer-sand",
        refreshing: "mdi-refresh mdi-spin",
        paused: "mdi-pause",
        background: "mdi-eye-off-outline",
        held: "mdi-hand-back-left-outline",
        failed: "mdi-alert-outline"
    });

    /**
     * The pill of a panel, made the first time it is shown.
     *
     * @param panel the panel
     * @param options its <code>data</code> attributes, and the <code>title</code>, <code>icon</code>, <code>label</code>
     *        and <code>click</code> of its button
     * @returns {HTMLElement} the pill
     */
    static in(panel, {data, title, icon, label, click}) {
        const slot = panel.querySelector("[data-palantir-poll-status]") ?? panel;
        const existing = Array.from(slot.children).find(child => child.matches(".palantir-poll-status"));
        if (existing) {
            return existing;
        }
        const attributes = Object.fromEntries(Object.entries(data).map(([key, value]) => [`data-${key}`, value]));
        const pill = $("<div>", {class: "palantir-poll-status", ...attributes})
            .append($("<span>", {class: "palantir-poll-status__state"}).append(
                $("<i>", {class: "palantir-poll-status__icon mdi", "aria-hidden": "true"}),
                $("<span>", {class: "palantir-poll-status__text"})))
            .append($("<button>", {type: "button", class: "palantir-poll-status__toggle", title})
                .append($("<i>", {class: `mdi ${icon}`, "aria-hidden": "true"}),
                    $("<span>", {class: "palantir-poll-status__action", text: label}))
                .on("click", click))[0];
        slot.prepend(pill);
        return pill;
    }

    /**
     * Show a state and its text in a pill, changing only what changed.
     *
     * @param pill the pill
     * @param state the state, one of {@link PalantirStatusPill.STATES}
     * @param text the text
     */
    static show(pill, state, text) {
        if (pill.dataset.state !== state) {
            pill.dataset.state = state;
            pill.querySelector(".palantir-poll-status__icon").className = `palantir-poll-status__icon mdi ${PalantirStatusPill.STATES[state]}`;
        }
        const label = pill.querySelector(".palantir-poll-status__text");
        if (label.textContent !== text) {
            label.textContent = text;
        }
    }
}

const PALANTIR_LARGE_IDS = new Set();

const PALANTIR_TEXT_IDS = new Set();

const PALANTIR_NUMBER_ID_HOLDERS = new WeakSet();

const PALANTIR_NUMBER_ID_MARK = "\uE000";

/**
 * Keep a numeric id too large for an exact JavaScript number as the text of its digits, and remember that it is a
 * number, so {@link palantirStringifyJson} writes it back as one. Text that only looks like such a number, such as a
 * value someone typed in a map, is not remembered and stays text.
 *
 * @param digits the digits of the id
 * @returns {string} the digits
 */
function palantirLargeId(digits) {
    PALANTIR_LARGE_IDS.add(digits);
    return digits;
}

/**
 * Whether a value is the text of an integer too large for an exact JavaScript number.
 *
 * @param value the value
 * @returns {boolean} true for such digits
 */
function palantirIsLargeDigits(value) {
    return typeof value === "string" && /^-?(?:0|[1-9]\d*)$/.test(value) && !Number.isSafeInteger(Number(value));
}

/**
 * Read JSON keeping every id exactly as CAS wrote it. CAS ids, such as those of applications, are 64-bit numbers, and
 * JavaScript numbers are exact only up to 2^53, so two neighbouring large ids would read as the same number and an
 * action on one could reach the other. An id too large to be exact is read as the text of its digits instead; ids that
 * fit stay numbers. The object that held such a number is remembered, and so are the digits of ids that were text, so
 * a text id is never written back as a number because another object held the same digits as one.
 *
 * @param text the JSON text
 * @returns {*} the value it holds
 */
function palantirParseJson(text) {
    const marked = String(text).replace(/("id"\s*:\s*)(-?(?:0|[1-9]\d*))(?=\s*[,}\]])/g,
        (match, key, digits) => Number.isSafeInteger(Number(digits)) ? match : `${key}"\\uE000${palantirLargeId(digits)}"`);
    return JSON.parse(marked, function (key, value) {
        if (key === "id" && typeof value === "string") {
            if (value.startsWith(PALANTIR_NUMBER_ID_MARK)) {
                PALANTIR_NUMBER_ID_HOLDERS.add(this);
                return value.slice(PALANTIR_NUMBER_ID_MARK.length);
            }
            if (palantirIsLargeDigits(value)) {
                PALANTIR_TEXT_IDS.add(value);
            }
        }
        return value;
    });
}

/**
 * Write JSON the way CAS reads it: an id kept as the text of its digits by {@link palantirParseJson}, because it is too
 * large for an exact JavaScript number, is written as the number it is. An id is written as a number when the object
 * holding it was read with it as one, or, for a copy of such an object or an id entered as a number
 * ({@link palantirLargeId}), when its digits were only ever a number; an id that was text, such as an entry of a map
 * holding digits, stays text.
 *
 * @param value the value
 * @param indent the indentation, as JSON.stringify takes it
 * @returns {string} the JSON text
 */
function palantirStringifyJson(value, indent) {
    const text = JSON.stringify(value, function (key, entry) {
        if (key === "id" && palantirIsLargeDigits(entry) && (PALANTIR_NUMBER_ID_HOLDERS.has(this)
            || PALANTIR_LARGE_IDS.has(entry) && !PALANTIR_TEXT_IDS.has(entry))) {
            return `${PALANTIR_NUMBER_ID_MARK}${entry}`;
        }
        return entry;
    }, indent);
    return text === undefined ? text : text.replace(/"\uE000(-?(?:0|[1-9]\d*))"/g, "$1");
}

if (typeof $ !== "undefined" && $.ajaxSetup) {
    $.ajaxSetup({converters: {"text json": palantirParseJson}});
}

/**
 * Send the CSRF token with every request Palantir makes that changes something on this server. CAS asks for the token
 * on such requests to the actuator and to Palantir when they rely on the browser's session, so another site cannot
 * make them on the operator's behalf; the token is read from the cookie CAS sets for the page.
 */
class PalantirCsrf {
    static HEADER = "X-CSRF-TOKEN";

    static PARAMETER = "_csrf";

    static token() {
        const cookie = document.cookie.split(";").map(entry => entry.trim()).find(entry => entry.startsWith("XSRF-TOKEN="));
        if (!cookie) {
            return null;
        }
        try {
            return decodeURIComponent(cookie.slice("XSRF-TOKEN=".length)) || null;
        } catch (error) {
            return null;
        }
    }

    static needed(method, url) {
        if (["GET", "HEAD", "OPTIONS", "TRACE"].includes(String(method ?? "GET").toUpperCase())) {
            return false;
        }
        try {
            return new URL(url, window.location.href).origin === window.location.origin;
        } catch (error) {
            return false;
        }
    }

    /**
     * Add the token to a form that is about to be posted to this server, such as the one that signs out.
     *
     * @param form the form
     */
    static addTo(form) {
        const token = PalantirCsrf.token();
        if (token !== null && PalantirCsrf.needed(form.method || "POST", form.action)) {
            const input = document.createElement("input");
            input.type = "hidden";
            input.name = PalantirCsrf.PARAMETER;
            input.value = token;
            form.appendChild(input);
        }
    }

    static install() {
        if (typeof $ !== "undefined" && $.ajaxPrefilter) {
            $.ajaxPrefilter((options, originalOptions, xhr) => {
                const token = PalantirCsrf.token();
                if (token !== null && PalantirCsrf.needed(options.type ?? options.method, options.url)) {
                    xhr.setRequestHeader(PalantirCsrf.HEADER, token);
                }
            });
        }
        if (typeof window.fetch === "function") {
            const send = window.fetch.bind(window);
            window.fetch = (input, init = {}) => {
                const request = input instanceof Request ? input : null;
                const method = init.method ?? request?.method ?? "GET";
                const url = request ? request.url : String(input);
                const token = PalantirCsrf.token();
                if (token === null || !PalantirCsrf.needed(method, url)) {
                    return send(input, init);
                }
                const headers = new Headers(init.headers ?? request?.headers ?? undefined);
                if (!headers.has(PalantirCsrf.HEADER)) {
                    headers.set(PalantirCsrf.HEADER, token);
                }
                return send(input, {...init, headers});
            };
        }
    }
}

PalantirCsrf.install();

/**
 * A modal progress dialog for work the operator has to wait for: a message saying what is happening, a bar that
 * shows how far along it is or, when the server does not say, that it is busy, and how long it has taken so far.
 */
class PalantirProgress {
    static timer = null;

    static started = 0;

    static detail = "";

    static message = "";

    static percent = null;

    /**
     * Open the dialog. The dialog shows what is happening once it has opened, which is the latest message reported by
     * then: the work may already have moved on, such as a request that was answered before the dialog finished opening.
     *
     * @param title what the work is
     * @param message what is happening first
     * @param detail what the work is about, such as a file name and size
     * @param percent how far along the work starts, or null to show it busy until progress is reported
     */
    static open(title, message, detail = "", percent = null) {
        PalantirProgress.stop();
        PalantirProgress.started = Date.now();
        PalantirProgress.detail = detail;
        PalantirProgress.message = message;
        PalantirProgress.percent = percent;
        Swal.fire({
            titleText: title,
            html: `
                <div class="palantir-progress">
                    <p class="palantir-progress__message" aria-live="polite"></p>
                    <div class="palantir-progress__track" role="progressbar" aria-valuemin="0" aria-valuemax="100">
                        <span class="palantir-progress__bar"></span>
                    </div>
                    <p class="palantir-progress__detail"></p>
                </div>`,
            allowOutsideClick: false,
            allowEscapeKey: false,
            showConfirmButton: false,
            didOpen: popup => {
                $(popup).find(".palantir-progress__track").attr("aria-label", title);
                PalantirProgress.update(PalantirProgress.message, PalantirProgress.percent);
            }
        });
        PalantirProgress.timer = setInterval(() => PalantirProgress.tick(), 1000);
    }

    /**
     * Say what is happening and how far along it is. Both are kept for the dialog to show once it has opened.
     *
     * @param message what is happening
     * @param percent how far along it is, from 0 to 100, or null when only the server knows and it is busy
     */
    static update(message, percent = null) {
        PalantirProgress.message = message;
        PalantirProgress.percent = percent;
        const progress = $(Swal.getHtmlContainer()).find(".palantir-progress");
        if (progress.length === 0) {
            return;
        }
        progress.find(".palantir-progress__message").text(message);
        const track = progress.find(".palantir-progress__track");
        if (percent === null) {
            track.addClass("is-busy").removeAttr("aria-valuenow").attr("aria-valuetext", message);
            track.find(".palantir-progress__bar").css("width", "");
        } else {
            const value = Math.max(0, Math.min(100, Math.round(percent)));
            track.removeClass("is-busy").attr("aria-valuenow", value).attr("aria-valuetext", `${value}%`);
            track.find(".palantir-progress__bar").css("width", `${value}%`);
        }
        PalantirProgress.tick();
    }

    /**
     * Show how long the work has taken so far.
     */
    static tick() {
        const seconds = Math.floor((Date.now() - PalantirProgress.started) / 1000);
        const elapsed = `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
        $(Swal.getHtmlContainer()).find(".palantir-progress__detail")
            .text([PalantirProgress.detail, `Elapsed ${elapsed}`].filter(Boolean).join(" · "));
    }

    static stop() {
        clearInterval(PalantirProgress.timer);
        PalantirProgress.timer = null;
    }

    /**
     * Close the dialog, if it is still the one open.
     */
    static close() {
        PalantirProgress.stop();
        if ($(Swal.getHtmlContainer()).find(".palantir-progress").length > 0) {
            Swal.close();
        }
    }

    /**
     * Write a size in bytes the way people read it.
     *
     * @param bytes the size
     * @returns {string} the size
     */
    static size(bytes) {
        const units = ["bytes", "KB", "MB", "GB"];
        let value = Number(bytes) || 0;
        let unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return unit === 0 ? `${value} ${units[0]}` : `${value.toFixed(1)} ${units[unit]}`;
    }
}

/**
 * Let a SweetAlert opened over a modal jQuery UI dialog take focus. The dialog keeps focus inside itself and would
 * otherwise pull it back from the alert's fields and buttons, which sit outside the dialog.
 */
function allowAlertsOverModalDialogs() {
    if (!$.ui?.dialog || $.ui.dialog.prototype.palantirAllowsAlerts) {
        return;
    }
    $.widget("ui.dialog", $.ui.dialog, {
        palantirAllowsAlerts: true,
        _allowInteraction(event) {
            return $(event.target).closest(".swal2-container").length > 0 || this._super(event);
        }
    });
}

/**
 * Read a date as the actuator endpoints answer it: an ISO date, possibly followed by a zone id in brackets, or a
 * number of seconds or milliseconds since the epoch.
 *
 * @param value the date as answered
 * @returns {Date|null} the date, or null when it cannot be read
 */
function palantirRecordDate(value) {
    if (value === undefined || value === null || value === "") {
        return null;
    }
    const date = typeof value === "number"
        ? new Date(value < 1e12 ? value * 1000 : value)
        : new Date(Date.parse(String(value).replace(/\[[^\]]*\]$/, "")));
    return Number.isNaN(date.getTime()) ? null : date;
}

function palantirRecordAgo(date) {
    if (!date) {
        return "at an unknown time";
    }
    const seconds = Math.max(0, Math.round((Date.now() - date.getTime()) / 1000));
    if (seconds < 45) {
        return "just now";
    }
    const minutes = Math.round(seconds / 60);
    if (minutes < 60) {
        return `${minutes} min ago`;
    }
    const hours = Math.round(minutes / 60);
    if (hours < 48) {
        return `${hours} h ago`;
    }
    return `${Math.round(hours / 24)} days ago`;
}

function palantirRecordWhen(date) {
    return date ? date.toLocaleString(undefined, {dateStyle: "medium", timeStyle: "short"}) : "Unknown";
}

/**
 * Put a switch of a dialog in the state chosen last time, which the browser keeps.
 *
 * @param {string|jQuery} scope where the switch is, or a selector of it
 * @param {string} id the id of the switch's input; its button has the same id followed by Button
 * @param {string} preference the browser storage key that holds the state chosen last time
 */
function restorePalantirSwitch(scope, id, preference) {
    let saved = null;
    try {
        saved = localStorage.getItem(preference);
    } catch (error) {
        console.debug("The state of a switch cannot be read from the browser", error);
    }
    if (saved === null) {
        return;
    }
    $(scope).find(`#${id}`).val(saved);
    $(scope).find(`#${id}Button`)
        .toggleClass("mdc-switch--selected", saved === "true")
        .toggleClass("mdc-switch--unselected", saved !== "true")
        .attr("aria-checked", saved === "true" ? "true" : "false");
}

/**
 * Give the rows and cells a data table drew the Material look the dashboard's tables share.
 *
 * @param {string|Element} table the table, or a selector of it
 */
function decoratePalantirTableRows(table) {
    $(table).find("tr").addClass("mdc-data-table__row");
    $(table).find("td").addClass("mdc-data-table__cell");
}

/**
 * Make a data table with the settings the dashboard's tables share: ten rows a page, column widths left to the page's
 * styles rather than measured by DataTables, and rows and cells given the dashboard's Material look after every draw.
 * Any setting can be overridden. A table's own <code>drawCallback</code> runs after the rows are decorated, with the
 * same <code>this</code> and arguments DataTables passes.
 *
 * @param {string|Element|jQuery} table the table, or a selector of it
 * @param {object} options the DataTables settings of this table
 * @returns {*} the DataTables API of the table
 */
function palantirDataTable(table, {drawCallback, ...options} = {}) {
    const element = $(table);
    return element.DataTable({
        pageLength: 10,
        autoWidth: false,
        ...options,
        drawCallback: function (...settings) {
            decoratePalantirTableRows(element);
            drawCallback?.apply(this, settings);
        }
    });
}

/**
 * Give the search box, page length menu and paging buttons around a data table the Material look of the dashboard.
 *
 * @param {string|Element} selector the table, or a selector of it
 */
function applyMdcDataTableControls(selector) {
    const wrapper = $(selector).closest(".dataTables_wrapper, .dt-container");
    wrapper.find(".dataTables_filter input, .dt-search input")
        .addClass("mdc-text-field__input form-control palantir-datatable-search-input")
        .attr("aria-label", "Search table");
    wrapper.find(".dataTables_length select, .dt-length select")
        .addClass("mdc-select__native-control form-select");
    wrapper.find(".paginate_button, .dt-paging-button")
        .addClass("mdc-button mdc-button--outlined");
}

/**
 * A time the server reports, as the browser shows times: the value itself when it is not a time.
 *
 * @param value the time, as text or milliseconds since the epoch
 * @returns {string|null} the time as the browser shows it, or null when there is no value
 */
function palantirLocalTime(value) {
    if (value === undefined || value === null || value === "") {
        return null;
    }
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString();
}

/**
 * A time the server reports as an element that shows it as the browser shows times and gives its exact ISO time as
 * a tooltip; the value itself, escaped, when it is not a time.
 *
 * @param value the time, as text or milliseconds since the epoch
 * @returns {string} the markup
 */
function palantirTimeMarkup(value) {
    const date = new Date(value ?? "");
    return Number.isNaN(date.getTime())
        ? escapePalantirMarkup(String(value ?? ""))
        : `<span title="${escapePalantirMarkup(date.toISOString())}">${escapePalantirMarkup(date.toLocaleString())}</span>`;
}

/**
 * The hour and minute of a time, as the browser shows them, for status lines and chart labels.
 *
 * @param value the time, as a date, text or milliseconds since the epoch
 * @returns {string} the hour and minute, or nothing when it is not a time
 */
function palantirClockTime(value) {
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? "" : date.toLocaleTimeString([], {hour: "2-digit", minute: "2-digit"});
}

/**
 * The day and time of an hour of a chart, as the browser shows them, for the chart's tooltips.
 *
 * @param value the hour, as a date or milliseconds since the epoch
 * @returns {string} the short weekday, hour and minute
 */
function palantirHourLabel(value) {
    return new Date(value).toLocaleString([], {weekday: "short", hour: "2-digit", minute: "2-digit"});
}

/**
 * Durations as servers report them and as Palantir shows them. A duration arrives as a number in a unit the caller
 * names, or as an ISO-8601 duration such as PT1H30M or P1DT2H; each format takes milliseconds.
 */
class PalantirDurations {
    static ISO_8601 = /^P(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$/;

    /**
     * The milliseconds a duration counts.
     *
     * @param value a number in the given unit, or an ISO-8601 duration
     * @param unit the milliseconds one of the number counts: 1 for milliseconds, 1000 for seconds
     * @returns {number|null} the milliseconds, or null when the value is not a duration
     */
    static millis(value, unit = 1) {
        if (value === undefined || value === null || value === "") {
            return null;
        }
        if (typeof value === "string" && /^P/i.test(value.trim())) {
            const match = value.trim().toUpperCase().match(PalantirDurations.ISO_8601);
            if (!match || match.slice(1).every(part => part === undefined)) {
                return null;
            }
            const [days, hours, minutes, seconds] = match.slice(1).map(part => Number(part ?? 0));
            return (((days * 24 + hours) * 60 + minutes) * 60 + seconds) * 1000;
        }
        const number = Number(value);
        return Number.isFinite(number) ? number * unit : null;
    }

    /**
     * A short duration, such as a request: 250 ms, 1.25 s.
     *
     * @param millis the milliseconds
     * @returns {string} the duration
     */
    static short(millis) {
        return millis < 1000 ? `${Math.round(millis)} ms` : `${(millis / 1000).toFixed(2)} s`;
    }

    /**
     * A duration measured in nanoseconds, such as a span of a trace: 800 ns, 12.5 us, 3.2 ms, 1.25 s.
     *
     * @param value the nanoseconds
     * @returns {string} the duration, or N/A when the value is not a number
     */
    static nanos(value) {
        const nanos = Number(value);
        if (!Number.isFinite(nanos)) {
            return "N/A";
        }
        if (nanos < 1_000) {
            return `${Math.round(nanos)} ns`;
        }
        if (nanos < 1_000_000) {
            return `${(nanos / 1_000).toFixed(1)} us`;
        }
        if (nanos < 1_000_000_000) {
            return `${(nanos / 1_000_000).toFixed(1)} ms`;
        }
        return `${(nanos / 1_000_000_000).toFixed(2)} s`;
    }

    /**
     * A duration of a session, to the second: 45s, 12m 5s, 2h 30m.
     *
     * @param millis the milliseconds
     * @returns {string} the duration
     */
    static clock(millis) {
        const seconds = Math.floor(millis / 1000);
        if (seconds < 60) {
            return `${Math.round(seconds)}s`;
        }
        const minutes = Math.floor(seconds / 60);
        const remainingSeconds = Math.round(seconds % 60);
        if (minutes < 60) {
            return remainingSeconds > 0 ? `${minutes}m ${remainingSeconds}s` : `${minutes}m`;
        }
        const hours = Math.floor(minutes / 60);
        const remainingMinutes = minutes % 60;
        return remainingMinutes > 0 ? `${hours}h ${remainingMinutes}m` : `${hours}h`;
    }

    /**
     * A long duration, such as how long a server has been up: 12 min, 3 h 5 min, 2 d 4 h.
     *
     * @param millis the milliseconds
     * @returns {string} the duration
     */
    static span(millis) {
        const seconds = millis / 1000;
        const days = Math.floor(seconds / 86400);
        const hours = Math.floor(seconds % 86400 / 3600);
        const minutes = Math.floor(seconds % 3600 / 60);
        return days > 0 ? `${days} d ${hours} h` : hours > 0 ? `${hours} h ${minutes} min` : `${minutes} min`;
    }

    /**
     * A configured duration, in the largest unit it is a whole number of: 0 ms, 1500 ms, 30 s, 5 min, 2 h.
     *
     * @param millis the milliseconds
     * @returns {string} the duration
     */
    static exact(millis) {
        if (millis === 0) {
            return "0 ms";
        }
        if (millis % 3_600_000 === 0) {
            return `${millis / 3_600_000} h`;
        }
        if (millis % 60_000 === 0) {
            return `${millis / 60_000} min`;
        }
        if (millis % 1_000 === 0) {
            return `${millis / 1_000} s`;
        }
        return `${millis} ms`;
    }
}

/**
 * Put a card view where a table sits, and show what to do before anything is searched.
 *
 * @param {string} tableId the table the cards stand in for
 * @param {string} cardsId the element that holds the cards
 * @param {string} prompt what to do before anything is searched
 */
function placePalantirRecordCards(tableId, cardsId, prompt) {
    const tableRow = $(`#${tableId}`).closest(".dt-layout-row");
    if (tableRow.length > 0) {
        $(`#${cardsId}`).insertAfter(tableRow);
    }
    $(`#${cardsId}`).html(palantirHtml`<p class="palantir-empty-state">${prompt}</p>`);
}

/**
 * The cards of the rows a table shows on its current page, each marked with its row, so that the row's context menu
 * also opens on its card.
 *
 * @param {object} table the table the cards stand in for
 * @param {Function} record the record a row carries, if any
 * @param {Function} card draws the card of one record
 * @returns {Array<object>} the cards, as elements
 */
function palantirRowCards(table, record, card) {
    return table.rows({page: "current", search: "applied"}).indexes().toArray()
        .map(index => ({index, value: record(table.row(index).data())}))
        .filter(({value}) => value)
        .map(({index, value}) => $(card(value)).attr("data-palantir-row", index));
}

/**
 * The button that opens the actions of a card, the same as the context menu of its row in the table.
 *
 * @param {string} label what the card is, for the button's accessible name
 * @returns {string} the button markup
 */
function palantirRecordCardMenuButton(label) {
    return palantirHtml`<button type="button" class="palantir-icon-button palantir-record-card__menu" data-palantir-card-menu
                aria-label="Actions for ${label}" title="More actions" aria-haspopup="menu">
                <i class="mdi mdi-dots-vertical" aria-hidden="true"></i>
            </button>`;
}

/**
 * Draw one card per row the table shows on its current page, once something was searched. A row carries the record
 * its card is drawn from.
 *
 * @param {object} table the table the cards stand in for
 * @param {string} cardsId the element that holds the cards
 * @param {Function} card draws the card of one record
 * @param {Function} emptyMessage what to say when the search found nothing, given what was searched for
 */
function renderPalantirRecordCards(table, cardsId, card, emptyMessage) {
    const container = $(`#${cardsId}`);
    if (container.length === 0 || container.data("searched") === undefined) {
        return;
    }
    const cards = palantirRowCards(table, row => row?.record, card);
    if (cards.length > 0) {
        container.empty().append(cards);
        applyPalantirEndpointAccess(container[0]);
    } else {
        const message = table.search() === "" ? emptyMessage(container.data("searched")) : "Nothing matches that search.";
        container.html(palantirHtml`<p class="palantir-empty-state">${message}</p>`);
    }
}

/**
 * Escape text for markup, the one way Palantir does it: put a value that may come from outside, such as from CAS or
 * from what someone typed, into HTML as text, in elements and attributes alike.
 *
 * @param value the value; nothing is written as an empty string
 * @returns {string} the escaped text
 */
function escapePalantirMarkup(value) {
    return String(value ?? "").replace(/[&<>"']/g, character => ({
        "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;"
    })[character]);
}

/**
 * Markup written on purpose, which {@link palantirHtml} puts in as it is, such as an icon or the markup of a
 * jQuery-built element. Made by {@link palantirHtml.raw}.
 */
class PalantirMarkup {
    constructor(markup) {
        this.markup = markup;
    }

    toString() {
        return this.markup;
    }
}

const PALANTIR_MARKUP_MADE = new Set();

/**
 * Build markup from a template, escaping every value put in it, in elements and attributes alike, so a value from CAS or
 * from what someone typed is always text. Between tags, these go in as markup: what another <code>palantirHtml</code>
 * template made in the same step (the same run of code, before any <code>await</code>), arrays of such values, which
 * are joined, and what {@link palantirHtml.raw} marks; there, <code>null</code>, <code>undefined</code> and
 * <code>false</code> write nothing, so <code>${shown && palantirHtml`…`}</code> works. Inside a tag, such as in an
 * attribute value, every value is escaped text except what {@link palantirHtml.raw} marks, and only <code>null</code>
 * and <code>undefined</code> write nothing, so <code>aria-checked="${checked}"</code> reads <code>true</code> or
 * <code>false</code>.
 *
 * @param strings the template's text
 * @param values the values put in it
 * @returns {string} the markup
 */
function palantirHtml(strings, ...values) {
    let markup = strings[0];
    values.forEach((value, index) => {
        const inTag = markup.lastIndexOf("<") > markup.lastIndexOf(">");
        markup += (inTag ? palantirAttributeOf(value) : palantirMarkupOf(value)) + strings[index + 1];
    });
    if (PALANTIR_MARKUP_MADE.size === 0) {
        queueMicrotask(() => PALANTIR_MARKUP_MADE.clear());
    }
    PALANTIR_MARKUP_MADE.add(markup);
    return markup;
}

palantirHtml.raw = markup => new PalantirMarkup(String(markup ?? ""));

function palantirAttributeOf(value) {
    if (value === null || value === undefined) {
        return "";
    }
    if (Array.isArray(value)) {
        return value.map(palantirAttributeOf).join("");
    }
    return value instanceof PalantirMarkup ? value.markup : escapePalantirMarkup(value);
}

function palantirMarkupOf(value) {
    if (value === null || value === undefined || value === false) {
        return "";
    }
    if (Array.isArray(value)) {
        return value.map(palantirMarkupOf).join("");
    }
    if (value instanceof PalantirMarkup) {
        return value.markup;
    }
    const text = String(value);
    return PALANTIR_MARKUP_MADE.has(text) ? text : escapePalantirMarkup(text);
}

/**
 * The renderer of a DataTables column that holds text: the cell keeps its value as it is for sorting, searching and
 * grouping, and shows it escaped, so a column of plain text needs no escaping where its rows are added. Use it as the
 * column's <code>render</code>.
 *
 * @param data the cell value
 * @param type the DataTables rendering type
 * @returns {*} the escaped text for display, otherwise the value
 */
function palantirTextColumn(data, type) {
    return type === "display" ? escapePalantirMarkup(data) : data ?? "";
}

/**
 * A value shown as code in a table cell or a card: the value is escaped, so text that came from a request, such as a
 * username, a user agent or an attribute value, is shown as written and never read as markup.
 *
 * @param value the value; null and undefined show as nothing
 * @returns {string} the markup
 */
function palantirCode(value) {
    const text = value === null || value === undefined ? "" : typeof value === "object" ? JSON.stringify(value) : String(value);
    return palantirHtml`<code>${text}</code>`;
}

/**
 * How an audit action turned out, as its name tells: what failed or was refused, what was held back such as a throttled
 * or unconfirmed request, and what succeeded. Each outcome is a regular expression over the action name; failure is
 * checked first, since names such as INVALID also contain a success word.
 */
const PALANTIR_AUDIT_OUTCOMES = Object.freeze({
    failure: "fail|deny|denied|error|exception|unauthori[sz]ed|unauthenticated|insufficient|invalid",
    warning: "throttl|not_confirmed|declin|cancel|expire",
    success: "success|succeed|grant|allow|valid"
});

/**
 * The outcome of an audit action: failure, warning, success or unknown.
 *
 * @param action the audit action, such as AUTHENTICATION_SUCCESS
 * @returns {string} the outcome
 */
function palantirAuditOutcome(action) {
    const value = String(action ?? "");
    return Object.entries(PALANTIR_AUDIT_OUTCOMES).find(([, pattern]) => new RegExp(pattern, "i").test(value))?.[0] ?? "unknown";
}

/**
 * An audit action as a pill colored by its outcome, the same on every page that lists audit records.
 *
 * @param action the audit action
 * @returns {string} the markup
 */
function palantirAuditAction(action) {
    const text = String(action ?? "") || "N/A";
    return `<span class="audit-action-tag audit-action-${palantirAuditOutcome(action)}" title="${escapePalantirMarkup(text)}">`
        + `${escapePalantirMarkup(text).replaceAll("_", "_<wbr>")}</span>`;
}

/**
 * Short-lived secrets Palantir keeps for the tab across a reload, such as the access token CAS issued to the MCP Server
 * page: in session storage, so they go with the tab, bound to the Palantir user, and dropped once expired. Storage may be
 * unavailable or full, in which case nothing is kept and the page asks again.
 */
class PalantirSessionSecrets {
    static PREFIX = "palantir.secret.";

    static user() {
        return String($("#palantirPageTitle").attr("data-palantir-user") ?? "");
    }

    static keep(name, value, expiresAt = null) {
        try {
            window.sessionStorage.setItem(PalantirSessionSecrets.PREFIX + name,
                JSON.stringify({user: PalantirSessionSecrets.user(), expiresAt, value}));
        } catch (error) {
            console.debug("Session storage is not available", error);
        }
    }

    static read(name) {
        try {
            const stored = JSON.parse(window.sessionStorage.getItem(PalantirSessionSecrets.PREFIX + name) ?? "null");
            if (stored && stored.user === PalantirSessionSecrets.user() && (stored.expiresAt === null || stored.expiresAt > Date.now())) {
                return stored.value;
            }
        } catch (error) {
            console.debug("Session storage is not available", error);
        }
        PalantirSessionSecrets.forget(name);
        return null;
    }

    static forget(name) {
        try {
            window.sessionStorage.removeItem(PalantirSessionSecrets.PREFIX + name);
        } catch (error) {
            console.debug("Session storage is not available", error);
        }
    }

    static forgetAll() {
        try {
            Object.keys(window.sessionStorage)
                .filter(key => key.startsWith(PalantirSessionSecrets.PREFIX))
                .forEach(key => window.sessionStorage.removeItem(key));
        } catch (error) {
            console.debug("Session storage is not available", error);
        }
    }
}

/**
 * Explain why a change cannot be made from Palantir.
 *
 * @param name the endpoint id
 * @returns {string} the explanation
 */
function palantirReadOnlyMessage(name) {
    return `The ${name} endpoint is read-only on this CAS server, so this change cannot be made from Palantir.`;
}

/**
 * Disable the controls that change something through a read-only endpoint, under the given element. Such a
 * control names its endpoint in a data-palantir-write attribute.
 *
 * @param root the element to look under
 */
function applyPalantirEndpointAccess(root = document) {
    $(root).find("[data-palantir-write]").addBack("[data-palantir-write]").each((index, element) => {
        const name = element.dataset.palantirWrite;
        if (CasActuatorEndpoints.writable(name)) {
            return;
        }
        const message = palantirReadOnlyMessage(name);
        if ("disabled" in element) {
            element.disabled = true;
        } else {
            element.setAttribute("aria-disabled", "true");
            element.setAttribute("tabindex", "-1");
        }
        element.classList.add("palantir-read-only");
        element.title = message;
    });
}

/**
 * Hold back what a read-only endpoint refuses: disable the controls that would change something through it, also
 * when they are drawn later, and refuse a request that would change something through it before it is sent.
 */
function initializePalantirEndpointAccess() {
    if (!CasActuatorEndpoints.anyReadOnly()) {
        return;
    }
    applyPalantirEndpointAccess();
    new MutationObserver(mutations => {
        for (const mutation of mutations) {
            for (const node of mutation.addedNodes) {
                if (node.nodeType === Node.ELEMENT_NODE) {
                    applyPalantirEndpointAccess(node);
                }
            }
        }
    }).observe(document.body, {childList: true, subtree: true});
    $.ajaxPrefilter((options, originalOptions, xhr) => {
        const method = String(options.type ?? options.method ?? "GET").toUpperCase();
        if (["GET", "HEAD", "OPTIONS"].includes(method)) {
            return;
        }
        const name = CasActuatorEndpoints.endpointFor(options.url);
        if (name && !CasActuatorEndpoints.writable(name) && !CasActuatorEndpoints.readOperation(options.url)) {
            xhr.abort(PALANTIR_READ_ONLY);
            notyf.dismissAll();
            notyf.error(palantirReadOnlyMessage(name));
        }
    });
}

/**
 * A context menu item that changes something through a read-only endpoint is shown disabled. Such an item names
 * its endpoint in its write property.
 *
 * @param item the menu item
 * @returns {object} the item as the menu shows it
 */
function restrictContextMenuItem(item) {
    if (item === null || typeof item !== "object" || !item.write) {
        return item;
    }
    const menuItem = {...item};
    delete menuItem.write;
    if (!CasActuatorEndpoints.writable(item.write)) {
        menuItem.disabled = true;
    }
    return menuItem;
}

function displayBanner(error) {
    if (error?.statusText === PALANTIR_READ_ONLY || error?.statusText === "abort") {
        return;
    }
    let message = "";
    if (error.hasOwnProperty("status")) {
        switch (error.status) {
        case 401:
            message = "You are not authorized to access this resource. Are you sure you are authenticated?";
            break;
        case 403:
            message = "You are forbidden from accessing this resource. Are you sure you have the necessary permissions and the entry is correctly registered with CAS?";
            break;
        case 400:
        case 500:
        case 503:
            message = "Unable to process or accept the request. Check CAS server logs for details.";
            break;
        case 0:
            message = error.statusText === "timeout"
                ? "The CAS server took too long to respond. Check CAS server logs for slow requests."
                : "Unable to contact the CAS server. Are you sure the server is reachable?";
            break;
        default:
            message = `HTTP error: ${error.status}. `;
            break;
        }
    }
    if (error.hasOwnProperty("path")) {
        message += `Unable to make an API call to ${error.path}. Is the endpoint enabled and available?`;
    }
    if (message.length === 0) {
        if (typeof error === "string") {
            message = error;
        } else {
            message = error.message;
        }
    }
    notyf.dismissAll();
    notyf.error(message);
}

/**
 * Highlight the code blocks in, or among, the given elements again, after their text changed. Only the blocks asked
 * for are highlighted, never the whole page, and never a block marked <code>nohighlight</code>, such as the log
 * streams, whose text is plain and long.
 *
 * @param root the elements, or a selector for them: code blocks, or elements holding them
 */
function highlightElements(root) {
    if (typeof hljs === "undefined") {
        return;
    }
    $(root).find("pre code").addBack("pre code").not(".nohighlight").each((index, element) => {
        delete element.dataset.highlighted;
        hljs.highlightElement(element);
    });
}

const palantirInputIconRules = [
    {
        icon: "mdi-key-variant",
        pattern: /\b(client secrets?|api keys?|access tokens?|bearer tokens?|auth(?:orization)? headers?|secrets?|tokens?)\b/
    },
    {icon: "mdi-lock-outline", pattern: /\b(passwords?|passphrases?|credentials?)\b/},
    {icon: "mdi-card-account-details-outline", pattern: /\b(user ?name attribute|principal (?:id )?attribute)\b/},
    {
        icon: "mdi-identifier",
        pattern: /\b(client ids?|entity ids?|tenant ids?|store ids?|requester ids?|subject ids?|resource ids?|zone ids?)\b/
    },
    {icon: "mdi-account-search", pattern: /\b(user ?names?|user ids?|principal names?|principal ids?)\b/},
    {icon: "mdi-email-outline", pattern: /\b(e-?mails?|mail addresses?)\b/},
    {icon: "mdi-phone-outline", pattern: /\b(phones?|telephones?|mobiles?|sms numbers?)\b/},
    {icon: "mdi-ticket-confirmation-outline", pattern: /\btickets?\b/},
    {icon: "mdi-link-variant", pattern: /\b(urls?|uris?|endpoints?|redirects?|callbacks?|webhooks?)\b/},
    {icon: "mdi-file-outline", pattern: /\b(files?|file paths?|resource paths?|metadata locations?)\b/},
    {icon: "mdi-web", pattern: /\b(services?|applications?)\b/},
    {icon: "mdi-ip-network", pattern: /\b(ip address|network address)\b/},
    {icon: "mdi-server", pattern: /\b(host ?name|server address|server host)\b/},
    {icon: "mdi-ethernet", pattern: /\b(port number|server port|ldap port)\b/},
    {icon: "mdi-database", pattern: /\b(database|data source|datasource|jdbc|sql query|database query)\b/},
    {icon: "mdi-certificate", pattern: /\b(certificate|key store|keystore|trust store|truststore|public key)\b/},
    {icon: "mdi-regex", pattern: /\b(regex|regular expressions?|patterns?)\b/},
    {icon: "mdi-calendar-clock", pattern: /\b(date|time|duration|expiration|expiry|timeout)\b/},
    {icon: "mdi-card-account-details-outline", pattern: /\b(attributes?|claims?)\b/},
    {icon: "mdi-account-group", pattern: /\bgroups?\b/},
    {icon: "mdi-shield-account", pattern: /\b(roles?|permissions?)\b/},
    {icon: "mdi-target", pattern: /\bscopes?\b/},
    {icon: "mdi-domain", pattern: /\b(domains?|namespaces?|tenants?|organizations?)\b/},
    {icon: "mdi-translate", pattern: /\b(locales?|languages?)\b/},
    {icon: "mdi-database-search", pattern: /\bqueries?\b/}
];
const palantirIconInputTypes = new Set([
    "text", "password", "email", "tel", "url", "search", "number", "date", "datetime-local", "time"
]);

function normalizePalantirInputDescriptor(value) {
    return String(value ?? "")
        .replace(/([a-z\d])([A-Z])/g, "$1 $2")
        .replace(/[_./:-]+/g, " ")
        .replace(/[^a-z\d\s-]/gi, " ")
        .replace(/\s+/g, " ")
        .trim()
        .toLowerCase();
}

function palantirInputDescriptors(input) {
    const textField = input.closest(".mdc-text-field");
    const floatingLabel = textField?.querySelector(".mdc-floating-label")?.textContent;
    const associatedLabel = !floatingLabel && input.labels?.length > 0
        ? input.labels[0].textContent
        : "";
    const identity = normalizePalantirInputDescriptor([input.id, input.name].filter(Boolean).join(" "))
        .replace(/\bregistered service\b/g, " ");
    return [
        normalizePalantirInputDescriptor([
            input.dataset.paramName,
            input.autocomplete,
            input.placeholder,
            floatingLabel,
            associatedLabel
        ].filter(Boolean).join(" ")),
        normalizePalantirInputDescriptor(identity),
        normalizePalantirInputDescriptor(input.title)
    ].filter(Boolean);
}

function resolvePalantirInputIcon(input) {
    const type = String(input.type ?? "text").toLowerCase();
    const descriptors = palantirInputDescriptors(input);
    if (type === "password") {
        return descriptors.some(descriptor => /\b(secret|token|authorization header)\b/.test(descriptor))
            ? "mdi-key-variant"
            : "mdi-lock-outline";
    }
    const typeIcons = {
        email: "mdi-email-outline",
        tel: "mdi-phone-outline",
        url: "mdi-link-variant",
        search: "mdi-magnify",
        date: "mdi-calendar-clock",
        "datetime-local": "mdi-calendar-clock",
        time: "mdi-clock-outline"
    };
    if (typeIcons[type]) {
        return typeIcons[type];
    }
    for (const descriptor of descriptors) {
        const rule = palantirInputIconRules.find(candidate => candidate.pattern.test(descriptor));
        if (rule) {
            return rule.icon;
        }
    }
    return undefined;
}

function decoratePalantirInputIcon(input) {
    const type = String(input.type ?? "text").toLowerCase();
    const textField = input.closest(".mdc-text-field");
    if (!textField || !palantirIconInputTypes.has(type)
        || textField.querySelector(".mdc-text-field__icon--leading")) {
        return;
    }

    const iconName = resolvePalantirInputIcon(input);
    if (!iconName) {
        return;
    }

    const icon = document.createElement("i");
    icon.className = `mdi ${iconName} mdc-text-field__icon mdc-text-field__icon--leading palantir-input-icon`;
    icon.setAttribute("aria-hidden", "true");
    icon.setAttribute("tabindex", "-1");
    input.before(icon);
    const outline = Array.from(textField.children)
        .find(child => child.classList.contains("mdc-notched-outline"));
    if (outline) {
        textField.append(outline);
    }
    textField.classList.add("mdc-text-field--with-leading-icon");
}

function decoratePalantirInputIcons(root = document) {
    const selector = "input.mdc-text-field__input";
    if (root.matches?.(selector)) {
        decoratePalantirInputIcon(root);
    }
    root.querySelectorAll?.(selector).forEach(decoratePalantirInputIcon);
}

/**
 * Watch for inputs added after load and decorate them, in batches.
 *
 * The inputs present at load are decorated by initializePalantirWidgets, panel by panel, as each
 * tab opens; this observer covers everything created afterwards.
 *
 * The observer watches the whole dashboard, and a data table redraw inserts hundreds of nodes at
 * once. Decorating each node as its mutation record arrives made every redraw pay for one
 * querySelectorAll per inserted row; the nodes are collected instead and swept once per frame.
 */
function initializePalantirInputIcons() {
    const pending = new Set();
    let sweepScheduled = false;

    const sweep = () => {
        sweepScheduled = false;
        const nodes = [...pending];
        pending.clear();
        for (const node of nodes) {
            if (node.isConnected) {
                decoratePalantirInputIcons(node);
            }
        }
    };

    const observer = new MutationObserver(mutations => {
        for (const mutation of mutations) {
            for (const node of mutation.addedNodes) {
                if (node.nodeType === Node.ELEMENT_NODE) {
                    pending.add(node);
                }
            }
        }
        if (pending.size > 0 && !sweepScheduled) {
            sweepScheduled = true;
            requestAnimationFrame(sweep);
        }
    });
    observer.observe(document.body, {childList: true, subtree: true});
}

const palantirPollingContextEvent = "palantir:polling-context-changed";
/**
 * Whether the polling context is watched, and whether a change of it is about to be announced.
 */
class PalantirPollingContext {
    static initialized = false;

    static notificationScheduled = false;
}

function isPalantirPollingContextActive(dashboardTab, panelSelector) {
    const tabIndex = typeof dashboardTab === "number" ? dashboardTab : dashboardTab.index;
    if (PalantirPages.active !== tabIndex || document.visibilityState !== "visible"
        || (typeof document.hasFocus === "function" && !document.hasFocus())) {
        return false;
    }

    const navigationItem = $(`nav.sidebar-navigation ul li[data-tab-index='${tabIndex}']`);
    const navigationButton = navigationItem.find(".sidebar-navigation-button");
    if (navigationItem.length === 0 || !navigationItem.is(":visible")
        || navigationItem.is("[disabled], [aria-disabled='true']") || navigationItem.hasClass("ui-state-disabled")
        || navigationButton.is("[disabled], [aria-disabled='true']")) {
        return false;
    }

    const panel = $(panelSelector);
    if (panel.length === 0 || !panel.is(":visible")
        || panel.is("[disabled], [aria-disabled='true']") || panel.hasClass("ui-state-disabled")) {
        return false;
    }

    const panelId = panel.attr("id");
    const innerTab = panelId ? $(`.jqueryui-tabs > ul a[href='#${panelId}']`).first().parent() : $();
    return innerTab.length === 0 || (innerTab.is(":visible")
        && !innerTab.is("[disabled], [aria-disabled='true']") && !innerTab.hasClass("ui-state-disabled"));
}

function notifyPalantirPollingContextChanged() {
    if (PalantirPollingContext.notificationScheduled) {
        return;
    }
    PalantirPollingContext.notificationScheduled = true;
    queueMicrotask(() => {
        PalantirPollingContext.notificationScheduled = false;
        window.dispatchEvent(new CustomEvent(palantirPollingContextEvent));
    });
}

function initializePalantirPollingContext() {
    if (PalantirPollingContext.initialized) {
        return;
    }
    PalantirPollingContext.initialized = true;
    window.addEventListener("focus", notifyPalantirPollingContextChanged);
    window.addEventListener("blur", notifyPalantirPollingContextChanged);
    document.addEventListener("visibilitychange", notifyPalantirPollingContextChanged);
}

/**
 * Collect the elements matching a selector within a root.
 *
 * When the root is the whole document the dashboard's tab panels are skipped: their widgets are
 * built when that tab is first opened, so building them all at load would be paying for fifteen
 * panels to show one.
 *
 * @param selector the widget selector
 * @param root the subtree to search
 * @returns {jQuery} the matching elements
 */
function palantirWidgetTargets(selector, root) {
    const $root = $(root ?? document);
    const found = $root.find(selector).addBack(selector);
    return root && root !== document
        ? found
        : found.filter((_, element) => !element.closest(".attribute-tab"));
}

/**
 * Build the jQuery UI widgets and input decorations inside a subtree.
 *
 * Safe to call more than once and on overlapping subtrees: an element that already carries its
 * widget is left alone.
 *
 * @param root the subtree to initialize; the document, minus the tab panels, when omitted
 */
function initializePalantirWidgets(root) {
    if (root === null) {
        return;
    }
    initializeTabs(root);
    initializeMenus(root);
    initializeDropDowns(root);
    initializeDatePickers(root);
    palantirWidgetTargets("input.mdc-text-field__input", root)
        .each((_, input) => decoratePalantirInputIcon(input));
}

function initializeTabs(root) {
    palantirWidgetTargets(".jqueryui-tabs", root).each(function () {
        if ($(this).data("ui-tabs")) {
            return;
        }
        $(this).tabs({
            activate: function () {
                const tabId = $(this).attr("id");
                if (tabId) {
                    const active = $(this).tabs("option", "active");
                    const panel = $(this).find("> ul > li").eq(active).attr("aria-controls");
                    try {
                        const activeTabs = JSON.parse(localStorage.getItem("ActiveTabs") ?? "{}") ?? {};
                        activeTabs[tabId] = panel ?? active;
                        localStorage.setItem("ActiveTabs", JSON.stringify(activeTabs));
                    } catch (error) {
                        console.debug("The inner page shown is not remembered", error);
                    }
                }
                notifyPalantirPollingContextChanged();
            }
        }).off().on("click", () => updateNavigationSidebar());
    });
}

/**
 * The position of the inner page a container of jQuery UI tabs remembers: the page is remembered by the id of its
 * panel, which does not change when pages are added or moved; a position remembered by an older version of Palantir
 * is still read.
 *
 * @param tabs the container
 * @param remembered the id of the panel, or the position
 * @returns {number} the position of that page in the container, or -1 when it has no such page
 */
function palantirInnerTabIndex(tabs, remembered) {
    if (typeof remembered === "number" || /^\d+$/.test(String(remembered ?? ""))) {
        return Number(remembered);
    }
    return tabs.find("> ul > li").toArray().findIndex(item => item.getAttribute("aria-controls") === remembered
        || $(item).find("a").attr("href") === `#${remembered}`);
}

function initializeMenus(root) {
    palantirWidgetTargets(".jqueryui-menu", root).each(function () {
        if (!$(this).data("ui-menu")) {
            $(this).menu();
        }
    });
}

function initializeDropDowns(root) {
    palantirWidgetTargets(".jqueryui-selectmenu", root).each(function () {
        if ($(this).data("ui-selectmenu")) {
            return;
        }
        $(this).selectmenu({
            width: "360px",
            change: function (event, ui) {
                const $select = $(this);
                const handlerNames = $select.data("change-handler");
                if (!handlerNames) {
                    return;
                }
                for (const handlerName of handlerNames.split(",")) {
                    if (handlerName && handlerName.length > 0 && typeof window[handlerName] === "function") {
                        const result = window[handlerName]($select, ui);
                        if (result !== undefined && result === false) {
                            break;
                        }
                    }
                }
            }
        });
    });
}

/**
 * Attach the jQuery UI date picker to every input marked jquery-datepicker.
 *
 * An input chooses the text a picked date becomes through its dateFormat data value, in the date
 * picker's notation; quoted text is copied as is, so a date and time field can carry a fixed time of
 * day, such as yy-mm-dd'T'00:00:00. Without one, the picker's own format applies. A picked date is
 * announced as input, so the field's own handler validates it and regenerates the definition.
 *
 * @param root the subtree to search; the document, minus the tab panels, when omitted
 */
function initializeDatePickers(root) {
    palantirWidgetTargets("input.jquery-datepicker", root).each(function () {
        if ($(this).data("datepicker")) {
            return;
        }
        const format = $(this).data("dateFormat");
        $(this).datepicker({
            ...format ? {dateFormat: format} : {},
            changeMonth: true,
            changeYear: true,
            showAnim: "slideDown",
            onSelect: function () {
                $(this).trigger("input");
            }
        });
    });
}

/**
 * Close a tooltip whose element was removed from the page or hidden. Tooltips close when the pointer leaves their
 * element or when jQuery removes it, but a part of the page redrawn by assigning its markup, or hidden with its
 * dialog, takes its elements away without either, and their open tooltips would stay on the screen.
 */
function closeOrphanedTooltips() {
    const targets = new Map();
    $(document)
        .off("tooltipopen.palantirOrphans tooltipclose.palantirOrphans")
        .on("tooltipopen.palantirOrphans", (event, ui) => {
            const id = ui.tooltip.attr("id");
            const target = document.querySelector(`[aria-describedby~="${id}"]`);
            if (target) {
                targets.set(id, target);
            }
        })
        .on("tooltipclose.palantirOrphans", (event, ui) => targets.delete(ui.tooltip.attr("id")));
    new MutationObserver(() => {
        for (const [id, target] of targets) {
            if (!target.isConnected || target.getClientRects().length === 0) {
                targets.delete(id);
                $(document).tooltip("close", $.Event("mouseleave", {target: target, currentTarget: target}));
                $(`#${id}`).remove();
            }
        }
    }).observe(document.body, {childList: true, subtree: true, attributes: true, attributeFilter: ["style", "class", "hidden"]});
}

/**
 * Show a document, such as metadata or a JSON response, read-only in a code editor inside a dialog sized to the window.
 * The dialog is the element with the given id, holding an editor element whose id is the dialog's id followed by
 * "Editor".
 *
 * @param dialogId the id of the dialog element
 * @param title the dialog's title
 * @param text the document
 * @param mode the editor mode, such as json or xml
 */
function showPalantirCodeDialog(dialogId, title, text, mode = "json") {
    const element = $(`#${dialogId}`);
    if (!element.dialog("instance")) {
        element.dialog({
            autoOpen: false,
            modal: true,
            resizable: false,
            classes: {"ui-dialog": "ui-corner-all palantir-code-dialog"}
        });
    }
    element.dialog("option", {
        title: title,
        width: Math.min(1100, $(window).width() - 32),
        height: Math.min(760, $(window).height() - 48),
        position: {my: "center", at: "center", of: window}
    });
    element.dialog("open");
    const editor = initializeAceEditor(`${dialogId}Editor`, mode, {useWorker: mode === "json"});
    editor.setReadOnly(true);
    editor.setValue(text, -1);
    editor.resize(true);
}

function initializeTooltips() {
    $(function () {
        closeOrphanedTooltips();
        $(document).tooltip({
            items: "[title]:not(a)",
            content: function () {
                return $(this).data("tooltip-html") ?? $("<div>").text($(this).attr("title")).html();
            },
            show: {
                effect: "fade",
                delay: 800,
                duration: 500
            },
            hide: {
                effect: "fade",
                delay: 100
            },
            position: {
                my: "center bottom-20",
                at: "center top",
                using: function (position, feedback) {
                    $(this).css(position);
                    $("<div>")
                        .addClass("arrow")
                        .addClass(feedback.vertical)
                        .addClass(feedback.horizontal)
                        .appendTo(this);
                }
            }
        });
    });
}

function contextMenuIcon(icon) {
    return () => `context-menu-icon mdi ${icon}`;
}

const contextMenuActiveRowClass = "context-menu-active";

function contextMenuRow(options, context) {
    if (context?.$row?.length) {
        return context.$row;
    }
    if (options?.$trigger?.length) {
        return options.$trigger.closest("tr");
    }
    return $();
}

function highlightContextMenuRow(options, context) {
    $(`.${contextMenuActiveRowClass}`).removeClass(contextMenuActiveRowClass);
    const $row = contextMenuRow(options, context);
    if ($row.length) {
        $row.addClass(contextMenuActiveRowClass);
    }
}

function clearContextMenuRow(options, context) {
    const $row = contextMenuRow(options, context);
    if ($row.length) {
        $row.removeClass(contextMenuActiveRowClass);
    } else {
        $(`.${contextMenuActiveRowClass}`).removeClass(contextMenuActiveRowClass);
    }
}

function prepareContextMenuItems(items, context) {
    const sourceItems = typeof items === "function" ? items(context) : items;
    const menuItems = {};
    let separator = null;

    for (const [key, item] of Object.entries(sourceItems || {})) {
        if (typeof item === "string") {
            if (Object.keys(menuItems).length > 0) {
                separator = [key, item];
            }
            continue;
        }

        const visible = typeof item.visible === "function"
            ? item.visible(context)
            : item.visible !== false;
        if (!visible) {
            continue;
        }

        if (separator) {
            menuItems[separator[0]] = separator[1];
            separator = null;
        }

        const menuItem = {...restrictContextMenuItem(item)};
        delete menuItem.visible;
        menuItems[key] = menuItem;
    }
    return menuItems;
}

/**
 * Restore the jQuery helpers that jQuery 4 removed and that jQuery contextMenu still calls, including the
 * jQuery UI 1.12 position plugin it ships. That plugin replaces jQuery UI's own position, so until these exist
 * every dialog, tooltip and menu that positions itself fails, and dialogs open unsized in the corner.
 */
function installJQueryCompatibility() {
    if (!jQuery.isFunction) {
        jQuery.isFunction = function (obj) {
            return typeof obj === "function";
        };
    }
    if (!jQuery.isWindow) {
        jQuery.isWindow = function (obj) {
            return obj != null && obj === obj.window;
        };
    }
}

/**
 * Give every jQuery UI dialog the shared CAS look. Dialogs are moved to the end of the body, outside the
 * main content that carries the cas-ui class, so the class is added to the dialog itself.
 */
function applySharedDialogStyle() {
    $(document).on("dialogcreate", event => $(event.target).closest(".ui-dialog").addClass("cas-ui palantir-dialog"));
}

/**
 * Keep dialogs and select menus inside the window on small screens. A dialog never grows wider or taller than
 * the window: its content scrolls instead, and once it is open it is moved back into view whenever it grows or the
 * window shrinks. Select menus open above their field when there is no room below, in the window or in the dialog
 * that holds them, which clips what falls outside it, and scroll when they are long.
 */
function keepPalantirPopupsInView() {
    const margin = 16;
    if ($.ui?.selectmenu) {
        $.ui.selectmenu.prototype.options.position = {my: "left top", at: "left bottom", collision: "flip fit"};
    }
    const fit = content => {
        const element = $(content);
        if (!element.hasClass("ui-dialog-content") || !element.dialog("isOpen")) {
            return;
        }
        const widget = element.dialog("widget");
        if (widget.outerWidth() > window.innerWidth - margin * 2) {
            element.dialog("option", "width", window.innerWidth - margin * 2);
        }
        const bounds = widget[0].getBoundingClientRect();
        if (bounds.top < margin || bounds.bottom > window.innerHeight - margin
            || bounds.left < 0 || bounds.right > window.innerWidth) {
            element.dialog("option", "position", {my: "center", at: "center", of: window, collision: "fit"});
        }
    };
    const pending = new Set();
    const observer = typeof ResizeObserver === "function"
        ? new ResizeObserver(entries => {
            entries.forEach(entry => pending.add(entry.target));
            requestAnimationFrame(() => {
                pending.forEach(widget => fit($(widget).find("> .ui-dialog-content")));
                pending.clear();
            });
        })
        : null;
    $(document)
        .off("dialogopen.palantirInView")
        .on("dialogopen.palantirInView", event => {
            const widget = $(event.target).closest(".ui-dialog");
            fit(event.target);
            observer?.observe(widget[0]);
        })
        .off("dialogclose.palantirInView")
        .on("dialogclose.palantirInView", event => observer?.unobserve($(event.target).closest(".ui-dialog")[0]));
    $(document)
        .off("selectmenuopen.palantirInView")
        .on("selectmenuopen.palantirInView", event => {
            const menu = $(event.target).selectmenu("instance");
            if (!menu) {
                return;
            }
            const dialog = menu.menuWrap.closest(".ui-dialog");
            const bounds = dialog.length > 0
                ? dialog[0].getBoundingClientRect()
                : {top: 0, bottom: window.innerHeight};
            const button = menu.button[0].getBoundingClientRect();
            const height = menu.menuWrap.outerHeight();
            const below = Math.min(bounds.bottom, window.innerHeight) - button.bottom;
            const above = button.top - Math.max(bounds.top, 0);
            const upward = height > below && above > below;
            menu.menuWrap.position({
                my: upward ? "left bottom" : "left top",
                at: upward ? "left top" : "left bottom",
                of: menu.button,
                collision: "fit",
                within: dialog.length > 0 ? dialog : window
            });
        });
    $(window)
        .off("resize.palantirInView")
        .on("resize.palantirInView", () => $(".ui-dialog-content").each((index, content) => fit(content)));
}

/**
 * Attach a context menu to the elements a selector matches. Every menu is built when it opens and removed when it
 * closes, also one with fixed items: jQuery contextMenu renders a menu without a builder into the page as soon as it
 * is registered, and that hidden list would sit before the open one, where anything looking for the open menu by its
 * classes finds it first.
 *
 * @param {string} selector the elements that open the menu
 * @param callback runs the chosen item, given its key and the menu's options, whose <code>context</code> is the context
 * @param items the menu items, or a function of the context that returns them
 * @param build gives the context of the element that opens the menu, or false when it opens none
 * @param {string} trigger what opens the menu
 */
function initializeContextMenu({selector, callback, items, build = () => ({}), trigger = "right"}) {
    installJQueryCompatibility();
    $.contextMenu("destroy", selector);
    $.contextMenu({
        selector: selector,
        trigger: trigger,
        build: function ($trigger, event) {
            const context = build($trigger, event);
            if (!context) {
                return false;
            }
            if (typeof context === "object") {
                context.$trigger ??= $trigger;
                context.$row ??= $trigger.closest("tr");
                context.event ??= event;
            }

            const menuItems = prepareContextMenuItems(items, context);
            if (Object.keys(menuItems).length === 0) {
                return false;
            }

            return {
                callback: function (key, options) {
                    options.context = context;
                    callback(key, options);
                },
                events: {
                    show: function (options) {
                        options.context = context;
                        highlightContextMenuRow(options, context);
                    },
                    hide: function (options) {
                        options.context = context;
                        clearContextMenuRow(options, context);
                    }
                },
                items: menuItems
            };
        }
    });
}

function initializeDataTableContextMenu({table, selector, callback, items, cards = null, trigger = "right"}) {
    initializeContextMenu({
        selector: selector,
        trigger: trigger,
        build: ($trigger, event) => {
            const $row = $trigger.closest("tr");
            if ($row.hasClass("dataTables_empty") || $row.hasClass("child") || $row.parent("thead").length > 0) {
                return false;
            }
            const row = table.row($row);
            const rowData = row.data();
            if (!rowData) {
                return false;
            }
            return {
                row: row,
                rowData: rowData,
                $row: $row,
                $trigger: $trigger,
                event: event
            };
        },
        items: items,
        callback: (key, options) => callback(key, options.context)
    });
    makeDataTableRowsKeyboardReachable(table, selector);
    if (cards) {
        initializeRecordCardContextMenu({table, cards, callback, items, trigger});
    }
}

/**
 * Give the cards that stand in for a table's rows the same actions as the rows: the row's context menu opens on its
 * card, with a right click, the context menu key or Shift+F10, or the card's actions button, and a button of the card
 * that names an action in <code>data-palantir-card-action</code> runs it as the menu would.
 *
 * @param table the DataTables instance
 * @param {string} cards the id of the element that holds the cards
 * @param callback runs the chosen action, given its key and the row's context
 * @param items the menu items, or a function of the row's context that returns them
 * @param {string} trigger what opens the menu
 */
function initializeRecordCardContextMenu({table, cards, callback, items, trigger = "right"}) {
    const selector = `#${cards} [data-palantir-row]`;
    const contextOf = $card => {
        const row = table.row(Number($card.attr("data-palantir-row")));
        const rowData = row.data();
        return rowData ? {row: row, rowData: rowData, $row: $card, $trigger: $card} : false;
    };
    initializeContextMenu({
        selector: selector,
        trigger: trigger,
        build: $trigger => contextOf($trigger.closest("[data-palantir-row]")),
        items: items,
        callback: (key, options) => callback(key, options.context)
    });
    const open = element => {
        const bounds = element.getBoundingClientRect();
        $(element).closest("[data-palantir-row]").contextMenu({x: bounds.left + window.scrollX, y: bounds.bottom + window.scrollY + 4});
    };
    $(`#${cards}`)
        .off("click.palantirCardMenu")
        .on("click.palantirCardMenu", "[data-palantir-card-menu]", event => {
            event.preventDefault();
            event.stopPropagation();
            open(event.currentTarget);
        })
        .off("click.palantirCardAction")
        .on("click.palantirCardAction", "[data-palantir-card-action]", event => {
            const button = event.currentTarget;
            const context = contextOf($(button).closest("[data-palantir-row]"));
            if (context && !button.disabled && button.getAttribute("aria-disabled") !== "true") {
                callback(button.dataset.palantirCardAction, context);
            }
        })
        .off("keydown.palantirCardMenu")
        .on("keydown.palantirCardMenu", "[data-palantir-row]", event => {
            if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
                event.preventDefault();
                open($(event.currentTarget).find("[data-palantir-card-menu]")[0] ?? event.currentTarget);
            }
        });
}

/**
 * Let keyboard users reach the rows of a table whose rows have actions: each row takes focus with Tab, Enter does
 * what a click does, and Shift+F10 or the context menu key opens the row's actions where a right click would.
 *
 * @param table the DataTables instance
 * @param selector the rows' selector, as given to the context menu
 */
function makeDataTableRowsKeyboardReachable(table, selector) {
    const focusable = () => $(selector).not(".dataTables_empty").filter((index, row) => !$(row).find("td.dataTables_empty").length)
        .attr("tabindex", "0");
    focusable();
    table.off("draw.palantirKeyboard").on("draw.palantirKeyboard", focusable);
    const namespace = `keydown.palantirRows${selector.replace(/[^A-Za-z0-9]/g, "")}`;
    $(document).off(namespace).on(namespace, selector, event => {
        if (event.target !== event.currentTarget) {
            return;
        }
        if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
            event.preventDefault();
            const bounds = event.currentTarget.getBoundingClientRect();
            $(event.currentTarget).contextMenu({x: bounds.left + window.scrollX + 24, y: bounds.top + window.scrollY + bounds.height / 2});
        } else if (event.key === "Enter") {
            event.preventDefault();
            $(event.currentTarget).trigger("click");
        }
    });
}

/**
 * Remove rows from a table and keep the keyboard where it was: when the focus was in the table, or was lost, such as
 * on a row that is gone, it moves to the row that took the first removed row's place, or the one before it, or to the
 * table's search field once the table is empty.
 *
 * @param rows the rows, as a DataTables row or rows selector result, such as <code>table.row(node)</code> or
 *             <code>table.rows(selector)</code>
 */
function removePalantirRows(rows) {
    const table = rows.table();
    const node = table.node();
    const container = $(node).closest(".dt-container")[0] ?? node;
    const removed = typeof rows.nodes === "function" ? rows.nodes().toArray() : [rows.node()].filter(Boolean);
    const active = document.activeElement;
    const lost = !active || active === document.body || removed.some(row => row.contains(active)) || container.contains(active);
    const shown = $(node).find("tbody > tr").toArray();
    const position = Math.max(0, Math.min(...removed.map(row => shown.indexOf(row)).filter(index => index >= 0), shown.length));
    rows.remove();
    table.draw(false);
    if (!lost) {
        return;
    }
    const rest = $(node).find("tbody > tr[tabindex]").filter(":visible").toArray();
    const target = rest[Math.min(position, rest.length - 1)] ?? $(container).find(".dt-search input").filter(":visible")[0];
    target?.focus();
}

/**
 * The accessible name of a table: the heading just before it, or the label of the inner tab it sits in, or its
 * id written out in words.
 *
 * @param table the table element
 * @returns {string} the name
 */
function palantirTableName(table) {
    let node = $(table).closest(".dt-container")[0] ?? table;
    for (let depth = 0; depth < 4 && node; depth++) {
        let sibling = node.previousElementSibling;
        while (sibling) {
            const heading = $(sibling).is("h1,h2,h3,h4,h5") ? $(sibling) : $(sibling).find("h1,h2,h3,h4,h5").last();
            if (heading.length > 0 && heading.text().trim()) {
                return heading.text().replace(/\s+/g, " ").trim();
            }
            sibling = sibling.previousElementSibling;
        }
        node = node.parentElement;
        if ($(node).is(".ui-tabs-panel, .ui-dialog-content, .attribute-tab")) {
            break;
        }
    }
    const panel = $(table).closest(".ui-tabs-panel");
    const tab = panel.length > 0 ? $(`.ui-tabs-anchor[href="#${panel.attr("id")}"]`).first().text().trim() : "";
    if (tab) {
        return tab;
    }
    return String(table.id || "Table").replace(/Table$/, "").replace(/([a-z0-9])([A-Z])/g, "$1 $2")
        .replace(/^./, character => character.toUpperCase());
}

/**
 * Give buttons and links that show only an icon the name their tooltip already carries.
 *
 * @param root the element to look in
 */
function nameIconOnlyControls(root = document) {
    $(root).find("button, a[href], [role=button]").each((index, control) => {
        if (control.hasAttribute("aria-label") || control.hasAttribute("aria-labelledby") || control.textContent.trim()) {
            return;
        }
        const name = control.getAttribute("title") || control.dataset.originalTitle;
        if (name) {
            control.setAttribute("aria-label", name);
        }
    });
}

/**
 * Accessibility of tables and dialogs across Palantir, applied as they are created rather than at every call site:
 * tables get a name and name their pagination after it, icon-only controls get the name of their tooltip, modal
 * dialogs say they are modal, and jQuery UI select menus take the name of their label (jQuery UI points the label
 * at its button, which a span cannot take a name from).
 */
function initializeTableAndDialogAccessibility() {
    $(document).off("init.dt.palantirA11y").on("init.dt.palantirA11y", (event, settings) => {
        const table = event.target?.tagName === "TABLE" ? event.target : settings && new $.fn.dataTable.Api(settings).table().node();
        if (!table) {
            return;
        }
        if (!table.hasAttribute("aria-label") && !table.hasAttribute("aria-labelledby") && !table.querySelector("caption")) {
            table.setAttribute("aria-label", palantirTableName(table));
        }
        const name = table.getAttribute("aria-label") ?? palantirTableName(table);
        $(table).closest(".dt-container").find("nav[aria-label]").attr("aria-label", `${name}, pages`);
        nameIconOnlyControls($(table).closest(".dt-container"));
    });
    $(document).off("draw.dt.palantirA11y").on("draw.dt.palantirA11y", event => nameIconOnlyControls(event.target));
    $(document).off("dialogcreate.palantirA11y").on("dialogcreate.palantirA11y", event => {
        const content = $(event.target);
        if (content.dialog("option", "modal")) {
            content.closest(".ui-dialog").attr("aria-modal", "true");
        }
    });
    $(document).off("dialogopen.palantirA11y").on("dialogopen.palantirA11y", event => {
        nameIconOnlyControls($(event.target).closest(".ui-dialog"));
    });
    $(document).off("selectmenucreate.palantirA11y").on("selectmenucreate.palantirA11y", event => {
        const select = event.target;
        const button = $(select).selectmenu("widget");
        if (button.attr("aria-label") || button.attr("aria-labelledby")) {
            return;
        }
        const label = select.labels?.[0] ?? $(`label[for="${button.attr("id")}"]`)[0] ?? $(select).closest("label")[0];
        let name = select.getAttribute("aria-label") || select.title || "";
        if (label) {
            const copy = label.cloneNode(true);
            $(copy).find("select, .ui-selectmenu-button, .ui-selectmenu-menu").remove();
            name = copy.textContent.replace(/\s+/g, " ").trim() || name;
        }
        if (name) {
            button.attr("aria-label", name);
        }
    });
    nameIconOnlyControls(document);
}

/**
 * Corrects the ARIA roles jQuery UI puts on accordions.
 *
 * jQuery UI marks accordion headers role="tab" and panels role="tabpanel".
 * Those roles are only meaningful inside a role="tablist", which an accordion
 * is not, and role="tab" on an <h3> overrides its heading semantics, so a
 * screen reader user cannot move through the sections by heading at all.
 *
 * The root loses role="tablist" for the same reason, since it no longer holds tabs.
 *
 * This restores what the ARIA authoring practices describe: headers stay
 * headings and keep aria-expanded and aria-controls, and each panel becomes a
 * region named by its header. jQuery UI's keyboard handling, roving tab index
 * and animation are untouched.
 *
 * @param element the accordion root element to correct
 */
function applyAccordionAccessibility(element) {
    const accordion = $(element);
    accordion.removeAttr("role");
    accordion.children(".ui-accordion-header").removeAttr("role").removeAttr("aria-selected");
    accordion.children(".ui-accordion-content").attr("role", "region");
}

/**
 * Teaches every jQuery UI accordion on the page to correct itself.
 *
 * Extending the widget rather than patching each call site covers accordions
 * created later and the internal refreshes jQuery UI performs when panels are
 * added or options change. Safe to call more than once.
 */
function initializeAccordionAccessibility() {
    if (typeof $.widget !== "function" || !$.ui?.accordion || $.ui.accordion.prototype.palantirAccessible) {
        return;
    }
    $.widget("ui.accordion", $.ui.accordion, {
        palantirAccessible: true,
        _refresh: function () {
            this._super();
            applyAccordionAccessibility(this.element);
        },
        _toggle: function (data) {
            this._super(data);
            applyAccordionAccessibility(this.element);
        }
    });
}

const PALANTIR_SAFE_HTML_TAGS = new Set(["A", "ABBR", "B", "BLOCKQUOTE", "BR", "CODE", "DIV", "EM", "H1", "H2", "H3", "H4",
    "H5", "H6", "HR", "I", "LI", "OL", "P", "PRE", "S", "SMALL", "SPAN", "STRONG", "SUB", "SUP", "U", "UL"]);

const PALANTIR_DROPPED_HTML_TAGS = new Set(["SCRIPT", "STYLE", "TEMPLATE", "IFRAME", "FRAME", "OBJECT", "EMBED", "NOSCRIPT",
    "SVG", "MATH", "LINK", "META", "BASE", "FORM", "INPUT", "BUTTON", "SELECT", "TEXTAREA", "TITLE"]);

/**
 * Turn markup from CAS, such as an interrupt message, into markup that is safe to put on the page.
 *
 * The markup is parsed into an inert document, where nothing runs or loads, and copied node by node into fresh
 * elements: text is kept, formatting tags on an allow list are kept without any of their attributes, links keep only
 * an http, https or mailto address and open in a new window, the content of scripts, styles, frames, forms and
 * embedded documents is dropped, and any other tag is replaced by its content.
 *
 * @param html the markup to clean
 * @returns {string} markup with only the allowed tags and link addresses
 */
function sanitizePalantirHtml(html) {
    const source = new DOMParser().parseFromString(`<!DOCTYPE html><body>${String(html ?? "")}</body>`, "text/html").body;
    const target = document.createElement("div");
    const copy = (from, to) => {
        for (const node of from.childNodes) {
            if (node.nodeType === Node.TEXT_NODE) {
                to.appendChild(document.createTextNode(node.textContent));
            } else if (node.nodeType === Node.ELEMENT_NODE) {
                const tag = node.tagName.toUpperCase();
                if (PALANTIR_DROPPED_HTML_TAGS.has(tag)) {
                    continue;
                }
                if (!PALANTIR_SAFE_HTML_TAGS.has(tag)) {
                    copy(node, to);
                    continue;
                }
                const element = document.createElement(tag.toLowerCase());
                if (tag === "A") {
                    try {
                        const url = new URL(node.getAttribute("href") ?? "", window.location.href);
                        if (["http:", "https:", "mailto:"].includes(url.protocol)) {
                            element.setAttribute("href", url.href);
                            element.setAttribute("target", "_blank");
                            element.setAttribute("rel", "noopener noreferrer");
                        }
                    } catch (error) {
                        console.debug("Palantir dropped a link it could not read", error);
                    }
                }
                copy(node, element);
                to.appendChild(element);
            }
        }
    };
    copy(source, target);
    return target.innerHTML;
}

/**
 * The text of markup from CAS, for places that show plain text such as table cells. The content of scripts,
 * styles and other dropped tags is not part of it.
 *
 * @param html the markup
 * @returns {string} its text
 */
function palantirHtmlText(html) {
    return new DOMParser().parseFromString(`<!DOCTYPE html><body>${sanitizePalantirHtml(html)}</body>`, "text/html").body.textContent.trim();
}

/**
 * Magnify a chart or a diagram in a dialog as large as the window. A button marked
 * <code>data-palantir-magnify="target-id"</code>, or a click on a target marked
 * <code>data-palantir-magnifiable</code>, opens it: a Chart.js canvas
 * is drawn again at the dialog's size, and an SVG diagram, such as a Mermaid flow, can be zoomed with the wheel, the
 * keyboard or the toolbar and moved by dragging.
 */
class PalantirMagnifier {
    static MIN_SCALE = .2;

    static MAX_SCALE = 8;

    static initialized = false;

    /**
     * Listen for magnify buttons and double-clicks on magnifiable targets, once.
     */
    static initialize() {
        if (PalantirMagnifier.initialized) {
            return;
        }
        PalantirMagnifier.initialized = true;
        $(document)
            .on("click.palantirMagnifier", "[data-palantir-magnify]", event => {
                event.preventDefault();
                const button = event.currentTarget;
                PalantirMagnifier.magnify(document.getElementById(button.dataset.palantirMagnify),
                    button.dataset.palantirMagnifyTitle || button.getAttribute("aria-label") || "");
            })
            .on("click.palantirMagnifier", "[data-palantir-magnifiable]", event => {
                if (PalantirMagnifier.opensOnClick(event)) {
                    PalantirMagnifier.magnify(event.currentTarget, event.currentTarget.dataset.palantirMagnifiable || "");
                }
            })
            .on("keydown.palantirMagnifier", "[data-palantir-magnifiable]", event => {
                if ((event.key === "Enter" || event.key === " ") && event.target === event.currentTarget) {
                    event.preventDefault();
                    PalantirMagnifier.magnify(event.currentTarget, event.currentTarget.dataset.palantirMagnifiable || "");
                }
            });
        PalantirMagnifier.markTargets();
    }

    /**
     * Whether a click on a magnifiable target opens it: not when it lands on a control or a link inside it, on a
     * chart's legend, which shows and hides series, or ends a text selection.
     *
     * @param event the click
     * @returns {boolean} true to magnify
     */
    static opensOnClick(event) {
        if ($(event.target).closest("a, button, input, select, textarea, [onclick], .clickable").length > 0
            || String(window.getSelection?.() ?? "").length > 0) {
            return false;
        }
        const canvas = event.currentTarget.tagName === "CANVAS" ? event.currentTarget : null;
        const chart = canvas && typeof Chart !== "undefined" ? Chart.getChart(canvas) : null;
        if (chart && typeof chart.config.options?.onClick === "function"
            && chart.getElementsAtEventForMode(event, "nearest", {intersect: true}, false).length > 0) {
            return false;
        }
        const legend = chart?.legend;
        if (legend) {
            const bounds = canvas.getBoundingClientRect();
            const x = event.clientX - bounds.left;
            const y = event.clientY - bounds.top;
            if (x >= legend.left && x <= legend.right && y >= legend.top && y <= legend.bottom) {
                return false;
            }
        }
        return true;
    }

    /**
     * Let keyboard users open magnifiable targets as they would a link.
     */
    static markTargets() {
        $("[data-palantir-magnifiable]").each((index, target) => {
            target.setAttribute("tabindex", target.getAttribute("tabindex") ?? "0");
            if (!target.getAttribute("title")) {
                target.setAttribute("title", "Click to magnify");
            }
        });
    }

    /**
     * Magnify what a target holds: a chart on a canvas, or an SVG diagram.
     *
     * @param target the canvas, or an element holding an SVG
     * @param title the dialog title
     */
    static magnify(target, title) {
        if (!target) {
            return;
        }
        const canvas = target.tagName === "CANVAS" ? target : target.querySelector("canvas");
        const chart = canvas && typeof Chart !== "undefined" ? Chart.getChart(canvas) : null;
        if (chart) {
            PalantirMagnifier.chart(chart, title);
            return;
        }
        const svg = target.tagName.toLowerCase() === "svg" ? target : target.querySelector("svg");
        if (svg) {
            PalantirMagnifier.svg(svg, title);
        }
    }

    /**
     * Open the magnifier dialog and let a builder fill its stage.
     *
     * @param title the dialog title
     * @param build called with the stage and the toolbar once the dialog is open; returns a function to call on close
     */
    static open(title, build) {
        const dialog = $(`
            <div class="palantir-magnifier">
                <div class="palantir-magnifier__toolbar" role="toolbar" aria-label="Magnifier"></div>
                <div class="palantir-magnifier__stage"></div>
            </div>`).attr("title", title || "Magnified view").appendTo(document.body);
        let cleanup = null;
        dialog.dialog({
            modal: true,
            width: window.innerWidth - 48,
            height: window.innerHeight - 48,
            draggable: false,
            resizable: false,
            position: {my: "center", at: "center", of: window},
            open: () => {
                cleanup = build(dialog.find(".palantir-magnifier__stage")[0], dialog.find(".palantir-magnifier__toolbar"));
            },
            close: () => {
                cleanup?.();
                dialog.dialog("destroy").remove();
            }
        });
    }

    /**
     * Draw a chart again, as large as the dialog, with the data it shows now.
     *
     * @param chart the Chart.js chart
     * @param title the dialog title
     */
    static chart(chart, title) {
        PalantirMagnifier.open(title, (stage, toolbar) => {
            toolbar.remove();
            const canvas = document.createElement("canvas");
            canvas.setAttribute("role", "img");
            canvas.setAttribute("aria-label", chart.canvas.getAttribute("aria-label") ?? title);
            stage.classList.add("is-chart");
            stage.append(canvas);
            const options = chart.config.options ?? {};
            const large = new Chart(canvas.getContext("2d"), {
                type: chart.config.type,
                data: typeof cloneChartValue === "function" ? cloneChartValue(chart.data) : JSON.parse(JSON.stringify(chart.data)),
                options: {...options, responsive: true, maintainAspectRatio: false, animation: false},
                plugins: chart.config.plugins ?? []
            });
            if (typeof followPalantirChart === "function") {
                followPalantirChart(chart, large);
            }
            return () => {
                if (typeof unfollowPalantirChart === "function") {
                    unfollowPalantirChart(chart, large);
                }
                large.destroy();
            };
        });
    }

    /**
     * Show a copy of an SVG diagram that can be zoomed and moved.
     *
     * @param svg the diagram
     * @param title the dialog title
     */
    static svg(svg, title) {
        PalantirMagnifier.open(title, (stage, toolbar) => {
            const copy = svg.cloneNode(true);
            const id = `palantirMagnified${Date.now()}`;
            if (svg.id) {
                copy.id = id;
                copy.querySelectorAll("style").forEach(style => {
                    style.textContent = style.textContent.split(`#${svg.id}`).join(`#${id}`);
                });
            }
            const box = svg.viewBox?.baseVal;
            const width = box?.width || svg.getBoundingClientRect().width || 800;
            const height = box?.height || svg.getBoundingClientRect().height || 600;
            copy.removeAttribute("style");
            copy.setAttribute("width", String(width));
            copy.setAttribute("height", String(height));
            const layer = $("<div>", {class: "palantir-magnifier__layer"}).append(copy)[0];
            stage.classList.add("is-diagram");
            stage.tabIndex = 0;
            stage.append(layer);

            const view = {scale: 1, x: 0, y: 0};
            const apply = () => {
                layer.style.transform = `translate(${view.x}px, ${view.y}px) scale(${view.scale})`;
                toolbar.find("[data-zoom-level]").text(`${Math.round(view.scale * 100)}%`);
            };
            const fit = () => {
                const bounds = stage.getBoundingClientRect();
                view.scale = Math.min(PalantirMagnifier.MAX_SCALE, Math.max(PalantirMagnifier.MIN_SCALE,
                    Math.min((bounds.width - 32) / width, (bounds.height - 32) / height)));
                view.x = (bounds.width - width * view.scale) / 2;
                view.y = (bounds.height - height * view.scale) / 2;
                apply();
            };
            const zoom = (factor, originX, originY) => {
                const bounds = stage.getBoundingClientRect();
                const pointX = originX ?? bounds.width / 2;
                const pointY = originY ?? bounds.height / 2;
                const scale = Math.min(PalantirMagnifier.MAX_SCALE, Math.max(PalantirMagnifier.MIN_SCALE, view.scale * factor));
                view.x = pointX - (pointX - view.x) * scale / view.scale;
                view.y = pointY - (pointY - view.y) * scale / view.scale;
                view.scale = scale;
                apply();
            };

            toolbar.html(`
                <button type="button" class="palantir-icon-button" data-zoom="out" title="Zoom out" aria-label="Zoom out"><i class="mdi mdi-magnify-minus-outline" aria-hidden="true"></i></button>
                <span class="palantir-magnifier__level" data-zoom-level aria-live="polite"></span>
                <button type="button" class="palantir-icon-button" data-zoom="in" title="Zoom in" aria-label="Zoom in"><i class="mdi mdi-magnify-plus-outline" aria-hidden="true"></i></button>
                <button type="button" class="palantir-icon-button" data-zoom="fit" title="Fit to the window" aria-label="Fit to the window"><i class="mdi mdi-fit-to-screen-outline" aria-hidden="true"></i></button>
                <span class="palantir-magnifier__hint">Scroll to zoom, drag to move</span>`);
            toolbar.on("click", "[data-zoom]", event => {
                const action = event.currentTarget.dataset.zoom;
                if (action === "fit") {
                    fit();
                } else {
                    zoom(action === "in" ? 1.25 : .8);
                }
            });
            stage.addEventListener("wheel", event => {
                event.preventDefault();
                const bounds = stage.getBoundingClientRect();
                zoom(Math.exp(-event.deltaY * .0015), event.clientX - bounds.left, event.clientY - bounds.top);
            }, {passive: false});
            let drag = null;
            stage.addEventListener("pointerdown", event => {
                drag = {x: event.clientX - view.x, y: event.clientY - view.y};
                stage.setPointerCapture(event.pointerId);
                stage.classList.add("is-dragging");
            });
            stage.addEventListener("pointermove", event => {
                if (drag) {
                    view.x = event.clientX - drag.x;
                    view.y = event.clientY - drag.y;
                    apply();
                }
            });
            const release = () => {
                drag = null;
                stage.classList.remove("is-dragging");
            };
            stage.addEventListener("pointerup", release);
            stage.addEventListener("pointercancel", release);
            stage.addEventListener("keydown", event => {
                const moves = {ArrowLeft: [40, 0], ArrowRight: [-40, 0], ArrowUp: [0, 40], ArrowDown: [0, -40]};
                if (event.key === "+" || event.key === "=") {
                    zoom(1.25);
                } else if (event.key === "-") {
                    zoom(.8);
                } else if (event.key === "0") {
                    fit();
                } else if (moves[event.key]) {
                    view.x += moves[event.key][0];
                    view.y += moves[event.key][1];
                    apply();
                } else {
                    return;
                }
                event.preventDefault();
            });
            requestAnimationFrame(() => {
                fit();
                stage.focus();
            });
            return null;
        });
    }
}

/**
 * Put the cursor in the first field of a page or inner tab as soon as the operator switches to it, so typing a
 * username, a query or a filter does not need another click. A field marked data-palantir-autofocus wins over the
 * first one; one inside data-palantir-no-autofocus is never chosen, and neither is one that opens a calendar or a list of
 * suggestions when it gets focus, unless it is marked.
 *
 * Focus is only moved when it is nowhere the operator is working: on the page, on the navigation or tab list that was
 * just used, or on something that the switch hid. It stays put while a dialog is open over the page, while the arrow
 * keys move along a tab list, and on touch screens, where focusing a field would pop up the keyboard. Escape in a field
 * of a page lets go of it again, so the single-key shortcuts that typing in a field turns off work at once.
 */
class PalantirPanelFocus {
    static FIELDS = [
        "input:not([type])", "input[type=text]", "input[type=search]", "input[type=email]", "input[type=password]",
        "input[type=number]", "input[type=url]", "input[type=tel]", "textarea"
    ].join(", ");

    static NAVIGATION = ".ui-tabs-nav, #palantirNavigation, nav.sidebar-navigation, #dashboardTabBar";

    static POPUPS = ".hasDatepicker, .ui-autocomplete-input, .ts-wrapper input";

    static arrowingTabs = false;

    static placed = null;

    static initialize() {
        document.addEventListener("pointerdown", () => {
            PalantirPanelFocus.arrowingTabs = false;
        }, true);
        document.addEventListener("keydown", event => {
            const key = typeof event.key === "string" ? event.key : "";
            PalantirPanelFocus.arrowingTabs = /^(Arrow|Home$|End$)/.test(key) && Boolean(event.target.closest?.(".ui-tabs-nav"));
        }, true);
        document.addEventListener("keydown", event => PalantirPanelFocus.release(event));
        document.addEventListener("input", event => {
            if (event.target === PalantirPanelFocus.placed) {
                PalantirPanelFocus.placed = null;
            }
        }, true);
        $(document).off("tabsactivate.palantirPanelFocus").on("tabsactivate.palantirPanelFocus", (_event, ui) => {
            if (ui?.newPanel?.length) {
                PalantirPanelFocus.into(ui.newPanel);
            }
        });
    }

    static usable(field) {
        const element = $(field);
        return !field.disabled && !field.readOnly && field.tabIndex >= 0 && element.is(":visible")
            && element.closest("[data-palantir-no-autofocus], [aria-hidden='true'], [inert], .ace_editor").length === 0;
    }

    static field(panel) {
        const root = $(panel);
        const preferred = root.find("[data-palantir-autofocus]").filter((_, field) => PalantirPanelFocus.usable(field)).first();
        return preferred.length ? preferred : root.find(PalantirPanelFocus.FIELDS)
            .filter((_, field) => PalantirPanelFocus.usable(field) && !$(field).is(PalantirPanelFocus.POPUPS)).first();
    }

    static allowed(panel) {
        if (PalantirPanelFocus.arrowingTabs || window.matchMedia?.("(pointer: coarse)")?.matches) {
            return false;
        }
        if (typeof Swal !== "undefined" && Swal.isVisible()) {
            return false;
        }
        const dialogs = $(".ui-dialog:visible");
        if (dialogs.length && !$(panel).closest(dialogs.last()).length) {
            return false;
        }
        const active = document.activeElement;
        return !active || active === document.body || active === PalantirPanelFocus.placed || !$(active).is(":visible")
            || $(active).closest(PalantirPanelFocus.NAVIGATION).length > 0;
    }

    static into(panel) {
        requestAnimationFrame(() => {
            const root = $(panel);
            if (root.length && root.is(":visible") && PalantirPanelFocus.allowed(root)) {
                PalantirPanelFocus.field(root).each((_, field) => {
                    field.focus({preventScroll: true});
                    PalantirPanelFocus.placed = field;
                });
            }
        });
    }

    static release(event) {
        const field = event.target;
        if (event.key !== "Escape" || event.defaultPrevented || !(field instanceof HTMLElement) || !field.matches(PalantirPanelFocus.FIELDS)
            || $(field).closest(".ui-dialog, .swal2-container, .ace_editor").length > 0 || !$(field).closest(".attribute-tab").length) {
            return;
        }
        field.blur();
    }
}

/**
 * The registered applications Palantir has read, by id, shared by every page that names or opens one.
 */
const registeredServicesById = new Map();

/**
 * The reads of the registered applications: the sequence of the latest read, its answer, and the version bumped
 * whenever they are read again.
 */
class PalantirRegisteredServices {
    /**
     * The sequence of the latest read of the registered applications, so a late answer to an earlier read never
     * replaces a newer one.
     */
    static request = 0;

    /**
     * The answer to the latest read of the registered applications.
     */
    static latest = Promise.resolve(true);

    /**
     * Bumped whenever the registered applications are read again, so views that derive from them, such as the access
     * check's sorted list, know to derive it again.
     */
    static version = 0;
}

/**
 * The text of a registered service description, without its markup, for search and tooltips.
 *
 * @param value the description
 * @returns {string} the text
 */
function describePalantirDescription(value) {
    const body = new DOMParser().parseFromString(String(value ?? ""), "text/html").body;
    body.querySelectorAll("script, style, template, noscript").forEach(element => element.remove());
    body.querySelectorAll("p, br").forEach(element => element.after(" "));
    return body.textContent.replace(/\s+/g, " ").trim();
}

/**
 * Describe the protocol of a registered service class for badges and summaries.
 *
 * @param serviceClass the fully qualified registered service class
 * @returns {{key: string, short: string, label: string}} the badge key, its short text and a readable name
 */
function applicationProtocolOf(serviceClass) {
    const friendly = PalantirDashboardConfiguration.supportedServiceTypes()[serviceClass];
    const name = String(serviceClass ?? "");
    const protocols = [
        {match: "CasRegisteredService", key: "cas", short: "CAS", label: "CAS"},
        {match: "SamlRegisteredService", key: "saml", short: "SAML", label: "SAML2 Service Provider"},
        {match: "OidcRegisteredService", key: "oidc", short: "OIDC", label: "OpenID Connect Relying Party"},
        {match: "OAuthRegisteredService", key: "oauth", short: "OAuth", label: "OAuth Client"},
        {match: "WSFederationRegisteredService", key: "wsfed", short: "WS", label: "WS-Federation Relying Party"}
    ];
    const protocol = protocols.find(entry => name.includes(entry.match));
    if (protocol) {
        return {key: protocol.key, short: protocol.short, label: friendly || protocol.label};
    }
    return {key: "other", short: name.split(".").pop().replace("RegisteredService", "").slice(0, 5) || "App", label: friendly || name.split(".").pop()};
}

/**
 * The name of a property source as the configuration pages show it.
 *
 * @param propertySource the name CAS reports
 * @returns {string} the name without the bootstrap prefix
 */
function configPropertySourceName(propertySource) {
    return propertySource.replace("bootstrapProperties-", "");
}

/**
 * Offer to refresh the CAS runtime context after a configuration change, then reload what the opened pages show of it.
 *
 * @param title the title of the question
 */
function refreshCasServerConfiguration(title) {
    if (CasActuatorEndpoints.refresh()) {
        PalantirDialogs.confirm({
            showConfirmButton: true,
            showCancelButton: true,
            icon: "question",
            title: title,
            width: "35%",
            confirmButtonText: "Refresh",
            html: `Do you want to refresh the CAS runtime context to apply the changes?
            <p class="text-justify"/>CAS will rebind components to external configuration properties <strong>internally without a restart</strong>,
            allowing components to be refreshed to reflect the changes. In-flight requests and operations keep running normally
            using the existing/old CAS components until they are fully refreshed in the runtime application context.
            <p class="text-justify"/>
            <strong>Note: Not every component is refreshable.</strong> Configuration properties that control
            fundamental aspects of CAS operation <strong>(specially those that are not owned or controlled by CAS)</strong>
            may not be dynamically reloaded. In such cases, a full restart of the CAS server
            may be required for the changes to take effect.
            `
        })
            .then((reloadResult) => {
                if (reloadResult.isConfirmed) {
                    Swal.close();
                    PalantirDialogs.wait("Refreshing CAS Server", "Please wait while the CAS application context is being refreshed...");

                    const endpoint = CasActuatorEndpoints.refresh();
                    $.post(endpoint)
                        .done(() => {
                            const authentication = isDashboardTabInitialized(Tabs.AUTHENTICATION);
                            if (authentication && typeof reloadAuthenticationHandlersTable === "function") {
                                reloadAuthenticationHandlersTable();
                            }
                            if (isDashboardTabInitialized(Tabs.PERSON_DIRECTORY) && typeof reloadAttributeRepositoriesTable === "function") {
                                reloadAttributeRepositoriesTable();
                            }
                            const providers = authentication && typeof loadExternalIdentityProvidersTable === "function"
                                ? loadExternalIdentityProvidersTable() : Promise.resolve();
                            providers.then(() => {
                                Swal.close();
                                PalantirDialogs.done("Configuration Reloaded", "CAS has reloaded its configuration.");
                            });
                        })
                        .fail((jqXHR, textStatus, errorThrown) => {
                            console.error("Error:", textStatus, errorThrown);
                            Swal.close();
                            PalantirDialogs.error("Configuration Not Reloaded", jqXHR);
                        });
                }
            });
    }
}

/**
 * Show the configuration CAS reports again on the Configuration page, when that page has been opened.
 *
 * @param response what the environment endpoint answered
 */
function reloadPalantirConfigurationTable(response) {
    if (typeof reloadConfigurationTable === "function" && isDashboardTabInitialized(Tabs.CONFIGURATION)) {
        reloadConfigurationTable(response);
    }
}

/**
 * Save what the browser holds, such as an export or a thread dump, as a file in the operator's downloads.
 *
 * @param blob the content
 * @param name the file name
 */
function savePalantirFile(blob, name) {
    const link = document.createElement("a");
    link.href = URL.createObjectURL(blob);
    link.download = name;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

const palantirTableRows = new WeakMap();

/**
 * Show the rows a poll read in a table, all at once, unless they are the rows the table shows already: an unchanged
 * answer leaves the table as it is, with its page, selection, open rows and scroll position, and draws nothing. A table
 * changed since, such as by removing a row, is drawn again.
 *
 * @param table the DataTables API of the table
 * @param rows the rows to show
 * @param draw how to draw the table: <code>false</code> keeps the page shown, <code>true</code> goes back to the first
 * @returns {boolean} true when the table was drawn again
 */
function replacePalantirTableRows(table, rows, draw = false) {
    const node = table.table().node();
    const signature = JSON.stringify(rows);
    if (palantirTableRows.get(node) === signature && table.rows().count() === rows.length) {
        return false;
    }
    palantirTableRows.set(node, signature);
    table.clear();
    table.rows.add(rows);
    table.draw(draw);
    return true;
}
