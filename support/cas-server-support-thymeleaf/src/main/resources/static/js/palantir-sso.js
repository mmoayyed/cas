/**
 * The Sessions page: the single sign-on sessions of a user, which can be viewed and ended one by one, for the user or
 * for everyone, and the Spring sessions of a user.
 */
async function initializeSsoSessionOperations() {
    PalantirSsoSessions.createDialogTables();
    PalantirSpringSessions.createTables();
    PalantirSsoSessions.createTable();
    placePalantirRecordCards("ssoSessionsTable", "ssoSessionsCards", "Search for a username to see their sessions.");
    placePalantirRecordCards("springSessionsTable", "springSessionsCards", "Search for a username to see their sessions.");
    PalantirSpringSessions.bindMenu();
    PalantirSsoSessions.bindMenu();
    PalantirSpringSessions.bindSearch();
    PalantirSsoSessions.bindButtons();
}

/**
 * A short description of the browser and system behind a user agent, and the kind of device it runs on.
 *
 * @param {string} userAgent the user agent
 * @returns {{device: string, icon: string, summary: string}} the device kind, its icon and the description
 */
function describePalantirUserAgent(userAgent) {
    const agent = String(userAgent ?? "");
    if (agent === "") {
        return {device: "unknown", icon: "mdi-devices", summary: "Unknown browser"};
    }
    const browsers = [[/Edg\//, "Edge"], [/OPR\/|Opera/, "Opera"], [/Firefox\//, "Firefox"], [/Chrome\/|CriOS\//, "Chrome"],
        [/Safari\//, "Safari"], [/curl\//i, "curl"], [/HeadlessChrome/, "Headless Chrome"]];
    const systems = [[/iPhone|iPad|iPod/, "iOS"], [/Android/, "Android"], [/Windows/, "Windows"],
        [/Mac OS X|Macintosh/, "macOS"], [/CrOS/, "ChromeOS"], [/Linux/, "Linux"]];
    const browser = browsers.find(([pattern]) => pattern.test(agent))?.[1];
    const system = systems.find(([pattern]) => pattern.test(agent))?.[1];
    const tablet = /iPad|Tablet/.test(agent) || (/Android/.test(agent) && !/Mobile/.test(agent));
    const mobile = !tablet && /Mobile|iPhone|Android/.test(agent);
    const summary = browser && system ? `${browser} on ${system}` : browser ?? system ?? agent.split(/[\s/]/)[0];
    return tablet
        ? {device: "tablet", icon: "mdi-tablet", summary}
        : mobile ? {device: "mobile", icon: "mdi-cellphone", summary} : {device: "desktop", icon: "mdi-monitor", summary};
}

/**
 * The single sign-on sessions of a user: a table with a card per session, the details and applications of one session
 * in a dialog, and the ways to end sessions.
 */
class PalantirSsoSessions {
    static table = null;

    static applications = null;

    static details = null;

    static createDialogTables() {
        PalantirSsoSessions.applications = palantirDataTable($("#ssoSessionApplicationsTable"));
        PalantirSsoSessions.details = palantirDataTable($("#ssoSessionDetailsTable"));
    }

    static createTable() {
        PalantirSsoSessions.table = palantirDataTable($("#ssoSessionsTable"), {
            deferRender: true,
            columnDefs: [
                {visible: false, targets: 6, render: palantirTextColumn}
            ],
            drawCallback: function () {
                renderPalantirRecordCards(this.api(), "ssoSessionsCards", PalantirSsoSessions.card,
                    username => username === "" ? "Every single sign-on session was removed." : `No single sign-on sessions were found for ${username}.`);
            }
        });
    }

    static bindMenu() {
        initializeDataTableContextMenu({
            table: PalantirSsoSessions.table,
            selector: "#ssoSessionsTable tbody tr",
            cards: "ssoSessionsCards",
            items: {
                view: {name: "View SSO Session Details", icon: contextMenuIcon("mdi-account-eye")},
                copy: {name: "Copy Ticket Granting Ticket", icon: contextMenuIcon("mdi-content-copy")},
                remove: {name: "Remove SSO Session", write: "ssoSessions", icon: contextMenuIcon("mdi-delete")}
            },
            callback: (key, context) => {
                if (key === "view") {
                    PalantirSsoSessions.view(context.rowData);
                } else if (key === "copy") {
                    copyToClipboard(context.rowData.ticketGrantingTicket);
                } else if (key === "remove") {
                    PalantirSsoSessions.remove(context.rowData.ticketGrantingTicket);
                }
            }
        });
    }

    static bindButtons() {
        $("#removeSsoSessionButton").off().on("click", () => PalantirSsoSessions.removeAllOfUser());
        $("button[name=ssoSessionButton]").off().on("click", () => PalantirSsoSessions.search());
        $("button[name=removeAllSsoSessionsButton]").off().on("click", () => PalantirSsoSessions.removeAll());
    }

    /**
     * Look up the sessions of the username in the form and show them.
     *
     * @returns {Promise<boolean>} false, so the form is not submitted
     */
    static async search() {
        if (!CasActuatorEndpoints.ssoSessions()) {
            return false;
        }
        if (!document.getElementById("fmSsoSessions").reportValidity()) {
            return false;
        }
        const username = $("#ssoSessionUsername").val();
        const {answered, value: response} = await PalantirBusy.during({
            region: "#ssosessions-tab",
            after: "#fmSsoSessions",
            button: "button[name=ssoSessionButton]",
            label: `Looking up the single sign-on sessions of ${username}`,
            failure: `The single sign-on sessions of ${username} could not be read`,
            showing: () => $("#ssoSessionsCards").data("searched") ? `the single sign-on sessions of ${$("#ssoSessionsCards").data("searched")}` : null,
            request: () => $.ajax({
                url: `${CasActuatorEndpoints.ssoSessions()}/users/${encodeURIComponent(username)}`,
                type: "GET",
                contentType: "application/x-www-form-urlencoded"
            })
        });
        if (answered) {
            PalantirSsoSessions.table.clear();
            PalantirSsoSessions.applications.clear();
            response.activeSsoSessions.forEach(session => PalantirSsoSessions.table.row.add(PalantirSsoSessions.row(session)));
            $("#ssoSessionsCards").data("searched", username);
            PalantirSsoSessions.table.draw();
        }
        return false;
    }

    static row(session) {
        const attributes = {
            principal: session.principal_attributes,
            authentication: session.authentication_attributes
        };
        const services = Object.fromEntries(Object.entries(session.authenticated_services).map(([key, value]) => [key, {id: value.id}]));
        return {
            0: palantirCode(session.authentication_date),
            1: palantirCode(session.ticket_granting_ticket),
            2: palantirCode(session.authentication_attributes?.clientIpAddress?.[0]),
            3: palantirCode(session.authentication_attributes?.userAgent?.[0]),
            4: palantirCode(session.number_of_uses),
            5: palantirCode(session.remember_me),
            6: JSON.stringify(attributes),
            ticketGrantingTicket: session.ticket_granting_ticket,
            attributes,
            services,
            record: session
        };
    }

    /**
     * Show the applications and the principal and authentication attributes of a session in its dialog.
     *
     * @param rowData the session's row
     */
    static view(rowData) {
        const {applications, details} = PalantirSsoSessions;
        applications.clear();
        details.clear();
        for (const [key, value] of Object.entries(rowData.services)) {
            applications.row.add({0: palantirCode(key), 1: palantirCode(value.id)});
        }
        for (const [kind, values] of [["Principal", rowData.attributes.principal], ["Authentication", rowData.attributes.authentication]]) {
            for (const [key, value] of Object.entries(values)) {
                details.row.add({0: palantirCode(kind), 1: palantirCode(key), 2: palantirCode(value)});
            }
        }
        details.draw();
        applications.draw();
        mdc.dialog.MDCDialog.attachTo(document.getElementById("ssoSession-dialog")).open();
    }

    static remove(ticket) {
        PalantirSsoSessions.confirmDelete({
            title: "Are you sure you want to delete this session?",
            text: "Once deleted, you may not be able to recover this session."
        }, `/${encodeURIComponent(ticket)}`,
        () => removePalantirRows(PalantirSsoSessions.table.rows((index, data) => data.ticketGrantingTicket === ticket)));
    }

    /**
     * Ask, then end every single sign-on session of the username in the form.
     *
     * @returns {boolean|undefined} false when the form is not valid, so it is not submitted
     */
    static removeAllOfUser() {
        if (!CasActuatorEndpoints.ssoSessions()) {
            return undefined;
        }
        if (!document.getElementById("fmSsoSessions").reportValidity()) {
            return false;
        }
        let username = "";
        PalantirSsoSessions.confirmDelete({
            title: "Are you sure you want to delete all sessions for the user?",
            text: "Once deleted, you may not be able to recover this and user's SSO session will be removed."
        }, () => {
            username = $("#ssoSessionUsername").val();
            return `/users/${encodeURIComponent(username)}`;
        }, () => {
            $("#ssoSessionsCards").data("searched", username);
            PalantirSsoSessions.table.clear().draw();
        });
        return undefined;
    }

    static removeAll() {
        if (!CasActuatorEndpoints.ssoSessions()) {
            return;
        }
        PalantirSsoSessions.confirmDelete({
            title: "Are you sure you want to delete all sessions for all users?",
            text: "Once deleted, you may not be able to recover and ALL sso sessions for ALL users will be removed."
        }, "", () => {
            $("#ssoSessionsCards").data("searched", "");
            PalantirSsoSessions.table.clear().draw();
        });
    }

    /**
     * Ask, then delete single sign-on sessions.
     *
     * @param question the confirmation's title and text
     * @param path what follows the endpoint, or a function that answers it once confirmed
     * @param done what to do once CAS deleted them
     */
    static confirmDelete(question, path, done) {
        PalantirDialogs.confirm(question).then(result => {
            if (result.isConfirmed) {
                $.ajax({
                    url: `${CasActuatorEndpoints.ssoSessions()}${typeof path === "function" ? path() : path}`,
                    type: "DELETE",
                    contentType: "application/x-www-form-urlencoded",
                    success: () => done(),
                    error: (xhr, status, error) => {
                        console.error("Error fetching data:", error);
                        displayBanner(xhr);
                    }
                });
            }
        });
    }

    /**
     * One single sign-on session as a card: when and from where the user signed in, how the session was used, and
     * the applications it reached.
     *
     * @param {object} session the session as the endpoint answers it
     * @returns {string} the card markup
     */
    static card(session) {
        const authentication = session.authentication_attributes ?? {};
        const date = palantirRecordDate(session.authentication_date);
        const agent = describePalantirUserAgent(authentication.userAgent?.[0]);
        const ticket = String(session.ticket_granting_ticket ?? "");
        const uses = Number(session.number_of_uses ?? 0);
        const applications = Object.keys(session.authenticated_services ?? {});
        const rememberMe = String(session.remember_me) === "true";
        const method = [].concat(authentication.authenticationMethod ?? authentication.successfulAuthenticationHandlers ?? [])[0];
        const clientIp = authentication.clientIpAddress?.[0];
        const principal = session.authenticated_principal;
        const details = [["User", principal, "", palantirHtml.raw(PalantirEntityLinks.user(principal))], ["Signed In", palantirRecordWhen(date), "is-text"],
            ["Method", method, ""], ["Ticket", ticket, "is-wrap", palantirHtml.raw(PalantirEntityLinks.ticket(ticket))]]
            .filter(([, value]) => value !== undefined && value !== null && String(value).trim() !== "");
        const shown = applications.slice(0, 3);
        return palantirHtml`
        <article class="palantir-record-card is-sso" aria-label="Session signed in ${palantirRecordWhen(date)}">
            <header class="palantir-record-card__head">
                <span class="palantir-protocol-badge is-sso" title="${agent.device}"><i class="mdi ${agent.icon}" aria-hidden="true"></i></span>
                <div class="palantir-record-card__title">
                    <h4 title="${palantirRecordWhen(date)}">Signed in ${palantirRecordAgo(date)}</h4>
                    <p title="${authentication.userAgent?.[0] ?? ""}">${agent.summary}${clientIp && palantirHtml` · ${clientIp}`}</p>
                </div>
            </header>
            <ul class="palantir-record-card__flags">
                <li class="is-on"><i class="mdi mdi-counter" aria-hidden="true"></i>${uses} ${uses === 1 ? "use" : "uses"}</li>
                <li class="is-on"><i class="mdi mdi-apps" aria-hidden="true"></i>${applications.length} ${applications.length === 1 ? "application" : "applications"}</li>
                <li class="${rememberMe ? "is-on" : ""}">
                    <i class="mdi ${rememberMe ? "mdi-check-circle" : "mdi-minus-circle-outline"}" aria-hidden="true"></i>Remember me<span class="palantir-sr-only">: ${rememberMe ? "yes" : "no"}</span>
                </li>
            </ul>
            ${shown.length > 0 && palantirHtml`
                <p class="palantir-record-card__label">Applications</p>
                <ul class="palantir-record-card__apps">
                    ${shown.map(url => palantirHtml`<li title="${url}"><i class="mdi mdi-web" aria-hidden="true"></i>${palantirHtml.raw(PalantirEntityLinks.service(url, palantirHtml`<span>${url}</span>`))}</li>`)}
                    ${applications.length > shown.length && palantirHtml`<li class="is-more">and ${applications.length - shown.length} more</li>`}
                </ul>`}
            ${details.length > 0 && palantirHtml`<dl class="palantir-record-card__details">${details.map(([label, value, style, markup]) => palantirHtml`
                <div><dt>${label}</dt><dd class="${style}" title="${value}">${markup ?? value}</dd></div>`)}</dl>`}
            <footer class="palantir-record-card__actions">
                <button type="button" class="palantir-button" data-palantir-card-action="view">
                    <i class="mdi mdi-account-eye-outline" aria-hidden="true"></i>Details
                </button>
                ${palantirRecordCardMenuButton(`the session signed in ${palantirRecordAgo(date)}`)}
            </footer>
        </article>`;
    }
}

/**
 * The Spring sessions of a user: a table with a card per session, the attributes of one session in a dialog, and
 * ending a session.
 */
class PalantirSpringSessions {
    static table = null;

    static details = null;

    static byId = new Map();

    static createTables() {
        PalantirSpringSessions.table = palantirDataTable($("#springSessionsTable"), {
            drawCallback: function () {
                renderPalantirRecordCards(this.api(), "springSessionsCards", PalantirSpringSessions.card,
                    username => `No Spring sessions were found for ${username}.`);
            }
        });
        PalantirSpringSessions.details = palantirDataTable($("#springSessionDetailsTable"));
    }

    static bindMenu() {
        initializeDataTableContextMenu({
            table: PalantirSpringSessions.table,
            selector: "#springSessionsTable tbody tr",
            cards: "springSessionsCards",
            items: {
                view: {name: "View Spring Session Details", icon: contextMenuIcon("mdi-eye")},
                remove: {name: "Remove Spring Session", write: "sessions", icon: contextMenuIcon("mdi-delete")}
            },
            callback: (key, context) => {
                const id = context.rowData.sessionId;
                if (key === "view") {
                    PalantirSpringSessions.view(id);
                } else if (key === "remove") {
                    PalantirSpringSessions.remove(id);
                }
            }
        });
    }

    static bindSearch() {
        $("#springSessionsButton").off().on("click", () => PalantirSpringSessions.search());
    }

    /**
     * Look up the Spring sessions of the username in the form and show them.
     *
     * @returns {Promise<boolean>} false, so the form is not submitted
     */
    static async search() {
        if (!CasActuatorEndpoints.sessions()) {
            return false;
        }
        if (!document.getElementById("fmSpringSessions").reportValidity()) {
            return false;
        }
        const username = $("#springSessionUsername").val();
        const {answered, value: response} = await PalantirBusy.during({
            region: "#springsession-tab",
            after: "#fmSpringSessions",
            button: "#springSessionsButton",
            label: `Looking up the Spring sessions of ${username}`,
            failure: `The Spring sessions of ${username} could not be read`,
            showing: () => $("#springSessionsCards").data("searched") ? `the Spring sessions of ${$("#springSessionsCards").data("searched")}` : null,
            request: () => $.ajax({
                url: `${CasActuatorEndpoints.sessions()}?username=${encodeURIComponent(username)}`,
                type: "GET",
                contentType: "application/x-www-form-urlencoded"
            })
        });
        if (answered) {
            PalantirSpringSessions.table.clear();
            PalantirSpringSessions.byId.clear();
            for (const session of response.sessions) {
                PalantirSpringSessions.byId.set(session.id, session);
                PalantirSpringSessions.table.row.add(PalantirSpringSessions.row(session));
            }
            $("#springSessionsCards").data("searched", username);
            PalantirSpringSessions.table.draw();
        }
        return false;
    }

    static row(session) {
        return {
            0: palantirCode(session.id),
            1: palantirCode(session.creationTime),
            2: palantirCode(session.lastAccessedTime),
            3: palantirCode(PalantirSpringSessions.idleTime(session)),
            4: palantirCode(PalantirSpringSessions.duration(PalantirSpringSessions.maxInactive(session))),
            5: palantirCode(PalantirSpringSessions.attributes(session).length),
            sessionId: session.id,
            record: session
        };
    }

    /**
     * Show the attribute names of a session in its dialog: those of the search at once, then those CAS answers for the
     * session alone.
     *
     * @param id the session id
     */
    static view(id) {
        const session = PalantirSpringSessions.byId.get(id);
        PalantirSpringSessions.showDetails(session);
        mdc.dialog.MDCDialog.attachTo(document.getElementById("springSession-dialog")).open();
        $.get(`${CasActuatorEndpoints.sessions()}/${encodeURIComponent(id)}`, response => {
            const detailed = response.session ?? response;
            detailed.id ??= id;
            PalantirSpringSessions.byId.set(id, detailed);
            PalantirSpringSessions.showDetails(detailed);
        }).fail(() => PalantirSpringSessions.showDetails(session));
    }

    static showDetails(session) {
        const details = PalantirSpringSessions.details;
        details.clear();
        if (session) {
            PalantirSpringSessions.attributes(session).forEach(attribute => details.row.add({0: palantirCode(attribute)}));
        }
        details.draw();
        $("#springSession-dialog-title").text(`Spring Session Details: ${session?.id ?? ""}`);
    }

    static remove(id) {
        PalantirDialogs.confirm({
            title: "Are you sure you want to delete this session?",
            text: "Once deleted, you may not be able to recover this session."
        }).then(result => {
            if (result.isConfirmed) {
                $.ajax({
                    url: `${CasActuatorEndpoints.sessions()}/${encodeURIComponent(id)}`,
                    type: "DELETE",
                    contentType: "application/x-www-form-urlencoded",
                    success: () => removePalantirRows(PalantirSpringSessions.table.rows((index, data) => data.sessionId === id)),
                    error: (xhr, status, error) => {
                        console.error("Error fetching data:", error);
                        displayBanner(xhr);
                    }
                });
            }
        });
    }

    /**
     * A duration as a clock, such as <code>00:30:00</code>, from seconds or an ISO-8601 duration; a dash when there is
     * none, and the value as it is when it is neither.
     *
     * @param value the duration
     * @returns {string} the text
     */
    static duration(value) {
        const millis = PalantirDurations.millis(value, 1000);
        if (millis !== null) {
            return PalantirDurations.clock(millis);
        }
        return value === undefined || value === null || value === "" ? "—" : String(value);
    }

    static idleTime(session) {
        const lastAccessed = Date.parse(session.lastAccessedTime);
        if (!Number.isFinite(lastAccessed)) {
            return "—";
        }
        return PalantirSpringSessions.duration(Math.max(0, Math.floor((Date.now() - lastAccessed) / 1000)));
    }

    static maxInactive(session) {
        return session.maxInactiveInterval
            ?? session.maxInactiveIntervalInSeconds
            ?? session.maxInactiveSeconds
            ?? session.maxInactiveTime;
    }

    static attributes(session) {
        if (session.attributes && typeof session.attributes === "object") {
            return Object.keys(session.attributes);
        }
        if (session.sessionAttributes && typeof session.sessionAttributes === "object") {
            return Object.keys(session.sessionAttributes);
        }
        const names = session.attributeNames ?? [];
        return Array.isArray(names) ? names : [];
    }

    static meter(session) {
        const accessed = palantirRecordDate(session.lastAccessedTime);
        const maxInactive = PalantirDurations.millis(PalantirSpringSessions.maxInactive(session), 1000);
        const idle = accessed ? Math.max(0, Date.now() - accessed.getTime()) : null;
        if (maxInactive === null || maxInactive <= 0 || idle === null) {
            return "";
        }
        const left = Math.max(0, maxInactive - idle);
        const expired = left < 1000;
        const share = expired ? 0 : Math.round(left / maxInactive * 100);
        const state = expired ? "is-expired" : share <= 20 ? "is-low" : "";
        return palantirHtml`
            <div class="palantir-record-card__meter ${state}">
                <div class="palantir-record-card__meter-label">
                    <span>${expired ? "Idle for longer than allowed" : "Expires if idle for"}</span>
                    <strong>${expired ? "Expired" : PalantirDurations.clock(left)}</strong>
                </div>
                <div class="palantir-record-card__meter-track" role="progressbar" aria-label="Time left before the session expires"
                     aria-valuemin="0" aria-valuemax="100" aria-valuenow="${share}">
                    <div class="palantir-record-card__meter-fill" data-palantir-style="width: ${share}%"></div>
                </div>
            </div>`;
    }

    /**
     * One Spring session as a card: when it started and was last used, and how long it has left before it expires
     * for being idle.
     *
     * @param {object} session the session as the endpoint answers it
     * @returns {string} the card markup
     */
    static card(session) {
        const id = String(session.id ?? "");
        const created = palantirRecordDate(session.creationTime);
        const accessed = palantirRecordDate(session.lastAccessedTime);
        const attributes = PalantirSpringSessions.attributes(session).length;
        return palantirHtml`
        <article class="palantir-record-card is-spring" aria-label="Spring session ${id}">
            <header class="palantir-record-card__head">
                <span class="palantir-protocol-badge is-spring" title="Spring session"><i class="mdi mdi-leaf" aria-hidden="true"></i></span>
                <div class="palantir-record-card__title">
                    <h4 title="${id}">${id}</h4>
                    <p>Started ${palantirRecordAgo(created)} · last used ${palantirRecordAgo(accessed)}</p>
                </div>
            </header>
            <ul class="palantir-record-card__flags">
                <li class="is-on"><i class="mdi mdi-timer-sand" aria-hidden="true"></i>Idle ${PalantirSpringSessions.idleTime(session)}</li>
                <li class="is-on"><i class="mdi mdi-clock-outline" aria-hidden="true"></i>Limit ${PalantirSpringSessions.duration(PalantirSpringSessions.maxInactive(session))}</li>
                <li class="${attributes > 0 ? "is-on" : ""}"><i class="mdi mdi-format-list-bulleted" aria-hidden="true"></i>${attributes} ${attributes === 1 ? "attribute" : "attributes"}</li>
            </ul>
            ${PalantirSpringSessions.meter(session)}
            <dl class="palantir-record-card__details">
                <div><dt>Started</dt><dd class="is-text">${palantirRecordWhen(created)}</dd></div>
                <div><dt>Last used</dt><dd class="is-text">${palantirRecordWhen(accessed)}</dd></div>
            </dl>
            <footer class="palantir-record-card__actions">
                <button type="button" class="palantir-button" data-palantir-card-action="view">
                    <i class="mdi mdi-eye-outline" aria-hidden="true"></i>Details
                </button>
                ${palantirRecordCardMenuButton(`Spring session ${id}`)}
            </footer>
        </article>`;
    }
}
