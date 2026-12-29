/**
 * Checks on the registered applications that point out definitions worth a second look, made in the browser from the
 * definitions Palantir already read: a pattern that matches every address, one that allows plain HTTP, the same pattern
 * as an application CAS evaluates first, an expired application and one with no description and no contacts. The
 * applications list can be narrowed to the applications with a check, their cards say so, and an application's page
 * lists its checks.
 */
class PalantirApplicationChecks {
    static PROBE = "https://palantir-check.invalid/any/path?query=value";

    static earlier = {key: null, winners: new Map()};

    static expressions = {key: null, compiled: new Map()};

    /**
     * The checks an application does not pass, warnings first.
     *
     * @param service the application's definition
     * @returns {Array<{key: string, label: string, detail: string, tone: string, icon: string}>} the checks
     */
    static of(service) {
        if (!service || typeof service !== "object") {
            return [];
        }
        const checks = [];
        if (PalantirApplicationChecks.catchAll(service)) {
            checks.push({key: "catchAll", label: "Catch-All", tone: "is-warning", icon: "mdi-asterisk",
                detail: PalantirApplicationChecks.isClient(service)
                    ? "Its redirect URI pattern accepts every address, so codes and tokens can be sent anywhere."
                    : "Its pattern matches every address, so it can take requests meant for other applications."});
        }
        if (PalantirApplicationChecks.plainHttp(service)) {
            checks.push({key: "plainHttp", label: "Plain HTTP", tone: "is-warning", icon: "mdi-lock-open-variant-outline",
                detail: "Its pattern allows addresses over plain HTTP."});
        }
        const winner = PalantirApplicationChecks.shadowedBy(service);
        if (winner) {
            checks.push({key: "samePattern", label: "Same Pattern", tone: "is-warning", icon: "mdi-content-duplicate",
                detail: `Same pattern as ${winner.name ?? `application ${winner.id}`}, which CAS evaluates first, so CAS never uses this one.`});
        }
        const expired = PalantirApplicationChecks.expiredOn(service);
        if (expired) {
            const on = expired.date.toLocaleDateString(undefined, {dateStyle: "medium", ...(expired.utc ? {timeZone: "UTC"} : {})});
            checks.push({key: "expired", label: "Expired", tone: "is-warning", icon: "mdi-calendar-remove-outline",
                detail: `Expired on ${on}; CAS refuses sign-ins to it.`});
        }
        if (PalantirApplicationChecks.undocumented(service)) {
            checks.push({key: "undocumented", label: "Undocumented", tone: "is-info", icon: "mdi-text-box-remove-outline",
                detail: "It has no description and no contacts."});
        }
        return checks;
    }

    /**
     * Whether an application is an OAuth or OpenID Connect client, which CAS finds by its client id rather than by its
     * pattern, a redirect URI pattern.
     *
     * @param service the application's definition
     * @returns {boolean} true for a client
     */
    static isClient(service) {
        return /OAuthRegisteredService|OidcRegisteredService/.test(String(service["@class"] ?? ""));
    }

    /**
     * Whether an application's address is a URL its pattern is written for, rather than a SAML entity id.
     *
     * @param service the application's definition
     * @returns {boolean} true when its pattern matches URLs
     */
    static matchesUrls(service) {
        return !String(service["@class"] ?? "").includes("SamlRegisteredService");
    }

    /**
     * The application's pattern as a browser regular expression, the way its matching strategy applies it: whole for
     * the default full match, anywhere for a partial match, and none for literal and starts-with matching; ignoring
     * case, as CAS compiles service patterns. A pattern the browser cannot read, such as one with Java-only syntax,
     * gives none. Expressions are compiled once for each version of the list.
     *
     * @param service the application's definition
     * @returns {RegExp|null} the expression
     */
    static expression(service) {
        const strategy = String(service.matchingStrategy?.["@class"] ?? "FullRegexRegisteredServiceMatchingStrategy");
        if (!strategy.includes("Regex") || !service.serviceId) {
            return null;
        }
        const version = `${PalantirRegisteredServices.version}:${registeredServicesById.size}`;
        if (PalantirApplicationChecks.expressions.key !== version) {
            PalantirApplicationChecks.expressions = {key: version, compiled: new Map()};
        }
        const partial = strategy.includes("PartialRegex");
        const key = `${partial ? "partial" : "full"}|${service.serviceId}`;
        const compiled = PalantirApplicationChecks.expressions.compiled;
        if (!compiled.has(key)) {
            try {
                compiled.set(key, partial ? new RegExp(service.serviceId, "i") : new RegExp(`^(?:${service.serviceId})$`, "i"));
            } catch (error) {
                compiled.set(key, null);
            }
        }
        return compiled.get(key);
    }

    /**
     * Whether the pattern matches an address no deployment would register, and so every address.
     *
     * @param service the application's definition
     * @returns {boolean} true when it matches everything
     */
    static catchAll(service) {
        const expression = PalantirApplicationChecks.matchesUrls(service) ? PalantirApplicationChecks.expression(service) : null;
        return expression !== null && expression.test(PalantirApplicationChecks.PROBE);
    }

    /**
     * Whether the pattern allows plain HTTP, other than for this machine: the scheme before the pattern's first
     * <code>://</code>, compiled on its own, accepts <code>http</code>, and the host after it is not only this machine;
     * or, for literal and starts-with matching, the address starts with <code>http://</code>.
     *
     * @param service the application's definition
     * @returns {boolean} true when it allows plain HTTP
     */
    static plainHttp(service) {
        if (!PalantirApplicationChecks.matchesUrls(service)) {
            return false;
        }
        const strategy = String(service.matchingStrategy?.["@class"] ?? "");
        if (strategy.includes("Literal") || strategy.includes("StartsWith")) {
            const address = String(strategy.includes("StartsWith") ? service.matchingStrategy?.expectedUrl ?? service.serviceId : service.serviceId ?? "")
                .toLowerCase();
            return address.startsWith("http://") && !PalantirApplicationChecks.isLocal(address.substring("http://".length));
        }
        const pattern = String(service.serviceId ?? "");
        const separator = /:(?:\\\/|\/)(?:\\\/|\/)/.exec(pattern);
        if (separator === null) {
            return false;
        }
        try {
            const scheme = new RegExp(`^(?:${pattern.substring(0, separator.index).replace(/^\^/, "")})$`, "i");
            const rest = pattern.substring(separator.index + separator[0].length).replace(/\\(.)/g, "$1").toLowerCase();
            return scheme.test("http") && !PalantirApplicationChecks.isLocal(rest);
        } catch (error) {
            return false;
        }
    }

    /**
     * Whether what follows <code>http://</code> names only this machine: <code>localhost</code>,
     * <code>127.0.0.1</code> or <code>[::1]</code>, or a group of them, whatever port follows.
     *
     * @param rest what follows the scheme, with its escapes removed
     * @returns {boolean} true for this machine only
     */
    static isLocal(rest) {
        const group = /^\(([^()]*)\)/.exec(rest);
        const host = rest.startsWith("[") ? rest.substring(0, rest.indexOf("]") + 1) : /^[^:/(?#]*/.exec(rest)[0];
        const hosts = group ? group[1].split("|") : [host];
        return hosts.every(name => /^(localhost|127\.0\.0\.1|\[::1\])$/.test(name));
    }

    /**
     * The application CAS evaluates before this one with the same type and the same pattern, so this one is never
     * used. Applications are evaluated by their order, then their name ignoring case, compared character by character
     * as CAS does, and then their id; the winners are worked out
     * once for each version of the list. Only CAS applications are checked: CAS finds OAuth and OpenID Connect clients by
     * their client id, SAML2 service providers by their metadata and WS-Federation relying parties by their realm, so
     * two of those may share a pattern.
     *
     * @param service the application's definition
     * @returns {object|null} the application evaluated first, or null
     */
    static shadowedBy(service) {
        const key = `${PalantirRegisteredServices.version}:${registeredServicesById.size}`;
        if (PalantirApplicationChecks.earlier.key !== key) {
            const winners = new Map();
            const folded = value => String(value ?? "").toUpperCase().toLowerCase();
            const ordered = [...registeredServicesById.values()].toSorted((first, second) => {
                const [left, right] = [folded(first.name), folded(second.name)];
                return (Number(first.evaluationOrder) || 0) - (Number(second.evaluationOrder) || 0)
                    || (left < right ? -1 : left > right ? 1 : 0)
                    || Number(first.id) - Number(second.id);
            });
            for (const entry of ordered) {
                const group = PalantirApplicationChecks.patternGroup(entry);
                if (entry.serviceId && !winners.has(group)) {
                    winners.set(group, entry);
                }
            }
            PalantirApplicationChecks.earlier = {key, winners};
        }
        if (!String(service["@class"] ?? "").endsWith(".CasRegisteredService")) {
            return null;
        }
        const winner = PalantirApplicationChecks.earlier.winners.get(PalantirApplicationChecks.patternGroup(service));
        return winner && String(winner.id) !== String(service.id) ? winner : null;
    }

    /**
     * What makes two applications match the same addresses: their type, their pattern and how their matching strategy
     * applies it.
     *
     * @param service the application's definition
     * @returns {string} the key
     */
    static patternGroup(service) {
        const strategy = service.matchingStrategy ?? {};
        return [service["@class"], strategy["@class"] ?? "org.apereo.cas.services.FullRegexRegisteredServiceMatchingStrategy",
            Boolean(strategy.caseInsensitive), strategy.expectedUrl ?? "", service.serviceId].join("|");
    }

    /**
     * When the application expired, if its expiration date has passed. A date and time without a zone, in ISO form or as
     * <code>MM/dd/yyyy HH:mm</code> or <code>MM/dd/yyyy hh:mm a</code>, is read as UTC, as CAS reads it, and a zone name
     * after the offset is set aside. A date alone, <code>yyyy-MM-dd</code> as the wizard saves it or
     * <code>MM/dd/yyyy</code>, takes the server's time of day in CAS, so it counts as expired only once that whole UTC
     * day has passed; a date or date-time without a zone is shown as written, in UTC.
     *
     * @param service the application's definition
     * @returns {{date: Date, utc: boolean}|null} the expiration date, and whether it was written without a zone and is
     *          shown in UTC, or null
     */
    static expiredOn(service) {
        const value = service.expirationPolicy?.expirationDate;
        if (!value) {
            return null;
        }
        const text = String(value).trim();
        const iso = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text);
        const slashed = /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/.exec(text);
        if (iso || slashed) {
            const [year, month, day] = iso ? [iso[1], iso[2], iso[3]] : [slashed[3], slashed[1], slashed[2]];
            const start = new Date(Date.UTC(Number(year), Number(month) - 1, Number(day)));
            return Number.isNaN(start.getTime()) || start.getTime() + 86400000 > Date.now() ? null : {date: start, utc: true};
        }
        const american = /^(\d{1,2})\/(\d{1,2})\/(\d{4})\s+(\d{1,2}):(\d{2})(?:\s*([AP]M))?$/i.exec(text);
        const local = /T\d{2}:\d{2}/.test(text) && !/(Z|[+-]\d{2}:?\d{2})(\[.*\])?$/i.test(text);
        const hour = american ? Number(american[4]) % (american[6] ? 12 : 24) + (/^PM$/i.test(american[6] ?? "") ? 12 : 0) : 0;
        const date = american
            ? new Date(Date.UTC(Number(american[3]), Number(american[1]) - 1, Number(american[2]), hour, Number(american[5])))
            : new Date(local ? `${text}Z` : text.replace(/\[.*\]$/, ""));
        return Number.isNaN(date.getTime()) || date.getTime() > Date.now() ? null : {date, utc: Boolean(american) || local};
    }

    /**
     * Whether the application has neither a description nor contacts; a description that is only markup, such as an
     * empty paragraph from the editor, counts as none.
     *
     * @param service the application's definition
     * @returns {boolean} true when it is undocumented
     */
    static undocumented(service) {
        const description = String(service.description ?? "");
        return (description.includes("<") ? describePalantirDescription(description) : description.trim()) === ""
            && PalantirApplicationAccess.entries(service.contacts).filter(contact => contact?.name || contact?.email).length === 0;
    }

    /**
     * How many registered applications have a check.
     *
     * @returns {number} the count
     */
    static count() {
        return [...registeredServicesById.values()].filter(service => PalantirApplicationChecks.of(service).length > 0).length;
    }

    /**
     * The tag a card shows for an application's checks, or nothing when it passes them all.
     *
     * @param service the application's definition
     * @returns {string} the markup
     */
    static tag(service) {
        const checks = PalantirApplicationChecks.of(service);
        if (checks.length === 0) {
            return "";
        }
        const tone = checks.some(check => check.tone === "is-warning") ? "is-warning" : "is-info";
        const title = checks.map(check => `${check.label}: ${check.detail}`).join("\n");
        return `<span class="palantir-tag palantir-check-tag ${tone}" title="${escapePalantirMarkup(title)}">
            <i class="mdi mdi-stethoscope" aria-hidden="true"></i>${escapePalantirMarkup(checks.map(check => check.label).join(", "))}</span>`;
    }

    /**
     * List an application's checks on its page, or hide the list when it passes them all.
     *
     * @param service the application's definition
     */
    static render(service) {
        const checks = PalantirApplicationChecks.of(service);
        $("#applicationDetailChecks").prop("hidden", checks.length === 0);
        $("#applicationDetailCheckList").empty().append(checks.map(check =>
            $("<li>", {class: check.tone}).append(
                $("<i>", {class: `mdi ${check.icon}`, "aria-hidden": "true"}),
                $("<div>").append($("<strong>", {text: check.label}), $("<span>", {text: check.detail})))));
    }
}
