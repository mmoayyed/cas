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

    static user = null;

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
        PalantirDeferredIssuance.table = palantirDataTable($("#deferredIssuanceTable"), {
            order: [[6, "desc"]],
            columnDefs: [
                {targets: 6, render: (data, type, row) => type === "sort" || type === "type" ? row.createdAt : data}
            ]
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
        $("#deferredIssuanceHint").off("click").on("click", "[data-deferred-show-all]", () => PalantirDeferredIssuance.showAll());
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
        PalantirDeferredIssuance.hint(rows);
    }

    /**
     * Say how many of the requests shown wait for a decision; when the table shows one user's requests only, say whose,
     * with a button that shows every request again.
     *
     * @param rows the rows of every request
     */
    static hint(rows) {
        const user = PalantirDeferredIssuance.user;
        const shown = user === null ? rows : rows.filter(row => String(row.principal ?? "").toLowerCase() === user.toLowerCase());
        const pending = shown.filter(row => row.status === "PENDING").length;
        const whose = user === null ? "" : ` of ${user}`;
        const hint = $("#deferredIssuanceHint").text(shown.length === 0
            ? `No credential requests${whose} are waiting for a decision.`
            : `${pending} of ${shown.length} credential request${shown.length === 1 ? "" : "s"}${whose} waiting for a decision. `
                + "Wallets collect approved credentials the next time they ask.");
        if (user !== null) {
            hint.append(" ", $("<button type=\"button\" class=\"palantir-button\" data-deferred-show-all></button>")
                .text("Show All Requests"));
        }
    }

    /**
     * Show every request again after the table was narrowed to one user's.
     *
     * @returns {Promise<void>} resolved once the requests are read
     */
    static showAll() {
        PalantirDeferredIssuance.user = null;
        PalantirDeferredIssuance.table?.column(1).search("").draw(false);
        return PalantirDeferredIssuance.read();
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
            6: Number.isFinite(created) && created > 0 ? palantirTimeMarkup(created) : "",
            createdAt: Number.isFinite(created) ? created : 0,
            transactionId: transaction.transactionId,
            principal: transaction.principal,
            name,
            status: transaction.status
        };
    }

    /**
     * Open Deferred Issuance on the Authentication page with the table narrowed to one user's requests, matched exactly
     * on the user column, as the Users page does for a user it shows; the hint says whose requests are shown.
     *
     * @param username the user
     * @returns {Promise<void>} resolved once the requests are read
     */
    static async openFor(username) {
        PalantirPages.open(Tabs.AUTHENTICATION);
        await initializeDashboardTab(Tabs.AUTHENTICATION);
        PalantirDeferredIssuance.user = username;
        PalantirDeferredIssuance.table?.search("").column(1).search(`^${$.fn.dataTable.util.escapeRegex(username)}$`, true, false).draw(false);
        const tabs = $("#authentication-tabs");
        if (tabs.data("ui-tabs")) {
            tabs.tabs("option", "active", tabs.find("> ul > li").index($("#credentialstatus").parent()));
        }
        const inner = $("#credentials-tabs");
        if (inner.data("ui-tabs")) {
            inner.tabs("option", "active", inner.find("> ul > li").index($("#credentialdeferred").parent()));
        }
        return PalantirDeferredIssuance.read();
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
