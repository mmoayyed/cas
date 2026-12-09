let palantirTicketDefinitions = null;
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
        $("#ticketDefinitions").empty();

        if (entries.length === 0) {
            setTicketCardsStatus("#ticketCatalogStatus", "mdi-ticket-outline", "No ticket definitions are available.");
            return;
        }

        setTicketCardsStatus("#ticketCatalogStatus", "", "");
        for (const entry of entries) {
            const item = $("<li>", {
                class: "mdc-list-item",
                "data-value": ticketCardText(entry?.prefix, ""),
                role: "option"
            });
            item.append($("<span>", {class: "mdc-list-item__ripple"}));
            item.append($("<span>", {class: "mdc-list-item__text"}).text(ticketCardText(entry?.apiClass)));
            $("#ticketDefinitions").append(item);

            cards.append(createTicketCard({
                title: entry?.prefix,
                subtitle: ticketCardText(entry?.apiClass),
                badge: "Definition",
                icon: "mdi-ticket-confirmation",
                variant: "catalog",
                data: entry
            }));
        }

        palantirTicketDefinitions = palantirTicketDefinitions ?? new mdc.select.MDCSelect(document.getElementById("ticketDefinitionsSelect"));
        palantirTicketDefinitions.layoutOptions?.();
        palantirTicketDefinitions.selectedIndex = 0;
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
        $("#ticketCount").selectmenu({width: 90});
        $("#fmTicketSearch").off("submit").on("submit", event => {
            event.preventDefault();
            PalantirTicketBrowser.search();
        });
        $("#ticketTypeCounts").off("click").on("click", "[data-ticket-prefix]", event => {
            PalantirTicketBrowser.choose(event.currentTarget.dataset.ticketPrefix);
            $("#ticket").val("");
            PalantirTicketBrowser.search();
        });
        $("#ticketDetail").off("click").on("click", "[data-ticket-action]", event => PalantirTicketBrowser.act(event.currentTarget.dataset.ticketAction));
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
        return String($("#ticketDefinitions .mdc-list-item--selected").attr("data-value") ?? "").trim();
    }

    static choose(prefix) {
        const prefixes = $("#ticketDefinitions li").toArray().map(item => String($(item).attr("data-value") ?? ""));
        const index = prefixes.indexOf(prefix);
        if (palantirTicketDefinitions && index >= 0) {
            palantirTicketDefinitions.selectedIndex = index;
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
        const read = tickets.length === count && !id ? ` (the first ${count} the registry returned)` : "";
        $("#ticketResultsSummary").text(tickets.length === 0
            ? `No ${type} ticket${id ? " has this id" : username ? ` of ${username}` : ""}.`
            : `${tickets.length.toLocaleString()} ${type} ${tickets.length === 1 ? "ticket" : "tickets"}${username && !id ? ` of ${username}` : ""}${read}.`);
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
        const policy = ticket?.expirationPolicy ?? {};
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
            rememberMe: /RememberMe/i.test(String(policy["@class"] ?? "")),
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
     * Show a ticket beside the table: its facts, the time it has left, the tickets it granted and what can be done
     * with it.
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
        const total = ticket.expiresAt !== null && ticket.created !== null ? ticket.expiresAt - ticket.created : null;
        const share = total && total > 0 ? Math.max(0, Math.min(100, Math.round((ticket.expiresAt - now) / total * 100))) : null;
        const attributes = ticket.authentication?.attributes ?? {};
        const first = value => [].concat(value ?? [])[0];
        const facts = [
            ["User", ticket.user ? PalantirEntityLinks.user(ticket.user, escape(ticket.user)) : null],
            ["Service", ticket.service ? PalantirEntityLinks.service(ticket.service, escape(ticket.service)) : null],
            ["Scopes", ticket.scopes.length > 0 ? escape(ticket.scopes.join(" ")) : null],
            ["Signed In", ticket.authentication?.authenticationDate
                ? escape(palantirRecordWhen(palantirRecordDate(ticket.authentication.authenticationDate))) : null],
            ["Methods", first(attributes.successfulAuthenticationHandlers) ? escape([].concat(attributes.successfulAuthenticationHandlers).join(", ")) : null],
            ["IP Address", first(attributes.clientIpAddress) ? palantirCode(first(attributes.clientIpAddress)) : null],
            ["Created", ticket.created ? escape(palantirRecordWhen(new Date(ticket.created))) : null],
            ["Uses", escape(ticket.uses)]
        ].filter(([, value]) => value !== null && value !== undefined && value !== "");
        const granted = [...ticket.services.map(entry => ({...entry, kind: "ST"})), ...ticket.proxies.map(entry => ({...entry, kind: "PGT"}))];
        const tgt = ticket.prefix === "TGT";
        $("#ticketDetailBody").html(`
            ${PalantirTicketBrowser.badge(ticket.prefix)}
            <h4><code title="Shortened; Copy copies the whole id">${escape(PalantirTicketBrowser.mask(ticket.id))}</code>
                <button type="button" class="palantir-button" data-ticket-action="copy" title="Copy the whole ticket id">Copy</button></h4>
            ${share === null ? "" : `<div class="palantir-tickets__meter ${share <= 20 ? "is-low" : ""}" role="progressbar" aria-label="Time left"
                aria-valuemin="0" aria-valuemax="100" aria-valuenow="${share}"><span style="width: ${share}%"></span></div>`}
            <p class="palantir-tickets__hint">${PalantirTicketBrowser.expires(ticket)}${ticket.live ? ` · lives at most ${escape(PalantirDurations.span(ticket.live * 1000))}` : ""}${ticket.idle && ticket.idle !== ticket.live ? ` · idle limit ${escape(PalantirDurations.span(ticket.idle * 1000))}` : ""}${ticket.lastUsed ? ` · last used ${escape(palantirRecordAgo(new Date(ticket.lastUsed)))}` : ""}</p>
            <dl class="palantir-tickets__facts">${facts.map(([name, value]) => `<dt>${escape(name)}</dt><dd>${value}</dd>`).join("")}</dl>
            ${granted.length === 0 ? "" : `
                <div class="palantir-tickets__section-label">Tickets It Granted</div>
                <ul class="palantir-tickets__granted">${granted.map(entry => `<li>${PalantirTicketBrowser.badge(entry.kind)}
                    <code>${escape(PalantirTicketBrowser.mask(entry.id))}</code>
                    ${entry.url ? PalantirEntityLinks.service(entry.url, escape(entry.url)) : ""}</li>`).join("")}</ul>`}
            <div class="palantir-tickets__detail-actions">
                ${tgt && CasActuatorEndpoints.ssoSessions() ? `<button type="button" class="palantir-button is-danger" data-ticket-action="end"
                    data-palantir-write="ssoSessions">End Session</button>` : ""}
                <button type="button" class="palantir-button" data-ticket-action="json">Show JSON</button>
            </div>`);
        $("#ticketJson").prop("hidden", true);
        $("#ticketDetail").prop("hidden", false);
    }

    static async act(action) {
        const ticket = PalantirTicketBrowser.selected;
        if (!ticket) {
            return;
        }
        if (action === "copy") {
            try {
                await navigator.clipboard.writeText(ticket.id);
                notyf.success("The ticket id is copied.");
            } catch (error) {
                console.debug("The ticket id could not be copied", error);
                notyf.error("The ticket id could not be copied.");
            }
        } else if (action === "json") {
            const json = $("#ticketJson");
            json.prop("hidden", !json.prop("hidden"));
            if (!json.prop("hidden")) {
                PalantirTicketBrowser.editor ??= initializeAceEditor("ticketEditor");
                PalantirTicketBrowser.editor.setReadOnly(true);
                PalantirTicketBrowser.editor.setValue(JSON.stringify(ticket.raw, null, 2));
                PalantirTicketBrowser.editor.gotoLine(1);
                PalantirTicketBrowser.editor.resize();
            }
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
    const prefixes = $("#ticketDefinitions li").toArray().map(item => String($(item).attr("data-value") ?? ""));
    const index = prefixes.findIndex(prefix => prefix !== "" && ticket.startsWith(`${prefix}-`));
    if (palantirTicketDefinitions && index >= 0) {
        palantirTicketDefinitions.selectedIndex = index;
    }
    $("#ticketUsername").val("");
    $("#ticket").val(ticket).trigger("input");
    await PalantirTicketBrowser.search();
}
