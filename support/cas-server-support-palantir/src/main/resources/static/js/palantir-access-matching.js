/**
 * Which application CAS uses for an address, on the Access page: every application whose pattern matches it, in the
 * order CAS evaluates them, read from <code>registeredServices/matches</code> so CAS itself does the matching, with its
 * protocol lookups, matching strategies and regular expressions. The address is sent as a service URL, or also as the
 * entity id of a SAML2 service provider; parameters in the address, such as an OAuth <code>client_id</code>, reach CAS
 * as they do at sign-in. Large ids stay exact through Palantir's JSON converter. Each match says whether CAS uses it, evaluates another one first, or passes it over for this
 * request, and opens the application's page.
 */
class PalantirApplicationMatcher {
    static RESULTS = Object.freeze({
        SELECTED: {
            label: "Used by CAS", tone: "is-selected", icon: "mdi-check-circle-outline",
            note: "CAS uses this application for the address."
        },
        SHADOWED: {
            label: "Shadowed", tone: "is-shadowed", icon: "mdi-layers-outline",
            note: "Matches too, but CAS uses an application it evaluates first."
        },
        PASSED_OVER: {
            label: "Not Used Here", tone: "is-passed", icon: "mdi-debug-step-over",
            note: "CAS evaluates it first, but does not use it for this request, as it does with a client it finds by its client id.",
            unused: "Matches, but CAS does not use it for this request."
        }
    });

    static STRATEGIES = Object.freeze({
        PartialRegexRegisteredServiceMatchingStrategy: "Partial Regex",
        LiteralRegisteredServiceMatchingStrategy: "Literal",
        StartsWithRegisteredServiceMatchingStrategy: "Starts With"
    });

    static shown = null;

    static sentAs = "service";

    static sequence = 0;

    /**
     * Offer the tab when the applications endpoint is there, and wire the form and the links to each application.
     */
    static initialize() {
        if (!CasActuatorEndpoints.registeredServices()) {
            hideElements($("#applicationMatching").parent());
            hideElements($("#applicationmatching-tab"));
            return;
        }
        showElements($("#applicationMatching").parent());
        $("#fmApplicationMatching").off("submit").on("submit", event => {
            event.preventDefault();
            const service = String($("#applicationMatchingService").val() ?? "").trim();
            if (service === "") {
                $("#applicationMatchingService").trigger("focus");
                return;
            }
            PalantirApplicationMatcher.find(service);
        });
        $("#applicationMatchingAs").off("click").on("click", "button[data-matching-as]", event => {
            PalantirApplicationMatcher.sentAs = event.currentTarget.dataset.matchingAs;
            $("#applicationMatchingAs button[data-matching-as]").each((index, button) =>
                $(button).attr("aria-pressed", String(button.dataset.matchingAs === PalantirApplicationMatcher.sentAs)));
        });
        $("#applicationMatchingResults").off("click").on("click", "[data-matching-open]", event =>
            openTopApplication(event.currentTarget.dataset.matchingOpen));
    }

    /**
     * Ask CAS which applications match an address, showing the lookup on the panel, and draw the answer once the
     * applications page's scripts, which tell whether an application is disabled, are loaded. An answer overtaken by a
     * newer lookup meanwhile is dropped.
     *
     * @param service the address an application sends to CAS
     * @returns {Promise<boolean>} true once CAS answered
     */
    static async find(service) {
        const {answered, value} = await PalantirBusy.during({
            region: "#applicationMatchingResults",
            after: "#fmApplicationMatching",
            button: "#applicationMatchingButton",
            label: `Finding the applications that match ${service}`,
            failure: "The matching applications could not be found",
            showing: () => PalantirApplicationMatcher.shown === null ? null : `the matches for ${PalantirApplicationMatcher.shown}`,
            request: () => $.ajax({
                url: `${CasActuatorEndpoints.registeredServices()}/matches`,
                data: PalantirApplicationMatcher.sentAs === "entityId" ? {service, entityId: service} : {service},
                dataType: "json",
                headers: {"Accept": "application/json"}
            })
        });
        if (!answered) {
            return false;
        }
        const sequence = ++PalantirApplicationMatcher.sequence;
        await PalantirScripts.ready("applications");
        if (sequence !== PalantirApplicationMatcher.sequence) {
            return false;
        }
        PalantirApplicationMatcher.shown = service;
        PalantirApplicationMatcher.render(value ?? {});
        return true;
    }

    /**
     * What the answer comes to, in one line: the application CAS uses, and how it found it when no pattern listed here
     * brought it there.
     *
     * @param answer what CAS answered
     * @returns {string} the summary
     */
    static summary(answer) {
        const matches = Array.isArray(answer.matches) ? answer.matches : [];
        const selected = answer.selected ?? null;
        if (selected !== null && matches.some(match => match.result === "SELECTED")) {
            return `CAS uses ${selected.name} for this address.`;
        }
        if (selected !== null && selected.internal) {
            return `CAS uses ${selected.name}, one of its own applications, for this address.`;
        }
        if (selected !== null) {
            return `CAS uses ${selected.name}, which it finds for this request by other means, such as its client id.`;
        }
        return matches.length > 0
            ? "CAS uses none of these applications for this request."
            : "No application matches this address.";
    }

    /**
     * Draw the summary and one row per matching application, in evaluation order.
     *
     * @param answer what CAS answered
     */
    static render(answer) {
        const matches = Array.isArray(answer.matches) ? answer.matches : [];
        const selected = answer.selected ?? null;
        const listed = matches.some(match => match.result === "SELECTED");
        const rows = matches.map((match, index) => PalantirApplicationMatcher.row(match, index + 1, listed));
        const extra = selected !== null && !matches.some(match => match.result === "SELECTED")
            ? [PalantirApplicationMatcher.row({...selected, result: "SELECTED"}, null, true)]
            : [];
        $("#applicationMatchingResults").empty().append(
            $("<div>", {class: "palantir-access__card palantir-matching__answer"}).append(
                $("<p>", {class: "palantir-matching__summary"}).append(
                    $("<strong>", {text: `${matches.length} ${matches.length === 1 ? "match" : "matches"}`}),
                    document.createTextNode(` for ${answer.service ?? PalantirApplicationMatcher.shown ?? ""}. `),
                    document.createTextNode(PalantirApplicationMatcher.summary(answer))),
                rows.length + extra.length > 0
                    ? $("<ol>", {class: "palantir-matching__list"}).append(extra, rows)
                    : null));
    }

    /**
     * One matching application: its place in the evaluation, its name and protocol, its order, pattern and matching
     * strategy, whether it is disabled, and what CAS does with it.
     *
     * @param match the match
     * @param place its place among the matches, or null when CAS found it without its pattern
     * @param used whether CAS uses one of the matches for the address
     * @returns {jQuery} the row
     */
    static row(match, place, used) {
        const result = PalantirApplicationMatcher.RESULTS[match.result] ?? PalantirApplicationMatcher.RESULTS.PASSED_OVER;
        const protocol = applicationProtocolOf(match.type);
        const strategy = PalantirApplicationMatcher.STRATEGIES[match.matchingStrategy] ?? null;
        const definition = registeredServicesById.get(String(match.id));
        const disabled = definition !== undefined && typeof PalantirApplicationAccess === "function"
            && PalantirApplicationAccess.isDisabled(definition.accessStrategy);
        return $("<li>", {class: `palantir-matching__row ${result.tone}`}).append(
            $("<span>", {class: "palantir-matching__place", text: place === null ? "–" : `#${place}`}),
            $("<span>", {class: `palantir-protocol-badge is-${protocol.key}`, title: protocol.label, text: protocol.short}),
            $("<div>", {class: "palantir-matching__what"}).append(
                match.internal
                    ? $("<strong>", {class: "palantir-matching__name", text: match.name ?? String(match.id)})
                    : $("<button>", {type: "button", class: "palantir-link-button palantir-matching__name", "data-matching-open": String(match.id),
                        text: match.name ?? String(match.id)}),
                $("<span>", {class: "palantir-matching__facts"}).append(
                    $("<span>", {text: protocol.label}),
                    $("<span>", {text: `Order ${match.evaluationOrder ?? 0}`}),
                    strategy ? $("<span>", {text: strategy}) : null,
                    disabled ? $("<span>", {class: "is-off", text: "Disabled"}) : null),
                $("<code>", {class: "palantir-matching__pattern", text: match.serviceId ?? ""}),
                $("<span>", {class: "palantir-matching__note", text: place !== null
                    ? (used ? result.note : result.unused ?? result.note)
                    : match.internal
                        ? "One of CAS's own applications, which handles its protocol requests."
                        : "CAS found it for this request by other means, such as its client id."})),
            $("<span>", {class: `palantir-matching__result ${result.tone}`}).append(
                $("<i>", {class: `mdi ${result.icon}`, "aria-hidden": "true"}), result.label));
    }
}
