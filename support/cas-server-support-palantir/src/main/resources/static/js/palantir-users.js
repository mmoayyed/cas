/**
 * The Users page: everything the enabled actuator endpoints know about one user, on one page.
 *
 * Each source reads one endpoint the dashboard already calls from its own tab and draws one card.
 * Sources load in parallel and independently, so a slow or failing endpoint leaves the other cards
 * usable. A source whose endpoint is not enabled has no card, and the page itself is hidden when no
 * source is available. A source with nothing recorded has no visible card.
 */
class PalantirUserLookup {

    static lookupSequence = 0;

    static currentUsername = "";

    static firstCardOpened = 0;

    static tokens = new Map();

    static resolvedAttributes = null;

    static counts = new Map();

    static RISKY_LOGIN_EVENT = "org.apereo.cas.support.events.authentication.adaptive.CasRiskyAuthenticationDetectedEvent";

    static settled = 0;

    static relativeTime = null;

    static scimService = null;

    static scimAccount = null;

    static ACTION_ENDPOINTS = {
        "end-session": "ssoSessions",
        "end-all-sessions": "ssoSessions",
        "revoke-token": "oauthTokens",
        "revoke-all-tokens": "oauthTokens",
        "remove-mfa-device": "mfaDevices",
        "remove-trusted-device": "multifactorTrustedDevices",
        "remove-qr-device": "qrDevices",
        "reset-aup": "acceptableUsagePolicy",
        "deactivate-scim": "scim",
        "remove-throttle": "throttles",
        "revoke-consent": "attributeConsent",
        "revoke-all-consent": "attributeConsent"
    };

    /**
     * The sources the page can draw, in the order their cards appear.
     *
     * Each source names its card, says whether its endpoint is enabled, reads the user's records and
     * draws them. Records are drawn with escaped text only; actions are buttons carrying a
     * data-user-action and the ids the action needs. A source drawn as a DataTable, like every other table
     * in Palantir, renders the empty table and fills it in afterRender once the card is on the page.
     *
     * @returns {Array<object>} every source the page knows about
     */
    static sources() {
        return [
            {
                key: "sessions",
                title: "SSO Sessions",
                icon: "mdi-account-key",
                available: PalantirAvailability.USER_LOOKUP.sessions,
                load: async username => {
                    const response = await PalantirUserLookup.get(
                        `${CasActuatorEndpoints.ssoSessions()}/users/${encodeURIComponent(username)}`);
                    return response?.activeSsoSessions ?? [];
                },
                render: sessions => PalantirUserLookup.sessionCards(sessions)
            },
            {
                key: "oauthTokens",
                title: "OAuth & OIDC Tokens",
                icon: "mdi-key-chain",
                available: PalantirAvailability.USER_LOOKUP.oauthTokens,
                load: async username => {
                    const tokens = await PalantirUserLookup.get(CasActuatorEndpoints.oauthTokens(), {username});
                    return (Array.isArray(tokens) ? tokens : []).filter(token => typeof token?.id === "string");
                },
                render: tokens => PalantirUserLookup.tokenGroups(tokens)
            },
            {
                key: "mfaDevices",
                title: "MFA Devices",
                icon: "mdi-cellphone-key",
                available: PalantirAvailability.USER_LOOKUP.mfaDevices,
                load: async username => Object.values(await PalantirUserLookup.get(
                    `${CasActuatorEndpoints.mfaDevices()}/${encodeURIComponent(username)}`) ?? {}),
                render: (devices, username) => PalantirUserLookup.deviceCards(devices, username)
            },
            {
                key: "trustedDevices",
                title: "Trusted Devices",
                icon: "mdi-shield-check",
                available: PalantirAvailability.USER_LOOKUP.trustedDevices,
                load: async username => Object.values(await PalantirUserLookup.get(
                    `${CasActuatorEndpoints.multifactorTrustedDevices()}/${encodeURIComponent(username)}`) ?? {}),
                render: devices => PalantirUserLookup.list(devices.map(device => ({
                    primary: device.name ?? device.deviceFingerprint,
                    secondary: [device.multifactorAuthenticationProvider, PalantirUserLookup.when(device.recordDate),
                        device.expirationDate ? `expires ${PalantirUserLookup.when(device.expirationDate)}` : null],
                    action: {name: "remove-trusted-device", label: "Remove", data: {key: device.recordKey}}
                })))
            },
            {
                key: "consent",
                title: "Consent Decisions",
                icon: "mdi-check-decagram",
                available: PalantirAvailability.USER_LOOKUP.consent,
                load: async username => await PalantirUserLookup.get(
                    `${CasActuatorEndpoints.attributeConsent()}/${encodeURIComponent(username)}`) ?? [],
                render: entries => PalantirUserLookup.consentDecisions(entries)
            },
            {
                key: "attributes",
                title: "Attributes",
                icon: "mdi-card-account-details",
                available: PalantirAvailability.USER_LOOKUP.attributes,
                load: async (username, sequence) => {
                    const response = await PalantirUserLookup.get(
                        `${CasActuatorEndpoints.personDirectory()}/cache/${encodeURIComponent(username)}`);
                    if (sequence === PalantirUserLookup.lookupSequence) {
                        PalantirUserLookup.resolvedAttributes = {username: username, attributes: response?.attributes ?? null};
                    }
                    return Object.entries(response?.attributes ?? {});
                },
                render: () => `
                    <table id="userLookupAttributesTable" class="mdc-data-table__table table table-striped noborder">
                        <thead>
                        <tr class="mdc-data-table__header-row">
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Attribute</th>
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Value(s)</th>
                        </tr>
                        </thead>
                        <tbody class="mdc-data-table__content">
                        </tbody>
                    </table>`,
                afterRender: attributes => {
                    const table = palantirDataTable($("#userLookupAttributesTable"));
                    for (const [name, values] of attributes) {
                        table.row.add({
                            0: `${palantirCode(name)}`,
                            1: `${palantirCode([].concat(values).join(", "))}`
                        });
                    }
                    table.draw();
                }
            },
            {
                key: "release",
                title: "Attribute Release",
                icon: "mdi-account-eye",
                counted: false,
                available: PalantirAvailability.USER_LOOKUP.release,
                load: async () => [true],
                render: () => `
                    <div class="palantir-user-release">
                        <p class="palantir-user-card__note">
                            <i class="mdi mdi-information-outline" aria-hidden="true"></i>
                            Pick an application to see the attributes it would receive for this user.
                        </p>
                        <div class="palantir-user-release__row">
                            <label class="palantir-access__field palantir-access__target" id="userReleaseApplicationField">
                                <i class="mdi mdi-application-outline" aria-hidden="true"></i>
                                <span class="palantir-sr-only">Application</span>
                                <input id="userReleaseApplication" type="text" autocomplete="off" spellcheck="false"
                                       placeholder="Application name, service id, client id or id"/>
                            </label>
                            <button type="button" class="palantir-button" data-user-release>
                                <i class="mdi mdi-account-eye" aria-hidden="true"></i>Preview
                            </button>
                        </div>
                        <div id="userReleaseResult" aria-live="polite"></div>
                    </div>`,
                afterRender: async () => {
                    PalantirAttributeRelease.selected = null;
                    const sequence = PalantirUserLookup.lookupSequence;
                    const field = document.getElementById("userReleaseApplication");
                    const choices = await PalantirAttributeRelease.applications();
                    if (sequence !== PalantirUserLookup.lookupSequence || !field?.isConnected || $(field).autocomplete("instance")) {
                        return;
                    }
                    PalantirAttributeRelease.choices = choices;
                    const input = $(field);
                    PalantirApplicationSuggestions.attach(input, {
                        field: "#userReleaseApplicationField",
                        source: term => PalantirAttributeRelease.choices.filter(service => PalantirApplicationSuggestions.matches(service, term)),
                        select: service => {
                            PalantirAttributeRelease.selected = service;
                            input.val(service.name ?? PalantirAccessCheck.identifierOf(service));
                        }
                    });
                    input.on("focus", function () {
                        if (!$(this).val()) {
                            $(this).autocomplete("search", "");
                        }
                    }).on("input", function () {
                        const selected = PalantirAttributeRelease.selected;
                        if (selected && $(this).val() !== (selected.name ?? PalantirAccessCheck.identifierOf(selected))) {
                            PalantirAttributeRelease.selected = null;
                        }
                    });
                }
            },
            {
                key: "impersonation",
                title: "Impersonation",
                icon: "mdi-account-switch",
                available: PalantirAvailability.USER_LOOKUP.impersonation,
                load: async username => await PalantirUserLookup.get(
                    `${CasActuatorEndpoints.impersonation()}/${encodeURIComponent(username)}`) ?? [],
                render: accounts => PalantirUserLookup.list(accounts.map(account => ({
                    primary: account,
                    secondary: ["may sign in as this account"]
                })))
            },
            {
                key: "qrDevices",
                title: "QR Code Devices",
                icon: "mdi-qrcode-scan",
                available: PalantirAvailability.USER_LOOKUP.qrDevices,
                shownEmpty: true,
                load: async username => {
                    const devices = await PalantirUserLookup.get(`${CasActuatorEndpoints.qrDevices()}/${encodeURIComponent(username)}`);
                    return Array.isArray(devices) ? devices : [];
                },
                render: devices => `
                    ${devices.length > 0
                        ? PalantirUserLookup.list(devices.map(device => ({
                            primary: device,
                            secondary: ["may sign in by scanning a QR code"],
                            action: {name: "remove-qr-device", label: "Remove", data: {key: device}}
                        })))
                        : `<p class="palantir-user-card__note"><i class="mdi mdi-information-outline" aria-hidden="true"></i>No device may sign this user in by scanning a QR code yet.</p>`}
                    <form class="palantir-user-qr__authorize" data-palantir-no-submit>
                        <label class="palantir-access__field">
                            <i class="mdi mdi-cellphone-key" aria-hidden="true"></i>
                            <span class="palantir-sr-only">Device ID</span>
                            <input id="userQrDeviceId" type="text" autocomplete="off" spellcheck="false" placeholder="Device ID"/>
                        </label>
                        <button type="submit" class="palantir-button" data-user-qr-authorize data-palantir-write="qrDevices">
                            <i class="mdi mdi-cellphone-check" aria-hidden="true"></i>Authorize Device
                        </button>
                    </form>`
            },
            {
                key: "passwordless",
                title: "Passwordless Account",
                icon: "mdi-email-fast",
                available: PalantirAvailability.USER_LOOKUP.passwordless,
                load: async username => {
                    const account = await PalantirUserLookup.get(CasActuatorEndpoints.passwordless(), {username});
                    return account && typeof account === "object" ? [account] : [];
                },
                render: accounts => PalantirUserLookup.accountCards(accounts)
            },
            {
                key: "passwordHistory",
                title: "Password History",
                icon: "mdi-form-textbox-password",
                available: PalantirAvailability.USER_LOOKUP.passwordHistory,
                load: async username => await PalantirUserLookup.get(
                    `${CasActuatorEndpoints.passwordManagement()}/history/${encodeURIComponent(username)}`) ?? [],
                render: records => PalantirUserLookup.list(records.map(record => ({
                    primary: PalantirUserLookup.when(record.recordDate),
                    secondary: ["password changed"]
                })))
            },
            {
                key: "acceptableUsagePolicy",
                title: "Acceptable Usage Policy",
                icon: "mdi-file-document-check-outline",
                available: PalantirAvailability.USER_LOOKUP.acceptableUsagePolicy,
                load: async username => {
                    const report = await PalantirUserLookup.get(`${CasActuatorEndpoints.acceptableUsagePolicy()}/${encodeURIComponent(username)}`);
                    return report && typeof report === "object" ? [report] : [];
                },
                render: reports => PalantirUserLookup.acceptableUsagePolicyCard(reports[0])
            },
            {
                key: "scim",
                title: "SCIM Account",
                icon: "mdi-account-sync-outline",
                available: PalantirAvailability.USER_LOOKUP.scim,
                shownEmpty: true,
                counted: false,
                load: async username => {
                    const targets = await PalantirUserLookup.get(`${CasActuatorEndpoints.scim()}/targets`) ?? [];
                    const selected = targets.find(target => String(target.id ?? "") === String(PalantirUserLookup.scimService ?? ""))
                        ?? targets[0];
                    PalantirUserLookup.scimService = selected?.id ?? null;
                    if (targets.length === 0) {
                        return [{report: null, targets: targets}];
                    }
                    const report = await PalantirUserLookup.get(`${CasActuatorEndpoints.scim()}/users/${encodeURIComponent(username)}`,
                        PalantirUserLookup.scimService === null ? undefined : {service: PalantirUserLookup.scimService});
                    return [{report: report, targets: targets}];
                },
                badge: entries => PalantirUserLookup.scimBadge(entries[0].report),
                render: entries => PalantirUserLookup.scimCard(entries[0].report, entries[0].targets),
                afterRender: () => initializeDropDowns(document.querySelector("#userLookupResults [data-user-source=scim]"))
            },
            {
                key: "interrupts",
                title: "Interrupts",
                icon: "mdi-alert-octagon-outline",
                available: PalantirAvailability.USER_LOOKUP.interrupts,
                load: async username => {
                    const report = await PalantirUserLookup.get(`${CasActuatorEndpoints.interrupts()}/${encodeURIComponent(username)}`);
                    const failed = (report?.inquirers ?? []).some(inquirer => inquirer.error);
                    return report && (report.interrupt || failed) ? [report] : [];
                },
                render: (reports, username) => PalantirUserLookup.interruptCard(reports[0], username)
            },
            {
                key: "credentials",
                title: "Verifiable Credentials",
                icon: "mdi-card-account-details-outline",
                available: PalantirAvailability.USER_LOOKUP.credentials,
                load: async username => {
                    const [entries, requests] = await Promise.all([
                        CasActuatorEndpoints.oidcVcStatus()
                            ? PalantirUserLookup.get(`${CasActuatorEndpoints.oidcVcStatus()}/${encodeURIComponent(username)}`)
                            : null,
                        CasActuatorEndpoints.oidcVcDeferred()
                            ? PalantirUserLookup.get(CasActuatorEndpoints.oidcVcDeferred(), {principal: username})
                            : null
                    ]);
                    return [
                        ...(Array.isArray(entries) ? entries : []),
                        ...(Array.isArray(requests) ? requests : [])
                            .filter(request => typeof request?.transactionId === "string")
                            .map(request => ({...request, requested: true}))
                    ];
                },
                render: (entries, username) => PalantirUserLookup.credentialsCard(entries, username)
            },
            {
                key: "throttles",
                title: "Throttled Attempts",
                icon: "mdi-timer-lock",
                available: PalantirAvailability.USER_LOOKUP.throttles,
                load: async username => {
                    const records = await PalantirUserLookup.get(CasActuatorEndpoints.throttles(), {username});
                    return Array.isArray(records) ? records : [];
                },
                render: records => PalantirUserLookup.list(records.map(record => ({
                    primary: record.clientIpAddress ?? record.username,
                    secondary: [PalantirUserLookup.when(record.value),
                        record.failures ? `${record.failures} failed attempt${record.failures === 1 ? "" : "s"}` : null,
                        record.expiration ? `expires ${PalantirUserLookup.when(record.expiration)}` : null],
                    code: record.key,
                    action: {name: "remove-throttle", label: "Remove", data: {key: record.key}}
                })))
            },
            {
                key: "riskyLogins",
                title: "Risky Logins",
                icon: "mdi-shield-alert-outline",
                available: PalantirAvailability.USER_LOOKUP.riskyLogins,
                load: async username => {
                    const events = await PalantirUserLookup.get(CasActuatorEndpoints.events(), {
                        principal: username,
                        type: PalantirUserLookup.RISKY_LOGIN_EVENT,
                        limit: 50
                    });
                    return Array.isArray(events) ? events : [];
                },
                render: events => PalantirUserLookup.riskyLoginsCard(events)
            },
            {
                key: "activity",
                title: "Recent Activity",
                icon: "mdi-history",
                available: PalantirAvailability.USER_LOOKUP.activity,
                load: async username => {
                    const records = await PalantirUserLookup.get(CasActuatorEndpoints.auditLog(), {
                        interval: $("#userLookupAuditWindow").val() || "P7D",
                        count: 500,
                        principal: `^${PalantirUserLookup.quoteRegex(username)}$`
                    });
                    return (Array.isArray(records) ? records : [])
                        .sort((first, second) => String(second.whenActionWasPerformed ?? "")
                            .localeCompare(String(first.whenActionWasPerformed ?? "")));
                },
                render: () => `
                    <table id="userLookupActivityTable" class="mdc-data-table__table table table-striped noborder">
                        <thead>
                        <tr class="mdc-data-table__header-row">
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">When</th>
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Action</th>
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Target</th>
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Resource</th>
                            <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Client</th>
                        </tr>
                        </thead>
                        <tbody class="mdc-data-table__content">
                        </tbody>
                    </table>`,
                afterRender: records => {
                    const table = palantirDataTable($("#userLookupActivityTable"), {
                        order: [],
                        columnDefs: [
                            {
                                targets: 0,
                                render: (data, type) => type === "display"
                                    ? escapePalantirMarkup(PalantirUserLookup.when(data)) : data
                            },
                            {
                                targets: 2,
                                render: (data, type) => type === "display" ? palantirAuditTarget(data) : data
                            },
                            {targets: 3, className: "palantir-user-card__resource"}
                        ],
                        drawCallback: () => {
                            namePalantirAuditTargetApplications("#userLookupActivityTable");
                        }
                    });
                    $("#userLookupActivityTable").off("click.auditTarget")
                        .on("click.auditTarget", "[data-audit-application]", openPalantirAuditTargetApplication);
                    for (const record of records) {
                        const resource = typeof record.resourceOperatedUpon === "string"
                            ? record.resourceOperatedUpon : JSON.stringify(record.resourceOperatedUpon ?? "");
                        table.row.add({
                            0: String(record.whenActionWasPerformed ?? ""),
                            1: palantirAuditAction(record.actionPerformed),
                            2: record.target ? String(record.target) : "",
                            3: escapePalantirMarkup(resource),
                            4: escapePalantirMarkup(record.clientInfo?.clientIpAddress ?? "")
                        });
                    }
                    table.draw();
                }
            }
        ];
    }

    /**
     * What kind of token a ticket is, from its id: CAS starts refresh token ids with RT- and access token ids with AT-.
     *
     * @param token the token
     * @returns {string} the kind of token
     */
    /**
     * Draw each SSO session as a card: when the user signed in and how long ago, what the session is marked as, the
     * facts an operator looks for (where from, when last used, when it ends, how often it was used, how the user
     * signed in), the applications it signed the user in to, and its ticket, shortened, with a way to copy it whole.
     *
     * @param sessions the sessions of the user
     * @returns {string} the markup
     */
    static sessionCards(sessions) {
        const cards = sessions.map(session => {
            const ticket = String(session.ticket_granting_ticket ?? "");
            const attributes = session.authentication_attributes ?? {};
            const policy = session.expiration_policy ?? {};
            const ends = PalantirUserLookup.earliest([policy.idleExpirationTime, policy.maxExpirationTime]);
            const services = Object.values(session.authenticated_services ?? {})
                .map(service => String(service?.originalUrl ?? service?.id ?? service ?? ""))
                .filter(url => url !== "");
            const applications = [...new Set(services)];
            const handlers = [].concat(attributes.successfulAuthenticationHandlers ?? []);
            const badges = [
                {label: "Active", style: "is-success"},
                session.remember_me === true ? {label: "Remember Me", style: "is-accent"} : null,
                session.is_proxied === true ? {label: "Proxied", style: "is-warn"} : null
            ].filter(Boolean);
            const facts = [
                {label: "IP Address", value: [].concat(attributes.clientIpAddress ?? [])[0], mono: true},
                {label: "Last Used", value: session.last_used_date_formatted},
                {label: "Ends", value: ends === null ? null : PalantirUserLookup.ago(ends), hint: ends === null ? null : PalantirUserLookup.when(ends)},
                {label: "Uses", value: session.number_of_uses},
                {label: "Signed In With", value: handlers.join(", ")}
            ];
            return `
                <article class="palantir-identity-item palantir-session">
                    <header class="palantir-identity-item__head">
                        <span class="palantir-identity-item__icon" aria-hidden="true"><i class="mdi mdi-monitor-account"></i></span>
                        <div class="palantir-identity-item__title">
                            <span class="palantir-identity-item__name">${escapePalantirMarkup(PalantirUserLookup.when(session.authentication_date) || "Unknown Sign-In Time")}</span>
                            <span class="palantir-identity-item__when">${escapePalantirMarkup(PalantirUserLookup.ago(session.authentication_date))}</span>
                        </div>
                        <span class="palantir-identity-item__badges">${PalantirUserLookup.badges(badges)}</span>
                        <button type="button" class="palantir-button is-danger palantir-identity-item__action" data-user-action="end-session"
                                data-palantir-write="ssoSessions" data-ticket="${escapePalantirMarkup(ticket)}">
                            <i class="mdi mdi-logout" aria-hidden="true"></i>End Session
                        </button>
                    </header>
                    ${PalantirUserLookup.facts(facts)}
                    <div class="palantir-identity-item__section">
                        <span class="palantir-identity-item__label">Applications <span class="palantir-identity-item__count">${applications.length}</span></span>
                        ${applications.length === 0
                            ? "<span class=\"palantir-identity-item__none\">None Yet</span>"
                            : `<span class="palantir-identity-item__chips">${applications.map(url => PalantirUserLookup.serviceChip(url)).join("")}</span>`}
                    </div>
                    <footer class="palantir-identity-item__foot">
                        <span class="palantir-identity-item__label">Ticket</span>
                        <code class="palantir-identity-item__code" title="${escapePalantirMarkup(ticket)}">${escapePalantirMarkup(PalantirUserLookup.maskToken(ticket))}</code>
                        <button type="button" class="palantir-identity-item__copy" data-user-copy="${escapePalantirMarkup(ticket)}"
                                title="Copy Ticket" aria-label="Copy Ticket"><i class="mdi mdi-content-copy" aria-hidden="true"></i></button>
                        ${PalantirEntityLinks.linkable("ticket", ticket) ? `<button type="button" class="palantir-identity-item__copy" data-palantir-open="ticket"
                                data-palantir-target="${escapePalantirMarkup(ticket)}" title="Look this ticket up on the Tickets page" aria-label="Look Up in Tickets">
                            <i class="mdi mdi-ticket-confirmation-outline" aria-hidden="true"></i></button>` : ""}
                    </footer>
                </article>`;
        });
        return `
            <div class="palantir-token-summary">
                <span class="palantir-token-summary__text">
                    <strong>${PalantirUserLookup.count(sessions.length, "session")}</strong>
                </span>
                <button type="button" class="palantir-button is-danger palantir-user-card__bulk" data-user-action="end-all-sessions"
                        data-palantir-write="ssoSessions">
                    <i class="mdi mdi-logout-variant" aria-hidden="true"></i>End All Sessions
                </button>
            </div>
            <div class="palantir-identity-list">${cards.join("")}</div>`;
    }

    /**
     * Draw the consent decisions of the user, one per application, each with its own Revoke and one to revoke them
     * all.
     *
     * @param entries the consent decisions of the user, each with the attributes it was given for
     * @returns {string} the markup
     */
    static consentDecisions(entries) {
        const rows = entries.map(entry => ({
            primary: entry.decision?.service,
            secondary: [PalantirUserLookup.when(entry.decision?.createdDate),
                PalantirUserLookup.count(Object.keys(entry.attributes ?? {}).length, "attribute")],
            action: {
                name: "revoke-consent",
                label: "Revoke",
                data: {principal: entry.decision?.principal, id: entry.decision?.id}
            }
        }));
        return `
            <div class="palantir-token-summary">
                <span class="palantir-token-summary__text">
                    <strong>${PalantirUserLookup.count(entries.length, "decision")}</strong>
                </span>
                <button type="button" class="palantir-button is-danger palantir-user-card__bulk" data-user-action="revoke-all-consent"
                        data-palantir-write="attributeConsent">
                    <i class="mdi mdi-cancel" aria-hidden="true"></i>Revoke All Decisions
                </button>
            </div>
            ${PalantirUserLookup.list(rows)}`;
    }

    /**
     * Draw the tokens of the user grouped by the application they were issued to, newest first: each token says what
     * kind it is, what it allows, how it was obtained, when it was issued, last used and ends, and shows its id
     * shortened only, since the id is the token itself.
     *
     * @param tokens the tokens of the user
     * @returns {string} the markup
     */
    static tokenGroups(tokens) {
        PalantirUserLookup.tokens = new Map(tokens.map((token, index) => [String(index), token.id]));
        const groups = new Map();
        tokens.forEach((token, index) => {
            const client = String(token.clientId ?? "Unknown Application");
            const group = groups.get(client);
            if (group) {
                group.push({token, index});
            } else {
                groups.set(client, [{token, index}]);
            }
        });
        const time = value => PalantirUserLookup.dateOf(value)?.getTime() ?? 0;
        const sections = [...groups.entries()].map(([client, entries]) => {
            const items = entries
                .sort((first, second) => time(second.token.creationTime) - time(first.token.creationTime))
                .map(({token, index}) => {
                    const refresh = PalantirUserLookup.tokenKind(token) === "Refresh token";
                    const scopes = [].concat(token.scopes ?? []).filter(scope => scope !== null && scope !== "");
                    const ends = PalantirUserLookup.tokenEnds(token);
                    const facts = [
                        {label: "Grant", value: token.grantType ? PalantirUserLookup.titleCase(String(token.grantType).toLowerCase().replaceAll("_", " ")) : null},
                        {label: "Issued", value: PalantirUserLookup.ago(token.creationTime), hint: PalantirUserLookup.when(token.creationTime)},
                        {label: "Last Used", value: PalantirUserLookup.ago(token.lastTimeUsed), hint: PalantirUserLookup.when(token.lastTimeUsed)},
                        {label: "Ends", value: ends === null ? null : PalantirUserLookup.ago(ends), hint: ends === null ? null : PalantirUserLookup.when(ends)}
                    ];
                    return `
                        <article class="palantir-identity-item palantir-token ${refresh ? "is-refresh" : "is-access"}">
                            <header class="palantir-identity-item__head">
                                <span class="palantir-identity-item__icon" aria-hidden="true"><i class="mdi ${refresh ? "mdi-autorenew" : "mdi-key-variant"}"></i></span>
                                <div class="palantir-identity-item__title">
                                    <span class="palantir-identity-item__name">${refresh ? "Refresh Token" : "Access Token"}</span>
                                    <code class="palantir-identity-item__code">${escapePalantirMarkup(PalantirUserLookup.maskToken(token.id))}</code>
                                </div>
                                <button type="button" class="palantir-button is-danger palantir-identity-item__action" data-user-action="revoke-token"
                                        data-palantir-write="oauthTokens" data-token="${index}">
                                    <i class="mdi mdi-key-remove" aria-hidden="true"></i>Revoke
                                </button>
                            </header>
                            <div class="palantir-identity-item__section">
                                <span class="palantir-identity-item__label">Scopes</span>
                                ${scopes.length === 0
                                    ? "<span class=\"palantir-identity-item__none\">None</span>"
                                    : `<span class="palantir-identity-item__chips">${scopes.map(scope =>
                                        `<span class="palantir-identity-chip is-scope">${escapePalantirMarkup(scope)}</span>`).join("")}</span>`}
                            </div>
                            ${PalantirUserLookup.facts(facts)}
                        </article>`;
                }).join("");
            return `
                <section class="palantir-token-client">
                    <header class="palantir-token-client__head">
                        <i class="mdi mdi-application-braces-outline" aria-hidden="true"></i>
                        <span class="palantir-token-client__name">${escapePalantirMarkup(client)}</span>
                        <span class="palantir-identity-item__count">${PalantirUserLookup.count(entries.length, "token")}</span>
                    </header>
                    <div class="palantir-identity-list">${items}</div>
                </section>`;
        });
        return `
            <div class="palantir-token-summary">
                <span class="palantir-token-summary__text">
                    <strong>${PalantirUserLookup.count(tokens.length, "token")}</strong>
                    issued to ${PalantirUserLookup.count(groups.size, "application")}
                </span>
                <button type="button" class="palantir-button is-danger palantir-user-card__bulk" data-user-action="revoke-all-tokens"
                        data-palantir-write="oauthTokens">
                    <i class="mdi mdi-key-remove" aria-hidden="true"></i>Revoke All Tokens
                </button>
            </div>
            ${sections.join("")}`;
    }

    /**
     * Draw each MFA device as a card: what it is and which provider it belongs to, with an icon for that provider, the
     * facts recorded for it, such as its model, number, when it was last used and when it expires, and a way to
     * remove it.
     *
     * @param devices the devices of the user
     * @param username the user
     * @returns {string} the markup
     */
    static deviceCards(devices, username) {
        const cards = devices.map(device => {
            const provider = String(device?.details?.providerId ?? "Unknown");
            const kind = PalantirUserLookup.deviceKind(device);
            const facts = [
                {label: "Type", value: device.type},
                {label: "Model", value: device.model},
                {label: "Number", value: device.number, mono: true},
                {label: kind.registeredOnly ? "Registered" : "Last Used", value: PalantirUserLookup.ago(device.lastUsedDateTime),
                    hint: PalantirUserLookup.when(device.lastUsedDateTime)},
                {label: "Expires", value: PalantirUserLookup.ago(device.expirationDateTime), hint: PalantirUserLookup.when(device.expirationDateTime)}
            ];
            return `
                <article class="palantir-identity-item palantir-device is-${kind.style}">
                    <header class="palantir-identity-item__head">
                        <span class="palantir-identity-item__icon" aria-hidden="true"><i class="mdi ${kind.icon}"></i></span>
                        <div class="palantir-identity-item__title">
                            <span class="palantir-identity-item__name">${escapePalantirMarkup(device.name ?? device.type ?? device.id ?? "Unnamed Device")}</span>
                            <span class="palantir-identity-item__when">${escapePalantirMarkup(device.source ?? provider)}</span>
                        </div>
                        <button type="button" class="palantir-button is-danger palantir-identity-item__action" data-user-action="remove-mfa-device"
                                data-palantir-write="mfaDevices" data-username="${escapePalantirMarkup(username)}"
                                data-provider="${escapePalantirMarkup(provider)}" data-key="${escapePalantirMarkup(device.id ?? "")}">
                            <i class="mdi mdi-delete-outline" aria-hidden="true"></i>Remove
                        </button>
                    </header>
                    ${PalantirUserLookup.facts(facts)}
                </article>`;
        });
        return `<div class="palantir-identity-list">${cards.join("")}</div>`;
    }

    /**
     * The icon and accent of a device, by the provider it belongs to, and whether the provider records only when the
     * device was registered rather than when it was last used, as WebAuthn and YubiKey do.
     *
     * @param device the device
     * @returns {{icon: string, style: string, registeredOnly?: boolean}} the icon, the accent and how its date reads
     */
    static deviceKind(device) {
        const text = `${device?.details?.providerId ?? ""} ${device?.source ?? ""} ${device?.type ?? ""}`.toLowerCase();
        const kinds = [
            {match: /web\s*authn|fido|passkey/, icon: "mdi-fingerprint", style: "webauthn", registeredOnly: true},
            {match: /yubi/, icon: "mdi-usb-flash-drive-outline", style: "yubikey", registeredOnly: true},
            {match: /duo/, icon: "mdi-cellphone-message", style: "duo"},
            {match: /gauth|google|authenticator|totp/, icon: "mdi-shield-key-outline", style: "totp"},
            {match: /sms|email|simple|text/, icon: "mdi-message-lock-outline", style: "message"}
        ];
        return kinds.find(kind => kind.match.test(text)) ?? {icon: "mdi-cellphone-key", style: "other"};
    }

    /**
     * Draw the passwordless account of the user as a card: who the user is, how CAS reaches them, where the account
     * comes from, and how they sign in without a password, each choice in words.
     *
     * @param accounts the account of the user, if there is one
     * @returns {string} the markup
     */
    static accountCards(accounts) {
        const choice = value => {
            const text = String(value ?? "").toUpperCase();
            return text === "TRUE" ? "Yes" : text === "FALSE" ? "No" : text === "" || text === "UNDEFINED" ? "Default" : PalantirUserLookup.titleCase(text.toLowerCase());
        };
        const cards = accounts.map(account => {
            const name = account.name || account.username || "Unnamed Account";
            const initials = String(name).split(/[\s._@-]+/).filter(Boolean).slice(0, 2).map(part => part[0].toUpperCase()).join("");
            const phone = account.phone ?? account.phoneNumber;
            const contacts = [
                account.email ? {icon: "mdi-email-outline", value: account.email} : null,
                phone ? {icon: "mdi-phone-outline", value: phone} : null
            ].filter(Boolean);
            const clients = [].concat(account.allowedDelegatedClients ?? []).filter(Boolean);
            const attributes = Object.keys(account.attributes ?? {});
            const facts = [
                {label: "MFA Eligible", value: choice(account.multifactorAuthenticationEligible)},
                {label: "Delegated Sign-In", value: choice(account.delegatedAuthenticationEligible)},
                {label: "Asks For Password", value: account.requestPassword === true ? "Yes" : "No"},
                {label: "Selection Menu", value: account.allowSelectionMenu === true ? "Shown" : "Hidden"}
            ];
            return `
                <article class="palantir-identity-item palantir-account">
                    <header class="palantir-identity-item__head">
                        <span class="palantir-identity-item__icon palantir-account__avatar" aria-hidden="true">${escapePalantirMarkup(initials || "?")}</span>
                        <div class="palantir-identity-item__title">
                            <span class="palantir-identity-item__name">${escapePalantirMarkup(name)}</span>
                            ${account.username && account.username !== name
                                ? `<span class="palantir-identity-item__when">${escapePalantirMarkup(account.username)}</span>` : ""}
                        </div>
                        ${account.source ? `<span class="palantir-identity-item__badges">${PalantirUserLookup.badges([{label: account.source, style: "is-accent"}])}</span>` : ""}
                    </header>
                    ${contacts.length === 0 ? "" : `<div class="palantir-account__contacts">${contacts.map(contact => `
                        <span class="palantir-account__contact"><i class="mdi ${contact.icon}" aria-hidden="true"></i>${escapePalantirMarkup(contact.value)}</span>`).join("")}
                    </div>`}
                    ${PalantirUserLookup.facts(facts)}
                    ${clients.length === 0 ? "" : `
                    <div class="palantir-identity-item__section">
                        <span class="palantir-identity-item__label">Identity Providers <span class="palantir-identity-item__count">${clients.length}</span></span>
                        <span class="palantir-identity-item__chips">${clients.map(client =>
                            `<span class="palantir-identity-chip"><i class="mdi mdi-account-arrow-right-outline" aria-hidden="true"></i>${escapePalantirMarkup(client)}</span>`).join("")}</span>
                    </div>`}
                    ${attributes.length === 0 ? "" : `
                    <div class="palantir-identity-item__section">
                        <span class="palantir-identity-item__label">Attributes <span class="palantir-identity-item__count">${attributes.length}</span></span>
                        <span class="palantir-identity-item__chips">${attributes.map(attribute =>
                            `<span class="palantir-identity-chip" title="${escapePalantirMarkup([].concat(account.attributes[attribute] ?? []).join(", "))}">${escapePalantirMarkup(attribute)}</span>`).join("")}</span>
                    </div>`}
                </article>`;
        });
        return `<div class="palantir-identity-list">${cards.join("")}</div>`;
    }

    /**
     * Facts about a session or token as labelled values; a fact with no value is left out.
     *
     * @param facts each with a label, a value, an optional hint shown on hover and whether the value is monospaced
     * @returns {string} the markup
     */
    static facts(facts) {
        const shown = facts.filter(fact => fact.value !== null && fact.value !== undefined && String(fact.value) !== "");
        return shown.length === 0 ? "" : `<dl class="palantir-identity-facts">${shown.map(fact => `
            <div class="palantir-identity-facts__fact">
                <dt>${escapePalantirMarkup(fact.label)}</dt>
                <dd class="${fact.mono ? "is-mono" : ""}" ${fact.hint ? `title="${escapePalantirMarkup(fact.hint)}"` : ""}>${escapePalantirMarkup(String(fact.value))}</dd>
            </div>`).join("")}</dl>`;
    }

    static badges(badges) {
        return badges.map(badge => `<span class="palantir-identity-badge ${badge.style}">${escapePalantirMarkup(badge.label)}</span>`).join("");
    }

    /**
     * An application a session signed the user in to, shown by its host and path, with the whole address on hover.
     *
     * @param url the address of the application
     * @returns {string} the markup
     */
    static serviceChip(url) {
        let shown = url;
        try {
            const parsed = new URL(url);
            shown = `${parsed.host}${parsed.pathname === "/" ? "" : parsed.pathname}`;
        } catch (error) {
            shown = url;
        }
        const chip = `<i class="mdi mdi-web" aria-hidden="true"></i>${escapePalantirMarkup(shown)}`;
        return PalantirEntityLinks.linkable("service", url)
            ? PalantirEntityLinks.link("service", url, chip, "palantir-identity-chip is-link")
            : `<span class="palantir-identity-chip" title="${escapePalantirMarkup(url)}">${chip}</span>`;
    }

    /**
     * When a token ends: when it has lived as long as it may, or sooner when it is not used for as long as it may stay
     * unused, as far as its expiration policy says.
     *
     * @param token the token
     * @returns {Date|null} when it ends, or null when that is not known
     */
    static tokenEnds(token) {
        const policy = token.expirationPolicy ?? {};
        const after = (start, seconds) => {
            const date = PalantirUserLookup.dateOf(start);
            const amount = Number(seconds);
            return date && Number.isFinite(amount) && amount > 0 ? new Date(date.getTime() + amount * 1000) : null;
        };
        return PalantirUserLookup.earliest([
            after(token.creationTime, policy.timeToLive),
            after(token.lastTimeUsed ?? token.creationTime, policy.timeToIdle)
        ]);
    }

    static earliest(values) {
        const dates = values.map(value => PalantirUserLookup.dateOf(value)).filter(Boolean);
        return dates.length === 0 ? null : new Date(Math.min(...dates.map(date => date.getTime())));
    }

    static titleCase(text) {
        return String(text).replace(/\b\w/g, letter => letter.toUpperCase());
    }

    /**
     * How long ago, or how soon, a moment is, in the words of the browser's locale.
     *
     * @param value a date as {@link #dateOf} reads it
     * @returns {string} such as "5 minutes ago" or "in 2 hours", or an empty string when it is not a date
     */
    static ago(value) {
        const date = PalantirUserLookup.dateOf(value);
        if (date === null) {
            return "";
        }
        const seconds = Math.round((date.getTime() - Date.now()) / 1000);
        const units = [["year", 31536000], ["month", 2592000], ["week", 604800], ["day", 86400], ["hour", 3600], ["minute", 60]];
        PalantirUserLookup.relativeTime ??= new Intl.RelativeTimeFormat(undefined, {numeric: "auto"});
        const format = PalantirUserLookup.relativeTime;
        const unit = units.find(([, size]) => Math.abs(seconds) >= size);
        return unit ? format.format(Math.round(seconds / unit[1]), unit[0]) : format.format(0, "second");
    }

    /**
     * Read a date as CAS writes one: an ISO date, an epoch in milliseconds, or the parts of a date as a list.
     *
     * @param value the date
     * @returns {Date|null} the date, or null when it is none
     */
    static dateOf(value) {
        if (value === null || value === undefined || value === "") {
            return null;
        }
        if (value instanceof Date) {
            return Number.isNaN(value.getTime()) ? null : value;
        }
        const date = new Date(Array.isArray(value) ? Date.UTC(value[0], (value[1] ?? 1) - 1, value[2] ?? 1,
            value[3] ?? 0, value[4] ?? 0, value[5] ?? 0) : value);
        return Number.isNaN(date.getTime()) ? null : date;
    }

    static tokenKind(token) {
        return /^RT-/.test(token.id) || /RefreshToken/.test(token["@class"] ?? "") ? "Refresh token" : "Access token";
    }

    /**
     * Show a token by its first and last characters only: the id of an access or refresh token is the token itself,
     * which anyone holding it can use.
     *
     * @param id the token id
     * @returns {string} the masked id
     */
    static maskToken(id) {
        return id.length > 16 ? `${id.slice(0, 10)}…${id.slice(-4)}` : `${id.slice(0, 4)}…`;
    }

    /**
     * Count things in words: 1 application, 2 applications.
     *
     * @param count how many
     * @param noun the singular noun
     * @returns {string} the count and the noun
     */
    static count(count, noun) {
        return `${count} ${noun}${count === 1 ? "" : "s"}`;
    }

    /**
     * Show a date the way the browser's locale writes it; a value that is not a date is shown as given.
     *
     * @param value an ISO date, an epoch in milliseconds or nothing
     * @returns {string} the formatted date, or an empty string
     */
    static when(value) {
        if (value === null || value === undefined || value === "") {
            return "";
        }
        const date = new Date(Array.isArray(value) ? Date.UTC(value[0], (value[1] ?? 1) - 1, value[2] ?? 1,
            value[3] ?? 0, value[4] ?? 0, value[5] ?? 0) : value);
        return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString();
    }

    /**
     * The sources whose endpoints this deployment enables.
     *
     * @returns {Array<object>} the available sources
     */
    static availableSources() {
        return PalantirUserLookup.sources().filter(source => source.available());
    }

    /**
     * Read one endpoint as JSON.
     *
     * The audit log endpoint only answers requests that declare a form content type, so every read
     * declares one. A 404 means the endpoint has nothing for this user and reads as no records; a
     * successful empty body reads as null.
     *
     * @param url the endpoint
     * @param data the query parameters, if any
     * @returns {Promise<any>} the parsed body, or null when there is none
     */
    static get(url, data) {
        return new Promise((resolve, reject) => {
            $.ajax({
                url: url,
                type: "GET",
                data: data,
                dataType: "text",
                contentType: "application/x-www-form-urlencoded",
                success: body => {
                    if (!body || body.trim() === "") {
                        resolve(null);
                        return;
                    }
                    try {
                        resolve(JSON.parse(body));
                    } catch (error) {
                        reject(new Error("The endpoint did not answer with JSON."));
                    }
                },
                error: xhr => xhr.status === 404
                    ? resolve(null)
                    : reject(new Error(xhr.status ? `The endpoint answered ${xhr.status}.` : "The endpoint could not be reached."))
            });
        });
    }

    /**
     * Quote a username for the audit endpoint, which matches its principal filter as a regular expression.
     *
     * @param value the username
     * @returns {string} the username with every regular expression metacharacter escaped
     */
    static quoteRegex(value) {
        return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    }

    /**
     * Draw what the login flow would show the user without an application: the interrupt with its message as
     * sanitized markup and its links, any interrupt source that failed, a note that interrupts for particular
     * applications are not covered, and a way to open the full inquiry on the Authentication page.
     *
     * @param report the interrupt inquiry report
     * @param username the user being looked up
     * @returns {string} the card body markup
     */
    static interruptCard(report, username) {
        const interrupt = report.interrupt;
        const rows = [];
        let message = "";
        if (interrupt) {
            const redirect = interrupt.autoRedirect
                ? `redirects ${Number(interrupt.autoRedirectAfterSeconds) > 0 ? `after ${interrupt.autoRedirectAfterSeconds} seconds` : "immediately"}`
                : null;
            const behavior = [interrupt.block ? "blocks the login" : "lets the user continue",
                interrupt.ssoEnabled ? "single sign-on afterwards" : "no single sign-on afterwards", redirect]
                .filter(Boolean).join(" · ");
            const text = interrupt.message
                ? sanitizePalantirHtml(interrupt.message)
                : escapePalantirMarkup(interrupt.messageCode || "Interrupts the login");
            message = `
                <div class="palantir-user-card__message">${text}</div>
                <p class="palantir-user-card__secondary">${escapePalantirMarkup(behavior)}</p>`;
        }
        for (const inquirer of (report.inquirers ?? []).filter(entry => entry.error)) {
            rows.push({primary: `${inquirer.name} failed`, secondary: [inquirer.error]});
        }
        const links = Object.entries(interrupt?.links ?? {})
            .map(([name, url]) => `<a class="palantir-tag" href="${escapePalantirMarkup(url)}" target="_blank" rel="noopener noreferrer">${escapePalantirMarkup(name)}</a>`)
            .join(" ");
        return `
            ${message}
            ${rows.length > 0 ? PalantirUserLookup.list(rows) : ""}
            ${links ? `<p class="palantir-user-card__links">${links}</p>` : ""}
            <p class="palantir-user-card__note">
                <i class="mdi mdi-information-outline" aria-hidden="true"></i>
                Asked without an application: interrupts that apply only when signing in to a particular application are not shown.
            </p>
            <button type="button" class="palantir-button" data-user-navigate="interrupts" data-username="${escapePalantirMarkup(username)}">
                <i class="mdi mdi-open-in-app" aria-hidden="true"></i>Open in Interrupts
            </button>`;
    }

    /**
     * Whether the user has accepted the acceptable usage policy, with a button to reset it once they have, unless their
     * own policy attribute decides it, which a reset cannot change, and the policy terms that apply to them. A policy
     * that is turned off, or a policy storage that remembers acceptance only for one sign-in, has nothing to show for a
     * user, and the card says so. The terms are shown as plain text, without their markup.
     *
     * @param report what the acceptable usage policy endpoint answered for the user
     * @returns {string} the card's content
     */
    static acceptableUsagePolicyCard(report) {
        if (report.enabled === false || !report.kept) {
            const reason = report.enabled === false
                ? "The acceptable usage policy is turned off."
                : "The policy storage remembers acceptance only for each sign-in, so it cannot be looked up for a user.";
            return `<p class="palantir-user-card__note"><i class="mdi mdi-information-outline" aria-hidden="true"></i>${escapePalantirMarkup(reason)}</p>`;
        }
        const states = {
            accepted: {label: "Accepted", line: "will not be asked again"},
            denied: {label: "Not Accepted", line: "is asked to accept the policy at sign-in"},
            skipped: {label: "Not Decided", line: "the policy storage does not decide for this user"}
        };
        const state = states[report.status] ?? states.skipped;
        const byAttribute = report.status === "accepted" && report.byAttribute === true;
        const terms = report.terms ? describePalantirDescription(report.terms.message || report.terms.defaultText) : "";
        return PalantirUserLookup.list([
            {
                primary: state.label,
                secondary: [byAttribute ? "accepted through the user's attributes, which a reset cannot change" : state.line],
                action: report.status === "accepted" && !byAttribute ? {name: "reset-aup", label: "Reset", data: {}} : null
            },
            report.terms ? {
                primary: "Policy Terms",
                secondary: [report.terms.code],
                code: terms
            } : null
        ].filter(Boolean));
    }

    /**
     * The verifiable credentials of a user that carry a status, then the user's deferred credential requests. A credential
     * shows its configuration, status, the application that obtained it, named as on the Authentication page, and expiry;
     * a request shows its credential, status, application and when it was made. When the Authentication page is offered,
     * a button opens the credentials there to change their status, and another opens the requests in Deferred Issuance.
     *
     * @param entries the status list entries, and the deferred requests, marked as requested
     * @param username the user
     * @returns {string} the card's content
     */
    static credentialsCard(entries, username) {
        const requests = entries.filter(entry => entry.requested === true);
        const issued = entries.filter(entry => entry.requested !== true);
        const rows = [
            ...issued.map(entry => ({
                primary: entry.credentialConfigurationId,
                secondary: [PalantirCredentialStatus.STATUSES[entry.status]?.label ?? entry.status,
                    `issued through ${PalantirCredentialStatus.client(entry.clientId)}`,
                    Number(entry.expiresAt) > 0 ? `expires ${PalantirUserLookup.when(new Date(Number(entry.expiresAt) * 1000).toISOString())}` : null]
            })),
            ...requests.map(request => ({
                primary: request.credentialConfigurationId,
                secondary: [`${PalantirDeferredIssuance.STATUSES[request.status]?.label ?? request.status} request`,
                    `requested through ${PalantirCredentialStatus.client(request.clientId)}`,
                    Number(request.createdAt) > 0 ? PalantirUserLookup.when(new Date(Number(request.createdAt) * 1000).toISOString()) : null]
            }))
        ];
        const authentication = PalantirPages.available(Tabs.AUTHENTICATION);
        const manage = authentication && issued.length > 0 ? `
            <button type="button" class="palantir-button" data-user-navigate="credentials" data-username="${escapePalantirMarkup(username)}">
                <i class="mdi mdi-open-in-app" aria-hidden="true"></i>Manage in Verifiable Credentials
            </button>` : "";
        const review = authentication && requests.length > 0 ? `
            <button type="button" class="palantir-button" data-user-navigate="deferred-issuance" data-username="${escapePalantirMarkup(username)}">
                <i class="mdi mdi-open-in-app" aria-hidden="true"></i>Review in Deferred Issuance
            </button>` : "";
        return `${PalantirUserLookup.list(rows)}${manage}${review}`;
    }

    /**
     * The risky login attempts of a user, newest first, each with the client it came from, its overall risk score
     * against the threshold it went over, and a bar per risk calculator with the calculator's score and weight, which
     * explain why the attempt was risky. A calculator that decided the outcome on its own is marked as decisive, and
     * one with a weight of zero, which did not count, as not counted.
     *
     * @param events the risky authentication events CAS recorded for the user
     * @returns {string} the card body markup
     */
    static riskyLoginsCard(events) {
        const number = value => (value === null || value === undefined || value === "" || Number.isNaN(Number(value)) ? null : Number(value));
        const items = events.map(event => {
            const properties = event?.properties ?? {};
            const score = number(properties.riskScore);
            const threshold = number(properties.riskThreshold);
            const location = [properties.geoLatitude, properties.geoLongitude].filter(Boolean).join(",");
            const client = [properties.clientip, properties.agent, properties.geoAddress || location, properties.eventId].filter(Boolean);
            let calculators = [];
            try {
                calculators = JSON.parse(properties.riskCalculators ?? "[]");
            } catch {
                calculators = [];
            }
            const bars = (Array.isArray(calculators) ? calculators : []).map(entry => {
                const value = number(entry?.score);
                const width = value === null ? 0 : Math.max(0, Math.min(100, value * 100));
                const counted = Number(entry?.weight ?? 1) > 0;
                return palantirHtml`
                    <li class="palantir-user-risk__calculator${counted ? "" : " is-ignored"}">
                        <span class="palantir-user-risk__name">${PalantirUserLookup.riskCalculatorTitle(entry?.calculator)}</span>
                        <span class="palantir-user-risk__bar" role="img" aria-label="${value === null ? "No score" : `Score ${value.toFixed(2)}`}">
                            <span data-palantir-style="width:${width}%"></span>
                        </span>
                        <span class="palantir-user-risk__score">${value === null ? "N/A" : value.toFixed(2)}</span>
                        <span class="palantir-user-risk__weight">Weight ${entry?.weight ?? 1}</span>
                        <span class="palantir-user-risk__tags">${entry?.decisive && palantirHtml`<span class="palantir-user-risk__tag is-decisive">Decisive</span>`}${
                            !counted && palantirHtml`<span class="palantir-user-risk__tag">Not Counted</span>`}</span>
                    </li>`;
            });
            return palantirHtml`
                <li class="palantir-user-risk">
                    <div class="palantir-user-risk__head">
                        <span class="palantir-user-card__primary">${PalantirUserLookup.when(event?.creationTime)}</span>
                        ${score !== null && palantirHtml`<span class="palantir-user-risk__total">${score.toFixed(2)}${
                            threshold !== null && ` over ${threshold.toFixed(2)}`}</span>`}
                    </div>
                    ${client.length > 0 && palantirHtml`<span class="palantir-user-card__secondary">${client.join(" · ")}</span>`}
                    ${bars.length > 0
                        ? palantirHtml`<ul class="palantir-user-risk__calculators">${bars}</ul>`
                        : palantirHtml`<p class="palantir-user-card__note">No risk calculator scores were recorded for this attempt.</p>`}
                </li>`;
        });
        return palantirHtml`<ul class="palantir-user-card__list palantir-user-risk__list">${items}</ul>`;
    }

    /**
     * The title of a risk calculator from its name, such as "IP Address" for ipAddress.
     *
     * @param name the name of the calculator
     * @returns {string} its title
     */
    static riskCalculatorTitle(name) {
        const known = {ipAddress: "IP Address", geoLocation: "Geolocation", dateTime: "Date & Time"};
        const text = String(name ?? "Unnamed");
        return known[text] ?? text.replace(/([a-z0-9])([A-Z])/g, "$1 $2").replace(/^./, first => first.toUpperCase());
    }

    /**
     * Draw records as a list of rows: a primary line, a muted secondary line, an optional code line and
     * an optional action button.
     *
     * @param rows the rows to draw
     * @returns {string} the list markup
     */
    static list(rows) {
        return `<ul class="palantir-user-card__list">${rows.map(row => {
            const secondary = [].concat(row.secondary ?? []).filter(value => value !== null && value !== undefined && value !== "");
            const data = Object.entries(row.action?.data ?? {})
                .map(([name, value]) => `data-${name}="${escapePalantirMarkup(value ?? "")}"`)
                .join(" ");
            return `
                <li>
                    <div class="palantir-user-card__row-text">
                        <span class="palantir-user-card__primary">${escapePalantirMarkup(row.primary ?? "Unnamed")}</span>
                        ${secondary.length > 0 ? `<span class="palantir-user-card__secondary">${secondary.map(escapePalantirMarkup).join(" · ")}</span>` : ""}
                        ${row.code ? `<code class="palantir-user-card__code">${escapePalantirMarkup(row.code)}</code>` : ""}
                    </div>
                    ${row.action ? `<button type="button" class="palantir-button" data-user-action="${row.action.name}" data-palantir-write="${PalantirUserLookup.ACTION_ENDPOINTS[row.action.name] ?? ""}" ${data}>${escapePalantirMarkup(row.action.label)}</button>` : ""}
                </li>`;
        }).join("")}</ul>`;
    }

    /**
     * The state of the user's SCIM account, as a pill in the card's header.
     *
     * @param report the account as the SCIM endpoint reports it, or null when no SCIM server is defined
     * @returns {string} the pill markup
     */
    static scimBadge(report) {
        const states = {
            active: {label: "Active", style: "is-active"},
            inactive: {label: "Inactive", style: "is-inactive"},
            missing: {label: "Not Provisioned", style: "is-missing"},
            error: {label: "Unreachable", style: "is-error"}
        };
        const state = states[report?.status];
        return state ? palantirHtml`<span class="palantir-user-scim__state ${state.style}">${state.label}</span>` : "";
    }

    /**
     * Draw the user's account on a SCIM server: the server to look at, Provision Now and the other actions, and the
     * account, or why there is none.
     *
     * @param report the account as the SCIM endpoint reports it, or null when no SCIM server is defined
     * @param targets the SCIM servers to choose from, the global one and those applications define
     * @returns {string} the card markup
     */
    static scimCard(report, targets) {
        PalantirUserLookup.scimAccount = report;
        if (targets.length === 0 || report === null) {
            return palantirHtml`<p class="palantir-user-card__note"><i class="mdi mdi-information-outline" aria-hidden="true"></i>${
                "No SCIM server is defined. Define one through CAS properties, or for an application in its SCIM Provisioning section."}</p>`;
        }
        const hostOf = address => {
            try {
                return new URL(address).host;
            } catch {
                return address;
            }
        };
        const selected = String(PalantirUserLookup.scimService ?? "");
        const options = targets.map(target => palantirHtml`<option value="${target.id ?? ""}"${
            palantirHtml.raw(String(target.id ?? "") === selected ? " selected" : "")}>${target.name} · ${hostOf(target.target)}</option>`);
        const account = report.resource ?? {};
        const exists = report.status === "active" || report.status === "inactive";
        const application = targets.find(target => target.id !== undefined && String(target.id) === selected);
        const bar = palantirHtml`
            <div class="palantir-user-scim__bar">
                <label class="palantir-user-scim__target" for="userScimTarget">
                    <span>SCIM Server</span>
                    <select id="userScimTarget" class="jqueryui-selectmenu">${options}</select>
                </label>
                <span class="palantir-user-scim__actions">
                    <button type="button" class="palantir-button is-primary" data-user-scim-provision data-palantir-write="scim">
                        <i class="mdi mdi-account-sync-outline" aria-hidden="true"></i>Provision Now
                    </button>
                    ${exists && palantirHtml`<button type="button" class="palantir-button palantir-user-scim__more" data-user-scim-menu
                        aria-label="More SCIM Actions" title="More SCIM Actions"><i class="mdi mdi-dots-horizontal" aria-hidden="true"></i></button>`}
                </span>
            </div>`;
        if (report.status === "error") {
            return palantirHtml`${bar}<p class="palantir-user-card__note is-error"><i class="mdi mdi-alert-circle-outline" aria-hidden="true"></i>${
                `The SCIM server could not answer: ${report.error ?? "unknown error"}. Check the server and its credentials in the SCIM settings${application ? " or on the application" : ""}.`}</p>`;
        }
        if (!exists) {
            return palantirHtml`${bar}<p class="palantir-user-card__note"><i class="mdi mdi-information-outline" aria-hidden="true"></i>${
                `No account with the user name ${report.username} exists on this server yet. It is created at the user's next sign-in${
                    application ? ` to ${application.name}` : ""}, or now.`}</p>`;
        }
        const emails = [].concat(account.emails ?? []).map(email => `${email.value}${email.primary ? " (primary)" : ""}`);
        const name = account.name?.formatted ?? [account.name?.givenName, account.name?.familyName].filter(Boolean).join(" ");
        const groups = [].concat(account.groups ?? []).map(group => group.display ?? group.value).filter(Boolean);
        const rows = [{
            primary: account.userName ?? report.username,
            secondary: [
                account.meta?.created ? `Created ${PalantirUserLookup.scimDate(account.meta.created)}` : null,
                account.meta?.lastModified ? `Last changed ${PalantirUserLookup.scimDate(account.meta.lastModified)}` : null
            ],
            code: account.id ? `SCIM ID ${account.id}` : null
        }];
        if (name || account.displayName || emails.length > 0) {
            rows.push({primary: "Name and Emails", secondary: [name || account.displayName, ...emails]});
        }
        return palantirHtml`${bar}
            ${palantirHtml.raw(PalantirUserLookup.list(rows))}
            ${groups.length > 0 && palantirHtml`<div class="palantir-user-scim__groups"><span class="palantir-user-card__primary">Groups</span>
                <span>${groups.map(group => palantirHtml`<span class="palantir-tag">${group}</span>`)}</span></div>`}
            <p class="palantir-user-card__secondary palantir-user-scim__about">${
                "Provision Now creates or updates the account and its groups from the attributes the attribute repositories hold; attributes only a sign-in adds are not known here, and no password is sent. Deactivate marks the account inactive and never deletes it; the next sign-in makes it active again."}</p>`;
    }

    /**
     * A SCIM date-time for reading, such as "Dec 26, 2026, 9:16 PM" in the browser's language and time zone. A value
     * the server sent without a time zone, as some SCIM servers do for some values, is read as UTC; read as local time
     * instead, it would be off by the browser's offset from UTC. A value that is not a date-time is shown as sent.
     *
     * @param value the date-time the SCIM server sent
     * @returns {string} the date-time to show
     */
    static scimDate(value) {
        const text = String(value);
        const date = new Date(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?$/.test(text) ? `${text}Z` : text);
        return Number.isNaN(date.getTime()) ? text : date.toLocaleString(undefined, {dateStyle: "medium", timeStyle: "short"});
    }

    /**
     * Provision the user shown to the SCIM server picked on the SCIM Account card, as a sign-in would, then redraw the
     * card if that user is still shown.
     *
     * @param button the Provision Now button
     * @returns {Promise<void>} resolved once the card is redrawn
     */
    static async provisionScim(button) {
        const username = PalantirUserLookup.currentUsername;
        const sequence = PalantirUserLookup.lookupSequence;
        const service = PalantirUserLookup.scimService;
        button.disabled = true;
        try {
            const result = await $.ajax({
                url: `${CasActuatorEndpoints.scim()}/users/${encodeURIComponent(username)}${service === null ? "" : `?service=${encodeURIComponent(service)}`}`,
                type: "POST",
                dataType: "json"
            });
            if (result?.provisioned) {
                notyf.success(`${username} is provisioned to ${result.target}.`);
            } else {
                PalantirDialogs.warning("Not Provisioned", `CAS could not provision ${username} to ${result?.target ?? "the SCIM server"}; see the CAS logs for the reason.`);
            }
        } catch (xhr) {
            displayBanner(xhr);
        } finally {
            button.disabled = false;
        }
        await PalantirUserLookup.reloadScim(username, sequence);
    }

    /**
     * Deactivate the account of the user shown on the SCIM server picked on the SCIM Account card, once the operator
     * confirms it, then redraw the card if that user is still shown.
     *
     * @returns {Promise<void>} resolved once the card is redrawn, or the operator declined
     */
    static async deactivateScim() {
        const username = PalantirUserLookup.currentUsername;
        const sequence = PalantirUserLookup.lookupSequence;
        const service = PalantirUserLookup.scimService;
        const confirmed = await PalantirDialogs.confirm({
            title: `Deactivate the SCIM Account of ${username}?`,
            text: "The account is marked inactive on the SCIM server and kept; provisioning at the user's next sign-in, or Provision Now, makes it active again."
        });
        if (!confirmed.isConfirmed) {
            return;
        }
        try {
            await $.ajax({
                url: `${CasActuatorEndpoints.scim()}/users/${encodeURIComponent(username)}${service === null ? "" : `?service=${encodeURIComponent(service)}`}`,
                type: "DELETE",
                dataType: "json"
            });
            notyf.success(`The SCIM account of ${username} is deactivated.`);
        } catch (xhr) {
            displayBanner(xhr);
        }
        await PalantirUserLookup.reloadScim(username, sequence);
    }

    /**
     * Redraw the SCIM Account card for a user, if that user is still shown.
     *
     * @param username the user
     * @param sequence the lookup the user was shown by
     * @returns {Promise<void>} resolved once the card is redrawn
     */
    static async reloadScim(username, sequence) {
        const source = PalantirUserLookup.sources().find(entry => entry.key === "scim");
        if (source && sequence === PalantirUserLookup.lookupSequence) {
            await PalantirUserLookup.loadSource(source, username, sequence);
        }
    }

    /**
     * Draw one card in its loading, empty, failed or loaded state.
     *
     * Cards are disclosure widgets stacked on top of each other. A source with nothing recorded keeps a hidden
     * card, so that reloading it after an action can bring it back.
     *
     * @param source the source the card belongs to
     * @param state one of loading, empty, error or loaded
     * @param content the records, or the error message for the failed state
     * @param username the user being looked up
     * @param open whether the card is expanded
     * @returns {string} the card markup
     */
    static card(source, state, content, username, open = false) {
        if (state === "empty") {
            return `<details class="palantir-user-card is-empty" data-user-source="${source.key}" hidden></details>`;
        }
        const count = state === "loaded" && source.counted !== false ? content.length : null;
        const body = {
            loading: "<p class=\"palantir-user-card__note\">Loading…</p>",
            error: `<p class="palantir-user-card__note is-error"><i class="mdi mdi-alert-circle-outline" aria-hidden="true"></i>${escapePalantirMarkup(content)}</p>`,
            loaded: state === "loaded" ? source.render(content, username) : ""
        }[state];
        return `
            <details class="palantir-user-card is-${state}" data-user-source="${source.key}"
                     aria-busy="${state === "loading"}"${open ? " open" : ""}>
                <summary class="palantir-user-card__head">
                    <i class="mdi ${source.icon}" aria-hidden="true"></i>
                    <h4>${escapePalantirMarkup(source.title)}</h4>
                    ${count === null ? "" : `<span class="palantir-user-card__count">${count}</span>`}
                    ${state === "loaded" && source.badge ? source.badge(content) : ""}
                    ${state === "error" ? "<i class=\"mdi mdi-alert-circle-outline palantir-user-card__alert\" aria-hidden=\"true\"></i>" : ""}
                    <i class="mdi mdi-chevron-down palantir-user-card__chevron" aria-hidden="true"></i>
                </summary>
                <div class="palantir-user-card__body">${body}</div>
            </details>`;
    }

    /**
     * Expand the first card that has something to show, once every card before it has answered, so the
     * card that opens does not depend on which endpoint answers first. Runs once per lookup.
     *
     * @param sequence the lookup the cards belong to
     */
    static openFirstCard(sequence) {
        if (PalantirUserLookup.firstCardOpened === sequence || sequence !== PalantirUserLookup.lookupSequence) {
            return;
        }
        for (const card of $("#userLookupResults .palantir-user-card").toArray()) {
            if (card.classList.contains("is-empty")) {
                continue;
            }
            if (!card.classList.contains("is-loading")) {
                card.open = true;
                PalantirUserLookup.firstCardOpened = sequence;
            }
            return;
        }
    }

    /**
     * Load one source for the user and redraw its card, unless a newer lookup has started since. A card
     * that is reloaded keeps whether it was expanded.
     *
     * @param source the source to load
     * @param username the user being looked up
     * @param sequence the lookup this load belongs to
     * @returns {Promise<{source: object, count: number|null}>} the source and how many records it found
     */
    static async loadSource(source, username, sequence) {
        const replace = (state, content) => {
            if (sequence === PalantirUserLookup.lookupSequence) {
                const current = $(`#userLookupResults [data-user-source="${source.key}"]`);
                current.find("table").filter((index, table) => $.fn.dataTable.isDataTable(table))
                    .each((index, table) => $(table).DataTable().destroy());
                current.replaceWith(PalantirUserLookup.card(source, state, content, username, current.prop("open") === true));
                if (state === "loaded" && source.afterRender) {
                    source.afterRender(content, username);
                }
                PalantirUserLookup.openFirstCard(sequence);
            }
        };
        const counted = count => {
            if (sequence === PalantirUserLookup.lookupSequence) {
                PalantirUserLookup.counts.set(source.key, count);
                PalantirUserLookup.summarize(username, sequence);
            }
        };
        try {
            const records = await source.load(username, sequence);
            replace(records.length === 0 && !source.shownEmpty ? "empty" : "loaded", records);
            counted(records.length);
            return {source, count: records.length};
        } catch (error) {
            replace("error", error.message);
            counted(null);
            return {source, count: null};
        }
    }

    /**
     * Summarize what the cards of a lookup found, once every card has answered, and again whenever a card loads later,
     * such as one reloaded after an action.
     *
     * @param username the user being looked up
     * @param sequence the lookup the cards belong to
     */
    static summarize(username, sequence) {
        if (sequence !== PalantirUserLookup.lookupSequence || PalantirUserLookup.settled !== sequence) {
            return;
        }
        const sources = PalantirUserLookup.availableSources();
        const counts = PalantirUserLookup.counts;
        const found = sources.filter(source => counts.get(source.key) > 0 && source.counted !== false);
        const failed = sources.filter(source => counts.has(source.key) && counts.get(source.key) === null);
        const parts = found.map(source => `${source.title} ${counts.get(source.key)}`);
        const summary = [
            parts.length > 0 ? `${username}: ${parts.join(" · ")}` : `Nothing is recorded for ${username}.`,
            failed.length > 0 ? `${failed.length} ${failed.length === 1 ? "source" : "sources"} could not be read.` : ""
        ].filter(Boolean).join(" ");
        $("#userLookupSummary").text(summary);
    }

    /**
     * Show no user: what an earlier lookup found is taken off the page, and the answers it is still waiting for are
     * dropped when they arrive.
     */
    static clear() {
        PalantirUserLookup.lookupSequence++;
        PalantirUserLookup.currentUsername = "";
        PalantirUserLookup.tokens = new Map();
        PalantirUserLookup.resolvedAttributes = null;
        PalantirUserLookup.counts = new Map();
        $("#userLookupResults table").filter((index, table) => $.fn.dataTable.isDataTable(table))
            .each((index, table) => $(table).DataTable().destroy());
        $("#userLookupResults").empty();
        $("#userLookupSummary").text("");
        $("#userLookupUsername").val("");
    }

    /**
     * Look up a user: draw a loading card per available source, load them all in parallel, then
     * summarize what was found.
     *
     * @param username the user to look up
     * @returns {Promise<void>} resolved once every source has answered
     */
    static async lookUp(username) {
        const trimmed = String(username ?? "").trim();
        if (trimmed === "") {
            return;
        }
        PalantirUserLookup.currentUsername = trimmed;
        PalantirLinks.shown(Tabs.USERS, trimmed);
        PalantirUserLookup.tokens = new Map();
        PalantirUserLookup.resolvedAttributes = null;
        PalantirUserLookup.counts = new Map();
        const sequence = ++PalantirUserLookup.lookupSequence;
        const sources = PalantirUserLookup.availableSources();
        $("#userLookupResults table").filter((index, table) => $.fn.dataTable.isDataTable(table))
            .each((index, table) => $(table).DataTable().destroy());
        $("#userLookupResults").html(sources.map(source => PalantirUserLookup.card(source, "loading", null, trimmed)).join(""));
        $("#userLookupSummary").text(`Looking up ${trimmed}…`);
        await Promise.all(sources.map(source => PalantirUserLookup.loadSource(source, trimmed, sequence)));
        if (sequence !== PalantirUserLookup.lookupSequence) {
            return;
        }
        PalantirUserLookup.settled = sequence;
        PalantirUserLookup.summarize(trimmed, sequence);

    }

    /**
     * Authorize the device typed on the QR Code Devices card to sign the user shown in by scanning a QR code, as the
     * QR devices endpoint registers it, then reload the card if that user is still shown. The devices are read again
     * to tell whether CAS kept it: without a device repository CAS keeps none and lets every device in.
     *
     * @returns {Promise<void>} resolved once the card is reloaded, or the device could not be authorized
     */
    static async authorizeQrDevice() {
        const field = $("#userQrDeviceId");
        const device = String(field.val() ?? "").trim();
        if (device === "") {
            field.trigger("focus");
            return;
        }
        const username = PalantirUserLookup.currentUsername;
        const sequence = PalantirUserLookup.lookupSequence;
        try {
            await $.ajax({
                url: `${CasActuatorEndpoints.qrDevices()}/${encodeURIComponent(username)}/${encodeURIComponent(device)}`,
                type: "POST",
                contentType: "application/x-www-form-urlencoded"
            });
            const devices = await PalantirUserLookup.get(`${CasActuatorEndpoints.qrDevices()}/${encodeURIComponent(username)}`);
            if (Array.isArray(devices) && devices.includes(device)) {
                notyf.success(`${device} may now sign ${username} in by scanning a QR code.`);
            } else {
                PalantirDialogs.warning("Device Not Kept",
                    "CAS accepted the device but keeps no QR code devices: with no device repository defined, every device may sign any user in, and none is listed. Define a device repository through CAS properties to authorize devices per user.");
            }
        } catch (xhr) {
            displayBanner(xhr);
            return;
        }
        const source = PalantirUserLookup.sources().find(entry => entry.key === "qrDevices");
        if (source && sequence === PalantirUserLookup.lookupSequence) {
            await PalantirUserLookup.loadSource(source, username, sequence);
        }
    }

    /**
     * Run a card action after the operator confirms it, then reload that card. What the action changes is settled when
     * its button is clicked, for the user then shown and named in the question, so going Back or looking up someone
     * else while the question is open never turns it on another user; the card is reloaded only if that user is still
     * shown.
     *
     * @param button the action button that was clicked
     */
    static runAction(button) {
        const data = button.dataset;
        const actions = {
            "end-session": {
                title: "End This SSO Session?",
                url: () => `${CasActuatorEndpoints.ssoSessions()}/${encodeURIComponent(data.ticket)}`
            },
            "end-all-sessions": {
                title: `End Every SSO Session of ${PalantirUserLookup.currentUsername}?`,
                text: "The user is signed out of single sign-on everywhere, and has to sign in again to every application.",
                url: () => `${CasActuatorEndpoints.ssoSessions()}/users/${encodeURIComponent(PalantirUserLookup.currentUsername)}`
            },
            "remove-mfa-device": {
                title: "Remove This MFA Device?",
                url: () => `${CasActuatorEndpoints.mfaDevices()}/${encodeURIComponent(data.username)}/${encodeURIComponent(data.provider)}/${encodeURIComponent(data.key)}`
            },
            "remove-trusted-device": {
                title: "Remove This Trusted Device?",
                url: () => `${CasActuatorEndpoints.multifactorTrustedDevices()}/${encodeURIComponent(data.key)}`
            },
            "remove-qr-device": {
                title: "Remove This QR Code Device?",
                text: "The device can no longer sign the user in by scanning a QR code, until it is authorized again.",
                url: () => `${CasActuatorEndpoints.qrDevices()}/${encodeURIComponent(data.key)}`
            },
            "reset-aup": {
                title: `Reset the Acceptable Usage Policy for ${PalantirUserLookup.currentUsername}?`,
                text: "The user is asked to accept the policy again at their next sign-in.",
                url: () => `${CasActuatorEndpoints.acceptableUsagePolicy()}/${encodeURIComponent(PalantirUserLookup.currentUsername)}`
            },
            "remove-throttle": {
                title: "Remove This Throttled Attempt?",
                url: () => `${CasActuatorEndpoints.throttles()}?key=${encodeURIComponent(data.key)}`
            },
            "revoke-consent": {
                title: "Revoke This Consent Decision?",
                url: () => `${CasActuatorEndpoints.attributeConsent()}/${encodeURIComponent(data.principal)}/${encodeURIComponent(data.id)}`
            },
            "revoke-token": {
                title: "Revoke This Token?",
                text: "The application can no longer use it, and has to ask the user again.",
                urls: () => [PalantirUserLookup.tokens.get(data.token)].filter(Boolean)
                    .map(token => `${CasActuatorEndpoints.oauthTokens()}/${encodeURIComponent(token)}`)
            },
            "revoke-all-consent": {
                title: `Revoke Every Consent Decision of ${PalantirUserLookup.currentUsername}?`,
                text: "The user is asked for consent again the next time an application asks for their attributes.",
                url: () => `${CasActuatorEndpoints.attributeConsent()}/${encodeURIComponent(PalantirUserLookup.currentUsername)}`
            },
            "revoke-all-tokens": {
                title: `Revoke Every Token of ${PalantirUserLookup.currentUsername}?`,
                text: "Their applications can no longer use these tokens, and have to ask the user again.",
                urls: () => [...PalantirUserLookup.tokens.values()]
                    .map(token => `${CasActuatorEndpoints.oauthTokens()}/${encodeURIComponent(token)}`)
            }
        };
        const action = actions[data.userAction];
        const card = button.closest("[data-user-source]");
        const source = PalantirUserLookup.sources().find(entry => entry.key === card?.dataset.userSource);
        if (!action || !source) {
            return;
        }
        const username = PalantirUserLookup.currentUsername;
        const sequence = PalantirUserLookup.lookupSequence;
        const urls = action.urls ? action.urls() : [action.url()];
        PalantirDialogs.confirm({
            title: action.title,
            text: action.text ?? "This cannot be undone."
        }).then(async result => {
            if (!result.isConfirmed) {
                return;
            }
            for (const url of urls) {
                try {
                    await $.ajax({url: url, type: "DELETE", contentType: "application/x-www-form-urlencoded"});
                } catch (xhr) {
                    displayBanner(xhr);
                    break;
                }
            }
            if (sequence === PalantirUserLookup.lookupSequence) {
                await PalantirUserLookup.loadSource(source, username, sequence);
            }
        });
    }
}

/**
 * Wire the Users page: the lookup form, the activity window and the card actions.
 */
async function initializeUserLookupOperations() {
    $("#userLookupButton").off("click").on("click", () => {
        const form = document.getElementById("fmUserLookup");
        if (form.reportValidity()) {
            PalantirUserLookup.lookUp($("#userLookupUsername").val());
        }
    });
    $("#userLookupAuditWindow").off("change selectmenuchange").on("change selectmenuchange", () => {
        const activity = PalantirUserLookup.availableSources().find(source => source.key === "activity");
        if (activity && PalantirUserLookup.currentUsername) {
            PalantirUserLookup.loadSource(activity, PalantirUserLookup.currentUsername, PalantirUserLookup.lookupSequence);
        }
    });
    $("#userLookupResults").off("click").on("click", "[data-user-action]", event => {
        PalantirUserLookup.runAction(event.currentTarget);
    }).on("click", "[data-user-copy]", async event => {
        const button = event.currentTarget;
        try {
            await navigator.clipboard.writeText(button.dataset.userCopy);
            button.classList.add("is-copied");
            setTimeout(() => button.classList.remove("is-copied"), 1500);
        } catch (error) {
            console.debug("The ticket could not be copied", error);
        }
    });
    $("#userLookupResults").on("click", "[data-user-navigate=interrupts]", async event => {
        const username = event.currentTarget.dataset.username;
        if (await PalantirScripts.ready("authentication")) {
            await openInterruptInquiry(username);
        }
    });
    $("#userLookupResults").on("click", "[data-user-navigate=credentials]", async event => {
        const username = event.currentTarget.dataset.username;
        if (await PalantirScripts.ready("authentication")) {
            await PalantirCredentialStatus.openFor(username);
        }
    });
    $("#userLookupResults").on("click", "[data-user-navigate=deferred-issuance]", async event => {
        const username = event.currentTarget.dataset.username;
        if (await PalantirScripts.ready("authentication")) {
            await PalantirDeferredIssuance.openFor(username);
        }
    });
    $("#userLookupResults").on("click", "[data-user-qr-authorize]", () => PalantirUserLookup.authorizeQrDevice());
    $("#userLookupResults").on("click", "[data-user-scim-provision]", event => PalantirUserLookup.provisionScim(event.currentTarget));
    $("#userLookupResults").on("selectmenuchange change", "#userScimTarget", event => {
        const value = String($(event.currentTarget).val() ?? "");
        PalantirUserLookup.scimService = value === "" ? null : value;
        PalantirUserLookup.reloadScim(PalantirUserLookup.currentUsername, PalantirUserLookup.lookupSequence);
    });
    initializeContextMenu({
        selector: "#userLookupResults [data-user-scim-menu]",
        trigger: "left",
        items: {
            json: {name: "View SCIM Resource", icon: contextMenuIcon("mdi-code-json")},
            copy: {name: "Copy SCIM ID", icon: contextMenuIcon("mdi-content-copy")},
            deactivate: {
                name: "Deactivate…",
                icon: contextMenuIcon("mdi-account-off-outline"),
                write: "scim",
                disabled: () => PalantirUserLookup.scimAccount?.status !== "active"
            }
        },
        callback: async key => {
            const account = PalantirUserLookup.scimAccount;
            if (key === "json" && account?.resource) {
                showPalantirCodeDialog("userScimResourceDialog", `SCIM Resource of ${account.username}`,
                    JSON.stringify(account.resource, null, 2), "json");
            } else if (key === "copy" && account?.resource?.id) {
                try {
                    await navigator.clipboard.writeText(account.resource.id);
                    notyf.success("The SCIM ID is copied.");
                } catch {
                    notyf.error("The SCIM ID could not be copied.");
                }
            } else if (key === "deactivate") {
                await PalantirUserLookup.deactivateScim();
            }
        }
    });
    $("#userLookupResults").on("click", "[data-user-release]", async event => {
        const picked = PalantirAttributeRelease.picked(String($("#userReleaseApplication").val() ?? ""));
        if (picked === null) {
            $("#userReleaseResult").html(palantirHtml`<p class="palantir-user-card__note is-error"><i class="mdi mdi-alert-circle-outline" aria-hidden="true"></i>${
                "Pick an application from the list: what is typed names no single application."}</p>`);
            $("#userReleaseApplication").trigger("focus");
            return;
        }
        const button = $(event.currentTarget).prop("disabled", true);
        const service = String(picked.id);
        const result = $("#userReleaseResult").html("<p class=\"palantir-user-card__note\">Working out the attributes…</p>");
        try {
            const released = await PalantirAttributeRelease.preview(PalantirUserLookup.currentUsername, service);
            const resolved = PalantirUserLookup.resolvedAttributes;
            result.html(PalantirAttributeRelease.render(released.attributes,
                resolved?.username === PalantirUserLookup.currentUsername ? resolved.attributes : null));
        } catch (error) {
            result.html(palantirHtml`<p class="palantir-user-card__note is-error"><i class="mdi mdi-alert-circle-outline" aria-hidden="true"></i>${error.message}</p>`);
        } finally {
            button.prop("disabled", false);
        }
    });
}

/**
 * The attributes an application would receive for a user, worked out by CAS with the application's attribute release
 * policy, as on the Users page and from an application's menu. The user's attributes are resolved without a password,
 * so attributes that only come from authenticating, such as those a login adds, are not part of the preview.
 */
class PalantirAttributeRelease {
    static choices = [];

    static selected = null;

    /**
     * The application to preview: the one picked from the suggestions, else the one application whose id or name is
     * typed. When what is typed is the id of one application and the name of another, or the name of several, nothing
     * is picked and the operator is asked to choose from the list.
     *
     * @param typed what the field holds
     * @returns {object|null} the application, or null when none is picked or exactly named
     */
    static picked(typed) {
        const text = typed.trim();
        if (PalantirAttributeRelease.selected) {
            return PalantirAttributeRelease.selected;
        }
        if (text === "") {
            return null;
        }
        const named = PalantirAttributeRelease.choices.filter(service => String(service.id) === text
            || String(service.name ?? "").toLowerCase() === text.toLowerCase());
        return named.length === 1 ? named[0] : null;
    }

    /**
     * Whether the preview can run: the release endpoint is enabled and accepts the POST it answers to.
     *
     * @returns {boolean} true when the preview can run
     */
    static available() {
        return PalantirAvailability.attributeRelease();
    }

    /**
     * The applications to choose from, by name.
     *
     * @returns {Promise<object[]>} the applications
     */
    static async applications() {
        let services = typeof registeredServicesById !== "undefined" ? [...registeredServicesById.values()] : [];
        if (services.length === 0) {
            try {
                const response = await $.get(CasActuatorEndpoints.registeredServices());
                services = Array.isArray(response?.[1]) ? response[1] : [];
            } catch (error) {
                console.debug("The applications could not be read for the attribute release preview", error);
            }
        }
        return services.slice().sort((left, right) => String(left.name ?? "").localeCompare(String(right.name ?? "")));
    }

    /**
     * Ask CAS for the attributes an application would receive for a user.
     *
     * @param username the user
     * @param service the numeric id of the application
     * @returns {Promise<{username: string, attributes: object}>} the released attributes
     */
    static async preview(username, service) {
        try {
            return await $.ajax({
                url: CasActuatorEndpoints.releaseAttributes(),
                type: "POST",
                contentType: "application/json",
                dataType: "json",
                data: JSON.stringify({username: username, service: String(service)})
            });
        } catch (xhr) {
            const message = xhr?.responseJSON?.message ?? xhr?.responseJSON?.error;
            throw new Error(message
                ? `CAS could not work out the attributes: ${message}`
                : "CAS could not work out the attributes for this user and application; the application may be disabled.");
        }
    }

    /**
     * Draw the released attributes, and the user's attributes that are not released under the same name.
     *
     * @param attributes the released attributes, by name
     * @param resolved the user's attributes, by name, when known
     * @returns {string} the markup
     */
    static render(attributes, resolved) {
        const released = Object.entries(attributes ?? {}).sort(([left], [right]) => left.localeCompare(right));
        const rows = released.map(([name, values]) => `
            <tr class="mdc-data-table__row">
                <td class="mdc-data-table__cell">${palantirCode(name)}</td>
                <td class="mdc-data-table__cell">${palantirCode([].concat(values ?? []).join(", "))}</td>
            </tr>`).join("");
        const withheld = resolved
            ? Object.keys(resolved).filter(name => !Object.hasOwn(attributes ?? {}, name)).sort()
            : [];
        return `
            ${released.length === 0
        ? "<p class=\"palantir-user-card__note\">The application would receive no attributes for this user.</p>"
        : `<table class="mdc-data-table__table table table-striped noborder palantir-user-release__table">
                    <thead>
                    <tr class="mdc-data-table__header-row">
                        <th class="mdc-data-table__header-cell" scope="col">Released As</th>
                        <th class="mdc-data-table__header-cell" scope="col">Value(s)</th>
                    </tr>
                    </thead>
                    <tbody class="mdc-data-table__content">${rows}</tbody>
                </table>`}
            ${withheld.length > 0 ? `
                <p class="palantir-user-card__secondary">Not released under the same name:
                    ${withheld.map(name => `<span class="palantir-tag">${escapePalantirMarkup(name)}</span>`).join(" ")}</p>` : ""}
            <p class="palantir-user-card__note">
                <i class="mdi mdi-information-outline" aria-hidden="true"></i>
                Worked out by the application's attribute release policy without signing the user in; what a protocol adds
                on top, such as SAML2 attribute name formats or OpenID Connect claims mapped from scopes, is not shown.
            </p>`;
    }

    /**
     * Preview the attributes an application would receive, from its menu: ask for the user, then show the attributes.
     *
     * @param serviceId the numeric id of the application
     * @returns {Promise<void>} resolved once the preview is closed
     */
    static async openForApplication(serviceId) {
        const service = typeof registeredServicesById !== "undefined" ? registeredServicesById.get(String(serviceId)) : null;
        const name = service?.name ?? `application ${serviceId}`;
        const asked = await Swal.fire({
            titleText: `Preview What ${name} Receives`,
            input: "text",
            inputLabel: "Username",
            inputValue: PalantirUserLookup.currentUsername,
            inputAttributes: {autocapitalize: "off", autocomplete: "off"},
            showCancelButton: true,
            confirmButtonText: "Preview",
            showLoaderOnConfirm: true,
            inputValidator: value => String(value ?? "").trim() === "" ? "Enter a username." : null,
            preConfirm: async value => {
                try {
                    return {username: String(value).trim(), released: await PalantirAttributeRelease.preview(String(value).trim(), serviceId)};
                } catch (error) {
                    Swal.showValidationMessage(error.message);
                    return false;
                }
            }
        });
        if (!asked.isConfirmed) {
            return;
        }
        let resolved = null;
        if (CasActuatorEndpoints.personDirectory()) {
            try {
                resolved = (await $.get(`${CasActuatorEndpoints.personDirectory()}/cache/${encodeURIComponent(asked.value.username)}`))?.attributes ?? null;
            } catch (error) {
                resolved = null;
            }
        }
        await Swal.fire({
            titleText: `What ${name} Receives for ${asked.value.username}`,
            html: `<div class="palantir-user-release is-dialog">${PalantirAttributeRelease.render(asked.value.released.attributes, resolved)}</div>`,
            width: Math.min(900, $(window).width() - 32),
            confirmButtonText: "Close"
        });
    }
}
