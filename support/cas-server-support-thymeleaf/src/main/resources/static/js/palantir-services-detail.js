/* The detail page of one application: what it is, who may use it, and what happened to it lately. */

/**
 * One application on its own page, where every link to an application lands: its protocol, name and state, its
 * definition, who may use it and how, how many signed in to it lately and its latest versions, with the actions of its
 * card. The list of applications stays behind it, and the breadcrumb, the rail or a link to the page brings it back.
 * What the page shows comes from the applications already read; the sign-ins and the versions are read when it opens.
 */
class PalantirApplicationDetail {
    static serviceId = null;

    static listed = null;

    static sequence = 0;

    static CHANGES = 3;

    static jwtPublicKey = null;

    static jwtRead = 0;

    static ACTIONS = [
        {key: "accessCheck", label: "Check Access", icon: "mdi-shield-account-outline", write: "serviceAccess",
            applies: () => Boolean(CasActuatorEndpoints.serviceAccess())},
        {key: "history", label: "Change History", icon: "mdi-history",
            applies: () => Boolean(CasActuatorEndpoints.entityHistory())},
        {key: "samlMetadataHealth", label: "Metadata Health", icon: "mdi-heart-pulse",
            applies: service => PalantirSamlMetadataHealth.applies(service)},
        {key: "copyLink", label: "Copy Link", icon: "mdi-link-variant", applies: () => true},
        {key: "editPlain", label: "JSON", icon: "mdi-code-json", applies: () => true},
        {key: "editWizard", label: "Edit", icon: "mdi-pencil", applies: () => true, primary: true}
    ];

    static shown() {
        return PalantirApplicationDetail.serviceId !== null;
    }

    /**
     * Show an application on its page, in place of the list.
     *
     * @param serviceId the id of the application, which the applications read already hold
     * @param definition its definition as just read from the server, if it was, which is newer than the list's
     */
    static open(serviceId, definition = null) {
        const id = String(serviceId);
        const listed = registeredServicesById.get(id);
        const service = definition ?? listed;
        if (!service) {
            return;
        }
        const sequence = ++PalantirApplicationDetail.sequence;
        PalantirApplicationDetail.serviceId = id;
        PalantirApplicationDetail.render(service);
        PalantirApplicationDetail.listed = listed;
        $(`#attribute-tab-${Tabs.APPLICATIONS.index}`).addClass("is-showing-detail");
        $("#applicationDetail").prop("hidden", false);
        $("#applicationDetailName").trigger("focus");
        $("#applicationDetailActivity").prop("hidden", !CasActuatorEndpoints.auditLog() && !CasActuatorEndpoints.entityHistory());
        $("#applicationDetailAccessCheck").prop("hidden", !CasActuatorEndpoints.serviceAccess());
        PalantirApplicationDetail.countSignIns(id, sequence);
        PalantirApplicationDetail.readChanges(id, sequence);
        PalantirApplicationDetail.readJwtSigningKey(service, sequence);
    }

    /**
     * Show the list of applications again. Going back to the list puts the focus back on the application's card, or its
     * row in the table, so the keyboard carries on from where it left.
     *
     * @param returnFocus whether the list is shown again, rather than another page
     */
    static close(returnFocus = false) {
        const id = PalantirApplicationDetail.serviceId;
        PalantirApplicationDetail.serviceId = null;
        PalantirApplicationDetail.listed = null;
        PalantirApplicationDetail.sequence++;
        $(`#attribute-tab-${Tabs.APPLICATIONS.index}`).removeClass("is-showing-detail");
        $("#applicationDetail").prop("hidden", true);
        if (returnFocus && id !== null) {
            PalantirApplicationDetail.focusListed(id);
        }
    }

    /**
     * Focus an application in the list: the Details button of its card, or its row in the table, whichever is shown.
     *
     * @param id the application's id
     * @returns {boolean} true when it is on the list as shown and was focused
     */
    static focusListed(id) {
        const card = $("#applicationsCards .palantir-application-card")
            .filter((_, element) => element.dataset.serviceId === String(id))
            .find("[data-application-action='details']")
            .filter(":visible")
            .first();
        let target = card;
        if (target.length === 0 && $.fn.dataTable.isDataTable("#applicationsTable")) {
            target = $($("#applicationsTable").DataTable().rows((_, data) => String(data?.serviceId) === String(id), {page: "current"}).nodes())
                .filter(":visible")
                .first();
            if (target.length > 0 && !target.is("[tabindex]")) {
                target.attr("tabindex", "-1");
            }
        }
        if (target.length === 0) {
            return false;
        }
        target[0].focus();
        return true;
    }

    /**
     * Show the application again once the applications were read again, such as after it was saved, or the list when
     * it no longer exists. A redraw of the list that did not read them again leaves the page as it is, so a definition
     * read for the page itself is not replaced by the older one of the list.
     */
    static refresh() {
        if (!PalantirApplicationDetail.shown()) {
            return;
        }
        const service = registeredServicesById.get(PalantirApplicationDetail.serviceId);
        if (service === PalantirApplicationDetail.listed) {
            return;
        }
        PalantirApplicationDetail.listed = service;
        if (service) {
            PalantirApplicationDetail.render(service);
            PalantirApplicationDetail.readJwtSigningKey(service, PalantirApplicationDetail.sequence);
        } else {
            PalantirApplicationDetail.close();
            PalantirLinks.shown(Tabs.APPLICATIONS);
        }
    }

    /**
     * Draw what the page shows of an application.
     *
     * @param service the application
     */
    static render(service) {
        const id = String(service.id);
        const protocol = applicationProtocolOf(service["@class"]);
        const disabled = PalantirApplicationAccess.isDisabled(service.accessStrategy);
        const singleSignOn = PalantirApplicationDetail.singleSignOn(service);
        $("#applicationDetailCrumb").text(service.name ?? `Application ${id}`);
        $("#applicationDetailBadge").attr("class", `palantir-protocol-badge is-${protocol.key}`)
            .attr("title", service["@class"] ?? "").text(protocol.short);
        $("#applicationDetailName").text(service.name ?? `Application ${id}`);
        $("#applicationDetailState").empty().append(
            $("<span>", {class: `palantir-status-tag ${disabled ? "is-disabled" : "is-enabled"}`, text: disabled ? "Disabled" : "Enabled"}),
            $("<span>", {class: "palantir-tag", text: singleSignOn.tag}));
        $("#applicationDetailSummary").text([protocol.label, `ID ${id}`,
            service.evaluationOrder === undefined || service.evaluationOrder === null ? null : `Evaluation Order ${service.evaluationOrder}`]
            .filter(Boolean).join(" · "));
        $("#applicationDetailActions").empty().append(PalantirApplicationDetail.ACTIONS
            .filter(action => action.applies(service))
            .map(action => $("<button>", {
                type: "button",
                class: `palantir-button${action.primary ? " is-primary" : ""}`,
                "data-application-detail-action": action.key,
                ...(action.write ? {"data-palantir-write": action.write} : {})
            }).append($("<i>", {class: `mdi ${action.icon}`, "aria-hidden": "true"}), action.label)));
        PalantirApplicationDetail.renderFacts("#applicationDetailDefinition", PalantirApplicationDetail.definition(service));
        PalantirApplicationChecks.render(service);
        PalantirApplicationDetail.renderAccess(service, disabled, singleSignOn);
        PalantirApplicationDetail.clampLongText();
    }

    /**
     * What the definition says about the application, as label and value pairs, leaving out what it does not set.
     *
     * @param service the application
     * @returns {Array<{label: string, value: string, code: boolean, multiline: boolean, long: boolean, contacts: Array}>} the facts
     */
    static definition(service) {
        const contacts = (PalantirApplicationDetail.entries(service.contacts) ?? [])
            .filter(contact => contact?.name || contact?.email);
        return [
            {label: "Service Pattern", value: service.serviceId, code: true},
            {label: "Description", value: describePalantirDescription(service.description), long: true},
            {label: "Client ID", value: service.clientId, code: true},
            {label: "Metadata", value: service.metadataLocation, code: true},
            {label: "Theme", value: service.theme},
            {label: "Logout", value: service.logoutType ? camelcaseToTitleCase(String(service.logoutType).toLowerCase()
                .replace(/_(\w)/g, (_, letter) => letter.toUpperCase())) : null},
            {label: "Information URL", value: service.informationUrl, code: true},
            {label: "Privacy URL", value: service.privacyUrl, code: true},
            {label: "Contacts", value: contacts.length > 0 ? contacts.length : null, contacts}
        ].filter(fact => fact.value !== undefined && fact.value !== null && String(fact.value).trim() !== "");
    }

    /**
     * Draw facts as a label above each value: a value to copy, such as a pattern or a URL, in a box with a copy button,
     * keeping its line breaks when it is multiline, a long text clamped to a few lines, and contacts one to a line with
     * their email address as a link.
     *
     * @param selector the list of facts
     * @param facts the facts, as {@link PalantirApplicationDetail.definition} gives them
     */
    static renderFacts(selector, facts) {
        $(selector).empty().append(facts.map(fact => {
            const value = $("<dd>");
            if (fact.code) {
                value.addClass("is-code").toggleClass("is-multiline", Boolean(fact.multiline)).append(
                    $("<code>", {text: String(fact.value)}),
                    $("<button>", {
                        type: "button", class: "palantir-application-detail__copy",
                        title: `Copy the ${fact.label.replace(/\b(?!ID\b|URL\b)[A-Z]/g, letter => letter.toLowerCase())}`,
                        "aria-label": `Copy ${fact.label}`, "data-application-detail-copy": String(fact.value)
                    }).append($("<i>", {class: "mdi mdi-content-copy", "aria-hidden": "true"})));
            } else if (fact.contacts) {
                value.append(fact.contacts.map(contact => $("<span>", {class: "palantir-application-detail__contact"}).append(
                    contact.name ? $("<span>", {text: contact.name}) : null,
                    contact.email ? $("<a>", {href: `mailto:${contact.email}`, text: contact.email}) : null)));
            } else {
                value.append(fact.long
                    ? [$("<span>", {class: "palantir-application-detail__long", text: String(fact.value)}),
                        $("<button>", {type: "button", class: "palantir-link-button palantir-application-detail__expand",
                            "aria-expanded": "false", text: "Show More"})]
                    : document.createTextNode(String(fact.value)));
            }
            return $("<div>", {class: "palantir-application-detail__fact"}).append($("<dt>", {text: fact.label}), value);
        }));
    }

    /**
     * Offer to show all of a long text clamped to a few lines only where it does not fit; the page measures again when
     * the window changes size, and a text not laid out yet keeps its button.
     */
    static clampLongText() {
        requestAnimationFrame(() => {
            $("#applicationDetail .palantir-application-detail__long:not(.is-expanded)").each((_, text) => {
                const fits = text.clientHeight > 0 && text.scrollHeight <= text.clientHeight + 1;
                $(text).next(".palantir-application-detail__expand").prop("hidden", fits);
            });
        });
    }

    /**
     * How the application takes part in single sign-on, from its access strategy and its participation policy together:
     * off when either turns it off, decided by a script when either is a script, and otherwise under the participation
     * policy's condition, if it has one.
     *
     * @param service the application
     * @returns {{tag: string, line: string}} the tag of the page's header and the line of its access card
     */
    static singleSignOn(service) {
        const allowed = PalantirApplicationAccess.singleSignOn(service.accessStrategy);
        const participation = PalantirApplicationAccess.participation(service.singleSignOnParticipationPolicy);
        if (allowed === false || participation.state === "never") {
            return {tag: "Single Sign-On Off", line: "Enabled, but every sign-in asks for credentials again."};
        }
        if (allowed === null || participation.state === "script") {
            return {tag: "Single Sign-On Decided by Script", line: "Enabled; a script decides whether it takes part in single sign-on."};
        }
        if (participation.state === "conditional") {
            return {tag: "Single Sign-On Conditional", line: `Enabled, and takes part in single sign-on ${participation.condition}.`};
        }
        return {tag: "Single Sign-On Allowed", line: "Enabled, and takes part in single sign-on."};
    }

    /**
     * How a member of a chained access strategy is named on the page: its kind, and for a chain within the chain,
     * whether all of its own members must allow access or any one of them is enough.
     *
     * @param member the member strategy
     * @returns {string} its name
     */
    static chainMemberName(member) {
        const kind = PalantirApplicationDetail.policyName(member?.["@class"], "RegisteredServiceAccessStrategy") || "Unknown";
        if (!PalantirApplicationAccess.isChain(member)) {
            return kind;
        }
        return `${kind}: ${PalantirApplicationAccess.isAndChain(member) ? "All Must Allow" : "Any One Allows"}`;
    }

    /**
     * Who may use the application and how, as its definition says, in short sections: whether it can be used and takes
     * part in single sign-on, the attributes it requires with their values, its multifactor providers and the
     * attributes it is given, with the names they are given as.
     *
     * @param service the application
     * @param disabled whether it is disabled
     * @param singleSignOn how it takes part in single sign-on
     */
    static renderAccess(service, disabled, singleSignOn) {
        const strategy = service.accessStrategy ?? {};
        const section = (title, count, ...content) => $("<section>", {class: "palantir-application-detail__section"})
            .append($("<h4>", {text: title}).append(count === null ? null : $("<span>", {class: "palantir-application-detail__count", text: count})),
                ...content);
        const chips = (values, code = false) => $("<ul>", {class: "palantir-application-detail__chips"})
            .append(values.map(value => $("<li>").append(code ? $("<code>", {text: value}) : document.createTextNode(value))));
        const state = disabled
            ? {icon: "mdi-cancel", tone: "is-off", text: "Disabled: nobody can use it."}
            : {icon: singleSignOn.tag === "Single Sign-On Allowed" ? "mdi-check-circle-outline" : "mdi-information-outline",
                tone: singleSignOn.tag === "Single Sign-On Off" ? "is-off" : "is-on", text: singleSignOn.line};
        const sections = [section("Status", null, $("<ul>", {class: "palantir-application-detail__status"}).append(
            $("<li>", {class: state.tone}).append($("<i>", {class: `mdi ${state.icon}`, "aria-hidden": "true"}), $("<span>", {text: state.text}))))];
        const kind = PalantirApplicationDetail.policyName(strategy["@class"], "RegisteredServiceAccessStrategy");
        if (PalantirApplicationAccess.isChain(strategy)) {
            const members = (PalantirApplicationAccess.entries(strategy.strategies) ?? [])
                .map(member => PalantirApplicationDetail.chainMemberName(member));
            sections.push(section("Access Strategy", null, chips(members), $("<p>", {
                class: "is-muted",
                text: PalantirApplicationAccess.isAndChain(strategy) ? "All of these must allow access." : "Any one of these is enough to allow access."
            })));
        } else if (kind && kind !== "Default") {
            sections.push(section("Access Strategy", null, chips([kind])));
        }
        const pairs = list => $("<ul>", {class: "palantir-application-detail__pairs"}).append(list.map(({name, values}) =>
            $("<li>").append($("<code>", {class: "palantir-application-detail__name", text: name}),
                values.length > 0 ? chips(values, true) : $("<span>", {class: "is-muted", text: "No Values: Never Matches"}))));
        const rules = PalantirApplicationDetail.attributeRules(strategy);
        const notes = {
            required: rule => rule.required.length > 1 && !rule.all ? "Any one of these is enough." : null,
            rejected: rule => rule.rejected.length > 1
                ? rule.all ? "Access is refused only when all of these match." : "Any one of these refuses access."
                : null
        };
        for (const [key, title] of [["required", "Required Attributes"], ["rejected", "Rejected Attributes"]]) {
            const groups = rules.filter(rule => rule[key].length > 0);
            if (groups.length > 0) {
                sections.push(section(title, groups.reduce((total, rule) => total + rule[key].length, 0), ...groups.flatMap(rule => {
                    const note = notes[key](rule);
                    return [
                        rule.label ? $("<p>", {class: "palantir-application-detail__group", text: rule.label}) : null,
                        pairs(rule[key]),
                        note ? $("<p>", {class: "is-muted", text: note}) : null];
                })));
            }
        }
        const providers = (PalantirApplicationDetail.entries(service.multifactorPolicy?.multifactorAuthenticationProviders) ?? []).map(String);
        if (providers.length > 0) {
            sections.push(section("Multifactor", null, chips(providers)));
        }
        const release = service.attributeReleasePolicy;
        if (release) {
            const mappings = PalantirApplicationDetail.attributeMappings(release.allowedAttributes);
            const policy = PalantirApplicationDetail.policyName(release["@class"], "AttributeReleasePolicy");
            if (mappings.length === 0) {
                sections.push(section("Released Attributes", null, $("<p>", {class: "is-muted", text: `Decided by the ${policy} policy.`})));
            } else if (mappings.every(mapping => mapping.as.length === 0)) {
                sections.push(section("Released Attributes", mappings.length, chips(mappings.map(mapping => mapping.name), true)));
            } else {
                sections.push(section("Released Attributes", mappings.length, $("<ul>", {class: "palantir-application-detail__pairs is-mapped"})
                    .append(mappings.map(mapping => $("<li>").append(
                        $("<code>", {class: "palantir-application-detail__name", text: mapping.name}),
                        mapping.as.length > 0
                            ? $("<span>", {class: "palantir-application-detail__as"}).append(
                                $("<i>", {class: "mdi mdi-arrow-right", "aria-hidden": "true"}),
                                $("<span>", {class: "palantir-sr-only", text: "released as"}),
                                $("<code>", {text: mapping.as.join(", "), title: mapping.as.join(", ")}))
                            : $("<span>", {class: "is-muted", text: "Same Name"}))))));
            }
        }
        $("#applicationDetailAccess").empty().append(sections);
    }

    /**
     * The attributes an access strategy requires and rejects, with the values it accepts or refuses, for each strategy
     * of a chain, nested chains included, named by their place in it. As CAS evaluates them, an attribute listed without
     * values never matches, and both lists match only when all of their attributes do, unless the strategy does not
     * require all attributes, when one is enough.
     *
     * @param strategy the access strategy
     * @param label where the strategy sits in a chain, if it does
     * @returns {Array<{label: string, required: Array, rejected: Array, all: boolean}>} the rules of each strategy that
     *          names attributes, each attribute with its values, and whether all attributes of a list must match
     */
    static attributeRules(strategy, label = "") {
        if (PalantirApplicationAccess.isChain(strategy)) {
            return (PalantirApplicationAccess.entries(strategy.strategies) ?? []).flatMap((member, index) => {
                const place = `Strategy ${index + 1} · ${PalantirApplicationDetail.chainMemberName(member)}`;
                return PalantirApplicationDetail.attributeRules(member, label ? `${label} › ${place}` : place);
            });
        }
        const named = key => Object.entries(strategy?.[key] ?? {})
            .filter(([name]) => name !== "@class")
            .map(([name, values]) => ({name, values: (PalantirApplicationDetail.entries(values) ?? []).map(String)}));
        const required = named("requiredAttributes");
        const rejected = named("rejectedAttributes");
        if (required.length === 0 && rejected.length === 0) {
            return [];
        }
        return [{label, required, rejected, all: strategy.requireAllAttributes !== false}];
    }

    /**
     * The values of a list or a set as CAS writes it, with or without the name of its class first.
     *
     * @param value the list, such as <code>["java.util.HashSet", ["staff"]]</code> or <code>["staff"]</code>
     * @returns {Array|null} the values, or null when it is not a list
     */
    static entries(value) {
        if (!Array.isArray(value)) {
            return value === undefined || value === null ? null : [value];
        }
        return value.length === 2 && typeof value[0] === "string" && Array.isArray(value[1]) ? value[1] : value;
    }

    /**
     * The attributes a release policy names, each with the names it is released as when it is renamed.
     *
     * @param value the list, or the map of names to the names they are released as
     * @returns {Array<{name: string, as: string[]}>} each attribute
     */
    static attributeMappings(value) {
        if (value !== null && typeof value === "object" && !Array.isArray(value)) {
            return Object.entries(value)
                .filter(([name]) => name !== "@class")
                .map(([name, mapped]) => ({
                    name,
                    as: (PalantirApplicationDetail.entries(mapped) ?? []).filter(entry => typeof entry === "string" && entry !== name)
                }));
        }
        return (PalantirApplicationDetail.entries(value) ?? []).filter(entry => typeof entry === "string").map(name => ({name, as: []}));
    }

    /**
     * A readable name for a policy class, such as "Return Allowed" for ReturnAllowedAttributeReleasePolicy.
     *
     * @param className the class of the policy
     * @param suffix what every class of that kind ends with
     * @returns {string} the name, or an empty string
     */
    static policyName(className, suffix) {
        const name = getLastWord(String(className ?? "")).replace(suffix, "");
        return name ? camelcaseToTitleCase(name) : "";
    }

    /**
     * Count the sign-ins to the application over the last 2 hours, from the same summary the Top Applications chart
     * reads, which the server keeps for a minute and counts for every application. The count is left out when the
     * audit storage cannot count.
     *
     * @param id the id of the application
     * @param sequence the page shown, so an answer for another one is dropped
     */
    static async countSignIns(id, sequence) {
        const tile = $("#applicationDetailSignIns");
        if (!CasActuatorEndpoints.auditLog()) {
            tile.prop("hidden", true);
            return;
        }
        tile.prop("hidden", false).removeAttr("title").find("strong").text("…");
        try {
            const response = await $.get(`${CasActuatorEndpoints.auditLog()}/summary`,
                {interval: "PT2H", actions: "AUTHENTICATION_SUCCESS", groupBy: "target"});
            if (sequence !== PalantirApplicationDetail.sequence) {
                return;
            }
            if (!response?.supported) {
                tile.prop("hidden", true);
                return;
            }
            const count = (response.counts ?? [])
                .filter(entry => entry.action === "AUTHENTICATION_SUCCESS" && String(entry.target) === id)
                .reduce((total, entry) => total + (Number(entry.count) || 0), 0);
            tile.find("strong").text(count.toLocaleString());
        } catch (xhr) {
            if (sequence === PalantirApplicationDetail.sequence) {
                tile.find("strong").text("—");
                tile.attr("title", "The sign-ins could not be counted just now.");
            }
        }
    }

    /**
     * The values of a property of the application, as text, whether the definition lists them alone or with the name of
     * their collection before them.
     *
     * @param service the application
     * @param name the name of the property
     * @returns {Array<string>} its values, or none when the application does not set it
     */
    static propertyValues(service, name) {
        const values = service.properties?.[name]?.values;
        if (!Array.isArray(values)) {
            return [];
        }
        const listed = values.length === 2 && typeof values[0] === "string" && values[0].startsWith("java.util.")
            && Array.isArray(values[1]) ? values[1] : values;
        return listed.map(String).map(value => value.trim()).filter(value => value !== "");
    }

    /**
     * How the application's service tickets are made when they are JWTs. An application with a signing or encryption
     * key of its own makes them with its own keys alone: signed only when it has a signing key and encrypted only when
     * it has an encryption key, each as its properties say or as they are by default, so an application with only an
     * encryption key of its own gets unsigned tickets. Any other application makes them with the keys of CAS, as the
     * token settings of CAS decide.
     *
     * @param service the application
     * @returns {{ownKeys: boolean, signed: boolean, ownKey: boolean, encrypted: boolean, algorithm: string|null}|null}
     *     how its tickets are made, or null when its service tickets are not JWTs
     */
    static jwtTickets(service) {
        const flag = (name, fallback) => {
            const [value] = PalantirApplicationDetail.propertyValues(service, name);
            return value === undefined ? fallback : value.toLowerCase() === "true";
        };
        if (!flag("jwtAsServiceTicket", false)) {
            return null;
        }
        const ownSigningKey = PalantirApplicationDetail.propertyValues(service, "jwtAsServiceTicketSigningKey").length > 0;
        const ownEncryptionKey = PalantirApplicationDetail.propertyValues(service, "jwtAsServiceTicketEncryptionKey").length > 0;
        const [algorithm] = PalantirApplicationDetail.propertyValues(service, "jwtAsServiceTicketEncryptionAlg");
        const ownKeys = ownSigningKey || ownEncryptionKey;
        return {
            ownKeys,
            signed: ownKeys ? ownSigningKey && flag("jwtAsServiceTicketSigningEnabled", true) : true,
            ownKey: ownSigningKey,
            encrypted: ownEncryptionKey && flag("jwtAsServiceTicketEncryptionEnabled", true),
            algorithm: algorithm ?? null
        };
    }

    /**
     * Show how the application's JWT service tickets are made, with the public key that verifies their signature, read
     * from CAS by the application's id, to copy or download. The card stays hidden for an application whose service
     * tickets are not JWTs; a disabled application is given no tickets, so its key is not read; CAS refuses the key of
     * an application it gives no tickets for otherwise (expired, or outside the window of its access strategy) with
     * 403, and the card says so; and when CAS publishes no public key, as for a signing key that is not an RSA key, the
     * card says so too. Only the latest read is shown.
     *
     * @param service the application
     * @param sequence the page shown, so an answer for another one is dropped
     */
    static async readJwtSigningKey(service, sequence) {
        const card = $("#applicationDetailJwt");
        const note = $("#applicationDetailJwtNote");
        const actions = $("#applicationDetailJwtActions");
        const tickets = PalantirApplicationDetail.jwtTickets(service);
        const read = ++PalantirApplicationDetail.jwtRead;
        PalantirApplicationDetail.jwtPublicKey = null;
        actions.prop("hidden", true);
        card.prop("hidden", tickets === null);
        if (tickets === null) {
            return;
        }
        const facts = [
            {label: "Signed With", value: tickets.signed
                ? (tickets.ownKey ? "This application's own key" : "The signing key of CAS")
                : "Not signed"},
            {label: "Encryption", value: tickets.ownKeys
                ? (tickets.encrypted ? ["This application's own key", tickets.algorithm].filter(Boolean).join(" · ") : "Off")
                : "As the token settings of CAS decide"}
        ];
        const render = (key, message) => {
            PalantirApplicationDetail.renderFacts("#applicationDetailJwtFacts", key
                ? [...facts, {label: "Public Key", value: key, code: true, multiline: true}]
                : facts);
            note.text(message ?? "").prop("hidden", !message);
            actions.prop("hidden", !key);
        };
        if (!tickets.signed) {
            render(null, "The tickets are not signed, so there is no key to verify them with.");
            return;
        }
        if (PalantirApplicationAccess.isDisabled(service.accessStrategy)) {
            render(null, "The application is disabled, so CAS gives it no tickets.");
            return;
        }
        if (!CasActuatorEndpoints.jwtTicketSigningPublicKey()) {
            render(null, "CAS does not offer the public key that verifies these tickets here.");
            return;
        }
        render(null, "Reading the public key…");
        try {
            const key = await $.ajax({
                url: CasActuatorEndpoints.jwtTicketSigningPublicKey(),
                data: {id: String(service.id)},
                dataType: "text",
                headers: {"Accept": "text/plain"}
            });
            if (sequence !== PalantirApplicationDetail.sequence || read !== PalantirApplicationDetail.jwtRead) {
                return;
            }
            const pem = String(key ?? "").trim();
            PalantirApplicationDetail.jwtPublicKey = pem === "" ? null : pem;
            render(PalantirApplicationDetail.jwtPublicKey, pem === ""
                ? "CAS publishes no public key for these tickets; their signing key is not an RSA key, or CAS does not sign them."
                : null);
        } catch (error) {
            if (sequence === PalantirApplicationDetail.sequence && read === PalantirApplicationDetail.jwtRead) {
                console.debug("The JWT signing key could not be read", error);
                render(null, error?.status === 403 && String(error?.responseText ?? "").includes("CAS refuses this application")
                    ? "CAS refuses this application, so it gives it no tickets: it is disabled, expired or outside its access window."
                    : "The public key could not be read just now.");
            }
        }
    }

    /**
     * Save the public key that verifies the application's JWT service tickets as a PEM file.
     */
    static downloadJwtPublicKey() {
        const key = PalantirApplicationDetail.jwtPublicKey;
        if (!key || PalantirApplicationDetail.serviceId === null) {
            return;
        }
        savePalantirFile(new Blob([`${key}\n`], {type: "application/x-pem-file"}),
            `application-${PalantirApplicationDetail.serviceId}-jwt-public-key.pem`);
    }

    /**
     * List the application's latest versions from the service history: when, by whom, and which parts of the
     * definition each one changed.
     *
     * @param id the id of the application
     * @param sequence the page shown, so an answer for another one is dropped
     */
    static async readChanges(id, sequence) {
        const section = $("#applicationDetailChanges");
        const list = $("#applicationDetailChangeList");
        if (!CasActuatorEndpoints.entityHistory()) {
            section.prop("hidden", true);
            return;
        }
        section.prop("hidden", false);
        list.empty().append($("<li>", {class: "is-muted", text: "Reading the history…"}));
        try {
            const history = await $.ajax({
                url: `${CasActuatorEndpoints.entityHistory()}/registeredServices/${encodeURIComponent(id)}`,
                data: {limit: PalantirApplicationDetail.CHANGES + 1},
                headers: {"Accept": "application/json"}
            });
            if (sequence !== PalantirApplicationDetail.sequence) {
                return;
            }
            const versions = Array.isArray(history) ? history : [];
            list.empty();
            if (versions.length === 0) {
                list.append($("<li>", {class: "is-muted", text: "No changes are recorded for this application."}));
                return;
            }
            versions.slice(0, PalantirApplicationDetail.CHANGES).forEach((version, index) => {
                const previous = versions[index + 1];
                const parts = previous ? PalantirApplicationDetail.changed(previous.entity, version.entity) : [];
                const what = previous ? parts.length > 0 ? `changed ${parts.join(", ")}` : "saved it unchanged" : "created it";
                list.append($("<li>").append(
                    $("<strong>", {text: version.author || "CAS"}),
                    document.createTextNode(` ${what}`),
                    $("<span>", {class: "palantir-application-detail__when", text: PalantirServiceHistory.when(version.date)})));
            });
        } catch (xhr) {
            if (sequence === PalantirApplicationDetail.sequence) {
                list.empty().append($("<li>", {class: "is-muted", text: "The history could not be read just now."}));
            }
        }
    }

    /**
     * The parts of a definition that differ between two versions, by their names.
     *
     * @param before the earlier definition
     * @param after the later definition
     * @returns {string[]} the names of the parts that changed
     */
    static changed(before, after) {
        const earlier = before ?? {};
        const later = after ?? {};
        return [...new Set([...Object.keys(earlier), ...Object.keys(later)])]
            .filter(key => key !== "@class" && key !== "id")
            .filter(key => palantirStringifyJson(earlier[key] ?? null) !== palantirStringifyJson(later[key] ?? null))
            .map(key => camelcaseToTitleCase(key).toLowerCase());
    }

    /**
     * Wire the page: its breadcrumb, its actions, which do what the same actions of the application's card do, and the
     * access check for a user, which runs on the access page.
     */
    static initialize() {
        $("#applicationDetailBack").off("click").on("click", () => {
            PalantirApplicationDetail.close(true);
            PalantirLinks.shown(Tabs.APPLICATIONS);
        });
        $("#applicationDetailActions").off("click").on("click", "[data-application-detail-action]", event => {
            const id = PalantirApplicationDetail.serviceId;
            const context = id === null ? null : applicationRowContext(id);
            if (context && PalantirApplications.actionHandler) {
                PalantirApplications.actionHandler(event.currentTarget.dataset.applicationDetailAction, context);
            }
        });
        $("#applicationDetailAccessCheck").off("submit").on("submit", event => {
            event.preventDefault();
            const id = PalantirApplicationDetail.serviceId;
            const username = String($("#applicationDetailAccessUser").val() ?? "").trim();
            if (id === null || username === "") {
                $("#applicationDetailAccessUser").trigger("focus");
                return;
            }
            PalantirScripts.ready("access").then(ready => ready && PalantirAccessCheck.openFor(id, username));
        });
        $("#applicationDetailJwtDownload").off("click").on("click", () => PalantirApplicationDetail.downloadJwtPublicKey());
        $("#applicationDetailDefinition, #applicationDetailJwtFacts").off("click").on("click", "[data-application-detail-copy]", async event => {
            try {
                await navigator.clipboard.writeText(event.currentTarget.dataset.applicationDetailCopy);
                notyf.success("Copied.");
            } catch (error) {
                console.debug("The value could not be copied", error);
                notyf.error("This browser did not allow copying.");
            }
        }).on("click", ".palantir-application-detail__expand", event => {
            const button = $(event.currentTarget);
            const expanded = button.attr("aria-expanded") !== "true";
            button.prev(".palantir-application-detail__long").toggleClass("is-expanded", expanded);
            button.attr("aria-expanded", String(expanded)).text(expanded ? "Show Less" : "Show More");
        });
        $(window).off("resize.palantirApplicationDetail").on("resize.palantirApplicationDetail", () => {
            if (PalantirApplicationDetail.shown()) {
                PalantirApplicationDetail.clampLongText();
            }
        });
        $("#applicationDetailAllVersions").off("click").on("click", () => {
            if (PalantirApplicationDetail.serviceId !== null) {
                PalantirServiceHistory.open(PalantirApplicationDetail.serviceId);
            }
        });
    }
}
