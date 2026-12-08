async function initializeConsentOperations() {
    if (CasActuatorEndpoints.attributeConsent()) {
        const consentAttributesTable = $("#consentAttributesTable").DataTable({
            pageLength: 10,
            autoWidth: false,
            drawCallback: settings => {
                $("#consentAttributesTable tr").addClass("mdc-data-table__row");
                $("#consentAttributesTable td").addClass("mdc-data-table__cell");
            }
        });

        const consentTable = $("#consentTable").DataTable({
            pageLength: 10,
            autoWidth: false,
            columnDefs: [
                {visible: false, targets: 0},
                {visible: false, targets: 3},
            ],
            drawCallback: settings => {
                $("#consentTable tr").addClass("mdc-data-table__row");
                $("#consentTable td").addClass("mdc-data-table__cell");
            }
        });
        consentTable.clear();

        function viewConsentAttributes(attributes) {
            consentAttributesTable.clear();
            for (const [key, value] of Object.entries(attributes)) {
                consentAttributesTable.row.add({
                    0: `${palantirCode(key)}`,
                    1: `${palantirCode(value)}`
                });
            }
            consentAttributesTable.draw();

            let dialog = mdc.dialog.MDCDialog.attachTo(document.getElementById("consentAttributes-dialog"));
            dialog["open"]();
        }

        function deleteConsent(context) {
            const {id, principal} = context.rowData.decision;
            PalantirDialogs.confirm({
                title: `Are You Sure You Want to Delete This Entry for ${principal}?`,
                text: "Once deleted, you may not be able to recover this entry."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.attributeConsent()}/${encodeURIComponent(principal)}/${encodeURIComponent(id)}`,
                            type: "DELETE",
                            contentType: "application/x-www-form-urlencoded",
                            success: (response, status, xhr) => {
                                removePalantirRows(context.row);
                                showConsentUsername(consentTable.rows().count());
                            },
                            error: (xhr, status, error) => {
                                console.error("Error fetching data:", error);
                                displayBanner(xhr);
                            }
                        });
                    }
                });
        }

        initializeDataTableContextMenu({
            table: consentTable,
            selector: "#consentTable tbody tr",
            items: {
                view: {name: "View Attributes", icon: contextMenuIcon("mdi-eye")},
                delete: {name: "Delete Consent", write: "attributeConsent", icon: contextMenuIcon("mdi-delete")}
            },
            callback: (key, context) => {
                if (key === "view") {
                    viewConsentAttributes(context.rowData.attributes);
                } else if (key === "delete") {
                    deleteConsent(context);
                }
            }
        });

        let consentUsername = "";
        let consentLookup = 0;

        function showConsentUsername(count) {
            $("#showAllConsentButton").prop("hidden", consentUsername === "");
            $("#consentUsernameHint").text(consentUsername === ""
                ? "Every consent decision is shown; enter a username to see only the decisions of that username."
                : `${count} consent decision${count === 1 ? "" : "s"} for ${consentUsername}. Export still includes every decision.`);
        }

        function fetchConsentDecisions() {
            const lookup = ++consentLookup;
            const url = consentUsername === ""
                ? CasActuatorEndpoints.attributeConsent()
                : `${CasActuatorEndpoints.attributeConsent()}/${encodeURIComponent(consentUsername)}`;
            return $.get(url, response => {
                if (lookup !== consentLookup) {
                    return;
                }
                consentTable.clear();
                for (const source of response) {
                    consentTable.row.add({
                        0: `${palantirCode(source.decision.id)}`,
                        1: PalantirEntityLinks.user(source.decision.principal, palantirCode(source.decision.principal)),
                        2: PalantirEntityLinks.service(source.decision.service, palantirCode(source.decision.service)),
                        3: `<code></code>`,
                        4: `${palantirCode(source.decision.createdDate)}`,
                        5: `${palantirCode(source.decision.options)}`,
                        6: palantirCode(`${source.decision.reminder} ${source.decision.reminderTimeUnit}`),
                        decision: source.decision,
                        attributes: source.attributes
                    });
                }
                consentTable.draw();
                showConsentUsername(response.length);
            }).fail((xhr, status, error) => {
                if (lookup !== consentLookup) {
                    return;
                }
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            });
        }

        const readConsentDecisions = PalantirReadStatus.track(`#attribute-tab-${Tabs.CONSENT.index}`, "the consent decisions",
            fetchConsentDecisions);

        $("#fmConsentUsername").off("submit").on("submit", event => {
            event.preventDefault();
            consentUsername = String($("#consentUsername").val() ?? "").trim();
            readConsentDecisions();
        });
        $("#showAllConsentButton").off("click").on("click", () => {
            $("#consentUsername").val("").trigger("input");
            consentUsername = "";
            readConsentDecisions();
            $("#consentUsername").trigger("focus");
        });

        $("#importConsentButton").off("click").on("click", () => $("#importConsentFile").val("").trigger("click"));
        $("#importConsentFile").off("change").on("change", async event => {
            const file = event.target.files?.[0];
            if (file) {
                await importConsentDecisions(file);
                readConsentDecisions();
            }
        });

        $("button[name=exportAllConsent]").off().on("click", () => {
            if (CasActuatorEndpoints.attributeConsent()) {
                fetch(`${CasActuatorEndpoints.attributeConsent()}/export`, {
                    credentials: "include"
                })
                    .then(async response => {
                        if (!response.ok) {
                            PalantirDialogs.error("Consent Decisions Could Not Be Exported",
                                `CAS answered ${response.status}${response.statusText ? ` ${response.statusText}` : ""}.`);
                            return;
                        }
                        const filename = response.headers.get("filename") || "consent.zip";
                        const blob = await response.blob();
                        const link = document.createElement("a");
                        link.href = window.URL.createObjectURL(blob);
                        link.download = filename;
                        document.body.appendChild(link);
                        link.click();
                        document.body.removeChild(link);
                        window.URL.revokeObjectURL(link.href);
                    })
                    .catch(error => {
                        console.debug("The consent decisions could not be exported", error);
                        PalantirDialogs.error("Consent Decisions Could Not Be Exported", error);
                    });
            }
        });
    }
}

/**
 * Import consent decisions after the operator confirms: one decision as a JSON document, or a zip of them as Export
 * writes it. A decision with the id of one CAS holds replaces it.
 *
 * @param file the chosen file
 * @returns {Promise<void>} resolved once the decisions are imported, or the operator declined
 */
async function importConsentDecisions(file) {
    const archive = /\.zip$/i.test(file.name) || /zip/i.test(file.type);
    const answer = await PalantirDialogs.confirm({
        title: `Import ${file.name}?`,
        text: archive
            ? "Every consent decision in the archive is stored, replacing a decision with the same id."
            : "The consent decision is stored, replacing a decision with the same id.",
        confirmButtonText: "Import",
        denyButtonText: "Cancel"
    });
    if (!answer.isConfirmed) {
        return;
    }
    PalantirDialogs.wait("Importing Consent Decisions", `CAS is storing the decisions of ${file.name}…`);
    try {
        const response = await $.ajax({
            url: `${CasActuatorEndpoints.attributeConsent()}/import`,
            type: "POST",
            contentType: archive ? "application/zip" : "application/json",
            data: file,
            processData: false,
            dataType: "text"
        });
        const counts = archive ? JSON.parse(response || "{}") : {imported: 1, skipped: 0};
        const imported = Number(counts.imported ?? 0);
        const skipped = Number(counts.skipped ?? 0);
        const decisions = count => `${count} consent decision${count === 1 ? "" : "s"}`;
        if (skipped > 0) {
            await Swal.fire({icon: "warning", titleText: "Partly Imported",
                text: `${decisions(imported)} imported; CAS could not read or store ${decisions(skipped)}.`});
        } else {
            await PalantirDialogs.done("Imported", `${decisions(imported)} imported.`);
        }
    } catch (xhr) {
        Swal.close();
        if (xhr?.statusText === PALANTIR_READ_ONLY) {
            return;
        }
        const reasons = {
            400: `CAS could not read ${file.name} as a consent decision.`,
            413: `${file.name} is too large to import.`,
            422: `CAS could not read or store any consent decision of ${file.name}.`
        };
        await PalantirDialogs.error("Nothing Imported", reasons[xhr?.status]
            ?? `CAS could not import ${file.name}${xhr?.status ? ` (it answered ${xhr.status})` : ""}.`);
    }
}
