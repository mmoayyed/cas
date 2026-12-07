/**
 * Compare two registered applications from the selection bar: their definitions are read again, keeping large ids
 * exact, then shown field by field, the changed fields only or all of them, or as the JSON difference the change
 * history draws. Useful when one application works and a near copy of it does not.
 */
class PalantirApplicationCompare {
    static FIRST_FIELDS = ["@class", "name", "description", "serviceId", "clientId", "evaluationOrder"];

    static LABELS = Object.freeze({
        "@class": "Type",
        serviceId: "Service Pattern",
        clientId: "Client ID",
        id: "ID",
        singleSignOnParticipationPolicy: "Single Sign-On Participation Policy"
    });

    static SHORT_WORDS = Object.freeze(["A", "An", "The", "And", "Or", "Nor", "But", "For", "On", "In", "To", "Of", "At", "By", "As"]);

    static ACRONYMS = Object.freeze({
        Id: "ID", Url: "URL", Uri: "URI", Mfa: "MFA", Saml: "SAML", Oidc: "OIDC", Sso: "SSO", Jwt: "JWT", Jwks: "JWKS",
        Jws: "JWS", Jwe: "JWE", Dpop: "DPoP", Tls: "TLS", Ciba: "CIBA", Par: "PAR", Acs: "ACS", Pkce: "PKCE", Http: "HTTP",
        Idp: "IdP", Sp: "SP", Wsdl: "WSDL", San: "SAN", Ip: "IP", Dn: "DN", Uma: "UMA", Rp: "RP"
    });

    static pair = null;

    static view = "changed";

    static table = null;

    static sequence = 0;

    /**
     * Build the dialog and its table once.
     *
     * @returns {jQuery} the dialog element
     */
    static dialog() {
        const element = $("#compareApplicationsDialog");
        if (!element.hasClass("ui-dialog-content")) {
            element.removeClass("hide").dialog({
                autoOpen: false,
                modal: true,
                closeOnEscape: true,
                draggable: false,
                resizable: false,
                width: Math.min(1100, window.innerWidth - 48),
                maxHeight: window.innerHeight - 48,
                classes: {"ui-dialog": "ui-corner-all palantir-compare-dialog"},
                buttons: [{text: "Close", click: () => element.dialog("close")}]
            });
            PalantirApplicationCompare.table = $("#compareApplicationsTable").DataTable({
                pageLength: 25,
                order: [],
                columns: [
                    {data: "label", render: palantirTextColumn},
                    {data: "first", render: palantirTextColumn, orderable: false},
                    {data: "second", render: palantirTextColumn, orderable: false}
                ],
                createdRow: (row, data) => $(row).toggleClass("is-changed", data.changed),
                drawCallback: () => {
                    $("#compareApplicationsTable tr").addClass("mdc-data-table__row");
                    $("#compareApplicationsTable td").addClass("mdc-data-table__cell");
                }
            });
            $("#compareApplicationsViews").off("click").on("click", "button[data-compare-view]", event => {
                PalantirApplicationCompare.view = event.currentTarget.dataset.compareView;
                PalantirApplicationCompare.render();
            });
            $("#compareApplicationsDiff").off("click").on("click", "[data-diff-fold]", event =>
                PalantirServiceHistory.unfold(event.currentTarget));
        }
        return element;
    }

    /**
     * Open the dialog, read the two selected applications again and compare them, starting with their changed fields.
     * An answer that arrives after another comparison was started is dropped.
     *
     * @param ids the ids of the two applications
     * @returns {Promise<boolean>} true once compared
     */
    static async open(ids) {
        if (ids.length !== 2) {
            return false;
        }
        const sequence = ++PalantirApplicationCompare.sequence;
        PalantirApplicationCompare.pair = null;
        PalantirApplicationCompare.view = "changed";
        PalantirApplicationCompare.dialog().dialog("open");
        PalantirApplicationCompare.table.clear().draw();
        $("#compareApplicationsDiff").empty();
        $("#compareApplicationsSummary").text("Reading both definitions…");
        try {
            const read = id => $.ajax({
                url: `${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(id)}`,
                dataType: "json",
                headers: {"Accept": "application/json"}
            });
            const pair = await Promise.all(ids.map(read));
            if (sequence !== PalantirApplicationCompare.sequence) {
                return false;
            }
            PalantirApplicationCompare.pair = pair;
            PalantirApplicationCompare.render();
            return true;
        } catch (xhr) {
            if (sequence === PalantirApplicationCompare.sequence) {
                $("#compareApplicationsSummary").text(xhr?.status === 404
                    ? "One of the applications no longer exists."
                    : "The applications could not be read just now.");
            }
            return false;
        }
    }

    /**
     * The label of a field: a known name, or its name split into words in title case, acronyms in capitals and short
     * words in lower case unless they come first or last.
     *
     * @param key the field
     * @returns {string} the label
     */
    static label(key) {
        if (PalantirApplicationCompare.LABELS[key]) {
            return PalantirApplicationCompare.LABELS[key];
        }
        const words = key.replace(/([a-z0-9])([A-Z])/g, "$1 $2").split(" ");
        return words
            .map((word, index) => {
                const capitalized = word.charAt(0).toUpperCase() + word.substring(1);
                const inner = index > 0 && index < words.length - 1;
                return PalantirApplicationCompare.ACRONYMS[capitalized]
                    ?? (inner && PalantirApplicationCompare.SHORT_WORDS.includes(capitalized) ? capitalized.toLowerCase() : capitalized);
            })
            .join(" ");
    }

    /**
     * A field's value as one line: text and numbers as they are, lists as their entries, and policies as their kind
     * with their settings.
     *
     * @param key the field
     * @param value the value
     * @returns {string} the text
     */
    static display(key, value) {
        if (value === undefined || value === null || value === "") {
            return "Not Set";
        }
        if (key === "@class") {
            return applicationProtocolOf(value).label;
        }
        if (typeof value !== "object") {
            return String(value);
        }
        const entries = PalantirApplicationAccess.entries(value);
        if (Array.isArray(value)) {
            return entries.length === 0
                ? "None"
                : entries.map(entry => typeof entry === "object" ? JSON.stringify(entry) : String(entry)).join(", ");
        }
        const {"@class": type, ...settings} = value;
        const kind = type ? String(type).split(".").pop() : null;
        const text = Object.keys(settings).length > 0 ? JSON.stringify(PalantirServiceHistory.sortKeys(settings)) : "";
        const line = [kind, text].filter(Boolean).join(" ");
        return line.length > 240 ? `${line.substring(0, 239)}…` : line;
    }

    /**
     * The fields of both definitions, the main ones first and the rest by name, with whether they differ.
     *
     * @param first the first definition
     * @param second the second definition
     * @returns {Array<{label: string, first: string, second: string, changed: boolean}>} the fields
     */
    static fields(first, second) {
        const keys = [...new Set([...Object.keys(first), ...Object.keys(second)])].filter(key => key !== "id");
        const rank = key => {
            const index = PalantirApplicationCompare.FIRST_FIELDS.indexOf(key);
            return index < 0 ? PalantirApplicationCompare.FIRST_FIELDS.length : index;
        };
        return keys
            .toSorted((left, right) => rank(left) - rank(right) || left.localeCompare(right))
            .map(key => ({
                label: PalantirApplicationCompare.label(key),
                first: PalantirApplicationCompare.display(key, first[key]),
                second: PalantirApplicationCompare.display(key, second[key]),
                changed: PalantirServiceHistory.canonical(first[key] ?? null) !== PalantirServiceHistory.canonical(second[key] ?? null)
            }));
    }

    /**
     * Draw the chosen view: the changed fields, all fields, or the JSON difference.
     */
    static render() {
        const pair = PalantirApplicationCompare.pair;
        if (!pair) {
            return;
        }
        const [first, second] = pair;
        const name = service => service.name ?? `Application ${service.id}`;
        const view = PalantirApplicationCompare.view;
        $("#compareApplicationsViews button[data-compare-view]").each((index, button) =>
            $(button).attr("aria-pressed", String(button.dataset.compareView === view)));
        const fields = PalantirApplicationCompare.fields(first, second);
        const changed = fields.filter(field => field.changed).length;
        $("#compareApplicationsSummary").text(changed === 0
            ? `${name(first)} and ${name(second)} are defined the same way, apart from their ids.`
            : `${changed} of ${fields.length} ${fields.length === 1 ? "field differs" : "fields differ"} between ${name(first)} and ${name(second)}.`);
        $("#compareApplicationsFields").prop("hidden", view === "json");
        $("#compareApplicationsDiff").prop("hidden", view !== "json");
        if (view === "json") {
            const strip = service => Object.fromEntries(Object.entries(service).filter(([key]) => key !== "id"));
            $("#compareApplicationsDiff").html(PalantirServiceHistory.table(name(first), name(second),
                PalantirServiceHistory.compare(PalantirServiceHistory.canonical(strip(first)), PalantirServiceHistory.canonical(strip(second)))));
            return;
        }
        const table = PalantirApplicationCompare.table;
        $(table.column(1).header()).text(name(first));
        $(table.column(2).header()).text(name(second));
        table.clear().rows.add(view === "changed" ? fields.filter(field => field.changed) : fields).draw();
    }
}
