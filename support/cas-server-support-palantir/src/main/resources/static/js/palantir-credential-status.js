/**
 * The verifiable credentials issued to a user that carry an entry in a Token Status List, on the Authentication page:
 * look up a user, see each credential with its status, and suspend, revoke or reinstate it through the
 * <code>oidcVcStatus</code> endpoint. Credentials are named as the issuer metadata names their configuration, and the
 * client that obtained one is named as the applications name it, when it is one of them.
 */
class PalantirCredentialStatus {
    static STATUSES = Object.freeze({
        VALID: {label: "Valid", icon: "mdi-check-circle-outline", tone: "is-valid"},
        SUSPENDED: {label: "Suspended", icon: "mdi-pause-circle-outline", tone: "is-suspended"},
        INVALID: {label: "Revoked", icon: "mdi-close-circle-outline", tone: "is-revoked"}
    });

    static ACTIONS = Object.freeze({
        VALID: ["SUSPENDED", "INVALID"],
        SUSPENDED: ["VALID", "INVALID"],
        INVALID: ["VALID"]
    });

    static VERBS = Object.freeze({
        VALID: {label: "Reinstate", icon: "mdi-restore", done: "reinstated", title: "Reinstated"},
        SUSPENDED: {label: "Suspend", icon: "mdi-pause", done: "suspended", title: "Suspended"},
        INVALID: {label: "Revoke", icon: "mdi-cancel", done: "revoked", title: "Revoked"}
    });

    static username = null;

    static entries = [];

    static filter = "ALL";

    static metadata = null;

    /**
     * Offer the tab when the endpoint is enabled, and wire the lookup, the filter, the actions and the copy buttons.
     */
    static initialize() {
        if (CasActuatorEndpoints.oidcVc()) {
            showElements($("#credentialstatus").parent());
        } else {
            hideElements($("#credentialstatus").parent());
            hideElements($("#credentialstatus-tab"));
        }
        if (!CasActuatorEndpoints.oidcVcStatus()) {
            hideElements($("#credentialissued").parent());
            hideElements($("#credentialissued-tab"));
            return;
        }
        showElements($("#credentialissued").parent());
        $("#credentialStatusLookupButton").off("click").on("click", () => {
            const username = String($("#credentialStatusUsername").val() ?? "").trim();
            if (username === "") {
                $("#credentialStatusUsername").trigger("focus");
                return;
            }
            PalantirCredentialStatus.lookUp(username);
        });
        $("#credentialStatusFilter").off("click").on("click", "[data-credential-filter]", event => {
            PalantirCredentialStatus.filter = event.currentTarget.dataset.credentialFilter;
            PalantirCredentialStatus.render();
            $(`#credentialStatusFilter [data-credential-filter="${PalantirCredentialStatus.filter}"]`).trigger("focus");
        });
        $("#credentialStatusList").off("click")
            .on("click", "[data-credential-status]", event => PalantirCredentialStatus.change(event.currentTarget))
            .on("click", "[data-credential-copy]", async event => {
                try {
                    await navigator.clipboard.writeText(event.currentTarget.dataset.credentialCopy);
                    notyf.success("Copied.");
                } catch (error) {
                    console.debug("The value could not be copied", error);
                    notyf.error("This browser did not allow copying.");
                }
            });
    }

    /**
     * Read the credentials of a user, showing the lookup in the panel, and draw them.
     *
     * @param username the user
     * @returns {Promise<boolean>} true once they were read
     */
    static async lookUp(username) {
        const [{answered, value}] = await Promise.all([
            PalantirBusy.during({
                region: "#credentialStatusResults",
                after: "#fmCredentialStatus",
                button: "#credentialStatusLookupButton",
                label: `Looking up the credentials of ${username}`,
                failure: `The credentials of ${username} could not be read`,
                showing: () => PalantirCredentialStatus.username === null ? null : `the credentials of ${PalantirCredentialStatus.username}`,
                request: () => $.ajax({
                    url: `${CasActuatorEndpoints.oidcVcStatus()}/${encodeURIComponent(username)}`,
                    dataType: "json",
                    headers: {"Accept": "application/json"}
                })
            }),
            PalantirCredentialStatus.loadMetadata()
        ]);
        if (!answered) {
            return false;
        }
        if (PalantirCredentialStatus.username !== username) {
            PalantirCredentialStatus.filter = "ALL";
        }
        PalantirCredentialStatus.username = username;
        PalantirCredentialStatus.entries = (Array.isArray(value) ? value : [])
            .toSorted((first, second) => PalantirCredentialStatus.order(first) - PalantirCredentialStatus.order(second)
                || Number(second.expiresAt ?? 0) - Number(first.expiresAt ?? 0));
        PalantirCredentialStatus.render();
        return true;
    }

    static order(entry) {
        return Object.keys(PalantirCredentialStatus.STATUSES).indexOf(entry.status);
    }

    /**
     * Read the issuer metadata once, for the names of the credential configurations; without it, credentials are named
     * by their configuration id.
     *
     * @returns {Promise<void>} resolved once read, or once it could not be
     */
    static async loadMetadata() {
        if (PalantirCredentialStatus.metadata !== null) {
            return;
        }
        try {
            PalantirCredentialStatus.metadata = await $.ajax({
                url: `${PalantirDashboardConfiguration.casServerPrefix()}/oidc/.well-known/openid-credential-issuer`,
                dataType: "json",
                headers: {"Accept": "application/json"}
            }) ?? {};
        } catch (error) {
            console.debug("The credential issuer metadata could not be read", error);
            PalantirCredentialStatus.metadata = {};
        }
    }

    /**
     * How a credential is named and what it is: the display name of its configuration, when the issuer metadata has
     * one, and its format.
     *
     * @param entry the credential
     * @returns {{name: string, kind: string}} its name, and its format and configuration id
     */
    static describe(entry) {
        const configuration = PalantirCredentialStatus.metadata?.credential_configurations_supported?.[entry.credentialConfigurationId] ?? {};
        const display = (configuration.credential_metadata?.display ?? configuration.display ?? [])
            .find(item => item?.name) ?? null;
        const formats = {"dc+sd-jwt": "SD-JWT VC", "vc+sd-jwt": "SD-JWT VC", "jwt_vc_json": "JWT VC", "mso_mdoc": "mdoc", "ldp_vc": "Data Integrity VC"};
        const format = formats[configuration.format] ?? configuration.format ?? null;
        return {
            name: display?.name ?? entry.credentialConfigurationId ?? "Credential",
            kind: [format, display ? entry.credentialConfigurationId : null].filter(Boolean).join(" · ")
        };
    }

    /**
     * The application that obtained a credential, by its client id.
     *
     * @param clientId the client id
     * @returns {string} the application's name, or the client id
     */
    static client(clientId) {
        const service = [...registeredServicesById.values()]
            .find(entry => entry?.clientId && String(entry.clientId).toLowerCase() === String(clientId ?? "").toLowerCase());
        return service?.name ?? clientId ?? "an unknown client";
    }

    /**
     * When a credential expires, as a date and how far away it is.
     *
     * @param expiresAt the expiration, in epoch seconds
     * @returns {{text: string, expired: boolean, iso: string}} the text, whether it has expired, and the date
     */
    static expiry(expiresAt) {
        const seconds = Number(expiresAt);
        if (!Number.isFinite(seconds) || seconds <= 0) {
            return {text: "No expiration recorded", expired: false, iso: ""};
        }
        const date = new Date(seconds * 1000);
        const days = Math.round((date.getTime() - Date.now()) / 86400000);
        const relative = new Intl.RelativeTimeFormat(undefined, {numeric: "auto"});
        const when = Math.abs(days) < 1
            ? relative.format(Math.round((date.getTime() - Date.now()) / 3600000), "hour")
            : relative.format(days, "day");
        const on = date.toLocaleDateString(undefined, {dateStyle: "medium"});
        const expired = date.getTime() <= Date.now();
        return {text: expired ? `Expired ${on}` : `Expires ${when} · ${on}`, expired, iso: date.toISOString()};
    }

    /**
     * Draw the summary, the filter and one card for each credential the filter shows; a filter that no longer matches
     * any credential, such as Suspended once the last suspended one is reinstated, goes back to all of them.
     */
    static render() {
        const entries = PalantirCredentialStatus.entries;
        const username = PalantirCredentialStatus.username;
        const counts = Object.fromEntries(Object.keys(PalantirCredentialStatus.STATUSES)
            .map(status => [status, entries.filter(entry => entry.status === status).length]));
        if (PalantirCredentialStatus.filter !== "ALL" && !counts[PalantirCredentialStatus.filter]) {
            PalantirCredentialStatus.filter = "ALL";
        }
        $("#credentialStatusResults").prop("hidden", false);
        $("#credentialStatusSummary").empty().append(
            $("<strong>", {text: `${entries.length} ${entries.length === 1 ? "credential" : "credentials"}`}),
            document.createTextNode(` issued to ${username}`));
        const chips = [["ALL", "All", entries.length],
            ...Object.entries(PalantirCredentialStatus.STATUSES).map(([status, details]) => [status, details.label, counts[status]])];
        $("#credentialStatusFilter").prop("hidden", entries.length === 0).empty().append(chips.map(([status, label, count]) =>
            $("<button>", {
                type: "button",
                class: `palantir-credentials__chip ${PalantirCredentialStatus.STATUSES[status]?.tone ?? ""}`,
                "data-credential-filter": status,
                "aria-pressed": String(PalantirCredentialStatus.filter === status),
                disabled: count === 0 && status !== "ALL"
            }).append($("<span>", {text: label}), $("<span>", {class: "palantir-credentials__chip-count", text: count}))));
        const shown = entries.filter(entry => PalantirCredentialStatus.filter === "ALL" || entry.status === PalantirCredentialStatus.filter);
        $("#credentialStatusList").empty().append(shown.map(entry => PalantirCredentialStatus.card(entry)));
        $("#credentialStatusEmpty").prop("hidden", entries.length > 0)
            .text(`No credentials with a status are recorded for ${username}. A credential is listed from its issuance until it expires.`);
        applyPalantirEndpointAccess($("#credentialStatusList")[0]);
    }

    /**
     * One credential: its name and status, the application it was issued through and when it expires, the status
     * changes it can take, and its identifiers under Details.
     *
     * @param entry the credential
     * @returns {jQuery} the card
     */
    static card(entry) {
        const status = PalantirCredentialStatus.STATUSES[entry.status]
            ?? {label: String(entry.status ?? "Unknown"), icon: "mdi-help-circle-outline", tone: ""};
        const {name, kind} = PalantirCredentialStatus.describe(entry);
        const expiry = PalantirCredentialStatus.expiry(entry.expiresAt);
        const key = `${entry.statusListId}/${entry.index}`;
        const copyable = (label, what, text) => $("<div>", {class: "palantir-credentials__fact"}).append(
            $("<dt>", {text: label}),
            $("<dd>").append($("<code>", {text}), $("<button>", {
                type: "button", class: "palantir-credentials__copy", title: `Copy the ${what}`,
                "aria-label": `Copy the ${what}`, "data-credential-copy": text
            }).append($("<i>", {class: "mdi mdi-content-copy", "aria-hidden": "true"}))));
        const actions = (PalantirCredentialStatus.ACTIONS[entry.status] ?? []).map(target => {
            const verb = PalantirCredentialStatus.VERBS[target];
            return $("<button>", {
                type: "button",
                class: `palantir-button${target === "INVALID" ? " is-danger" : ""}`,
                "data-credential-status": target,
                "data-credential-key": key,
                "data-palantir-write": "oidcVcStatus"
            }).append($("<i>", {class: `mdi ${verb.icon}`, "aria-hidden": "true"}), verb.label);
        });
        return $("<li>", {class: `palantir-credentials__card ${status.tone}${expiry.expired ? " is-expired" : ""}`, "data-credential-key": key}).append(
            $("<div>", {class: "palantir-credentials__head"}).append(
                $("<span>", {class: "palantir-credentials__badge", "aria-hidden": "true"})
                    .append($("<i>", {class: "mdi mdi-card-account-details-outline"})),
                $("<div>", {class: "palantir-credentials__title"}).append(
                    $("<h3>", {text: name}),
                    kind ? $("<span>", {class: "palantir-credentials__kind", text: kind}) : null),
                $("<span>", {class: `palantir-credentials__status ${status.tone}`}).append(
                    $("<i>", {class: `mdi ${status.icon}`, "aria-hidden": "true"}), status.label)),
            $("<ul>", {class: "palantir-credentials__meta"}).append(
                $("<li>").append($("<i>", {class: "mdi mdi-application-outline", "aria-hidden": "true"}),
                    document.createTextNode("Issued through "), $("<strong>", {text: PalantirCredentialStatus.client(entry.clientId)})),
                $("<li>", {class: expiry.expired ? "is-expired" : null}).append(
                    $("<i>", {class: "mdi mdi-calendar-clock-outline", "aria-hidden": "true"}),
                    $("<time>", {datetime: expiry.iso, text: expiry.text}))),
            $("<div>", {class: "palantir-credentials__foot"}).append(
                $("<details>", {class: "palantir-credentials__details"}).append(
                    $("<summary>").append($("<i>", {class: "mdi mdi-chevron-right", "aria-hidden": "true"}), "Details"),
                    $("<dl>").append(
                        copyable("Credential ID", "credential ID", String(entry.credentialId ?? "")),
                        copyable("Client ID", "client ID", String(entry.clientId ?? "")),
                        $("<div>", {class: "palantir-credentials__fact"}).append(
                            $("<dt>", {text: "Status List Entry"}),
                            $("<dd>", {text: `List ${entry.statusListId}, index ${entry.index}`})),
                        copyable("Status List", "status list address", String(entry.uri ?? "")))),
                $("<div>", {class: "palantir-credentials__actions", role: "group", "aria-label": `Change the status of ${name}`})
                    .append(actions)));
    }

    /**
     * Change the status of a credential, asking first when it revokes one or brings back a revoked one, and draw the
     * credential as CAS answers.
     *
     * @param button the button that asks for the change
     * @returns {Promise<boolean>} true once changed
     */
    static async change(button) {
        const target = button.dataset.credentialStatus;
        const key = button.dataset.credentialKey;
        const entry = PalantirCredentialStatus.entries.find(item => `${item.statusListId}/${item.index}` === key);
        if (!entry || !PalantirCredentialStatus.VERBS[target]) {
            return false;
        }
        const {name} = PalantirCredentialStatus.describe(entry);
        const verb = PalantirCredentialStatus.VERBS[target];
        if (target === "INVALID" || entry.status === "INVALID") {
            const answer = await PalantirDialogs.confirm({
                icon: "warning",
                title: target === "INVALID" ? `Revoke ${name}?` : `Reinstate ${name}?`,
                text: target === "INVALID"
                    ? "Wallets and verifiers will treat it as revoked once they read the status list again. Suspend it instead if this may be temporary."
                    : "It was revoked. Reinstating it makes it valid again for every wallet and verifier that reads the status list.",
                confirmButtonText: verb.label,
                denyButtonText: "Cancel"
            });
            if (!answer.isConfirmed) {
                return false;
            }
        }
        const buttons = $(button).closest(".palantir-credentials__actions").find("button").prop("disabled", true);
        try {
            const updated = await $.ajax({
                url: `${CasActuatorEndpoints.oidcVcStatus()}/${encodeURIComponent(entry.statusListId)}/${encodeURIComponent(entry.index)}`,
                method: "POST",
                contentType: "application/json",
                dataType: "json",
                data: JSON.stringify({status: target})
            });
            PalantirCredentialStatus.entries = PalantirCredentialStatus.entries
                .map(item => item === entry ? {...entry, ...updated} : item);
            PalantirCredentialStatus.render();
            const card = $(`#credentialStatusList [data-credential-key="${CSS.escape(key)}"]`);
            (card.length > 0 ? card.find(".palantir-credentials__actions button").first() : $("#credentialStatusSummary").attr("tabindex", "-1"))
                .trigger("focus");
            notyf.success(`${name} is ${verb.done}.`);
            return true;
        } catch (xhr) {
            buttons.prop("disabled", false);
            if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                PalantirDialogs.error(`${name} Could Not Be ${verb.title}`,
                    xhr?.status === 404 ? "CAS no longer has this credential; it may have expired." : xhr);
            }
            return false;
        }
    }

    /**
     * Open the tab and look up a user, as the Users page does.
     *
     * @param username the user
     * @returns {Promise<boolean>} true once the credentials were read
     */
    static async openFor(username) {
        PalantirPages.open(Tabs.AUTHENTICATION);
        await initializeDashboardTab(Tabs.AUTHENTICATION);
        const tabs = $("#authentication-tabs");
        if (tabs.data("ui-tabs")) {
            tabs.tabs("option", "active", tabs.find("> ul > li").index($("#credentialstatus").parent()));
        }
        const inner = $("#credentials-tabs");
        if (inner.data("ui-tabs")) {
            inner.tabs("option", "active", inner.find("> ul > li").index($("#credentialissued").parent()));
        }
        $("#credentialStatusUsername").val(username).trigger("input");
        return PalantirCredentialStatus.lookUp(username);
    }
}
