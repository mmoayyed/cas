/**
 * The Deferred Issuance tab under Verifiable Credentials on the Authentication page: the verifiable credential requests CAS holds for a decision, as
 * the <code>oidcVcDeferred</code> endpoint lists them, with their user, application, credential and status. A pending
 * request is approved or denied from its row menu; the wallet collects approved credentials, or is told they will not be
 * issued, the next time it asks.
 */
class PalantirDeferredIssuance {
    static STATUSES = Object.freeze({
        PENDING: {label: "Pending", tone: "warning"},
        APPROVED: {label: "Approved", tone: "success"},
        DENIED: {label: "Denied", tone: "failure"}
    });

    static DECISIONS = Object.freeze({
        APPROVED: {label: "Approve", done: "approved", title: "Approved"},
        DENIED: {label: "Deny", done: "denied", title: "Denied"}
    });

    static table = null;

    static read = () => null;

    /**
     * Offer the tab when the endpoint is enabled, and set up the table, its row menu and the refresh button.
     */
    static initialize() {
        if (!CasActuatorEndpoints.oidcVcDeferred()) {
            hideElements($("#credentialdeferred").parent());
            hideElements($("#credentialdeferred-tab"));
            return;
        }
        showElements($("#credentialdeferred").parent());
        if (PalantirDeferredIssuance.table !== null) {
            return;
        }
        PalantirDeferredIssuance.table = $("#deferredIssuanceTable").DataTable({
            pageLength: 10,
            autoWidth: false,
            order: [[6, "desc"]],
            columnDefs: [
                {targets: 6, render: (data, type, row) => type === "sort" || type === "type" ? row.createdAt : data}
            ],
            drawCallback: () => decoratePalantirTableRows("#deferredIssuanceTable")
        });
        initializeDataTableContextMenu({
            table: PalantirDeferredIssuance.table,
            selector: "#deferredIssuanceTable tbody tr",
            items: context => ({
                approve: {
                    name: "Approve",
                    write: "oidcVcDeferred",
                    icon: contextMenuIcon("mdi-check-circle-outline"),
                    visible: context.rowData.status !== "APPROVED"
                },
                deny: {
                    name: "Deny",
                    write: "oidcVcDeferred",
                    icon: contextMenuIcon("mdi-close-circle-outline"),
                    visible: context.rowData.status !== "DENIED"
                },
                copy: {name: "Copy Transaction ID", icon: contextMenuIcon("mdi-content-copy")}
            }),
            callback: (key, context) => {
                if (key === "approve") {
                    PalantirDeferredIssuance.decide(context, "APPROVED");
                } else if (key === "deny") {
                    PalantirDeferredIssuance.decide(context, "DENIED");
                } else if (key === "copy") {
                    copyToClipboard(context.rowData.transactionId);
                }
            }
        });
        PalantirDeferredIssuance.read = PalantirPolling.every("deferred credential requests", PalantirDeferredIssuance.fetch,
            {tab: Tabs.AUTHENTICATION, panel: "#credentialdeferred-tab", status: "#credentialdeferred-tab"});
        $("#refreshDeferredIssuanceButton").off("click").on("click", () => PalantirDeferredIssuance.read());
        $("#authentication-tabs, #credentials-tabs").off("tabsactivate.deferredIssuance").on("tabsactivate.deferredIssuance", () => {
            if ($("#credentialdeferred-tab").is(":visible")) {
                PalantirDeferredIssuance.read();
            }
        });
    }

    /**
     * Read the requests and draw them, naming credentials as the issuer metadata names their configuration.
     *
     * @returns {Promise<void>} resolved once drawn
     */
    static async fetch() {
        const [transactions] = await Promise.all([
            $.ajax({url: CasActuatorEndpoints.oidcVcDeferred(), dataType: "json", headers: {"Accept": "application/json"}})
                .fail(xhr => displayBanner(xhr)),
            PalantirCredentialStatus.loadMetadata()
        ]);
        const rows = (Array.isArray(transactions) ? transactions : []).map(PalantirDeferredIssuance.toRow);
        replacePalantirTableRows(PalantirDeferredIssuance.table, rows);
        const pending = rows.filter(row => row.status === "PENDING").length;
        $("#deferredIssuanceHint").text(rows.length === 0
            ? "No credential requests are waiting for a decision."
            : `${pending} of ${rows.length} credential request${rows.length === 1 ? "" : "s"} waiting for a decision. `
                + "Wallets collect approved credentials the next time they ask.");
    }

    static toRow(transaction) {
        const status = PalantirDeferredIssuance.STATUSES[transaction.status]
            ?? {label: String(transaction.status ?? "Unknown"), tone: "unknown"};
        const {name, kind} = PalantirCredentialStatus.describe(transaction);
        const created = Number(transaction.createdAt) * 1000;
        return {
            0: palantirCode(transaction.transactionId),
            1: PalantirEntityLinks.user(transaction.principal, palantirCode(transaction.principal)),
            2: escapePalantirMarkup(PalantirCredentialStatus.client(transaction.clientId)),
            3: `<span title="${escapePalantirMarkup(kind)}">${escapePalantirMarkup(name)}</span>`,
            4: escapePalantirMarkup(String(transaction.credentials ?? "")),
            5: `<span class="audit-action-tag audit-action-${status.tone}">${escapePalantirMarkup(status.label)}</span>`,
            6: Number.isFinite(created) && created > 0
                ? `<span title="${escapePalantirMarkup(new Date(created).toISOString())}">${escapePalantirMarkup(new Date(created).toLocaleString())}</span>`
                : "",
            createdAt: Number.isFinite(created) ? created : 0,
            transactionId: transaction.transactionId,
            principal: transaction.principal,
            name,
            status: transaction.status
        };
    }

    /**
     * Approve or deny a request; denying asks first, since the wallet is then told the credentials will not be issued.
     *
     * @param context the row of the request
     * @param decision APPROVED or DENIED
     * @returns {Promise<boolean>} true once decided
     */
    static async decide(context, decision) {
        const {transactionId, principal, name} = context.rowData;
        const verb = PalantirDeferredIssuance.DECISIONS[decision];
        if (decision === "DENIED") {
            const answer = await PalantirDialogs.confirm({
                icon: "warning",
                title: `Deny ${name} for ${principal}?`,
                text: "The wallet is told the credential will not be issued the next time it asks.",
                confirmButtonText: verb.label,
                denyButtonText: "Cancel"
            });
            if (!answer.isConfirmed) {
                return false;
            }
        }
        try {
            await $.ajax({
                url: `${CasActuatorEndpoints.oidcVcDeferred()}/${encodeURIComponent(transactionId)}`,
                method: "POST",
                contentType: "application/json",
                dataType: "json",
                data: JSON.stringify({status: decision})
            });
            notyf.success(`${name} for ${principal} is ${verb.done}.`);
            await PalantirDeferredIssuance.read();
            return true;
        } catch (xhr) {
            if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                PalantirDialogs.error(`The Request Could Not Be ${verb.title}`,
                    xhr?.status === 404 ? "CAS no longer has this request; it may have expired or been collected." : xhr);
            }
            return false;
        }
    }
}
