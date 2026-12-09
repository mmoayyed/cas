let palantirTicketCatalog = null;

async function initializeTicketsOperations() {
    PalantirTicketBrowser.initialize();

    $("button#cleanTicketsButton").off().on("click", async () => {
        hideBanner();
        if (!CasActuatorEndpoints.ticketRegistry()) {
            return;
        }
        const answer = await PalantirDialogs.confirm({
            title: "Clean the Ticket Registry?",
            text: "CAS removes every expired ticket from the registry now, as its scheduled cleaner does.",
            confirmButtonText: "Clean",
            denyButtonText: "Cancel"
        });
        if (!answer.isConfirmed) {
            return;
        }
        PalantirDialogs.wait("Cleaning the Ticket Registry", "CAS is removing expired tickets…");
        try {
            const response = await $.ajax({url: `${CasActuatorEndpoints.ticketRegistry()}/clean`, type: "DELETE"});
            const removed = Number(response?.removed ?? 0);
            await PalantirDialogs.done(`${removed.toLocaleString()} ${removed === 1 ? "Ticket" : "Tickets"} Removed`,
                `The registry held ${Number(response?.total ?? 0).toLocaleString()} tickets before the cleaning.`);
            PalantirTicketBrowser.count();
        } catch (xhr) {
            Swal.close();
            if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                PalantirDialogs.error("The Ticket Registry Could Not Be Cleaned", xhr);
            }
        }
    });

    function ticketCardText(value, fallback = "Not available") {
        const text = value === null || value === undefined ? "" : String(value).trim();
        return text || fallback;
    }

    function ticketCardFieldValue(value) {
        if (value === null) {
            return "null";
        }
        if (value === undefined) {
            return "Not available";
        }
        if (typeof value === "object") {
            try {
                return JSON.stringify(value);
            } catch (e) {
                return String(value);
            }
        }
        return String(value);
    }

    function setTicketCardsStatus(selector, icon, message) {
        const status = $(selector).empty();
        if (!message) {
            status.addClass("d-none");
            return;
        }
        status.append($("<i>", {class: `mdi ${icon}`, "aria-hidden": "true"}));
        status.append(document.createTextNode(message));
        status.removeClass("d-none");
    }

    function createTicketFields(data) {
        const flattened = flattenJSON(data ?? {});
        const entries = Object.entries(flattened).filter(([, value]) => value !== null);
        const fields = $("<section>", {class: "ticket-card-fields"});
        fields.append($("<div>", {class: "ticket-card-fields-title"})
            .append($("<i>", {class: "mdi mdi-tag-multiple", "aria-hidden": "true"}))
            .append(document.createTextNode(`${entries.length} ${entries.length === 1 ? "field" : "fields"}`)));

        if (entries.length === 0) {
            fields.append($("<p>", {class: "ticket-card-no-fields"}).text("No Additional Fields"));
            return fields;
        }

        const fieldList = $("<dl>", {class: "ticket-card-field-list"});
        for (const [name, value] of entries) {
            const field = $("<div>", {class: "ticket-card-field"});
            field.append($("<dt>").text(name));
            field.append($("<dd>").append($("<code>").text(ticketCardFieldValue(value))));
            fieldList.append(field);
        }
        fields.append(fieldList);
        return fields;
    }

    function createTicketCard({title, subtitle, badge, icon, variant, data}) {
        const card = $("<article>", {
            class: `mdc-card ticket-item-card ticket-item-card-${variant}`,
            "aria-label": `${badge}: ${ticketCardText(title)}`
        });
        const header = $("<div>", {class: "ticket-item-card-header"});
        const identity = $("<div>", {class: "ticket-item-identity"});
        identity.append($("<i>", {class: `mdi ${icon}`, "aria-hidden": "true"}));
        const titleGroup = $("<div>", {class: "ticket-item-title-group"});
        titleGroup.append($("<code>", {class: "ticket-item-title"}).text(ticketCardText(title)));
        if (subtitle) {
            titleGroup.append($("<p>", {class: "ticket-item-subtitle"}).text(subtitle));
        }
        identity.append(titleGroup);
        header.append(identity);
        header.append($("<span>", {class: `ticket-item-badge ticket-item-badge-${variant}`})
            .append($("<i>", {
                class: `mdi ${variant === "catalog" ? "mdi-book-open-page-variant" : "mdi-clock-outline"}`,
                "aria-hidden": "true"
            }))
            .append(document.createTextNode(badge)));
        card.append(header);
        card.append(createTicketFields(data));
        return card;
    }

    function renderTicketCatalog(response) {
        const entries = Array.isArray(response)
            ? [...response].sort((first, second) => ticketCardText(first?.prefix, "")
                .localeCompare(ticketCardText(second?.prefix, "")))
            : [];
        const cards = $("#ticketCatalogCards").empty();
        $("#ticketCatalogCount").text(entries.length);
        $("#ticketCatalogSummary").removeClass("d-none");
        const chosen = $("#ticketType").val();
        const types = $("#ticketType").empty();

        if (entries.length === 0) {
            setTicketCardsStatus("#ticketCatalogStatus", "mdi-ticket-outline", "No ticket definitions are available.");
            return;
        }

        setTicketCardsStatus("#ticketCatalogStatus", "", "");
        for (const entry of entries) {
            const prefix = ticketCardText(entry?.prefix, "");
            if (prefix !== "") {
                types.append($("<option>", {value: prefix, title: ticketCardText(entry?.apiClass)})
                    .text(`${PalantirTicketBrowser.typeName(entry?.apiClass, prefix)} (${prefix})`));
            }

            cards.append(createTicketCard({
                title: entry?.prefix,
                subtitle: ticketCardText(entry?.apiClass),
                badge: "Definition",
                icon: "mdi-ticket-confirmation",
                variant: "catalog",
                data: entry
            }));
        }

        if (chosen && types.find(`option[value="${CSS.escape(chosen)}"]`).length > 0) {
            types.val(chosen);
        } else if (types.find("option[value='TGT']").length > 0) {
            types.val("TGT");
        }
        PalantirTicketBrowser.markType();
    }

    const ticketRegistryEndpoint = CasActuatorEndpoints.ticketRegistry();
    if (ticketRegistryEndpoint) {
        PalantirReadStatus.track("#ticketCatalogOps-tab", "the ticket catalog", () => {
            palantirTicketCatalog = $.get(`${ticketRegistryEndpoint}/ticketCatalog`, renderTicketCatalog)
                .fail((xhr, status, error) => {
                    console.error("Error fetching data:", error);
                    $("#ticketCatalogCards").empty();
                    $("#ticketCatalogSummary").addClass("d-none");
                    setTicketCardsStatus("#ticketCatalogStatus", "mdi-alert-circle", "Unable to load the ticket catalog.");
                    displayBanner(xhr);
                });
            return palantirTicketCatalog;
        });
    } else {
        setTicketCardsStatus("#ticketCatalogStatus", "mdi-ticket-off-outline", "The ticket catalog endpoint is unavailable.");
    }

    function renderTicketExpirationPolicies(response) {
        const policies = response && typeof response === "object" && !Array.isArray(response)
            ? Object.entries(response).sort(([first], [second]) => first.localeCompare(second))
            : [];
        const cards = $("#ticketExpirationPoliciesCards").empty();
        $("#ticketExpirationPoliciesCount").text(policies.length);
        $("#ticketExpirationPoliciesSummary").removeClass("d-none");

        if (policies.length === 0) {
            setTicketCardsStatus("#ticketExpirationPoliciesStatus", "mdi-timer-off-outline",
                "No ticket expiration policies are available.");
            return;
        }

        setTicketCardsStatus("#ticketExpirationPoliciesStatus", "", "");
        for (const [name, policy] of policies) {
            const policyData = policy && typeof policy === "object" ? policy : {value: policy};
            cards.append(createTicketCard({
                title: name,
                subtitle: ticketCardText(policyData.name, "Ticket expiration policy"),
                badge: "Expiration",
                icon: "mdi-timer-sand",
                variant: "expiration",
                data: policyData
            }));
        }
    }

    const ticketExpirationPoliciesEndpoint = CasActuatorEndpoints.ticketExpirationPolicies();
    if (ticketExpirationPoliciesEndpoint) {
        $.get(ticketExpirationPoliciesEndpoint, renderTicketExpirationPolicies)
            .fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                $("#ticketExpirationPoliciesCards").empty();
                $("#ticketExpirationPoliciesSummary").addClass("d-none");
                setTicketCardsStatus("#ticketExpirationPoliciesStatus", "mdi-alert-circle",
                    "Unable to load ticket expiration policies.");
                displayBanner(xhr);
            });
    } else {
        setTicketCardsStatus("#ticketExpirationPoliciesStatus", "mdi-timer-off-outline",
            "The ticket expiration policies endpoint is unavailable.");
    }
}

/**
 * The Ticket Registry tab: look a ticket up by its id, or browse the tickets of a type, of one user or of everyone, in
 * a table; the selected ticket is shown beside it with its facts, the time it has left, the tickets it granted and its
 * JSON. Tickets are read decoded, and a read is bounded by how many the operator asks for. Ticket ids are shown
 * shortened, copied whole only when asked, and never put in the address.
 */
class PalantirTicketBrowser {
    static table = null;

    static tickets = new Map();

    static selected = null;

    static editor = null;

    static dialog = null;

    static menu = null;

    static jsonTicket = null;

    static initialize() {
        PalantirTicketBrowser.table = $("#ticketsTable").DataTable({
            pageLength: 25,
            autoWidth: false,
            order: [[3, "desc"]],
            columns: [
                {data: "id", render: (data, type) => type === "display" ? palantirCode(PalantirTicketBrowser.mask(data)) : data},
                {data: "prefix", render: (data, type) => type === "display" ? PalantirTicketBrowser.badge(data) : data},
                {data: "user", render: (data, type) => type === "display" ? (data ? PalantirEntityLinks.user(data, escapePalantirMarkup(data)) : "-") : data ?? ""},
                {data: "created", render: (data, type) => PalantirTicketBrowser.time(data, type)},
                {data: "lastUsed", render: (data, type) => PalantirTicketBrowser.time(data, type)},
                {data: "uses"},
                {data: "expiresAt", render: (data, type, row) => type === "display" ? PalantirTicketBrowser.expires(row) : data ?? Number.MAX_SAFE_INTEGER},
                {data: "granted"}
            ],
            createdRow: (row, data) => $(row).attr("data-ticket-key", data.key),
            drawCallback: () => decoratePalantirTableRows("#ticketsTable")
        });
        makeDataTableRowsKeyboardReachable(PalantirTicketBrowser.table, "#ticketsTable tbody tr");
        $("#ticketsTable tbody").off("click.ticket").on("click.ticket", "tr[data-ticket-key]", event => {
            if (!$(event.target).closest("a, button").length) {
                PalantirTicketBrowser.select(event.currentTarget.dataset.ticketKey);
            }
        });
        $("#ticketType").off("change").on("change", () => PalantirTicketBrowser.markType());
        $("#fmTicketSearch").off("submit").on("submit", event => {
            event.preventDefault();
            PalantirTicketBrowser.search();
        });
        $("#ticketTypeCounts").off("click").on("click", "[data-ticket-prefix]", event => {
            PalantirTicketBrowser.choose(event.currentTarget.dataset.ticketPrefix);
            $("#ticket").val("");
            PalantirTicketBrowser.search();
        });
        $("#ticketsTable tbody").off("contextmenu.ticket").on("contextmenu.ticket", "tr[data-ticket-key]", event => {
            event.preventDefault();
            PalantirTicketBrowser.openMenu(event.currentTarget, event.clientX, event.clientY);
        });
        $("#ticketsTable tbody").off("keydown.ticket").on("keydown.ticket", "tr[data-ticket-key]", event => {
            if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
                event.preventDefault();
                const box = event.currentTarget.getBoundingClientRect();
                PalantirTicketBrowser.openMenu(event.currentTarget, box.left + 24, box.bottom);
            }
        });
        $("#ticketDetail").off("click").on("click", "[data-ticket-action]", event => PalantirTicketBrowser.act(event.currentTarget.dataset.ticketAction));
        $("#ticketJsonDialog").off("click.ticket").on("click.ticket", "[data-ticket-json-action='copy']", () => PalantirTicketBrowser.copyJson());
        PalantirTicketBrowser.count();
    }

    /**
     * Show the ticket counts by type, as the ticket statistics count them, as chips that browse a type.
     *
     * @returns {Promise|null} the read
     */
    static count() {
        if (!CasActuatorEndpoints.statistics()) {
            return null;
        }
        return $.get(CasActuatorEndpoints.statistics(), response => {
            const types = (Array.isArray(response?.ticketsByType) ? response.ticketsByType : []).filter(type => Number(type.count) > 0);
            const counts = $("#ticketTypeCounts").empty().prop("hidden", types.length === 0);
            for (const type of types) {
                counts.append($("<button>", {type: "button", class: "palantir-tickets__count-chip", "data-ticket-prefix": type.prefix,
                    title: `Browse the ${type.name} tickets`})
                    .append(document.createTextNode(`${type.prefix} `))
                    .append($("<b>").text(Number(type.count).toLocaleString())));
            }
            counts.append($("<span>", {class: "palantir-tickets__counted"})
                .text(`Counted at ${new Date(response?.counted ?? Date.now()).toLocaleTimeString()} · click a type to browse it`));
            PalantirTicketBrowser.markType();
        }).fail(xhr => console.debug("The tickets could not be counted", xhr));
    }

    static type() {
        return String($("#ticketType").val() ?? "").trim();
    }

    static choose(prefix) {
        if ($("#ticketType option").toArray().some(option => option.value === prefix)) {
            $("#ticketType").val(prefix);
        }
    }

    static markType() {
        const type = PalantirTicketBrowser.type();
        $("#ticketTypeCounts [data-ticket-prefix]").each((index, chip) => chip.classList.toggle("is-selected", chip.dataset.ticketPrefix === type));
    }

    /**
     * Read the tickets the form asks for: the one with the given id, or those of the chosen type, of the given user
     * when one is given, at most as many as asked for.
     *
     * @returns {Promise<void>} resolved once they are shown
     */
    static async search() {
        const type = PalantirTicketBrowser.type();
        if (!type || !CasActuatorEndpoints.ticketRegistry()) {
            return;
        }
        PalantirTicketBrowser.markType();
        const id = String($("#ticket").val() ?? "").trim();
        const username = String($("#ticketUsername").val() ?? "").trim();
        const count = Number($("#ticketCount").val() ?? 50);
        const query = {type, decode: true, count};
        if (id) {
            query.id = id;
        } else if (username) {
            query.principal = username;
        }
        const what = id ? `the ${type} ticket` : username ? `the ${type} tickets of ${username}` : `the ${type} tickets`;
        const {answered, value: response} = await PalantirBusy.during({
            region: "#ticketRegistryOps-tab",
            after: "#fmTicketSearch",
            button: "#searchTicketButton",
            label: `Reading ${what}`,
            failure: `${what.charAt(0).toUpperCase()}${what.slice(1)} could not be read`,
            request: () => $.get(`${CasActuatorEndpoints.ticketRegistry()}/query`, query)
        });
        if (!answered) {
            return;
        }
        const answer = Array.isArray(response) ? response : [];
        const objects = PalantirTicketBrowser.identities(answer);
        const tickets = answer.map((ticket, index) => PalantirTicketBrowser.normalize(ticket, type, index, objects));
        PalantirTicketBrowser.tickets = new Map(tickets.map(ticket => [ticket.key, ticket]));
        PalantirTicketBrowser.selected = null;
        $("#ticketResults").prop("hidden", false);
        $("#ticketDetail").prop("hidden", true);
        PalantirTicketBrowser.table.clear().rows.add(tickets).draw();
        PalantirTicketBrowser.table.columns.adjust();
        if (tickets.length === 1) {
            PalantirTicketBrowser.select(tickets[0].key);
        }
    }

    /**
     * The facts of a ticket as the registry decoded it, whatever its kind: the user from its authentication or from the
     * ticket-granting ticket it came from, its service or client, its times, and when it expires, from its expiration
     * policy's time to live and time to idle.
     *
     * @param ticket the decoded ticket
     * @param type the type it was read as
     * @param index its position in the answer
     * @param objects the objects of the answer by their identity, for a ticket that refers to one written earlier
     * @returns {object} the facts
     */
    static normalize(ticket, type, index, objects = new Map()) {
        const id = String(ticket?.id ?? "");
        const reference = ticket?.ticketGrantingTicket;
        const parent = reference && typeof reference === "object" ? reference
            : typeof reference === "number" ? objects.get(reference) ?? null : null;
        const authentication = ticket?.authentication ?? parent?.authentication ?? null;
        const created = palantirRecordDate(ticket?.creationTime);
        const lastUsed = palantirRecordDate(ticket?.lastTimeUsed) ?? created;
        const remembered = [].concat(authentication?.attributes?.["org.apereo.cas.authentication.principal.REMEMBER_ME"] ?? [])
            .some(value => String(value) === "true");
        const policy = PalantirTicketBrowser.policyOf(ticket?.expirationPolicy, remembered);
        const live = Number(policy.timeToLive ?? policy.maxTimeToLiveInSeconds ?? policy.timeToKillInSeconds);
        const idle = Number(policy.timeToIdle ?? policy.timeToKillInSeconds);
        const ends = [];
        if (created && Number.isFinite(live) && live > 0) {
            ends.push(created.getTime() + live * 1000);
        }
        if (lastUsed && Number.isFinite(idle) && idle > 0 && idle !== live) {
            ends.push(lastUsed.getTime() + idle * 1000);
        }
        const services = Object.entries(ticket?.services ?? {})
            .filter(([key]) => key !== "@class")
            .map(([key, service]) => ({id: key, url: service?.originalUrl ?? service?.id ?? ""}));
        const proxies = Object.entries(ticket?.proxyGrantingTickets ?? {})
            .filter(([key]) => key !== "@class")
            .map(([key, service]) => ({id: key, url: service?.originalUrl ?? service?.id ?? ""}));
        const descendants = [].concat(ticket?.descendantTickets ?? []).filter(value => typeof value === "string");
        return {
            key: `t${index}`,
            id,
            prefix: String(ticket?.prefix ?? (id.includes("-") ? id.slice(0, id.indexOf("-")) : type)),
            user: authentication?.principal?.id ?? null,
            authentication,
            service: ticket?.service?.originalUrl ?? ticket?.service?.id ?? ticket?.clientId ?? null,
            client: ticket?.clientId ?? null,
            scopes: [].concat(ticket?.scopes ?? []).filter(scope => typeof scope === "string"),
            created: created?.getTime() ?? null,
            lastUsed: lastUsed?.getTime() ?? null,
            uses: Number(ticket?.countOfUses ?? 0),
            expired: ticket?.expired === true,
            expiresAt: ends.length > 0 ? Math.min(...ends) : null,
            live: Number.isFinite(live) && live > 0 ? live : null,
            idle: Number.isFinite(idle) && idle > 0 ? idle : null,
            rememberMe: remembered,
            methods: [].concat(authentication?.attributes?.successfulAuthenticationHandlers ?? []).filter(value => typeof value === "string"),
            ipAddress: [].concat(authentication?.attributes?.clientIpAddress ?? [])[0] ?? null,
            signedIn: palantirRecordDate(authentication?.authenticationDate)?.getTime() ?? null,
            services,
            proxies,
            granted: Math.max(services.length + proxies.length, descendants.length),
            raw: ticket
        };
    }

    /**
     * The objects of an answer by the identity CAS gives them: a ticket written once in an answer is written as its
     * identity alone wherever it comes again, such as the ticket-granting ticket of every service ticket after the first.
     *
     * @param answer the answer
     * @returns {Map<number, object>} the objects by their identity
     */
    static identities(answer) {
        const objects = new Map();
        const seen = new Set();
        const visit = value => {
            if (value === null || typeof value !== "object" || seen.has(value)) {
                return;
            }
            seen.add(value);
            if (Number.isInteger(value["@id"])) {
                objects.set(value["@id"], value);
            }
            Object.values(value).forEach(visit);
        };
        visit(answer);
        return objects;
    }

    /**
     * The name of a kind of ticket, from its class: OAuth20AccessToken reads as OAuth Access Token.
     *
     * @param apiClass the class of the ticket's kind
     * @param prefix the prefix of its ids, when it has no class
     * @returns {string} the name
     */
    static typeName(apiClass, prefix) {
        const simple = String(apiClass ?? "").split(".").pop();
        if (!simple) {
            return prefix;
        }
        return simple.replace(/OAuth20/g, "OAuth")
            .replace(/([a-z0-9])([A-Z])/g, "$1 $2")
            .replace(/([A-Z]+)([A-Z][a-z])/g, "$1 $2")
            .replace(/\bO Auth\b/g, "OAuth")
            .replace(/\bOidc\b/g, "OIDC")
            .replace(/\bCiba\b/g, "CIBA")
            .replace(/\bSaml\b/g, "SAML2")
            .replace(/\b(Ticket|Proxy) Granting\b/g, "$1-Granting");
    }

    /**
     * The expiration policy that applies to a ticket: the policy itself, or, for a policy that delegates, the one for
     * a remembered sign-in or the default one.
     *
     * @param policy the ticket's expiration policy as decoded
     * @param remembered whether the sign-in was remembered
     * @returns {object} the policy whose limits apply
     */
    static policyOf(policy, remembered) {
        if (!policy || typeof policy !== "object") {
            return {};
        }
        const delegates = policy.policies && typeof policy.policies === "object"
            ? Object.entries(policy.policies).filter(([name, value]) => name !== "@class" && value && typeof value === "object")
            : [];
        if (delegates.length === 0) {
            return policy;
        }
        const chosen = delegates.find(([name]) => remembered ? /REMEMBER/i.test(name) : /DEFAULT/i.test(name)) ?? delegates[0];
        return chosen[1];
    }

    static mask(id) {
        return id.length > 16 ? `${id.slice(0, 6)}…${id.slice(-4)}` : id;
    }

    static badge(prefix) {
        const kind = String(prefix ?? "").toLowerCase();
        return `<span class="palantir-tickets__badge is-${escapePalantirMarkup(kind)}">${escapePalantirMarkup(prefix ?? "")}</span>`;
    }

    static time(value, type) {
        if (type !== "display") {
            return value ?? 0;
        }
        if (value === null || value === undefined) {
            return "-";
        }
        const date = new Date(value);
        return `<span title="${escapePalantirMarkup(palantirRecordWhen(date))}">${escapePalantirMarkup(palantirRecordAgo(date))}</span>`;
    }

    static expires(ticket) {
        if (ticket.expired || (ticket.expiresAt !== null && ticket.expiresAt <= Date.now())) {
            return `<span class="palantir-tickets__expires is-expired">Expired</span>`;
        }
        if (ticket.expiresAt === null) {
            return "-";
        }
        const left = ticket.expiresAt - Date.now();
        const soon = left < 3_600_000;
        return `<span class="palantir-tickets__expires ${soon ? "is-soon" : ""}" title="${escapePalantirMarkup(palantirRecordWhen(new Date(ticket.expiresAt)))}">`
            + `in ${escapePalantirMarkup(PalantirDurations.span(Math.max(left, 60_000)))}${ticket.rememberMe ? " (Remember Me)" : ""}</span>`;
    }

    /**
     * The name of a kind of ticket, as the Type list offers it.
     *
     * @param prefix the prefix of its ids
     * @returns {string} the name, or the prefix when the kind is not listed
     */
    static kindName(prefix) {
        const option = $("#ticketType option").toArray().find(entry => entry.value === prefix);
        return option ? option.textContent.replace(/\s*\([^)]*\)\s*$/, "") : prefix;
    }

    /**
     * The state of a ticket as its panel shows it: whether it is still valid, and the words and icon for that.
     *
     * @param ticket the ticket
     * @returns {{state: string, icon: string, title: string, detail: string}} the state
     */
    static status(ticket) {
        const now = Date.now();
        if (ticket.expired || (ticket.expiresAt !== null && ticket.expiresAt <= now)) {
            return {state: "is-expired", icon: "mdi-alert-circle-outline", title: "Expired", detail: "Removed at the next cleaning"};
        }
        if (ticket.expiresAt === null) {
            return {state: "is-active", icon: "mdi-check-circle-outline", title: "Active", detail: "No expiry could be worked out"};
        }
        const left = ticket.expiresAt - now;
        const idleFirst = ticket.idle !== null && ticket.lastUsed !== null && ticket.expiresAt === ticket.lastUsed + ticket.idle * 1000;
        return {
            state: left < 3_600_000 ? "is-soon" : "is-active",
            icon: left < 3_600_000 ? "mdi-timer-sand" : "mdi-check-circle-outline",
            title: "Active",
            detail: `${idleFirst ? "Expires if idle for" : "Expires in"} ${left < 60_000 ? "less than a minute" : PalantirDurations.span(left)}`
        };
    }

    /**
     * Show a ticket as the registry gives it, in a dialog over the page.
     *
     * @param ticket the ticket
     */
    static showJson(ticket) {
        const element = document.getElementById("ticketJsonDialog");
        if (!element) {
            return;
        }
        $("#ticketJsonDialogTitle").text(`${PalantirTicketBrowser.kindName(ticket.prefix)} JSON`);
        $("#ticketJsonDialogId").text(PalantirTicketBrowser.mask(ticket.id));
        PalantirTicketBrowser.editor ??= initializeAceEditor("ticketEditor");
        PalantirTicketBrowser.editor.setReadOnly(true);
        PalantirTicketBrowser.editor.setValue(JSON.stringify(ticket.raw, null, 2));
        PalantirTicketBrowser.editor.gotoLine(1);
        PalantirTicketBrowser.jsonTicket = ticket;
        if (!PalantirTicketBrowser.dialog) {
            PalantirTicketBrowser.dialog = window.mdc.dialog.MDCDialog.attachTo(element);
            PalantirTicketBrowser.dialog.listen("MDCDialog:opened", () => PalantirTicketBrowser.editor.resize());
        }
        PalantirTicketBrowser.dialog.open();
    }

    /**
     * Copy the ticket shown in the JSON dialog, as JSON.
     */
    static async copyJson() {
        const ticket = PalantirTicketBrowser.jsonTicket;
        if (!ticket) {
            return;
        }
        try {
            await navigator.clipboard.writeText(JSON.stringify(ticket.raw, null, 2));
            notyf.success("The ticket JSON is copied.");
        } catch (error) {
            console.debug("The ticket JSON could not be copied", error);
            notyf.error("The ticket JSON could not be copied.");
        }
    }

    /**
     * The actions the context menu of a ticket offers.
     *
     * @param ticket the ticket
     * @returns {Array<object>} each action, with its icon and label, and the endpoint it changes something through
     */
    static menuItems(ticket) {
        return [
            {action: "details", icon: "mdi-card-text-outline", label: "Show Details"},
            {action: "copy", icon: "mdi-content-copy", label: "Copy Ticket Id"},
            {action: "json", icon: "mdi-code-json", label: "Show JSON"},
            ticket.user ? {action: "user", icon: "mdi-account-search-outline", label: `Show Tickets of ${ticket.user}`} : null,
            ticket.prefix === "TGT" && CasActuatorEndpoints.ssoSessions()
                ? {action: "end", icon: "mdi-logout", label: "End Session", danger: true, write: "ssoSessions"} : null
        ].filter(Boolean);
    }

    /**
     * Open the context menu of a ticket in the table, at the given point of the window.
     *
     * @param row the ticket's row
     * @param x where the menu goes, from the left of the window
     * @param y where the menu goes, from the top of the window
     */
    static openMenu(row, x, y) {
        const ticket = PalantirTicketBrowser.tickets.get(row.dataset.ticketKey);
        if (!ticket) {
            return;
        }
        PalantirTicketBrowser.closeMenu(false);
        const escape = escapePalantirMarkup;
        const items = PalantirTicketBrowser.menuItems(ticket);
        const menu = $("<div>", {class: "palantir-context-menu", role: "menu", "aria-label": `Actions for ${PalantirTicketBrowser.mask(ticket.id)}`});
        items.forEach((item, index) => {
            if (item.danger && index > 0) {
                menu.append($("<div>", {class: "palantir-context-menu__divider", role: "separator"}));
            }
            const button = $(`<button type="button" role="menuitem" tabindex="-1" class="palantir-context-menu__item${item.danger ? " is-danger" : ""}">
                <i class="mdi ${item.icon}" aria-hidden="true"></i><span>${escape(item.label)}</span></button>`);
            button.attr("data-ticket-menu-action", item.action);
            if (item.write) {
                button.attr("data-palantir-write", item.write);
            }
            menu.append(button);
        });
        $("body").append(menu);
        applyPalantirEndpointAccess(menu);
        const width = menu.outerWidth();
        const height = menu.outerHeight();
        menu.css({
            left: Math.max(8, Math.min(x, window.innerWidth - width - 8)),
            top: Math.max(8, Math.min(y, window.innerHeight - height - 8))
        });
        PalantirTicketBrowser.menu = {element: menu, row};
        $(row).addClass("is-menu-open");
        menu.on("click", "[data-ticket-menu-action]", event => {
            if (event.currentTarget.disabled) {
                return;
            }
            const action = event.currentTarget.dataset.ticketMenuAction;
            PalantirTicketBrowser.closeMenu(action !== "details" && action !== "json");
            PalantirTicketBrowser.act(action, ticket);
        });
        menu.on("keydown", event => PalantirTicketBrowser.menuKey(event));
        $(document).on("mousedown.ticketMenu", event => {
            if (!$(event.target).closest(".palantir-context-menu").length) {
                PalantirTicketBrowser.closeMenu(false);
            }
        });
        $(window).on("blur.ticketMenu resize.ticketMenu", () => PalantirTicketBrowser.closeMenu(false));
        document.addEventListener("scroll", PalantirTicketBrowser.closeOnScroll, true);
        menu.find("[role='menuitem']:not(:disabled)").first().trigger("focus");
    }

    /**
     * Close the context menu when anything outside it scrolls.
     *
     * @param event the scroll
     */
    static closeOnScroll(event) {
        if (!$(event.target).closest(".palantir-context-menu").length) {
            PalantirTicketBrowser.closeMenu(false);
        }
    }

    /**
     * Move through the context menu with the keyboard: up and down, Home and End, Escape and Tab close it.
     *
     * @param event the key press
     */
    static menuKey(event) {
        const items = PalantirTicketBrowser.menu?.element.find("[role='menuitem']:not(:disabled)").toArray() ?? [];
        const index = items.indexOf(document.activeElement);
        const moves = {
            ArrowDown: (index + 1) % items.length,
            ArrowUp: (index - 1 + items.length) % items.length,
            Home: 0,
            End: items.length - 1
        };
        if (event.key in moves && items.length > 0) {
            event.preventDefault();
            items[moves[event.key]].focus();
        } else if (event.key === "Escape" || event.key === "Tab") {
            event.preventDefault();
            PalantirTicketBrowser.closeMenu(true);
        }
    }

    /**
     * Close the context menu, if it is open.
     *
     * @param refocus whether to put the focus back on the ticket's row
     */
    static closeMenu(refocus) {
        const open = PalantirTicketBrowser.menu;
        if (!open) {
            return;
        }
        PalantirTicketBrowser.menu = null;
        open.element.remove();
        $(open.row).removeClass("is-menu-open");
        $(document).off("mousedown.ticketMenu");
        $(window).off("blur.ticketMenu resize.ticketMenu");
        document.removeEventListener("scroll", PalantirTicketBrowser.closeOnScroll, true);
        if (refocus && document.contains(open.row)) {
            open.row.focus();
        }
    }

    /**
     * Show a ticket beside the table: how long it stays valid, when it was made and used, who it belongs to, what it
     * was issued for, the tickets it granted and what can be done with it.
     *
     * @param key the ticket's key in the table
     */
    static select(key) {
        const ticket = PalantirTicketBrowser.tickets.get(key);
        if (!ticket) {
            return;
        }
        PalantirTicketBrowser.selected = ticket;
        $("#ticketsTable tbody tr").removeClass("is-selected");
        $(`#ticketsTable tbody tr[data-ticket-key="${CSS.escape(key)}"]`).addClass("is-selected");
        const escape = escapePalantirMarkup;
        const now = Date.now();
        const status = PalantirTicketBrowser.status(ticket);
        const total = ticket.expiresAt !== null && ticket.created !== null ? ticket.expiresAt - ticket.created : null;
        const share = total && total > 0 ? Math.max(0, Math.min(100, Math.round((ticket.expiresAt - now) / total * 100))) : null;
        const limits = [
            ticket.live ? `Lives ${PalantirDurations.exact(ticket.live * 1000)}` : null,
            ticket.idle && ticket.idle !== ticket.live ? `Idle limit ${PalantirDurations.exact(ticket.idle * 1000)}` : null,
            ticket.rememberMe ? "Remember Me" : null
        ].filter(Boolean);
        const stat = (label, time) => `<div class="palantir-ticket-panel__stat"><span>${escape(label)}</span>
            <strong title="${time === null ? "" : escape(palantirRecordWhen(new Date(time)))}">${time === null ? "-" : escape(palantirRecordAgo(new Date(time)))}</strong></div>`;
        const initials = String(ticket.user ?? "?").replace(/[^A-Za-z0-9]/g, "").slice(0, 2).toUpperCase() || "?";
        const signedIn = [
            ticket.signedIn ? palantirRecordWhen(new Date(ticket.signedIn)) : null,
            ticket.ipAddress ? ticket.ipAddress : null
        ].filter(Boolean).map(escape).join(" · ");
        const issued = [
            ticket.service ? `<li><i class="mdi mdi-application-outline" aria-hidden="true"></i>${PalantirEntityLinks.service(ticket.service, escape(ticket.service))}</li>` : "",
            ticket.client && ticket.client !== ticket.service ? `<li><i class="mdi mdi-key-outline" aria-hidden="true"></i>Client ${palantirCode(ticket.client)}</li>` : ""
        ].join("");
        const granted = [...ticket.services.map(entry => ({...entry, kind: "ST"})), ...ticket.proxies.map(entry => ({...entry, kind: "PGT"}))];
        const chips = (values, icon) => values.length === 0 ? "" : `<div class="palantir-ticket-panel__chips">${values
            .map(value => `<span class="palantir-ticket-panel__chip">${icon ? `<i class="mdi ${icon}" aria-hidden="true"></i>` : ""}${escape(value)}</span>`)
            .join("")}</div>`;
        const tgt = ticket.prefix === "TGT";
        $("#ticketDetailBody").html(`
            <header class="palantir-ticket-panel__head">
                <div class="palantir-ticket-panel__kind">${PalantirTicketBrowser.badge(ticket.prefix)}
                    <span>${escape(PalantirTicketBrowser.kindName(ticket.prefix))}</span></div>
                <button type="button" class="palantir-icon-button" data-ticket-action="close" title="Close" aria-label="Close the Ticket">
                    <i class="mdi mdi-close" aria-hidden="true"></i></button>
            </header>
            <div class="palantir-ticket-panel__id">
                <code title="Shortened; copy it to get the whole id">${escape(PalantirTicketBrowser.mask(ticket.id))}</code>
                <button type="button" class="palantir-icon-button" data-ticket-action="copy" title="Copy the whole ticket id"
                        aria-label="Copy the Whole Ticket Id"><i class="mdi mdi-content-copy" aria-hidden="true"></i></button>
            </div>
            <section class="palantir-ticket-panel__status ${status.state}" aria-label="Validity">
                <div class="palantir-ticket-panel__state"><i class="mdi ${status.icon}" aria-hidden="true"></i>
                    <strong>${escape(status.title)}</strong><span>${escape(status.detail)}</span></div>
                ${share === null ? "" : `<div class="palantir-ticket-panel__meter" role="progressbar" aria-label="Time left"
                    aria-valuemin="0" aria-valuemax="100" aria-valuenow="${share}"><span style="width: ${share}%"></span></div>`}
                ${limits.length === 0 ? "" : `<div class="palantir-ticket-panel__limits">${limits.map(limit => `<span>${escape(limit)}</span>`).join("")}</div>`}
            </section>
            <div class="palantir-ticket-panel__stats">
                ${stat("Created", ticket.created)}
                ${stat("Last Used", ticket.lastUsed)}
                <div class="palantir-ticket-panel__stat"><span>Uses</span><strong>${escape(ticket.uses)}</strong></div>
            </div>
            ${ticket.user ? `
            <section class="palantir-ticket-panel__section">
                <h5>Signed In As</h5>
                <div class="palantir-ticket-panel__user">
                    <span class="palantir-ticket-panel__avatar" aria-hidden="true">${escape(initials)}</span>
                    <div>${PalantirEntityLinks.user(ticket.user, escape(ticket.user))}${signedIn ? `<small>${signedIn}</small>` : ""}</div>
                </div>
                ${chips(ticket.methods, "mdi-shield-key-outline")}
            </section>` : ""}
            ${issued || ticket.scopes.length > 0 ? `
            <section class="palantir-ticket-panel__section">
                <h5>Issued For</h5>
                <ul class="palantir-ticket-panel__list">${issued}</ul>
                ${chips(ticket.scopes)}
            </section>` : ""}
            ${granted.length === 0 ? "" : `
            <section class="palantir-ticket-panel__section">
                <h5>Tickets It Granted <span class="palantir-ticket-panel__count">${granted.length}</span></h5>
                <ul class="palantir-ticket-panel__list">${granted.map(entry => `<li>${PalantirTicketBrowser.badge(entry.kind)}
                    <code>${escape(PalantirTicketBrowser.mask(entry.id))}</code>
                    ${entry.url ? PalantirEntityLinks.service(entry.url, escape(entry.url)) : ""}</li>`).join("")}</ul>
            </section>`}
            <footer class="palantir-ticket-panel__actions">
                <button type="button" class="palantir-button" data-ticket-action="json"><i class="mdi mdi-code-json" aria-hidden="true"></i>Show JSON</button>
                ${tgt && CasActuatorEndpoints.ssoSessions() ? `<button type="button" class="palantir-button is-danger" data-ticket-action="end"
                    data-palantir-write="ssoSessions"><i class="mdi mdi-logout" aria-hidden="true"></i>End Session</button>` : ""}
            </footer>`);
        $("#ticketDetail").prop("hidden", false);
    }

    static async act(action, ticket = PalantirTicketBrowser.selected) {
        if (!ticket) {
            return;
        }
        if (action === "details") {
            PalantirTicketBrowser.select(ticket.key);
        } else if (action === "user") {
            PalantirTicketBrowser.choose(ticket.prefix);
            $("#ticket").val("");
            $("#ticketUsername").val(ticket.user ?? "");
            await PalantirTicketBrowser.search();
        } else if (action === "close") {
            PalantirTicketBrowser.selected = null;
            $("#ticketsTable tbody tr").removeClass("is-selected");
            $("#ticketDetail").prop("hidden", true);
        } else if (action === "copy") {
            try {
                await navigator.clipboard.writeText(ticket.id);
                notyf.success("The ticket id is copied.");
            } catch (error) {
                console.debug("The ticket id could not be copied", error);
                notyf.error("The ticket id could not be copied.");
            }
        } else if (action === "json") {
            PalantirTicketBrowser.showJson(ticket);
        } else if (action === "end") {
            const answer = await PalantirDialogs.confirm({
                title: `End This Single Sign-On Session${ticket.user ? ` of ${ticket.user}` : ""}?`,
                text: "The user has to sign in again to every application.",
                confirmButtonText: "End Session",
                denyButtonText: "Cancel"
            });
            if (!answer.isConfirmed) {
                return;
            }
            try {
                await $.ajax({url: `${CasActuatorEndpoints.ssoSessions()}/${encodeURIComponent(ticket.id)}`, type: "DELETE",
                    contentType: "application/x-www-form-urlencoded"});
                notyf.success("The single sign-on session is ended.");
                await PalantirTicketBrowser.search();
                PalantirTicketBrowser.count();
            } catch (xhr) {
                if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                    displayBanner(xhr);
                }
            }
        }
    }
}

/**
 * Look a ticket up on the Ticket Registry tab, as if its id was entered there with its type, the definition whose
 * prefix the id starts with, chosen.
 *
 * @param id the ticket id
 * @returns {Promise<void>} resolved once the lookup was started
 */
async function lookUpPalantirTicket(id) {
    try {
        await palantirTicketCatalog;
    } catch (error) {
        console.debug("The ticket catalog could not be read", error);
    }
    const tabs = $("#tickets-tabs");
    if (tabs.data("ui-tabs")) {
        tabs.tabs("option", "active", 0);
    }
    const ticket = String(id);
    const prefix = $("#ticketType option").toArray().map(option => option.value)
        .filter(value => value !== "" && ticket.startsWith(`${value}-`))
        .sort((first, second) => second.length - first.length)[0];
    if (prefix) {
        $("#ticketType").val(prefix);
    }
    $("#ticketUsername").val("");
    $("#ticket").val(ticket).trigger("input");
    await PalantirTicketBrowser.search();
}
