async function initializeServicesOperations() {
    const columnDefinitions = [
        {visible: true, targets: 0, width: "84px", className: "palantir-application-type"},
        {visible: true, targets: 1},
        {visible: true, targets: 2},
        {visible: true, targets: 3},
        {visible: false, targets: 4}
    ];

    const applicationsTable = palantirDataTable($("#applicationsTable"), {
        deferRender: true,
        pageLength: 25,
        columnDefs: columnDefinitions,
        rowCallback: (row, data) => {
            row.classList.toggle("is-disabled", PalantirApplicationAccess.isServiceDisabled(data.serviceId));
            row.classList.toggle("is-checked", PalantirApplicationSelection.has(data.serviceId));
        },
        drawCallback: settings => {
            PalantirApplicationSelection.refresh();
        }
    });
    applicationsTable.on("click", "tbody tr", e => e.currentTarget.classList.remove("selected"));
    PalantirApplicationSelection.initialize();

    palantirDataTable($("#entityHistoryTable"), {
        order: [[3, "asc"]],
        layout: {topStart: null, topEnd: null},
        columnDefs: [
            {visible: false, type: "num", targets: 3}
        ]
    });

    initializeApplicationCards();
    initializeApplicationTypeFilter();
    await fetchServices();
    await initializeFooterButtons();
}

/**
 * Sizes the plain editor dialog to the window, leaving a small margin.
 *
 * Matches the wizard beside it: the editor is a working surface rather than a message, so it takes
 * the whole window, and Ace is told to re-measure afterwards since it cannot detect a container
 * resize on its own.
 */
function sizeServiceEditorDialog() {
    const element = $("#editServiceDialog");
    if (!element.hasClass("ui-dialog-content") || !element.dialog("isOpen")) {
        return;
    }
    const margin = 24;
    element.dialog("option", {
        width: Math.max(320, $(window).width() - margin * 2),
        height: Math.max(320, $(window).height() - margin * 2)
    });
    element.dialog("option", "position", {my: "center", at: "center", of: window});
    PalantirApplications.editor?.resize(true);
}

/**
 * The plain service-definition editor, as a jQuery UI dialog.
 *
 * A jQuery UI dialog like the wizard and every other dialog in Palantir: the widget supplies the
 * focus trap, Escape handling, a title bar and role=dialog, which the hand-written MDC markup did
 * not. The returned handle exposes open and close so the shared save handler can drive this dialog
 * and the wizard's through the same two calls.
 *
 * @returns {{open: function, close: function}} a handle onto the dialog
 */
function getEditServiceDialogInstance() {
    if (!PalantirApplications.editDialog) {
        const element = $("#editServiceDialog");
        if (!element.hasClass("ui-dialog-content")) {
            element.removeClass("hide").dialog({
                autoOpen: false,
                modal: true,
                closeOnEscape: true,
                draggable: false,
                resizable: false,
                classes: {"ui-dialog": "ui-corner-all registered-service-wizard-dialog"},
                beforeClose: () => PalantirServiceEditGuard.beforeClose("editor"),
                close: () => {
                    $(window).off("resize.serviceEditor");
                    PalantirServiceEditGuard.closed("editor");
                }
            });
        }
        PalantirApplications.editDialog = {
            open: () => {
                element.dialog("open");
                sizeServiceEditorDialog();
                $(window)
                    .off("resize.serviceEditor")
                    .on("resize.serviceEditor", sizeServiceEditorDialog);
                const text = PalantirApplications.editor.getValue();
                let serviceId = null;
                if (element.attr("newService") !== "true") {
                    try {
                        serviceId = palantirParseJson(text).id;
                    } catch (error) {
                        serviceId = null;
                    }
                }
                const key = PalantirServiceEditGuard.key("editor", serviceId);
                const carried = PalantirServiceEditor.pendingText !== null;
                PalantirServiceEditGuard.offerDraft(key, text).then(draft => {
                    if (draft !== null) {
                        PalantirApplications.editor.setValue(draft, -1);
                    }
                    PalantirServiceEditGuard.watch("editor", key, draft !== null || carried);
                    PalantirServiceEditor.opened(element.attr("newService") === "true", draft !== null);
                });
            },
            close: () => element.dialog("close")
        };
    }
    return PalantirApplications.editDialog;
}

/**
 * The content type the import endpoint expects for a file of application definitions, chosen by its extension.
 *
 * @param file the chosen file
 * @returns {string} the content type
 */
function serviceImportContentType(file) {
    const name = file.name.toLowerCase();
    if (name.endsWith(".zip")) {
        return "application/octet-stream";
    }
    if (name.endsWith(".yaml") || name.endsWith(".yml")) {
        return "application/yaml";
    }
    return "application/json";
}

/**
 * Say why CAS refused an application definition when it said why, and fall back to the usual banner otherwise.
 *
 * @param xhr the failed request
 * @param title what failed
 */
function showUnreadableDefinition(xhr, title) {
    const reason = xhr?.status === 400 ? xhr.responseJSON?.error : null;
    if (reason) {
        PalantirDialogs.error(title, `CAS cannot read this definition: ${reason}`);
    } else {
        displayBanner(xhr);
    }
}

/**
 * What CAS answered to an import. A definition is imported once CAS answers that it created the application and names
 * its id, and an archive once CAS answers that it created its applications, unless it says it saved none; an earlier
 * CAS answers an archive with an empty 200 instead, which is taken as imported without a count. An answer of 401 or
 * 403, or the login page an expired session is sent to instead, means nothing more can be imported in this session.
 * No answer at all, as when the connection drops, or a server error, which CAS or a gateway can give after the
 * application was saved, leaves it unknown whether CAS saved what it was sent.
 *
 * @param request the import request, answered or failed
 * @param archive whether an archive was imported
 * @returns {string} imported, stopped, unknown, or failed
 */
function palantirImportOutcome(request, archive = false) {
    const status = request?.status;
    const page = /text\/html/i.test(request?.getResponseHeader?.("Content-Type") ?? "");
    if (status === 401 || status === 403 || (page && status >= 200 && status < 300)) {
        return "stopped";
    }
    if (request && (status === 0 || status >= 500)) {
        return "unknown";
    }
    const imported = archive
        ? (status === 201 && palantirArchiveCounts(request).imported !== 0) || status === 200
        : status === 201 && Boolean(request?.getResponseHeader?.("id"));
    return imported ? "imported" : "failed";
}

/**
 * Whether CAS answered a save with the application it saved, which names its id.
 *
 * @param response the answer to the save
 * @returns {boolean} true when the application was saved
 */
function palantirSavedApplication(response) {
    return response !== null && typeof response === "object" && !Array.isArray(response)
        && response.id !== null && response.id !== undefined && String(response.id) !== "";
}

/**
 * Tell the operator that CAS did not confirm a save, as when the session expired and the login page answered instead.
 * The dialog stays open and the draft is kept, so nothing typed is lost.
 */
function showUnconfirmedSave() {
    PalantirDialogs.warning(
        "Not Saved",
        "CAS did not confirm that it saved the application, and your session may have expired. Your changes and their "
            + "draft are kept: sign in again, then save once more."
    );
}

/**
 * How many definitions of an imported archive CAS saved and how many it did not, as its answer says. A count the
 * answer does not give is unknown, which is not the same as none.
 *
 * @param request the answered import request
 * @returns {{imported: number|null, skipped: number|null}} the counts, each null when unknown
 */
function palantirArchiveCounts(request) {
    let answer = null;
    try {
        answer = JSON.parse(request?.responseText ?? "");
    } catch (error) {
        answer = null;
    }
    const count = value => Number.isInteger(value) && value >= 0 ? value : null;
    return {imported: count(answer?.imported), skipped: count(answer?.skipped)};
}

/**
 * What an imported archive saved, as CAS counted it: how many definitions were imported, and how many were left out.
 * When CAS did not say how many, the archive is only said to be imported.
 *
 * @param name the name of the archive
 * @param request the answered import request
 * @returns {string} the summary
 */
function palantirArchiveImported(name, request) {
    const {imported, skipped} = palantirArchiveCounts(request);
    const saved = imported === null
        ? `The applications in ${name} are imported; CAS did not say how many.`
        : `${imported} application${imported === 1 ? "" : "s"} from ${name} ${imported === 1 ? "is" : "are"} imported.`;
    return saved + (skipped > 0
        ? ` CAS could not read or save ${skipped} definition${skipped === 1 ? "" : "s"} in it, which ${skipped === 1 ? "was" : "were"} left out.`
        : "");
}

/**
 * Download what an export of CAS answers. Only an answer CAS gives as a download is saved: a redirect, a 401 or 403,
 * or a page that is not an attachment, such as the login page an expired session is sent to, is refused instead of
 * being saved as the export.
 *
 * @param url the export to download
 * @param fallbackName the file name to use when CAS does not give one
 * @returns {Promise<void>} resolved once the download is handed to the browser
 */
async function palantirDownloadExport(url, fallbackName) {
    const response = await fetch(url, {credentials: "include", redirect: "manual"});
    const expired = "CAS did not answer with the export, and your session may have expired. Sign in again, then export once more.";
    if (response.type === "opaqueredirect" || response.status === 401 || response.status === 403) {
        throw new Error(expired);
    }
    if (!response.ok) {
        throw new Error(`CAS answered ${response.status} ${response.statusText}`.trim());
    }
    if (!/attachment/i.test(response.headers.get("Content-Disposition") ?? "")) {
        throw new Error(expired);
    }
    const blob = await response.blob();
    const link = document.createElement("a");
    link.href = window.URL.createObjectURL(blob);
    link.download = response.headers.get("filename") || fallbackName;
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => window.URL.revokeObjectURL(link.href), 1000);
}

/**
 * Import several application definition files of the same kind, JSON or YAML, once the operator confirms them: one
 * after another, showing the progress, then reading the applications again once. A file counts as imported only when
 * CAS answers that it created the application and names its id; a file CAS cannot read, or that fails to save, does
 * not stop the others, and is named at the end, apart from a file CAS did not answer for, which may have been imported
 * and is named so the operator checks before importing it again. Once CAS no longer accepts imports, as when the session expired, the
 * rest are not sent, and the operator is told which were imported and which were left. Several files of different kinds, or with an
 * archive among them, are refused before anything is sent, since an archive is imported on its own.
 *
 * @param files the chosen files
 * @returns {Promise<void>} resolved once they are imported or declined
 */
async function importServiceFiles(files) {
    const kinds = new Set(files.map(file => serviceImportContentType(file)));
    if (kinds.has("application/octet-stream") || kinds.size > 1) {
        PalantirDialogs.info(
            "Choose Files of One Kind",
            "Several JSON definitions, or several YAML definitions, can be imported together; an archive is imported on its own."
        );
        return;
    }
    const contentType = [...kinds][0];
    const listed = files.slice(0, 8).map(file => `<li>${escapePalantirMarkup(file.name)}</li>`).join("");
    const more = files.length > 8 ? `<li>and ${files.length - 8} more</li>` : "";
    const result = await PalantirDialogs.confirm({
        title: `Import ${files.length} Applications?`,
        html: `<p>Each application takes effect immediately, replacing an application with the same id.</p>
               <ul class="palantir-selection-list">${listed}${more}</ul>`,
        confirmButtonText: `Import ${files.length}`,
        denyButtonText: "Cancel"
    });
    if (!result.isConfirmed) {
        return;
    }
    const button = $("button[name=importService]");
    const wasDisabled = button.prop("disabled");
    button.prop("disabled", true);
    const failed = [];
    const imported = [];
    const unknown = [];
    const unanswered = () => unknown.length === 0 ? ""
        : ` CAS did not answer for ${unknown.join(", ")}, so ${unknown.length === 1 ? "it" : "they"} may already be imported: `
            + "check the applications before importing again, or an application may be created twice.";
    PalantirProgress.open("Importing applications", `Importing ${files[0].name}...`, `${files.length} files`, 0);
    try {
        let stopped = false;
        let settled = 0;
        for (let index = 0; index < files.length && !stopped; index++) {
            const file = files[index];
            PalantirProgress.update(`Importing ${file.name} (${index + 1} of ${files.length})...`, index / files.length * 100);
            let request = null;
            try {
                request = $.ajax({
                    url: `${CasActuatorEndpoints.registeredServices()}/import`,
                    type: "POST",
                    contentType: contentType,
                    data: file,
                    processData: false,
                    dataType: "text"
                });
                await request;
            } catch (xhr) {
                if (xhr?.statusText === PALANTIR_READ_ONLY) {
                    PalantirProgress.close();
                    return;
                }
            }
            const outcome = palantirImportOutcome(request);
            stopped = outcome === "stopped";
            if (outcome === "imported") {
                imported.push(file.name);
            } else if (outcome === "unknown") {
                unknown.push(file.name);
            } else if (outcome === "failed") {
                failed.push(file.name);
            }
            settled += stopped ? 0 : 1;
        }
        if (stopped) {
            PalantirProgress.close();
            const left = files.slice(settled).map(file => file.name);
            PalantirDialogs.warning(
                "Import Stopped",
                `CAS no longer accepts imports in this session, which may have expired. ${imported.length} of ${files.length} `
                    + `were imported; sign in again to import the rest: ${left.join(", ")}.`
                    + (failed.length === 0 ? "" : ` CAS could not read or save these: ${failed.join(", ")}.`)
                    + unanswered()
            );
            return;
        }
        PalantirProgress.update("Refreshing the applications...", null);
        await PalantirApplicationSelection.reload(imported.length > 0);
        PalantirProgress.close();
        PalantirDialogs.say(
            failed.length === 0 && unknown.length === 0 ? "success" : imported.length === 0 && unknown.length === 0 ? "error" : "warning",
            `${imported.length} Application${imported.length === 1 ? "" : "s"} Imported`,
            ((failed.length === 0 ? "" : `CAS could not read or save these, and they were not imported: ${failed.join(", ")}.`)
                + unanswered()).trim()
        );
    } finally {
        PalantirProgress.close();
        button.prop("disabled", wasDisabled);
    }
}

/**
 * Import a JSON or YAML application definition, or a zip of JSON definitions as exported by Palantir, once the
 * operator confirms it.
 *
 * @param file the chosen file
 * @returns {Promise<void>} resolved once the import is sent or declined
 */
async function importServiceFile(file) {
    const contentType = serviceImportContentType(file);
    const archive = contentType === "application/octet-stream";
    const result = await PalantirDialogs.confirm({
        title: `Import ${file.name}?`,
        text: archive
            ? "Every JSON application definition in the archive takes effect immediately, replacing an application with the same id."
            : "The application takes effect immediately, replacing an application with the same id.",
        confirmButtonText: "Import",
        denyButtonText: "Cancel"
    });
    if (!result.isConfirmed) {
        return;
    }
    const button = $("button[name=importService]");
    const wasDisabled = button.prop("disabled");
    button.prop("disabled", true);
    const processing = archive ? "CAS is reading and saving the applications in the archive..." : "CAS is reading and saving the application...";
    PalantirProgress.open(archive ? "Importing applications" : "Importing an application",
        `Uploading ${file.name}...`, `${file.name} · ${PalantirProgress.size(file.size)}`);
    try {
        const request = $.ajax({
            url: `${CasActuatorEndpoints.registeredServices()}/import`,
            type: "POST",
            contentType: contentType,
            data: file,
            processData: false,
            dataType: "text",
            xhr: () => {
                const xhr = $.ajaxSettings.xhr();
                xhr.upload?.addEventListener("progress", event => {
                    if (event.lengthComputable && event.loaded < event.total) {
                        PalantirProgress.update(`Uploading ${file.name}...`, event.loaded / event.total * 100);
                    } else {
                        PalantirProgress.update(processing);
                    }
                });
                xhr.upload?.addEventListener("load", () => PalantirProgress.update(processing));
                return xhr;
            }
        });
        await request;
        const outcome = palantirImportOutcome(request, archive);
        if (outcome !== "imported") {
            PalantirProgress.close();
            PalantirDialogs.error("Nothing Imported", outcome === "stopped"
                    ? `CAS no longer accepts imports in this session, which may have expired. Sign in again to import ${file.name}.`
                    : archive && palantirArchiveCounts(request).imported === 0
                        ? `CAS found no application definition in ${file.name}.`
                        : `CAS did not confirm that it saved ${file.name}.`);
            return;
        }
        PalantirProgress.update("Refreshing the applications...");
        await PalantirApplicationSelection.reload();
        PalantirProgress.close();
        const id = request.getResponseHeader("id");
        PalantirDialogs.say(
            archive && palantirArchiveCounts(request).skipped > 0 ? "warning" : "success",
            "Imported",
            archive
                ? palantirArchiveImported(file.name, request)
                : `${file.name} is imported${id ? ` as application ${id}` : ""}.`
        );
    } catch (xhr) {
        PalantirProgress.close();
        if (palantirImportOutcome(xhr, archive) === "unknown") {
            await PalantirApplicationSelection.reload(false);
            PalantirDialogs.warning(
                "Import Outcome Unknown",
                `CAS did not answer for ${file.name}, so it may already be imported. Check the applications before `
                    + "importing it again, or an application may be created twice."
            );
        } else if (palantirImportOutcome(xhr, archive) === "stopped") {
            PalantirDialogs.error("Nothing Imported", `CAS no longer accepts imports in this session, which may have expired. Sign in again to import ${file.name}.`);
        } else if (xhr?.status === 400 || xhr?.status === 422) {
            const skipped = archive ? palantirArchiveCounts(xhr).skipped : null;
            PalantirDialogs.error("Nothing Imported", archive
                    ? `CAS could not read or save ${skipped === null ? "the definitions" : `any of the ${skipped} definition${skipped === 1 ? "" : "s"}`} in ${file.name}.`
                    : `CAS could not read ${file.name} as an application definition.`);
        } else if (xhr?.status === 413) {
            PalantirDialogs.error("Nothing Imported", `${file.name} is larger than an import allows, or holds a definition that is, so none of it was imported.`);
        } else if (xhr?.statusText !== PALANTIR_READ_ONLY) {
            console.error("Importing applications failed:", xhr?.status, xhr?.responseText);
            displayBanner(xhr);
        }
    } finally {
        button.prop("disabled", wasDisabled);
    }
}

async function initializeServiceButtons() {
    PalantirServiceEditGuard.initialize();
    getEditServiceDialogInstance();
    PalantirApplications.editor = PalantirServiceEditor.editor();
    PalantirApplicationActions.historyMenu();
    $("button[name=saveService],button[name=saveServiceWizard]").off().on("click", async function () {
        await PalantirApplicationActions.save($(this));
    });
    PalantirApplicationActions.applicationsMenu();
    PalantirApplications.actionHandler = (key, context) => PalantirApplicationActions.handle(key, context);
}

/**
 * What can be done with an application from the applications table and its details: open, edit in the editor or the
 * wizard, save, duplicate, enable or disable, delete, and read its history; and restoring a version from the history.
 */
class PalantirApplicationActions {
    /**
     * The row menu of the service history table: restore the version.
     */
    static historyMenu() {
        initializeDataTableContextMenu({
            table: $("#entityHistoryTable").DataTable(),
            selector: "#entityHistoryTable tbody tr",
            items: {
                restore: {name: "Restore Version", write: "entityHistory", icon: contextMenuIcon("mdi-history")}
            },
            callback: (key, context) => {
                if (key === "restore") {
                    PalantirServiceHistory.restore(context.rowData.serviceId, context.rowData.revisionId);
                }
            }
        });
    }

    /**
     * The row menu of the applications table.
     */
    static applicationsMenu() {
        initializeDataTableContextMenu({
            table: $("#applicationsTable").DataTable(),
            selector: "#applicationsTable tbody tr",
            items: {
                details: {name: "Open Details", icon: contextMenuIcon("mdi-card-text-outline")},
                editPlain: {name: "Edit in Editor", icon: contextMenuIcon("mdi-pencil")},
                editWizard: {name: "Edit in Wizard", icon: contextMenuIcon("mdi-wizard-hat")},
                duplicate: {name: "Duplicate Application", write: "registeredServices", icon: contextMenuIcon("mdi-content-duplicate")},
                disable: {
                    name: "Disable Application",
                    write: "registeredServices",
                    icon: contextMenuIcon("mdi-cancel"),
                    visible: context => !PalantirApplicationAccess.isServiceDisabled(context.rowData.serviceId)
                },
                enable: {
                    name: "Enable Application",
                    write: "registeredServices",
                    icon: contextMenuIcon("mdi-check-circle-outline"),
                    visible: context => PalantirApplicationAccess.isServiceDisabled(context.rowData.serviceId)
                },
                delete: {name: "Delete Service Definition", write: "registeredServices", icon: contextMenuIcon("mdi-delete")},
                sep1: "---------",
                samlMetadataHealth: {
                    name: "Check Metadata Health",
                    icon: contextMenuIcon("mdi-heart-pulse"),
                    visible: context => PalantirSamlMetadataHealth.applies(registeredServicesById.get(String(context.rowData.serviceId)))
                },
                rotateClientSecrets: {
                    name: "Rotate Client Secrets",
                    write: "oauthClientSecrets",
                    icon: contextMenuIcon("mdi-key-change"),
                    visible: context => PalantirClientSecretRotation.applies(registeredServicesById.get(String(context.rowData.serviceId)))
                },
                accessCheck: {
                    name: "Check Access",
                    icon: contextMenuIcon("mdi-shield-account-outline"),
                    write: "serviceAccess",
                    visible: () => Boolean(CasActuatorEndpoints.serviceAccess())
                },
                releasePreview: {
                    name: "Preview Released Attributes",
                    icon: contextMenuIcon("mdi-account-eye"),
                    visible: () => PalantirAvailability.attributeRelease()
                },
                history: {
                    name: "View Change History",
                    icon: contextMenuIcon("mdi-history"),
                    visible: () => CasActuatorEndpoints.entityHistory()
                },
                changelog: {
                    name: "View Change Log",
                    icon: contextMenuIcon("mdi-delta"),
                    visible: () => CasActuatorEndpoints.entityHistory()
                },
                sep2: "---------",
                copyLink: {name: "Copy Link", icon: contextMenuIcon("mdi-link-variant")}
            },
            callback: (key, context) => PalantirApplications.actionHandler(key, context)
        });
    }

    /**
     * Run an application action chosen from a row menu or the application details.
     *
     * @param key the action
     * @param context the row the action is for
     */
    static handle(key, context) {
        const serviceId = context.rowData.serviceId;
        if (key === "details") {
            navigateToApplication(serviceId);
        } else if (key === "editPlain") {
            PalantirApplicationActions.edit(serviceId, false);
        } else if (key === "editWizard") {
            PalantirApplicationActions.edit(serviceId, true);
        } else if (key === "duplicate") {
            PalantirApplicationActions.duplicate(serviceId);
        } else if (key === "disable" || key === "enable") {
            PalantirApplicationAccess.change(serviceId, key === "disable");
        } else if (key === "delete") {
            PalantirApplicationActions.remove(context);
        } else if (key === "history") {
            PalantirServiceHistory.open(serviceId);
        } else if (key === "changelog") {
            PalantirApplicationActions.changelog(serviceId);
        } else if (key === "samlMetadataHealth") {
            PalantirSamlMetadataHealth.open(serviceId);
        } else if (key === "releasePreview") {
            PalantirScripts.ready("users").then(ready => ready && PalantirAttributeRelease.openForApplication(serviceId));
        } else if (key === "rotateClientSecrets") {
            PalantirClientSecretRotation.open(serviceId);
        } else if (key === "accessCheck") {
            PalantirScripts.ready("access").then(ready => ready && PalantirAccessCheck.openFor(serviceId));
        } else if (key === "copyLink") {
            PalantirLinks.copy(Tabs.APPLICATIONS, serviceId);
        }
    }

    /**
     * Show the change log of an application, read-only.
     *
     * @param serviceId the numeric id of the application
     */
    static changelog(serviceId) {
        $.get(`${CasActuatorEndpoints.entityHistory()}/registeredServices/${encodeURIComponent(serviceId)}/changelog`, response => {
            const editor = initializeAceEditor("entityChangelogEditor", "text");
            editor.setValue(response);
            editor.setReadOnly(true);
            editor.gotoLine(1);
            const dialog = window.mdc.dialog.MDCDialog.attachTo(document.getElementById("viewEntityChangelogDialog"));
            dialog["open"]();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    /**
     * Delete an application once confirmed, remove its row, read the applications again and offer to restore it.
     *
     * @param context the row of the application
     */
    static remove(context) {
        const serviceId = context.rowData.serviceId;
        const name = registeredServicesById.get(String(serviceId))?.name ?? String(serviceId);
        if (!CasActuatorEndpoints.registeredServices()) {
            return;
        }
        PalantirDialogs.confirm({
            title: `Delete ${name}?`,
            text: PalantirApplicationRestore.available()
                ? "It is removed from the service registry, and can be restored from the service history afterwards."
                : "It is removed from the service registry. Once deleted, you may not be able to recover it."
        })
            .then(result => {
                if (!result.isConfirmed) {
                    return;
                }
                $.ajax({
                    url: `${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(serviceId)}`,
                    type: "DELETE",
                    headers: {"Content-Type": "application/json"},
                    success: async () => {
                        removePalantirRows($("#applicationsTable").DataTable().row(context.$row));
                        await fetchServices(() => updateNavigationSidebar());
                        await PalantirApplicationRestore.deleted({ids: [String(serviceId)], names: [name], title: `${name} Deleted`});
                    },
                    error: (xhr, status, error) => {
                        console.error("Error deleting resource:", error);
                        displayBanner(xhr);
                    }
                });
            });
    }

    /**
     * Open an application in the wizard, or in the editor with its definition remembered for the edit guard.
     *
     * @param serviceId the numeric id of the application
     * @param wizard whether to open it in the wizard
     */
    static edit(serviceId, wizard) {
        if (!CasActuatorEndpoints.registeredServices()) {
            return;
        }
        $.get(`${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(serviceId)}`, response => {
            if (wizard) {
                PalantirServiceEditor.openApplicationInWizard(response);
                return;
            }
            const value = palantirStringifyJson(response, 4);
            PalantirServiceEditGuard.remember(PalantirServiceEditGuard.key("editor", response.id), response);
            PalantirApplications.editor.setValue(value, -1);
            PalantirApplications.editor.gotoLine(1);
            $(document.getElementById("editServiceDialog")).attr("newService", false);
            getEditServiceDialogInstance()["open"]();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    /**
     * Open a copy of an application in the wizard as a new application: named "Copy of" the original, without its
     * numeric id, with an empty service id to fill in, and with a new client id and secret where it has them.
     *
     * @param serviceId the numeric id of the application to duplicate
     */
    static duplicate(serviceId) {
        if (!CasActuatorEndpoints.registeredServices()) {
            return;
        }
        $.get(`${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(serviceId)}`, response => {
            const clone = structuredClone(response);
            delete clone.id;
            clone.name = `Copy of ${response.name ?? serviceId}`;
            clone.serviceId = "";
            if (Object.hasOwn(clone, "clientId")) {
                clone.clientId = generateRandom(24);
            }
            if (Object.hasOwn(clone, "clientSecret") || Object.hasOwn(clone, "clientSecrets")) {
                delete clone.clientSecrets;
                delete clone.clientSecretExpiration;
                clone.clientSecret = generateRandom(48);
            }
            PalantirServiceEditor.openApplicationInWizard(clone, {duplicate: true, original: response.name ?? String(serviceId)});
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    /**
     * What a save button saves: the wizard's definition, once the wizard's fields are valid, or the editor's.
     *
     * @param saveButton the save button pressed
     * @returns {{isNewService: boolean, value: string, dialogInstance: object, mode: string}|null} the definition and
     *     the dialog it came from, or null when the wizard's fields are not valid
     */
    static editing(saveButton) {
        if (saveButton.attr("name") === "saveServiceWizard") {
            flushServiceDefinition();
            if (!PalantirWizardValidity.report()) {
                return null;
            }
            return {
                isNewService: $(document.getElementById("editServiceWizardDialog")).attr("newService") === "true",
                value: initializeAceEditor("wizardServiceEditor").getValue(),
                dialogInstance: PalantirWizard.dialog,
                mode: "wizard"
            };
        }
        return {
            isNewService: $(document.getElementById("editServiceDialog")).attr("newService") === "true",
            value: PalantirApplications.editor.getValue(),
            dialogInstance: getEditServiceDialogInstance(),
            mode: "editor"
        };
    }

    /**
     * Save the definition in the wizard or the editor: refuse left-out secrets, check for a newer saved version,
     * confirm, then create or update the application, close the dialog and select its row.
     *
     * @param saveButton the save button pressed
     */
    static async save(saveButton) {
        if (!CasActuatorEndpoints.registeredServices()) {
            return;
        }
        const editing = PalantirApplicationActions.editing(saveButton);
        if (!editing) {
            return;
        }
        const {isNewService, value, dialogInstance, mode} = editing;
        if (!PalantirServiceEditGuard.refuseLeftOutSecrets(value)) {
            return;
        }
        const release = PalantirServiceEditGuard.holdWhileSaving(mode);
        let conflict;
        try {
            conflict = isNewService ? "save" : await PalantirServiceEditGuard.checkConflict(mode, value);
        } catch (error) {
            release();
            throw error;
        }
        if (conflict === "cancel") {
            release();
            return;
        }
        const confirmation = conflict === "overwrite"
            ? Promise.resolve({isConfirmed: true})
            : PalantirDialogs.confirm({
                title: `Are You Sure You Want to ${isNewService ? "Create" : "Update"} This Entry?`,
                text: "Once updated, you may not be able to revert this entry."
            });
        confirmation.then(result => {
            if (!result.isConfirmed) {
                release();
                return;
            }
            $.ajax({
                url: `${CasActuatorEndpoints.registeredServices()}`,
                type: isNewService ? "POST" : "PUT",
                contentType: "application/json",
                dataType: "json",
                headers: {"Accept": "application/json"},
                data: value,
                success: async response => {
                    release();
                    if (!palantirSavedApplication(response)) {
                        showUnconfirmedSave();
                        return;
                    }
                    PalantirServiceEditGuard.saved(mode);
                    dialogInstance["close"]();
                    await fetchServices(() => {
                        $("#applicationsTable tr").removeClass("selected");
                        $(`#applicationsTable tr td span[serviceId=${response.id}]`).each(function () {
                            $(this).closest("tr").addClass("selected");
                        });
                        updateNavigationSidebar();
                    });
                },
                error: (xhr, status, error) => {
                    release();
                    console.error("Update failed:", error);
                    if (status === "parsererror" || palantirImportOutcome(xhr) === "stopped") {
                        showUnconfirmedSave();
                        return;
                    }
                    const reason = xhr?.status === 400 ? xhr.responseJSON?.error : null;
                    if (mode === "editor" && reason) {
                        PalantirServiceEditor.showProblem("Not saved", `CAS cannot read this definition: ${reason}`, PalantirServiceEditor.rowOf(reason));
                    } else {
                        showUnreadableDefinition(xhr, "The application was not saved");
                    }
                }
            });
        });
    }
}

/**
 * Read the registered services into the applications table. When the applications are read again before an earlier
 * read is answered, only the latest is shown: an earlier answer arriving late is dropped, with its callback, so an
 * older list never replaces a newer one, and it resolves as the latest does.
 *
 * @param callback called with the table once it holds the services
 * @returns {Promise<boolean>} resolved once the services are in the table, with true, or could not be read, with false
 */
async function fetchServices(callback) {
    if (CasActuatorEndpoints.registeredServices()) {
        const sequence = ++PalantirRegisteredServices.request;
        const superseded = () => sequence !== PalantirRegisteredServices.request;
        const answer = new Promise(resolve => $.ajax({
            url: CasActuatorEndpoints.registeredServices(),
            dataType: "json",
            headers: {"Accept": "application/json"}
        }).done(response => {
            if (superseded()) {
                resolve(PalantirRegisteredServices.latest);
                return;
            }
            if (!Array.isArray(response) || !Array.isArray(response[1])) {
                console.warn("CAS did not answer with the applications, and the session may have expired", response);
                displayBanner("CAS did not answer with the applications. Your session may have expired; sign in again to see them.");
                resolve(false);
                return;
            }
            try {
                renderRegisteredServices(response[1], callback);
                resolve(true);
            } catch (error) {
                console.error("The applications could not be shown", error);
                resolve(false);
            }
        }).fail((xhr, status, error) => {
            if (superseded()) {
                resolve(PalantirRegisteredServices.latest);
                return;
            }
            console.error("Error fetching data:", error);
            $("#servicesChartTitle").closest(".palantir-chart-card").prop("hidden", registeredServicesById.size === 0);
            displayBanner(xhr);
            resolve(false);
        }));
        PalantirRegisteredServices.latest = answer;
        return answer;
    } else {
        $("#servicesChartTitle").closest(".palantir-chart-card").prop("hidden", true);
    }
}

/**
 * Show the applications CAS listed, replacing those shown, in the table, the cards and the chart.
 *
 * @param services the applications
 * @param callback called with the table once it is drawn, if given
 */
function renderRegisteredServices(services, callback) {
    let serviceCountByType = [0, 0, 0, 0, 0];
    let applicationsTable = $("#applicationsTable").DataTable();
    applicationsTable.clear();
    registeredServicesById.clear();
    PalantirRegisteredServices.version++;
    if (typeof palantirListedApplications === "function") {
        palantirListedApplications();
    }

    for (const service of services) {
        registeredServicesById.set(String(service.id), service);
        let icon = "mdi-web-box";
        const serviceClass = service["@class"];
        if (serviceClass.includes("CasRegisteredService")) {
            icon = "mdi-alpha-c-box-outline";
            serviceCountByType[0]++;
        } else if (serviceClass.includes("SamlRegisteredService")) {
            icon = "mdi-alpha-s-box-outline";
            serviceCountByType[1]++;
        } else if (serviceClass.includes("OAuthRegisteredService")) {
            icon = "mdi-alpha-o-circle-outline";
            serviceCountByType[2]++;
        } else if (serviceClass.includes("OidcRegisteredService")) {
            icon = "mdi-alpha-o-box-outline";
            serviceCountByType[3]++;
        } else if (serviceClass.includes("WSFederationRegisteredService")) {
            icon = "mdi-alpha-w-box-outline";
            serviceCountByType[4]++;
        }

        const name = escapePalantirMarkup(service.name ?? "");
        const links = [
            applicationLink(service.informationUrl, "Information URL"),
            applicationLink(service.privacyUrl, "Privacy URL")
        ].filter(Boolean);
        let serviceDetails = `<span serviceId="${service.id}" title="${name}">${name}</span>`;
        if (PalantirApplicationAccess.isDisabled(service.accessStrategy)) {
            serviceDetails += " <span class=\"palantir-status-tag is-disabled\"><i class=\"mdi mdi-cancel\" aria-hidden=\"true\"></i>Disabled</span>";
        }
        if (links.length > 0) {
            serviceDetails += `<div class="palantir-application-links">${links.join("")}</div>`;
        }

        let serviceIdDetails = `<span serviceId="${service.id}" class="text-wrap">${escapePalantirMarkup(service.serviceId ?? "")}</span>`;
        const metadataLink = serviceClass.includes("SamlRegisteredService")
            ? samlMetadataLocationMarkup(service.metadataLocation)
            : null;
        if (metadataLink) {
            serviceIdDetails += `<div class="palantir-application-links">${metadataLink}</div>`;
        }

        applicationsTable.row.add({
            0: `${PalantirApplicationSelection.checkbox(service.id, service.name ?? service.id)}<i serviceId='${escapePalantirMarkup(service.id)}' title='${escapePalantirMarkup(serviceClass)}' class='mdi ${icon}'></i>`,
            1: `${serviceDetails}`,
            2: `${serviceIdDetails}`,
            3: `<span serviceId='${service.id}' class="text-wrap palantir-application-description">${renderPalantirDescription(service.description)}</span>`,
            4: `${service.id}`,
            serviceId: service.id
        });
    }

    applicationsTable.off("draw.palantirServiceButtons").on("draw.palantirServiceButtons", async () => {
        await initializeServiceButtons();
    });

    updateApplicationTypeFilter();
    applicationsTable.draw();
    if (typeof prepareRegisteredServiceWizardWhenIdle === "function") {
        prepareRegisteredServiceWizardWhenIdle();
    }

    $("#servicesChartTitle").closest(".palantir-chart-card").prop("hidden", registeredServicesById.size === 0);
    if (PalantirApplicationCharts.servicesChart) {
        PalantirApplicationCharts.servicesChart.data.datasets[0].data = serviceCountByType;
        PalantirApplicationCharts.servicesChart.update();
    }

    if (callback !== undefined) {
        callback(applicationsTable);
    }
}

async function initializeFooterButtons() {
    $("button[name=cancelServiceWizard]").off().on("click", () => {
        const element = $("#editServiceWizardDialog");
        if (element.hasClass("ui-dialog-content")) {
            element.dialog("close");
        }
    });

    $("button[name=cancelService]").off().on("click", () => {
        const element = $("#editServiceDialog");
        if (element.hasClass("ui-dialog-content")) {
            element.dialog("close");
        }
    });

    $("button[name=fillServiceWizardFromMetadata]").off().on("click", () => PalantirSamlMetadataImport.open());

    $("#saveServiceWizardHint").off("click").on("click", () => PalantirWizardValidity.report());
    let wizardValidityTimer = null;
    $("#editServiceWizardDialog").off("input.palantirValidity change.palantirValidity")
        .on("input.palantirValidity change.palantirValidity", "input, select, textarea", () => {
            clearTimeout(wizardValidityTimer);
            wizardValidityTimer = setTimeout(() => PalantirWizardValidity.refresh(), 150);
        });
    $("button[name=copyServiceDefinitionWizard]").off().on("click", () => {
        flushServiceDefinition();
        const editor = initializeAceEditor("wizardServiceEditor");
        copyToClipboard(editor.getValue());
    });

    $("button[name=validateServiceWizard]").off().on("click", () => {
        flushServiceDefinition();
        let valid = true;
        const originalKey = RegisteredServiceSections.currentKey();
        const wasReviewing = RegisteredServiceSections.reviewing;
        RegisteredServiceSections.eachAvailableSection(section => {
            $(section.panel).find("input:visible").each(function () {
                const input = $(this);
                valid = input.get(0).checkValidity();
                if (!valid) {
                    input.get(0).reportValidity();
                    return false;
                }
            });
            return valid;
        });
        if (valid) {
            if (RegisteredServiceSections.currentKey() !== originalKey) {
                RegisteredServiceSections.activate(originalKey);
            }
            RegisteredServiceSections.setReviewing(wasReviewing);
            RegisteredServiceSections.render();
            if (CasActuatorEndpoints.registeredServices()) {
                const editor = initializeAceEditor("wizardServiceEditor");
                $.ajax({
                    url: `${CasActuatorEndpoints.registeredServices()}/validate`,
                    type: "POST",
                    contentType: "application/json",
                    data: editor.getValue(),
                    success: response => {
                        if (response === false || response === "false") {
                            PalantirDialogs.error("The Application Definition Is Not Valid", "CAS cannot read this definition.");
                            return;
                        }
                        PalantirDialogs.done("Definition Is Valid", "CAS can read and store this application definition. "
                            + "That it is valid does not mean it behaves as intended.");
                    },
                    error: (xhr, status, error) => {
                        console.error(`Error: ${status} / ${error} / ${xhr.responseText}`);
                        showUnreadableDefinition(xhr, "The application definition is not valid");
                    }
                });
            }
        }
    });

    $("button[name=newServiceWizard]").off().on("click", () => {
        openPalantirWizard();
    });

    $("button[name=newServicePlain]").off().on("click", () => {
        if (CasActuatorEndpoints.registeredServices()) {
            const editServiceDialogElement = document.getElementById("editServiceDialog");
            const editor = PalantirServiceEditor.editor();
            editor.setValue("");
            editor.gotoLine(1);

            $(editServiceDialogElement).attr("newService", true);
            getEditServiceDialogInstance()["open"]();
        }
    });

    $("#serviceFileInput")
        .attr("accept", ".json,.yaml,.yml,.zip")
        .prop("multiple", true)
        .off("change.import")
        .on("change.import", event => {
            const files = [...event.target.files];
            $(event.target).val("");
            if (files.length === 1) {
                importServiceFile(files[0]);
            } else if (files.length > 1) {
                importServiceFiles(files);
            }
        });

    $("#newService").off("click.palantirMenu").on("click.palantirMenu", () => cas.openMenu());
    $("button[name=reloadAll]").off("click.palantirReload").on("click.palantirReload", () => fetchServices());

    $("button[name=importService]").off().on("click", () => {
        if (CasActuatorEndpoints.registeredServices()) {
            $("#serviceFileInput").trigger("click");
        }
    });

    $("button[name=exportAll]").off().on("click", async () => {
        if (CasActuatorEndpoints.registeredServices()) {
            try {
                await palantirDownloadExport(`${CasActuatorEndpoints.registeredServices()}/export`, "services.zip");
            } catch (error) {
                PalantirDialogs.error("The Applications Were Not Exported", String(error?.message ?? error));
            }
        }
    });
}

const APPLICATIONS_VIEW_STORAGE_KEY = "PalantirApplicationsView";

const APPLICATIONS_TYPE_STORAGE_KEY = "PalantirApplicationsType";

const APPLICATION_TYPES = [
    {key: "cas", label: "CAS"},
    {key: "saml", label: "SAML2"},
    {key: "oauth", label: "OAuth"},
    {key: "oidc", label: "OpenID Connect"},
    {key: "wsfed", label: "WS-Federation"},
    {key: "other", label: "Other"}
];

/**
 * The state of the Applications page: the editors, the handler of application actions, and the type filter,
 * checks filter and selection of the cards.
 */
class PalantirApplications {
    static editor = null;

    static editDialog = null;

    static actionHandler = null;

    static typeFilter = storedApplicationTypeFilter();

    static checksOnly = false;

    static cardsSelection = "";
}

/**
 * Mark the one row of a registered service in the applications table and open the page it is on. When the search or
 * the type filter hides it, both are cleared first.
 *
 * @param serviceId the numeric id of the registered service
 * @returns {boolean} true when the service is in the table
 */
function revealApplicationRow(serviceId) {
    const table = $("#applicationsTable").DataTable();
    const index = table.rows((_, data) => String(data.serviceId) === serviceId).indexes()[0];
    if (index === undefined) {
        return false;
    }
    const position = () => table.rows({search: "applied", order: "applied"}).indexes().toArray().indexOf(index);
    if (position() < 0) {
        table.search("");
        $("#applications-tab .dt-search input").val("");
        if (PalantirApplications.typeFilter === "all") {
            table.draw();
        } else {
            setApplicationTypeFilter("all");
        }
    }
    const length = table.page.len();
    table.page(length > 0 ? Math.floor(Math.max(position(), 0) / length) : 0).draw(false);
    table.rows(".selected").nodes().to$().removeClass("selected");
    const node = table.row(index).node();
    node?.classList.add("selected");
    node?.scrollIntoView({block: "center"});
    return true;
}

/**
 * Select no application, in the table and as cards, as when the operator goes back to the applications without one.
 */
function clearApplicationRowSelection() {
    if ($.fn.dataTable.isDataTable("#applicationsTable")) {
        $("#applicationsTable").DataTable().rows(".selected").nodes().to$().removeClass("selected");
    }
    $("#applicationsCards .palantir-application-card.is-selected").removeClass("is-selected");
    PalantirApplications.cardsSelection = selectedApplicationRows();
}

/**
 * The ids of the selected rows on the table's current page, as one string.
 *
 * @returns {string} the selected service ids, comma separated
 */
function selectedApplicationRows() {
    if (!$.fn.dataTable.isDataTable("#applicationsTable")) {
        return "";
    }
    const table = $("#applicationsTable").DataTable();
    return table.rows({search: "applied", page: "current"}).indexes().toArray()
        .filter(index => table.row(index).node()?.classList.contains("selected"))
        .map(index => table.row(index).data().serviceId)
        .join(",");
}

/**
 * Escape text for insertion into markup built as a string.
 *
 * @param value the text to escape
 * @returns {string} the escaped text
 */
/**
 * A link from an application's row to one of its pages, for web addresses only.
 *
 * @param url the address
 * @param label the link text
 * @returns {string|null} the link, or null when there is no web address
 */
function applicationLink(url, label) {
    if (typeof url !== "string" || !/^https?:\/\//i.test(url.trim())) {
        return null;
    }
    return `<a target="_blank" rel="noopener noreferrer" href="${escapePalantirMarkup(url.trim())}">${escapePalantirMarkup(label)}</a>`;
}

const SAML_METADATA_SOURCES = {
    mongodb: "MongoDB",
    jdbc: "JDBC",
    git: "Git",
    redis: "Redis",
    dynamodb: "DynamoDB",
    awss3: "Amazon S3",
    rest: "REST",
    json: "JSON",
    file: "File",
    classpath: "Classpath"
};

/**
 * Show where a SAML2 application reads its metadata from. A web address is a link to the metadata; a metadata
 * manager source such as <code>mongodb://</code> is tagged with its kind and links to the metadata management
 * section under Protocols; a file or classpath location is tagged with its kind.
 *
 * @param location the metadata location
 * @returns {string|null} the markup, or null when there is no location
 */
function samlMetadataLocationMarkup(location) {
    const value = typeof location === "string" ? location.trim() : "";
    if (value === "") {
        return null;
    }
    const link = applicationLink(value, "Metadata Location");
    if (link) {
        return link;
    }
    const scheme = (value.match(/^([a-z][a-z0-9+.-]*):/i)?.[1] ?? "").toLowerCase();
    const kind = SAML_METADATA_SOURCES[scheme] ?? (scheme === "" ? "Location" : scheme.toUpperCase());
    const tag = `<span class="palantir-tag palantir-metadata-source" title="${escapePalantirMarkup(value)}">`
        + `<i class="mdi mdi-database-outline" aria-hidden="true"></i>${escapePalantirMarkup(kind)}</span>`;
    if (!value.startsWith(`${scheme}://`) || !CasActuatorEndpoints.samlIdpRegisteredServiceMetadata() || $("#saml2protocol").length === 0) {
        return tag;
    }
    return `${tag}<a href="#" data-saml-metadata-manager="${escapePalantirMarkup(`${scheme}://`)}"
        title="Open the ${escapePalantirMarkup(kind)} metadata manager under Protocols">Metadata Location</a>`;
}

/**
 * Render a registered service description, which the wizard's editor keeps as HTML, as safe markup: paragraphs, line
 * breaks and bold, italic and underlined text are kept without attributes, scripts and styles are dropped, and every
 * other element is replaced by its text, so a description from metadata or dynamic registration cannot inject markup.
 *
 * @param value the description
 * @returns {string} the markup to show
 */
function renderPalantirDescription(value) {
    const allowed = new Set(["P", "BR", "B", "STRONG", "I", "EM", "U"]);
    const dropped = new Set(["SCRIPT", "STYLE", "TEMPLATE", "NOSCRIPT"]);
    const copy = (from, to) => from.childNodes.forEach(node => {
        if (node.nodeType === Node.TEXT_NODE) {
            to.append(node.textContent);
        } else if (node.nodeType === Node.ELEMENT_NODE && !dropped.has(node.tagName)) {
            if (allowed.has(node.tagName)) {
                const element = document.createElement(node.tagName.toLowerCase());
                copy(node, element);
                to.append(element);
            } else {
                copy(node, to);
            }
        }
    });
    const target = document.createElement("div");
    copy(new DOMParser().parseFromString(String(value ?? ""), "text/html").body, target);
    return target.innerHTML;
}

/**
 * The view the operator last chose for the applications: cards or table.
 *
 * @returns {string} cards or table
 */
function applicationsView() {
    try {
        return window.localStorage.getItem(APPLICATIONS_VIEW_STORAGE_KEY) === "table" ? "table" : "cards";
    } catch (error) {
        return "cards";
    }
}

/**
 * Show the applications as cards or as the table, and remember the choice.
 *
 * @param view cards or table
 */
function showApplicationsView(view) {
    const cards = view !== "table";
    try {
        window.localStorage.setItem(APPLICATIONS_VIEW_STORAGE_KEY, cards ? "cards" : "table");
    } catch (error) {
        console.debug("Palantir could not persist the applications view", error);
    }
    $("#applications-tab").toggleClass("is-cards-view", cards);
    $("#applicationsCardsView").attr("aria-pressed", String(cards));
    $("#applicationsTableView").attr("aria-pressed", String(!cards));
    if (cards) {
        renderApplicationCards();
    } else if ($.fn.dataTable.isDataTable("#applicationsTable")) {
        $("#applicationsTable").DataTable().columns.adjust();
    }
}

/**
 * Summarize the registry above the applications: how many there are and of how many types.
 *
 * The rows of the table are counted, so a definition deleted from the table drops out at once.
 */
function updateApplicationsSummary() {
    const table = $.fn.dataTable.isDataTable("#applicationsTable") ? $("#applicationsTable").DataTable() : null;
    const services = table
        ? table.rows().data().toArray().map(row => registeredServicesById.get(String(row.serviceId)) ?? {})
        : [...registeredServicesById.values()];
    const types = new Set(services.map(service => applicationProtocolOf(service["@class"]).label));
    const count = services.length;
    const text = count === 0
        ? "No applications are registered yet."
        : `${count} application${count === 1 ? "" : "s"} · ${types.size} type${types.size === 1 ? "" : "s"}`;
    const summary = $("#applicationsSummary");
    if (summary.text() !== text) {
        summary.text(text);
    }
}

/**
 * The type of applications the operator last chose to show, or all.
 *
 * @returns {string} a type key, or all
 */
function storedApplicationTypeFilter() {
    try {
        return window.localStorage.getItem(APPLICATIONS_TYPE_STORAGE_KEY) || "all";
    } catch (error) {
        return "all";
    }
}

/**
 * Show only the applications of one type, or all of them, and remember the choice.
 *
 * The table filters its rows, so its paging and the card view drawn from it follow.
 *
 * @param type a type key, or all
 */
function setApplicationTypeFilter(type) {
    PalantirApplications.typeFilter = type;
    try {
        window.localStorage.setItem(APPLICATIONS_TYPE_STORAGE_KEY, type);
    } catch (error) {
        console.debug("Palantir could not persist the applications type filter", error);
    }
    $("#applicationsTypeFilter button[data-application-type]").each(function () {
        $(this).attr("aria-pressed", String($(this).data("application-type") === type));
    });
    if ($.fn.dataTable.isDataTable("#applicationsTable")) {
        $("#applicationsTable").DataTable().draw();
    }
}

/**
 * List the types of the registered applications, with how many of each, as the choices of the type filter, and
 * Needs a Look when an application has a check.
 *
 * The filter is hidden while the registry holds a single type and no application has a check; a chosen type that no
 * application has any more falls back to all, and Needs a Look turns off once no application has a check.
 */
function updateApplicationTypeFilter() {
    const counts = new Map();
    for (const service of registeredServicesById.values()) {
        const key = applicationProtocolOf(service["@class"]).key;
        counts.set(key, (counts.get(key) ?? 0) + 1);
    }
    if (PalantirApplications.typeFilter !== "all" && !counts.has(PalantirApplications.typeFilter)) {
        PalantirApplications.typeFilter = "all";
    }
    const choices = [{key: "all", label: "All", count: registeredServicesById.size}]
        .concat(APPLICATION_TYPES.filter(type => counts.has(type.key)).map(type => ({...type, count: counts.get(type.key)})));
    const flagged = PalantirApplicationChecks.count();
    if (flagged === 0) {
        PalantirApplications.checksOnly = false;
    }
    const checks = flagged === 0 ? "" : `
            <button type="button" class="palantir-type-filter__checks" data-application-checks aria-pressed="${PalantirApplications.checksOnly}"
                    title="Applications with a check worth a second look">
                <i class="mdi mdi-stethoscope" aria-hidden="true"></i>Needs a Look<span class="palantir-type-filter__count">${flagged}</span>
            </button>`;
    $("#applicationsTypeFilter")
        .html(choices.map(choice => `
            <button type="button" data-application-type="${choice.key}" aria-pressed="${choice.key === PalantirApplications.typeFilter}">
                ${choice.key === "all" ? "" : `<span class="palantir-type-filter__dot is-${choice.key}" aria-hidden="true"></span>`}
                ${escapePalantirMarkup(choice.label)}<span class="palantir-type-filter__count">${choice.count}</span>
            </button>`).join("") + checks)
        .prop("hidden", counts.size < 2 && flagged === 0);
}

/**
 * Wire the type filter: a search function that keeps the applications table to the chosen type, and its buttons.
 */
function initializeApplicationTypeFilter() {
    if (!$.fn.dataTable.ext.search.some(search => search.palantirApplicationType)) {
        const search = (settings, data, index, rowData) => {
            if (new $.fn.dataTable.Api(settings).table().node().id !== "applicationsTable") {
                return true;
            }
            const service = registeredServicesById.get(String(rowData?.serviceId));
            return (PalantirApplications.typeFilter === "all" || applicationProtocolOf(service?.["@class"]).key === PalantirApplications.typeFilter)
                && (!PalantirApplications.checksOnly || PalantirApplicationChecks.of(service).length > 0);
        };
        search.palantirApplicationType = true;
        $.fn.dataTable.ext.search.push(search);
    }
    $("#applicationsTypeFilter").off("click").on("click", "button[data-application-type]", event => {
        setApplicationTypeFilter(String($(event.currentTarget).data("application-type")));
    }).on("click", "button[data-application-checks]", event => {
        PalantirApplications.checksOnly = !PalantirApplications.checksOnly;
        $(event.currentTarget).attr("aria-pressed", String(PalantirApplications.checksOnly));
        if ($.fn.dataTable.isDataTable("#applicationsTable")) {
            $("#applicationsTable").DataTable().draw();
        }
    });
}

/**
 * Draw the card view from the rows the applications table currently shows.
 *
 * The table stays the source: its search, paging and the selected row decide which cards appear
 * and which one is marked, so both views always agree.
 */
function renderApplicationCards() {
    const container = $("#applicationsCards");
    if (container.length === 0 || !$.fn.dataTable.isDataTable("#applicationsTable")) {
        return;
    }
    const table = $("#applicationsTable").DataTable();
    PalantirApplications.cardsSelection = selectedApplicationRows();
    const indexes = table.rows({search: "applied", page: "current"}).indexes().toArray();
    const cards = indexes.map(index => {
        const rowData = table.row(index).data();
        const node = table.row(index).node();
        const service = registeredServicesById.get(String(rowData.serviceId)) || {};
        const protocol = applicationProtocolOf(service["@class"]);
        const name = service.name ?? String(rowData.serviceId);
        const links = [];
        if (service.informationUrl) {
            links.push(`<a href="${escapePalantirMarkup(service.informationUrl)}" target="_blank" rel="noopener">Information URL</a>`);
        }
        if (service.privacyUrl) {
            links.push(`<a href="${escapePalantirMarkup(service.privacyUrl)}" target="_blank" rel="noopener">Privacy URL</a>`);
        }
        const metadataLocation = samlMetadataLocationMarkup(service.metadataLocation);
        if (metadataLocation) {
            links.push(metadataLocation);
        }
        const tags = [];
        if (service.evaluationOrder !== undefined && service.evaluationOrder !== null) {
            tags.push(`<span class="palantir-tag">Order ${escapePalantirMarkup(service.evaluationOrder)}</span>`);
        }
        if (service.clientId) {
            tags.push(`<span class="palantir-tag">Client ${escapePalantirMarkup(service.clientId)}</span>`);
        }
        const checks = PalantirApplicationChecks.tag(service);
        if (checks) {
            tags.unshift(checks);
        }
        const selected = node && node.classList.contains("selected");
        const disabled = PalantirApplicationAccess.isDisabled(service.accessStrategy);
        if (disabled) {
            tags.unshift("<span class=\"palantir-status-tag is-disabled\"><i class=\"mdi mdi-cancel\" aria-hidden=\"true\"></i>Disabled</span>");
        }
        const checked = PalantirApplicationSelection.has(rowData.serviceId);
        return `
            <article class="palantir-application-card${selected ? " is-selected" : ""}${disabled ? " is-disabled" : ""}${checked ? " is-checked" : ""}" data-service-id="${escapePalantirMarkup(rowData.serviceId)}">
                <header class="palantir-application-card-header">
                    ${PalantirApplicationSelection.checkbox(rowData.serviceId, name)}
                    <span class="palantir-protocol-badge is-${protocol.key}" title="${escapePalantirMarkup(service["@class"])}">${escapePalantirMarkup(protocol.short)}</span>
                    <div class="palantir-application-card-title">
                        <h4>${escapePalantirMarkup(name)}</h4>
                        <p>${escapePalantirMarkup(protocol.label)} · ID ${escapePalantirMarkup(rowData.serviceId)}</p>
                    </div>
                    <button type="button" class="palantir-icon-button" data-application-action="menu"
                            aria-label="More actions for ${escapePalantirMarkup(name)}" title="More actions">
                        <i class="mdi mdi-dots-horizontal" aria-hidden="true"></i>
                    </button>
                </header>
                <code class="palantir-application-card-pattern" title="${escapePalantirMarkup(service.serviceId)}">${escapePalantirMarkup(service.serviceId)}</code>
                ${describePalantirDescription(service.description) ? `<div class="palantir-application-card-description">${renderPalantirDescription(service.description)}</div>` : ""}
                ${tags.length > 0 || links.length > 0 ? `<div class="palantir-application-card-tags">${tags.join("")}${links.join("")}</div>` : ""}
                <footer class="palantir-application-card-actions">
                    <button type="button" class="palantir-button" data-application-action="details">
                        <i class="mdi mdi-card-text-outline" aria-hidden="true"></i>Details
                    </button>
                    <button type="button" class="palantir-button is-primary" data-application-action="editWizard">
                        <i class="mdi mdi-wizard-hat" aria-hidden="true"></i>Open in Wizard
                    </button>
                    <button type="button" class="palantir-button" data-application-action="editPlain">
                        <i class="mdi mdi-code-json" aria-hidden="true"></i>JSON
                    </button>
                </footer>
            </article>`;
    });
    if (cards.length === 0) {
        const searching = table.search() !== "";
        const filtered = PalantirApplications.typeFilter !== "all" || PalantirApplications.checksOnly;
        const message = searching || filtered
            ? `No application matches ${searching && filtered ? "that search and filter" : searching ? "that search" : "that filter"}.`
            : "No applications are registered yet.";
        container.html(palantirHtml`<p class="palantir-empty-state">${message}</p>`);
    } else {
        container.html(cards.join(""));
    }
}

/**
 * Find the table row behind a card, in the shape the row context menu hands its callback.
 *
 * @param serviceId the registered service id the card shows
 * @returns {object|null} the row, its data and its node, or null when the row is not drawn
 */
function applicationRowContext(serviceId) {
    const table = $("#applicationsTable").DataTable();
    const index = table.rows().indexes().toArray()
        .find(rowIndex => String(table.row(rowIndex).data().serviceId) === String(serviceId));
    if (index === undefined) {
        return null;
    }
    const row = table.row(index);
    return {row: row, rowData: row.data(), $row: $(row.node())};
}

/**
 * Wire the card view: the view switch, the card buttons, and redrawing whenever the table redraws or
 * the selected row changes. Other class changes on the rows, such as the highlight a context menu
 * puts on its row, leave the cards alone, so a card keeps focus while its menu is open.
 */
function initializeApplicationCards() {
    const tableRow = $("#applicationsTable").closest(".dt-layout-row");
    if (tableRow.length > 0) {
        $("#applicationsCards").insertAfter(tableRow);
    }
    $(document)
        .off("click.palantirSamlMetadataManager")
        .on("click.palantirSamlMetadataManager", "[data-saml-metadata-manager]", event => {
            event.preventDefault();
            showSamlMetadataManager(String($(event.currentTarget).data("saml-metadata-manager")));
        });
    $("#applicationsCardsView, #applicationsTableView").off("click").on("click", event => {
        showApplicationsView($(event.currentTarget).data("applications-view"));
    });

    $("#applicationsCards").off("click").on("click", "[data-application-action]", event => {
        const button = event.currentTarget;
        const card = $(button).closest(".palantir-application-card");
        const context = applicationRowContext(card.data("service-id"));
        if (!context) {
            return;
        }
        const action = $(button).data("application-action");
        if (action === "menu") {
            const bounds = button.getBoundingClientRect();
            context.$row.contextMenu({x: bounds.left + window.scrollX, y: bounds.bottom + window.scrollY});
        } else if (PalantirApplications.actionHandler) {
            PalantirApplications.actionHandler(action, context);
        }
        event.preventDefault();
    });

    const table = $("#applicationsTable").DataTable();
    table.off("draw.palantirCards").on("draw.palantirCards", () => {
        updateApplicationsSummary();
        renderApplicationCards();
        PalantirApplicationDetail.refresh();
    });
    PalantirApplicationDetail.initialize();

    const body = document.querySelector("#applicationsTable tbody");
    if (body && !body.dataset.cardsObserved) {
        body.dataset.cardsObserved = "true";
        let scheduled = false;
        new MutationObserver(() => {
            if (!scheduled) {
                scheduled = true;
                requestAnimationFrame(() => {
                    scheduled = false;
                    if ($("#applications-tab").hasClass("is-cards-view")
                        && selectedApplicationRows() !== PalantirApplications.cardsSelection) {
                        renderApplicationCards();
                    }
                });
            }
        }).observe(body, {subtree: true, attributes: true, attributeFilter: ["class"]});
    }
    showApplicationsView(applicationsView());
}
