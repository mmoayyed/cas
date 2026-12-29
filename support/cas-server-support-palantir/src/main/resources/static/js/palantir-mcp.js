/**
 * The MCP Server page: what the MCP server of CAS offers, as its catalog endpoint describes it, and a workbench that
 * calls it through the MCP endpoint itself, either with an access token CAS issues when the operator signs in with CAS,
 * or with MCP credentials the operator gives for the page. Neither is kept anywhere but in the memory of the page. Calls go through the same authentication, confirmation and auditing as those of any MCP client;
 * a tool that changes CAS asks for confirmation, which the panel shows as a dialog. When CAS knows tenants, the page may
 * act in one of them: the workbench names it with the tenant header, so the MCP server lists and runs tools as that
 * tenant, and the Access and Sessions tabs only show that tenant's requests and sessions.
 */
class PalantirMcp {
    static PROTOCOL_VERSION = "2025-06-18";

    static SIGN_IN_MESSAGE = "cas-palantir-mcp-sign-in";

    static SIGN_IN_SECRET = "mcp";

    static resuming = false;

    static outputEditor = null;

    static argumentsEditor = null;

    static KINDS = Object.freeze({
        read: {label: "Read", icon: "mdi-eye-outline"},
        write: {label: "Changes CAS", icon: "mdi-pencil-lock-outline"},
        resource: {label: "Resources", icon: "mdi-file-document-outline"},
        prompt: {label: "Prompts", icon: "mdi-message-text-outline"}
    });

    static catalog = null;

    static entries = [];

    static filter = "all";

    static selected = null;

    static connection = null;

    static tenant = null;

    static allowed = null;

    static history = [];

    static requestId = 0;

    static view = "result";

    static last = null;

    /**
     * Show the panel: read the catalog the first time, then draw the list, the connection and the selected entry, and
     * connect again with an access token CAS issued earlier in this tab, if it has not expired.
     *
     * @returns {Promise<void>} resolved once the panel is drawn
     */
    static async show() {
        if (!CasActuatorEndpoints.mcpServer()) {
            return;
        }
        if (!PalantirMcp.catalog) {
            const {answered, value} = await PalantirBusy.during({
                region: "#mcpworkbench-tab",
                label: "Reading what the MCP server offers",
                failure: "The MCP server could not be described",
                request: () => $.get(CasActuatorEndpoints.mcpServer())
            });
            if (!answered || !value) {
                $("#mcpDetail").html("<p class=\"palantir-empty-state\">The MCP server is not running.</p>");
                return;
            }
            PalantirMcp.catalog = value;
            PalantirMcp.entries = PalantirMcp.entriesOf(value);
            PalantirMcp.bind();
        }
        PalantirMcp.drawConnection();
        PalantirMcp.drawFilters();
        PalantirMcp.drawList();
        PalantirMcp.select(PalantirMcp.selected?.key ?? PalantirMcp.entries[0]?.key);
        PalantirMcp.loadTenants().catch(error => console.debug("Could not list the tenants", error));
        PalantirMcp.resume().catch(error => console.debug("Could not connect to the MCP server again", error));
    }

    /**
     * Offer the tenants CAS knows in the tenant picker, once; the picker stays hidden when there are none.
     *
     * @returns {Promise<void>} resolved once the tenants are offered
     */
    static async loadTenants() {
        const picker = $("#mcpTenant");
        if (!CasActuatorEndpoints.multitenancy() || !CAS_FEATURES.includes("Multitenancy") || picker.data("loaded")) {
            return;
        }
        picker.data("loaded", true);
        const response = await $.get(`${CasActuatorEndpoints.multitenancy()}/tenants`);
        const tenants = Object.values(response ?? {}).map(tenant => tenant?.id).filter(Boolean).sort();
        tenants.forEach(tenant => picker.append($("<option>").val(tenant).text(tenant)));
        $("#mcpTenantPicker").toggleClass("hide", tenants.length === 0);
        if (picker.selectmenu("instance")) {
            picker.selectmenu("refresh");
        }
    }

    /**
     * The header that names the tenant the page acts in, if any.
     *
     * @returns {object} the header, or nothing outside any tenant
     */
    static tenantHeaders() {
        return PalantirMcp.tenant ? {"X-Tenant-Id": PalantirMcp.tenant} : {};
    }

    /**
     * Act in another tenant, or outside any tenant: an MCP session belongs to the tenant it was started in, so the
     * workbench ends its session and connects again with the same credentials, and the Access and Sessions tabs are read
     * again for that tenant.
     *
     * @param tenant the tenant id, or nothing for no tenant
     * @returns {Promise<void>} resolved once the page acts in the tenant
     */
    static async changeTenant(tenant) {
        const chosen = tenant || null;
        if (chosen === PalantirMcp.tenant) {
            return;
        }
        const connection = PalantirMcp.connection;
        if (connection?.session) {
            try {
                await fetch(PalantirMcp.url(), {method: "DELETE", credentials: "omit", headers: PalantirMcp.headers(connection)});
            } catch (error) {
                console.debug("The MCP session could not be ended", error);
            }
        }
        PalantirMcp.tenant = chosen;
        if (connection) {
            PalantirMcp.connection = null;
            const reconnected = await PalantirMcp.open({kind: connection.kind, authorization: connection.authorization, user: connection.user}, true);
            if (reconnected) {
                notyf.success(chosen ? `The MCP server now acts in tenant ${chosen}.` : "The MCP server now acts outside any tenant.");
            } else {
                notyf.error(chosen ? `Could not connect to the MCP server in tenant ${chosen}.` : "Could not connect to the MCP server.");
            }
        }
        PalantirMcpAccess.readAccess();
        PalantirMcpAccess.readSessions();
    }

    /**
     * The entries of the catalog, one per tool, resource, resource template and prompt.
     *
     * @param catalog the catalog
     * @returns {Array<object>} the entries, tools first
     */
    static entriesOf(catalog) {
        const tools = (catalog.tools ?? []).map(tool => ({
            key: `tool:${tool.name}`, kind: tool.changesCas ? "write" : "read", type: "tool", name: tool.name,
            title: tool.title, description: tool.description ?? "", item: tool
        }));
        const resources = (catalog.resources ?? []).map(resource => ({
            key: `resource:${resource.uri}`, kind: "resource", type: "resource", name: resource.uri,
            title: resource.title ?? resource.name, description: resource.description ?? "", item: resource
        }));
        const templates = (catalog.resourceTemplates ?? []).map(template => ({
            key: `template:${template.uriTemplate}`, kind: "resource", type: "template", name: template.uriTemplate,
            title: template.title ?? template.name, description: template.description ?? "", item: template
        }));
        const prompts = (catalog.prompts ?? []).map(prompt => ({
            key: `prompt:${prompt.name}`, kind: "prompt", type: "prompt", name: prompt.name,
            title: prompt.title, description: prompt.description ?? "", item: prompt
        }));
        return [...tools, ...resources, ...templates, ...prompts];
    }

    /**
     * Listen to the search, the filters, the list and the detail.
     */
    static bind() {
        $("#mcpCatalogSearch").off("input.mcp").on("input.mcp", () => PalantirMcp.drawList());
        $("#mcpCatalogFilters").off("click.mcp").on("click.mcp", "[data-mcp-filter]", event => {
            PalantirMcp.filter = event.currentTarget.dataset.mcpFilter;
            PalantirMcp.drawFilters();
            PalantirMcp.drawList();
        });
        $("#mcpCatalogList")
            .off("click.mcp").on("click.mcp", "[data-mcp-entry]", event => PalantirMcp.select(event.currentTarget.dataset.mcpEntry))
            .off("keydown.mcp").on("keydown.mcp", "[data-mcp-entry]", event => PalantirMcp.moveInList(event));
        $("#mcpTenant").off("selectmenuchange.mcp change.mcp").on("selectmenuchange.mcp change.mcp",
            () => PalantirMcp.changeTenant(String($("#mcpTenant").val() ?? "")));
        $("#mcpConnection").off("click.mcp").on("click.mcp", "[data-mcp-action]", event => {
            const action = event.currentTarget.dataset.mcpAction;
            if (action === "connect") {
                PalantirMcp.connect();
            } else if (action === "disconnect") {
                PalantirMcp.disconnect();
            }
        });
        $("#mcpDetail")
            .off("click.mcp").on("click.mcp", "[data-mcp-action]", event => PalantirMcp.act(event.currentTarget.dataset.mcpAction, event.currentTarget))
            .off("keydown.mcp").on("keydown.mcp", "form", event => {
                if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
                    event.preventDefault();
                    PalantirMcp.run();
                }
            })
            .off("submit.mcp").on("submit.mcp", "form", event => {
                event.preventDefault();
                PalantirMcp.run();
            });
    }

    /**
     * Move through the list with the arrow keys, and select with Enter or Space.
     *
     * @param event the key press
     */
    static moveInList(event) {
        const items = $("#mcpCatalogList [data-mcp-entry]").toArray();
        const index = items.indexOf(event.currentTarget);
        const next = {ArrowDown: index + 1, ArrowUp: index - 1, Home: 0, End: items.length - 1}[event.key];
        if (next !== undefined && items[next]) {
            event.preventDefault();
            items.forEach(item => item.setAttribute("tabindex", item === items[next] ? "0" : "-1"));
            items[next].focus();
        } else if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            PalantirMcp.select(event.currentTarget.dataset.mcpEntry);
        }
    }

    static drawFilters() {
        const count = kind => PalantirMcp.entries.filter(entry => kind === "all" || entry.kind === kind).length;
        const chip = (kind, label) => `<button type="button" data-mcp-filter="${kind}" aria-pressed="${PalantirMcp.filter === kind}">
            ${kind === "all" ? "" : `<span class="palantir-type-filter__dot is-mcp-${kind}" aria-hidden="true"></span>`}${escapePalantirMarkup(label)}<span class="palantir-type-filter__count">${count(kind)}</span></button>`;
        $("#mcpCatalogFilters").html([chip("all", "All"),
            ...Object.entries(PalantirMcp.KINDS).filter(([kind]) => count(kind) > 0).map(([kind, value]) => chip(kind, value.label))].join(""));
    }

    static drawList() {
        const escape = escapePalantirMarkup;
        const text = String($("#mcpCatalogSearch").val() ?? "").trim().toLowerCase();
        const shown = PalantirMcp.entries.filter(entry => (PalantirMcp.filter === "all" || entry.kind === PalantirMcp.filter)
            && (text === "" || `${entry.name} ${entry.title ?? ""} ${entry.description}`.toLowerCase().includes(text)));
        const groups = Object.entries(PalantirMcp.KINDS)
            .map(([kind, value]) => ({kind, value, items: shown.filter(entry => entry.kind === kind)}))
            .filter(group => group.items.length > 0);
        if (groups.length === 0) {
            $("#mcpCatalogList").html("<p class=\"palantir-empty-state\">Nothing matches that search.</p>");
            return;
        }
        const focused = shown.some(entry => entry.key === PalantirMcp.selected?.key) ? PalantirMcp.selected.key : shown[0].key;
        $("#mcpCatalogList").html(groups.map(group => `
            <div role="group" aria-labelledby="mcpGroup-${group.kind}">
            <p class="palantir-mcp__group" id="mcpGroup-${group.kind}">${escape(group.value.label)}</p>
            ${group.items.map(entry => `
                <div class="palantir-mcp__item${entry.key === PalantirMcp.selected?.key ? " is-selected" : ""}${PalantirMcp.isLocked(entry) ? " is-locked" : ""}"
                     role="option" tabindex="${entry.key === focused ? "0" : "-1"}" data-mcp-entry="${escape(entry.key)}" aria-selected="${entry.key === PalantirMcp.selected?.key}">
                    <span class="palantir-mcp__icon is-${entry.kind}"><i class="mdi ${PalantirMcp.KINDS[entry.kind].icon}" aria-hidden="true"></i></span>
                    <span class="palantir-mcp__item-text"><b>${escape(entry.name)}</b><small>${escape(PalantirMcp.summary(entry.description))}</small></span>
                    ${PalantirMcp.isLocked(entry) ? "<i class=\"mdi mdi-lock-outline palantir-mcp__lock\" title=\"Your MCP roles do not allow this tool\" aria-hidden=\"true\"></i>" : ""}
                </div>`).join("")}
            </div>`).join(""));
    }

    /**
     * The first sentence of a description, for the list.
     *
     * @param description the description
     * @returns {string} its first sentence
     */
    static summary(description) {
        const text = String(description ?? "");
        const end = text.search(/[.:;](\s|$)/);
        return end > 0 ? text.slice(0, end) : text;
    }

    /**
     * Whether the connected caller may not call a tool: it is not among the tools the server lists to the caller.
     *
     * @param entry the entry
     * @returns {boolean} true when it is known the caller may not call it
     */
    static isLocked(entry) {
        return entry.type === "tool" && PalantirMcp.allowed !== null && !PalantirMcp.allowed.has(entry.name);
    }

    static drawConnection() {
        $("#mcpDetail .palantir-mcp__actions").prop("hidden", !PalantirMcp.connection);
        const catalog = PalantirMcp.catalog;
        const meta = palantirHtml`<span class="palantir-mcp__meta"><i class="mdi mdi-server-network" aria-hidden="true"></i>${catalog.name} ${catalog.version} · Streamable HTTP</span>`;
        if (!PalantirMcp.connection) {
            $("#mcpConnection").html(palantirHtml`
                <span class="palantir-mcp__dot" aria-hidden="true"></span>
                <span class="palantir-mcp__who">Not connected. Browse freely; connect to run anything.</span>
                ${meta}
                <button type="button" class="palantir-button is-primary" data-mcp-action="connect"><i class="mdi mdi-connection" aria-hidden="true"></i>Connect</button>`);
            return;
        }
        const allowed = PalantirMcp.allowed ?? new Set();
        const operator = PalantirMcp.entries.some(entry => entry.kind === "write" && allowed.has(entry.name));
        const admin = PalantirMcp.entries.some(entry => entry.kind === "read" && allowed.has(entry.name));
        $("#mcpConnection").html(palantirHtml`
            <span class="palantir-mcp__dot is-on" aria-hidden="true"></span>
            <span class="palantir-mcp__who">Connected as <strong>${PalantirMcp.connection.user}</strong>
                ${admin ? palantirHtml`<span class="palantir-mcp__chip is-read"><i class="mdi mdi-shield-check-outline" aria-hidden="true"></i>MCP Admin</span>` : ""}
                ${operator ? palantirHtml`<span class="palantir-mcp__chip is-write"><i class="mdi mdi-pencil-lock-outline" aria-hidden="true"></i>MCP Operator</span>` : ""}
            </span>
            ${meta}
            <button type="button" class="palantir-button" data-mcp-action="disconnect"><i class="mdi mdi-link-off" aria-hidden="true"></i>Disconnect</button>`);
    }

    /**
     * Show an entry in the detail pane.
     *
     * @param key the key of the entry
     */
    static select(key) {
        PalantirMcp.argumentsEditor?.destroy();
        PalantirMcp.argumentsEditor = null;
        const entry = PalantirMcp.entries.find(candidate => candidate.key === key);
        if (!entry) {
            $("#mcpDetail").html("<p class=\"palantir-empty-state\">The MCP server offers nothing.</p>");
            return;
        }
        if (PalantirMcp.selected?.key !== entry.key) {
            PalantirMcp.last = null;
        }
        PalantirMcp.selected = entry;
        $("#mcpCatalogList [data-mcp-entry]").each((index, element) => {
            const on = element.dataset.mcpEntry === entry.key;
            element.classList.toggle("is-selected", on);
            element.setAttribute("aria-selected", String(on));
            element.setAttribute("tabindex", on ? "0" : "-1");
        });
        const item = entry.item;
        const chips = [];
        if (entry.type === "tool") {
            chips.push(entry.kind === "write"
                ? palantirHtml`<span class="palantir-mcp__chip is-write"><i class="mdi mdi-pencil-lock-outline" aria-hidden="true"></i>Changes CAS · asks to confirm</span>`
                : palantirHtml`<span class="palantir-mcp__chip is-read"><i class="mdi mdi-eye-outline" aria-hidden="true"></i>Reads only</span>`);
            chips.push(palantirHtml`<span class="palantir-mcp__chip"><i class="mdi mdi-account-key-outline" aria-hidden="true"></i>${PalantirMcp.roleName(item.role)}</span>`);
            if (item.timeLimit) {
                chips.push(palantirHtml`<span class="palantir-mcp__chip"><i class="mdi mdi-timer-outline" aria-hidden="true"></i>Time limit ${item.timeLimit} s</span>`);
            }
            if (item.annotations?.openWorldHint) {
                chips.push(palantirHtml`<span class="palantir-mcp__chip"><i class="mdi mdi-earth" aria-hidden="true"></i>Calls outside systems</span>`);
            }
        } else if (item.mimeType) {
            chips.push(palantirHtml`<span class="palantir-mcp__chip"><i class="mdi mdi-file-outline" aria-hidden="true"></i>${item.mimeType}</span>`);
        }
        $("#mcpDetail").html(palantirHtml`
            <header class="palantir-mcp__head">
                <h3><span class="palantir-mcp__icon is-${entry.kind}"><i class="mdi ${PalantirMcp.KINDS[entry.kind].icon}" aria-hidden="true"></i></span>${entry.name}</h3>
                ${entry.title && entry.title !== entry.name ? palantirHtml`<p class="palantir-mcp__title">${entry.title}</p>` : ""}
                <p class="palantir-mcp__description">${entry.description}</p>
                ${chips.length > 0 ? palantirHtml`<div class="palantir-mcp__chips">${chips}</div>` : ""}
            </header>
            <div class="palantir-mcp__body">
                <form class="palantir-mcp__form" novalidate>
                    <p class="palantir-mcp__label">${entry.type === "tool" ? "Parameters" : entry.type === "prompt" ? "Arguments" : entry.type === "template" ? "Address" : "Resource"}</p>
                    <div class="palantir-mcp__fields">${PalantirMcp.fields(entry)}</div>
                    <pre class="ace-editor ace-relative palantir-mcp__json" id="mcpArgumentsJson" aria-label="Arguments as JSON" hidden></pre>
                    <div class="palantir-mcp__actions"${PalantirMcp.connection ? "" : " hidden"}>
                        <button type="submit" class="palantir-button is-primary"${PalantirMcp.connection && !PalantirMcp.isLocked(entry) ? "" : " disabled"}>
                            <i class="mdi mdi-play" aria-hidden="true"></i>${entry.type === "tool" ? "Run Tool" : entry.type === "prompt" ? "Get Prompt" : "Read Resource"}
                        </button>
                        ${entry.type === "resource" ? "" : palantirHtml`<button type="button" class="palantir-button" data-mcp-action="json"><i class="mdi mdi-code-json" aria-hidden="true"></i>Edit as JSON</button>`}
                        <span class="palantir-mcp__note">${PalantirMcp.isLocked(entry) ? "Your MCP roles do not allow this tool." : "Ctrl+Enter runs"}</span>
                    </div>
                </form>
                <section class="palantir-mcp__result" aria-label="Result">
                    <div class="palantir-mcp__tabs" role="tablist">
                        ${[["result", "Result"], ["raw", "Raw JSON-RPC"], ["history", `History ${PalantirMcp.history.length}`]].map(([view, label]) => palantirHtml`
                            <button type="button" role="tab" class="palantir-mcp__tab${PalantirMcp.view === view ? " is-selected" : ""}" aria-controls="mcpOutput"
                                    aria-selected="${PalantirMcp.view === view}" data-mcp-action="view-${view}">${label}</button>`)}
                    </div>
                    <div class="palantir-mcp__output" id="mcpOutput" role="tabpanel" aria-live="polite"></div>
                </section>
            </div>`);
        PalantirMcp.drawOutput();
    }

    /**
     * The name of an MCP role as people read it: MCP_OPERATOR is MCP Operator.
     *
     * @param role the role
     * @returns {string} its name
     */
    static roleName(role) {
        return String(role ?? "").split("_").filter(Boolean)
            .map(word => word === "MCP" ? word : `${word.charAt(0)}${word.slice(1).toLowerCase()}`).join(" ");
    }

    /**
     * The fields of an entry's form: one per parameter of a tool, argument of a prompt or variable of a resource
     * template, each as its schema describes it.
     *
     * @param entry the entry
     * @returns {string} the markup
     */
    static fields(entry) {
        if (entry.type === "resource") {
            return palantirHtml`<p class="palantir-mcp__hint">Reads ${palantirCode(entry.name)}; it takes no arguments.</p>`;
        }
        const parameters = PalantirMcp.parametersOf(entry);
        if (parameters.length === 0) {
            return palantirHtml`<p class="palantir-mcp__hint">It takes no arguments.</p>`;
        }
        return palantirHtml`${parameters.map(parameter => {
            const id = `mcpField-${parameter.name.replace(/[^A-Za-z0-9_-]/g, "_")}`;
            const label = camelcaseToTitleCase(parameter.name).replace(/\bId\b/g, "ID");
            const type = [].concat(parameter.schema.type ?? "string").find(value => value !== "null") ?? "string";
            const required = parameter.required ? " required" : "";
            let control;
            if (Array.isArray(parameter.schema.enum)) {
                control = palantirHtml`<select id="${id}" name="${parameter.name}" data-mcp-type="${type}"${required}>${parameter.required ? "" : palantirHtml`<option value="">Not set</option>`}${parameter.schema.enum
                    .map(value => palantirHtml`<option value="${value}">${String(value)}</option>`)}</select>`;
            } else if (type === "boolean") {
                control = palantirHtml`<select id="${id}" name="${parameter.name}" data-mcp-type="${type}"${required}><option value="">Not set</option><option value="true">true</option><option value="false">false</option></select>`;
            } else if (type === "array" || type === "object") {
                control = palantirHtml`<textarea id="${id}" name="${parameter.name}" data-mcp-type="${type}"${required} rows="3" spellcheck="false" placeholder="${type === "array" ? "One value per line, or a JSON array" : "A JSON object"}"></textarea>`;
            } else if (parameter.schema.default === undefined) {
                control = palantirHtml`<input id="${id}" name="${parameter.name}" data-mcp-type="${type}"${required} type="${type === "integer" || type === "number" ? "number" : "text"}" autocomplete="off"
                    >`;
            } else {
                control = palantirHtml`<input id="${id}" name="${parameter.name}" data-mcp-type="${type}"${required} type="${type === "integer" || type === "number" ? "number" : "text"}" autocomplete="off"
                    value="${parameter.schema.default}">`;
            }
            return palantirHtml`
                <div class="palantir-mcp__field">
                    <label for="${id}">${label} <em>${parameter.required ? "required" : "optional"} · ${type}</em></label>
                    ${control}
                    ${parameter.schema.description ? palantirHtml`<p class="palantir-mcp__hint">${parameter.schema.description}</p>` : ""}
                </div>`;
        })}`;
    }

    /**
     * The parameters of an entry, with their schemas and whether they are required.
     *
     * @param entry the entry
     * @returns {Array<object>} the parameters, required ones first
     */
    static parametersOf(entry) {
        if (entry.type === "tool") {
            const schema = entry.item.inputSchema ?? {};
            const required = new Set(schema.required ?? []);
            return Object.entries(schema.properties ?? {})
                .map(([name, value]) => ({name, schema: value ?? {}, required: required.has(name)}))
                .sort((left, right) => Number(right.required) - Number(left.required));
        }
        if (entry.type === "prompt") {
            return (entry.item.arguments ?? []).map(argument => ({
                name: argument.name, schema: {type: "string", description: argument.description}, required: Boolean(argument.required)
            }));
        }
        if (entry.type === "template") {
            return [...String(entry.item.uriTemplate).matchAll(/\{([^}]+)}/g)]
                .map(match => ({name: match[1], schema: {type: "string"}, required: true}));
        }
        return [];
    }

    /**
     * The arguments the form holds, or the JSON being edited.
     *
     * @returns {object} the arguments
     */
    static arguments() {
        const json = $("#mcpArgumentsJson");
        if (!json.prop("hidden")) {
            const parsed = JSON.parse(String(PalantirMcp.argumentsEditor?.getValue() || "{}"));
            if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
                throw new Error("The arguments must be a JSON object.");
            }
            return parsed;
        }
        const values = {};
        $("#mcpDetail .palantir-mcp__fields [name]").each((index, element) => {
            const raw = String($(element).val() ?? "").trim();
            if (raw === "") {
                return;
            }
            const type = element.dataset.mcpType;
            if (type === "integer" || type === "number") {
                values[element.name] = Number(raw);
            } else if (type === "boolean") {
                values[element.name] = raw === "true";
            } else if (type === "array") {
                values[element.name] = raw.startsWith("[") ? JSON.parse(raw) : raw.split("\n").map(line => line.trim()).filter(Boolean);
            } else if (type === "object") {
                values[element.name] = JSON.parse(raw);
            } else {
                values[element.name] = raw;
            }
        });
        return values;
    }

    static act(action, element) {
        if (action === "json") {
            const json = $("#mcpArgumentsJson");
            const editing = json.prop("hidden");
            try {
                if (editing) {
                    const text = JSON.stringify(PalantirMcp.arguments(), null, 2);
                    PalantirMcp.argumentsEditor?.destroy();
                    json.prop("hidden", false);
                    PalantirMcp.argumentsEditor = PalantirMcp.codeEditor("mcpArgumentsJson", text, "json", false);
                }
            } catch (error) {
                PalantirDialogs.error("The Arguments Are Not Valid", error);
                return;
            }
            json.prop("hidden", !editing);
            if (editing) {
                PalantirMcp.argumentsEditor.focus();
            }
            $("#mcpDetail .palantir-mcp__fields").prop("hidden", editing);
            $(element).html(editing ? "<i class=\"mdi mdi-form-select\" aria-hidden=\"true\"></i>Edit as Form" : "<i class=\"mdi mdi-code-json\" aria-hidden=\"true\"></i>Edit as JSON");
        } else if (action.startsWith("view-")) {
            PalantirMcp.view = action.slice("view-".length);
            $("#mcpDetail .palantir-mcp__tab").each((index, tab) => {
                const on = tab.dataset.mcpAction === action;
                tab.classList.toggle("is-selected", on);
                tab.setAttribute("aria-selected", String(on));
            });
            PalantirMcp.drawOutput();
        } else if (action === "copy-result" && PalantirMcp.last) {
            copyToClipboard(JSON.stringify(PalantirMcp.last.response?.result ?? PalantirMcp.last.response, null, 2));
        } else if (action === "replay") {
            const call = PalantirMcp.history[Number(element.dataset.mcpCall)];
            if (call) {
                PalantirMcp.select(call.key);
                PalantirMcp.last = call;
                PalantirMcp.act("view-result");
            }
        }
    }

    static drawOutput() {
        const escape = escapePalantirMarkup;
        const output = $("#mcpOutput");
        PalantirMcp.outputEditor?.destroy();
        PalantirMcp.outputEditor = null;
        if (PalantirMcp.view === "history") {
            output.html(PalantirMcp.history.length === 0
                ? "<p class=\"palantir-empty-state\">Nothing was run on this page yet.</p>"
                : `<ul class="palantir-mcp__history">${PalantirMcp.history.map((call, index) => `
                    <li><button type="button" data-mcp-action="replay" data-mcp-call="${index}">
                        <i class="mdi ${call.ok ? "mdi-check" : "mdi-close"} ${call.ok ? "is-ok" : "is-failed"}" aria-hidden="true"></i>
                        <span>${escape(call.name)}</span><small>${escape(palantirRecordAgo(call.at))} · ${escape(call.millis)} ms</small>
                    </button></li>`).join("")}</ul>`);
            return;
        }
        const last = PalantirMcp.last;
        if (!last) {
            output.html(palantirHtml`<p class="palantir-empty-state">${PalantirMcp.connection ? "Run it to see what CAS answers." : "Connect, then run it to see what CAS answers."}</p>`);
            return;
        }
        if (PalantirMcp.view === "raw") {
            output.html("<pre class=\"ace-editor ace-relative palantir-mcp__code\" id=\"mcpOutputEditor\" aria-label=\"Messages exchanged\"></pre>");
            PalantirMcp.outputEditor = PalantirMcp.codeEditor("mcpOutputEditor",
                JSON.stringify({request: last.request, response: last.response}, null, 2), "json", true);
            return;
        }
        const result = last.response?.result;
        const content = result?.structuredContent ?? PalantirMcp.textOf(result) ?? last.response?.error ?? last.error;
        output.html(palantirHtml`
            <div class="palantir-mcp__status">
                <span class="${last.ok ? "is-ok" : "is-failed"}"><i class="mdi ${last.ok ? "mdi-check-circle" : "mdi-alert-circle"}" aria-hidden="true"></i>${last.ok ? "Succeeded" : "Failed"}</span>
                <span>in ${last.millis} ms${last.confirmed ? " · confirmed" : ""} · ${palantirRecordWhen(last.at)}</span>
                <button type="button" class="palantir-icon-button" data-mcp-action="copy-result" title="Copy the result" aria-label="Copy the Result">
                    <i class="mdi mdi-content-copy" aria-hidden="true"></i></button>
            </div>
            <pre class="ace-editor ace-relative palantir-mcp__code" id="mcpOutputEditor" aria-label="Result"></pre>`);
        const text = typeof content === "string" ? content : JSON.stringify(content, null, 2) ?? "";
        PalantirMcp.outputEditor = PalantirMcp.codeEditor("mcpOutputEditor", text, PalantirMcp.isJson(text) ? "json" : "text", true);
    }

    /**
     * Show code in the Ace editor Palantir uses for JSON elsewhere, read-only for what CAS answered and editable for
     * the arguments.
     *
     * @param id the element to turn into the editor
     * @param text the code
     * @param mode the language, json or text
     * @param readOnly whether the code cannot be changed
     * @returns {*} the editor
     */
    static codeEditor(id, text, mode, readOnly) {
        const editor = initializeAceEditor(id, mode, {useWorker: !readOnly && mode === "json"});
        editor.setOptions({fontSize: "13px", highlightActiveLine: !readOnly, highlightGutterLine: !readOnly});
        editor.setReadOnly(readOnly);
        editor.setValue(text, -1);
        editor.resize(true);
        return editor;
    }

    static isJson(text) {
        const trimmed = String(text ?? "").trim();
        if (!/^[[{]/.test(trimmed)) {
            return false;
        }
        try {
            JSON.parse(trimmed);
            return true;
        } catch (error) {
            return false;
        }
    }

    /**
     * What the output shows, as text: the status line and the code, which the editor draws only in part.
     *
     * @returns {string} the text
     */
    static outputText() {
        const status = $("#mcpOutput .palantir-mcp__status").text().replace(/\s+/g, " ").trim();
        return `${status}\n${$("#mcpOutputEditor").length > 0 ? PalantirMcp.outputEditor?.getValue() ?? "" : ""}`.trim();
    }

    /**
     * The text of a result that carries no structured content: the text of its content blocks, or of the resource or
     * prompt it read, parsed when it is JSON.
     *
     * @param result the result
     * @returns {*} the text or the parsed JSON, or undefined
     */
    static textOf(result) {
        if (!result) {
            return undefined;
        }
        const blocks = result.content ?? result.contents ?? result.messages?.map(message => message.content) ?? [];
        const text = [].concat(blocks).map(block => block?.text ?? (block?.blob ? `(${block.mimeType ?? "binary"} content)` : "")).join("\n").trim();
        if (text === "") {
            return result;
        }
        try {
            return JSON.parse(text);
        } catch (error) {
            return text;
        }
    }

    /**
     * Ask how to sign in to the MCP server, open an MCP session and learn which tools may be called. With CAS, a window
     * opens where CAS signs the operator in and asks to allow Palantir to use the MCP server; the access token CAS
     * issues then stays in this page's memory, as do a username and password, and is gone once the page is closed or
     * the session is ended.
     *
     * @returns {Promise<void>} resolved once connected, or once the operator cancels
     */
    static async connect() {
        if (PalantirMcp.resuming) {
            return;
        }
        await PalantirMcp.resume();
        if (PalantirMcp.connection) {
            return;
        }
        const signIn = PalantirMcp.catalog.signIn;
        const answer = await PalantirDialogs.confirm({
            title: "Connect to the MCP Server",
            html: `<div class="palantir-mcp__connect">
                    ${signIn ? `<label>Sign In With <select id="mcpAuthKind" class="palantir">
                        <option value="cas">CAS</option><option value="basic">Username and Password</option></select></label>` : ""}
                    <p class="palantir-mcp__connect-help is-cas"${signIn ? "" : " hidden"}>CAS opens in a new window to sign you in and asks you to
                        allow Palantir to use the MCP server. What you may do follows from who you are in CAS.</p>
                    <p class="palantir-mcp__connect-help is-basic"${signIn ? " hidden" : ""}>Use the credentials of an MCP administrator or operator.
                        They are kept only while this page is open.</p>
                    <label class="is-basic"${signIn ? " hidden" : ""}>Username <input id="mcpUsername" class="swal2-input" autocomplete="username"></label>
                    <label class="is-basic"${signIn ? " hidden" : ""}>Password <input id="mcpPassword" class="swal2-input" type="password" autocomplete="current-password"></label>
                </div>`,
            confirmButtonText: signIn ? "Sign In With CAS" : "Connect",
            denyButtonText: "Cancel",
            didOpen: () => {
                $("#mcpAuthKind").on("change", () => {
                    const cas = $("#mcpAuthKind").val() === "cas";
                    $(".palantir-mcp__connect .is-basic").prop("hidden", cas);
                    $(".palantir-mcp__connect .is-cas").prop("hidden", !cas);
                    $(Swal.getConfirmButton()).text(cas ? "Sign In With CAS" : "Connect");
                });
                $(".palantir-mcp__connect").on("keydown", "input", event => {
                    if (event.key === "Enter" && !event.originalEvent?.isComposing) {
                        event.preventDefault();
                        Swal.clickConfirm();
                    }
                });
                (signIn ? $("#mcpAuthKind") : $("#mcpUsername")).trigger("focus");
            },
            preConfirm: () => {
                if (signIn && $("#mcpAuthKind").val() === "cas") {
                    if (!window.isSecureContext || !window.crypto?.subtle) {
                        Swal.showValidationMessage("Signing in with CAS needs Palantir to be opened over HTTPS.");
                        return false;
                    }
                    const popup = window.open("about:blank", "casPalantirMcpSignIn", "popup,width=520,height=720");
                    if (!popup) {
                        Swal.showValidationMessage("The browser blocked the sign-in window. Allow pop-ups for CAS and try again.");
                        return false;
                    }
                    return {kind: "cas", popup};
                }
                const username = String($("#mcpUsername").val() ?? "").trim();
                const password = String($("#mcpPassword").val() ?? "");
                if (username === "" || password === "") {
                    Swal.showValidationMessage("Enter the username and the password.");
                    return false;
                }
                const bytes = new TextEncoder().encode(`${username}:${password}`);
                return {kind: "basic", authorization: `Basic ${btoa(String.fromCharCode(...bytes))}`, user: username};
            }
        });
        if (!answer.isConfirmed || !answer.value) {
            return;
        }
        let credentials = answer.value;
        if (credentials.kind === "cas") {
            try {
                credentials = await PalantirMcp.signInWithCas(signIn, answer.value.popup);
            } catch (error) {
                PalantirDialogs.error("Could Not Sign In With CAS", error);
                return;
            }
        }
        await PalantirMcp.open(credentials);
    }

    /**
     * Open an MCP session with the given credentials and learn which tools they may call. An access token CAS issued is
     * kept for the tab, so that a reload connects again with it until it expires or the MCP server refuses it.
     *
     * @param credentials the credentials, and for an access token from CAS, when it expires
     * @param quiet whether a failure is only logged, as when connecting again after a reload
     * @returns {Promise<boolean>} true once connected
     */
    static async open(credentials, quiet = false) {
        const connection = {kind: credentials.kind, authorization: credentials.authorization, user: credentials.user, session: null};
        PalantirMcp.connection = connection;
        let connected = false;
        try {
            const started = await PalantirMcp.send("initialize", {
                protocolVersion: PalantirMcp.PROTOCOL_VERSION,
                capabilities: {elicitation: {form: {}}},
                clientInfo: {name: "Palantir", title: "CAS Palantir", version: PalantirMcp.catalog.version}
            });
            if (started.response?.error) {
                throw new Error(started.response.error.message);
            }
            PalantirMcp.connection.protocol = started.response?.result?.protocolVersion ?? PalantirMcp.PROTOCOL_VERSION;
            await PalantirMcp.notify("notifications/initialized");
            const listed = await PalantirMcp.send("tools/list", {});
            PalantirMcp.allowed = new Set((listed.response?.result?.tools ?? []).map(tool => tool.name));
            if (credentials.kind !== "cas") {
                PalantirSessionSecrets.forget(PalantirMcp.SIGN_IN_SECRET);
            } else if (credentials.expiresAt !== undefined) {
                PalantirSessionSecrets.keep(PalantirMcp.SIGN_IN_SECRET,
                    {authorization: credentials.authorization, user: credentials.user}, credentials.expiresAt);
            }
            if (!quiet) {
                notyf.success(`Connected to the MCP server as ${PalantirMcp.connection.user}.`);
            }
            connected = true;
        } catch (error) {
            if (PalantirMcp.connection === connection || PalantirMcp.connection === null) {
                PalantirMcp.connection = null;
                PalantirMcp.allowed = null;
            }
            if (credentials.kind === "cas") {
                PalantirSessionSecrets.forget(PalantirMcp.SIGN_IN_SECRET);
            }
            if (quiet) {
                console.debug("Could not connect to the MCP server again", error);
            } else {
                PalantirDialogs.error("Could Not Connect to the MCP Server", error);
            }
        }
        PalantirMcp.drawConnection();
        PalantirMcp.drawList();
        PalantirMcp.select(PalantirMcp.selected?.key);
        return connected;
    }

    /**
     * Connect again with the access token CAS issued earlier in this tab, if it is still there and has not expired.
     *
     * @returns {Promise<void>} resolved once connected, or once there was nothing to connect with
     */
    static async resume() {
        if (PalantirMcp.connection || PalantirMcp.resuming || !PalantirMcp.catalog?.signIn) {
            return;
        }
        const saved = PalantirSessionSecrets.read(PalantirMcp.SIGN_IN_SECRET);
        if (!saved?.authorization) {
            return;
        }
        PalantirMcp.resuming = true;
        try {
            await PalantirMcp.open({kind: "cas", authorization: saved.authorization, user: saved.user}, true);
        } finally {
            PalantirMcp.resuming = false;
        }
    }

    /**
     * Sign in to the MCP server with CAS, as any MCP client would: send the sign-in window to the authorization endpoint
     * of CAS with PKCE, the MCP scopes and the MCP endpoint as the resource, wait for CAS to return the authorization
     * code to Palantir, and exchange it for an access token. The window closes on its own once CAS has answered.
     *
     * @param signIn how to sign in, as the catalog describes it
     * @param popup the sign-in window, opened while the operator clicked so that the browser allows it
     * @returns {Promise<{kind: string, authorization: string, user: string, expiresAt: number|null}>} the credentials for
     *          the MCP server, and when the access token expires
     */
    static async signInWithCas(signIn, popup) {
        try {
            const discovery = await PalantirMcp.fetchJson(signIn.discoveryUrl, {credentials: "omit"});
            const verifier = PalantirMcp.randomValue(48);
            const state = PalantirMcp.randomValue(24);
            const nonce = PalantirMcp.randomValue(24);
            const digest = await window.crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier));
            const authorize = new URL(discovery.authorization_endpoint);
            authorize.search = new URLSearchParams({
                response_type: "code",
                client_id: signIn.clientId,
                redirect_uri: signIn.redirectUri,
                scope: signIn.scopes.join(" "),
                resource: signIn.resource,
                state,
                nonce,
                prompt: "consent",
                code_challenge: PalantirMcp.base64Url(new Uint8Array(digest)),
                code_challenge_method: "S256"
            }).toString();
            popup.location.href = authorize.toString();

            const returned = new URLSearchParams(await PalantirMcp.waitForSignIn(popup));
            if (returned.get("state") !== state) {
                throw new Error("CAS answered a sign-in that Palantir did not start.");
            }
            if (returned.has("error")) {
                throw new Error(returned.get("error") === "access_denied"
                    ? "Palantir was not allowed to use the MCP server."
                    : returned.get("error_description") || returned.get("error"));
            }
            const tokens = await PalantirMcp.fetchJson(discovery.token_endpoint, {
                method: "POST",
                credentials: "omit",
                headers: {"Content-Type": "application/x-www-form-urlencoded", Accept: "application/json"},
                body: new URLSearchParams({
                    grant_type: "authorization_code",
                    code: returned.get("code") ?? "",
                    redirect_uri: signIn.redirectUri,
                    client_id: signIn.clientId,
                    code_verifier: verifier,
                    resource: signIn.resource
                })
            });
            if (!tokens.access_token) {
                throw new Error("CAS did not issue an access token.");
            }
            const claims = PalantirMcp.claimsOf(tokens.id_token);
            if (claims && claims.nonce !== nonce) {
                throw new Error("CAS answered a sign-in that Palantir did not start.");
            }
            const lifetime = Number(tokens.expires_in);
            return {kind: "cas", authorization: `Bearer ${tokens.access_token}`, user: claims?.sub ?? "CAS user",
                expiresAt: Number.isFinite(lifetime) && lifetime > 0 ? Date.now() + lifetime * 1000 : null};
        } finally {
            if (!popup.closed) {
                popup.close();
            }
        }
    }

    /**
     * Wait for the sign-in window to hand back what CAS returned to Palantir. Only a message from that window, on the
     * origin of this page, counts; closing the window first ends the sign-in.
     *
     * @param popup the sign-in window
     * @returns {Promise<string>} the query string CAS returned
     */
    static waitForSignIn(popup) {
        return new Promise((resolve, reject) => {
            let watch = null;
            const listen = event => {
                if (event.origin !== window.location.origin || event.source !== popup || event.data?.type !== PalantirMcp.SIGN_IN_MESSAGE) {
                    return;
                }
                window.removeEventListener("message", listen);
                clearInterval(watch);
                resolve(String(event.data.search ?? ""));
            };
            window.addEventListener("message", listen);
            watch = setInterval(() => {
                if (popup.closed) {
                    clearInterval(watch);
                    setTimeout(() => {
                        window.removeEventListener("message", listen);
                        reject(new Error("The sign-in window was closed before CAS answered."));
                    }, 500);
                }
            }, 500);
        });
    }

    static async fetchJson(url, options) {
        const answer = await fetch(url, options);
        const text = await answer.text();
        let body = {};
        try {
            body = text === "" ? {} : JSON.parse(text);
        } catch (error) {
            body = {};
        }
        if (!answer.ok) {
            throw new Error(body.error_description || body.error || `CAS answered ${answer.status}.`);
        }
        return body;
    }

    static randomValue(size) {
        return PalantirMcp.base64Url(window.crypto.getRandomValues(new Uint8Array(size)));
    }

    static base64Url(bytes) {
        return btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
    }

    static claimsOf(idToken) {
        const payload = String(idToken ?? "").split(".")[1];
        if (!payload) {
            return null;
        }
        try {
            const padded = payload.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(payload.length / 4) * 4, "=");
            const bytes = Uint8Array.from(atob(padded), character => character.charCodeAt(0));
            return JSON.parse(new TextDecoder().decode(bytes));
        } catch (error) {
            return null;
        }
    }

    /**
     * End the MCP session and forget the credentials.
     *
     * @returns {Promise<void>} resolved once disconnected
     */
    static async disconnect() {
        const connection = PalantirMcp.connection;
        PalantirMcp.connection = null;
        PalantirMcp.allowed = null;
        PalantirSessionSecrets.forget(PalantirMcp.SIGN_IN_SECRET);
        if (connection?.session) {
            try {
                await fetch(PalantirMcp.url(), {method: "DELETE", credentials: "omit", headers: PalantirMcp.headers(connection)});
            } catch (error) {
                console.debug("The MCP session could not be ended", error);
            }
        }
        PalantirMcp.drawConnection();
        PalantirMcp.drawList();
        PalantirMcp.select(PalantirMcp.selected?.key);
    }

    static url() {
        return `${PalantirDashboardConfiguration.casServerPrefix()}${PalantirMcp.catalog.endpoint}`;
    }

    static headers(connection = PalantirMcp.connection) {
        const headers = {
            "Content-Type": "application/json",
            Accept: "application/json, text/event-stream",
            Authorization: connection.authorization,
            ...PalantirMcp.tenantHeaders()
        };
        if (connection.session) {
            headers["Mcp-Session-Id"] = connection.session;
        }
        if (connection.protocol) {
            headers["MCP-Protocol-Version"] = connection.protocol;
        }
        return headers;
    }

    /**
     * Send a notification, which the server does not answer.
     *
     * @param method the method
     * @returns {Promise<void>} resolved once sent
     */
    static async notify(method) {
        await fetch(PalantirMcp.url(), {method: "POST", credentials: "omit", headers: PalantirMcp.headers(),
            body: JSON.stringify({jsonrpc: "2.0", method})});
    }

    /**
     * Send a request and read the answer, as JSON or as a stream of events; a request the server makes in the stream,
     * such as asking to confirm a change, is answered on the way.
     *
     * @param method the method
     * @param params the parameters
     * @returns {Promise<{request: object, response: object, confirmed: boolean}>} the request, the answer and whether
     *          a change was confirmed while it ran
     */
    static async send(method, params) {
        const request = {jsonrpc: "2.0", id: ++PalantirMcp.requestId, method, params};
        const answer = await fetch(PalantirMcp.url(), {method: "POST", credentials: "omit", headers: PalantirMcp.headers(), body: JSON.stringify(request)});
        const session = answer.headers.get("Mcp-Session-Id");
        if (session) {
            PalantirMcp.connection.session = session;
        }
        if (answer.status === 404 && PalantirMcp.connection.session) {
            PalantirMcp.connection = null;
            PalantirMcp.allowed = null;
            PalantirMcp.drawConnection();
            PalantirMcp.drawList();
            throw new Error("The MCP session has ended, after being idle or because CAS restarted. Connect again.");
        }
        if (answer.status === 401 && PalantirMcp.connection.kind === "cas") {
            PalantirSessionSecrets.forget(PalantirMcp.SIGN_IN_SECRET);
            PalantirMcp.connection = null;
            PalantirMcp.allowed = null;
            PalantirMcp.drawConnection();
            PalantirMcp.drawList();
            throw new Error("The access token from CAS has expired or was revoked. Sign in with CAS again.");
        }
        if (answer.status === 401 || answer.status === 403) {
            throw new Error(answer.status === 401 ? "The MCP server did not accept the credentials." : "The MCP server refused the request.");
        }
        const state = {request, response: null, confirmed: false};
        if ((answer.headers.get("Content-Type") ?? "").includes("text/event-stream")) {
            await PalantirMcp.readEvents(answer, request.id, state);
        } else {
            const text = await answer.text();
            state.response = text === "" ? {error: {message: `The MCP server answered ${answer.status}.`}} : JSON.parse(text);
        }
        return state;
    }

    /**
     * Read the events of a stream until the answer to the request arrives.
     *
     * @param answer the HTTP answer
     * @param id the id of the request
     * @param state where the answer, and whether a change was confirmed, are kept
     * @returns {Promise<void>} resolved once the answer arrived or the stream ended
     */
    static async readEvents(answer, id, state) {
        const reader = answer.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";
        while (state.response === null) {
            const {value, done} = await reader.read();
            if (done) {
                break;
            }
            buffer += decoder.decode(value, {stream: true}).replace(/\r\n/g, "\n");
            let boundary = buffer.indexOf("\n\n");
            while (boundary >= 0) {
                const event = buffer.slice(0, boundary);
                buffer = buffer.slice(boundary + 2);
                const data = event.split("\n").filter(line => line.startsWith("data:")).map(line => line.slice(5).trimStart()).join("\n");
                if (data !== "") {
                    await PalantirMcp.receive(JSON.parse(data), id, state);
                }
                boundary = buffer.indexOf("\n\n");
            }
        }
        reader.cancel().catch(() => undefined);
        state.response ??= {error: {message: "The MCP server ended the answer early."}};
    }

    static async receive(message, id, state) {
        if (!PalantirMcp.connection) {
            return;
        }
        if (message.id === id && (message.result !== undefined || message.error !== undefined)) {
            state.response = message;
        } else if (message.method === "elicitation/create" && message.id !== undefined) {
            const result = await PalantirMcp.elicit(message.params ?? {});
            state.confirmed = state.confirmed || result.action === "accept";
            await fetch(PalantirMcp.url(), {method: "POST", credentials: "omit", headers: PalantirMcp.headers(),
                body: JSON.stringify({jsonrpc: "2.0", id: message.id, result})});
        } else if (message.method === "notifications/message" && message.params?.data) {
            const data = message.params.data;
            notyf.error(typeof data === "string" ? data : JSON.stringify(data));
        }
    }

    /**
     * Ask the operator what the server asks, such as to confirm a change: its message, and a field per property of the
     * form it requests.
     *
     * @param params the request of the server
     * @returns {Promise<object>} the answer: accepted with the values given, declined, or cancelled
     */
    static async elicit(params) {
        const escape = escapePalantirMarkup;
        const properties = Object.entries(params.requestedSchema?.properties ?? {});
        const answer = await PalantirDialogs.confirm({
            icon: "warning",
            title: "Confirm This Change",
            html: `<p class="palantir-mcp__elicit-message">${escape(params.message ?? "CAS asks you to confirm.")}</p>
                ${properties.map(([name, schema]) => schema.type === "boolean"
        ? `<label class="palantir-mcp__elicit-check"><input type="checkbox" data-mcp-elicit="${escape(name)}" data-mcp-type="boolean">
                        ${escape(schema.description ?? schema.title ?? name)}</label>`
        : `<label class="palantir-mcp__elicit-field">${escape(schema.title ?? name)}
                        <input class="swal2-input" data-mcp-elicit="${escape(name)}" data-mcp-type="${escape(schema.type ?? "string")}"></label>`).join("")}`,
            confirmButtonText: "Go Ahead",
            showDenyButton: true,
            denyButtonText: "Decline",
            showCancelButton: true,
            cancelButtonText: "Cancel",
            preConfirm: () => {
                const content = {};
                $("[data-mcp-elicit]").each((index, element) => {
                    const type = element.dataset.mcpType;
                    content[element.dataset.mcpElicit] = type === "boolean" ? element.checked
                        : type === "integer" || type === "number" ? Number(element.value) : element.value;
                });
                const missing = (params.requestedSchema?.required ?? []).filter(name => content[name] === "" || content[name] === false);
                if (missing.length > 0) {
                    Swal.showValidationMessage("Check the box to confirm.");
                    return false;
                }
                return content;
            }
        });
        if (answer.isConfirmed) {
            return {action: "accept", content: answer.value};
        }
        return {action: answer.isDenied ? "decline" : "cancel"};
    }

    /**
     * Run the selected entry: call the tool, read the resource or get the prompt, with the arguments of the form.
     *
     * @returns {Promise<void>} resolved once the answer is shown
     */
    static async run() {
        const entry = PalantirMcp.selected;
        if (!entry || !PalantirMcp.connection || PalantirMcp.isLocked(entry)) {
            return;
        }
        const form = $("#mcpDetail form")[0];
        if (form && $("#mcpArgumentsJson").prop("hidden") && !form.reportValidity()) {
            return;
        }
        let args;
        try {
            args = PalantirMcp.arguments();
        } catch (error) {
            PalantirDialogs.error("The Arguments Are Not Valid", error);
            return;
        }
        const [method, params] = entry.type === "tool" ? ["tools/call", {name: entry.name, arguments: args}]
            : entry.type === "prompt" ? ["prompts/get", {name: entry.name, arguments: args}]
                : ["resources/read", {uri: entry.type === "template"
                    ? entry.name.replace(/\{([^}]+)}/g, (match, name) => encodeURIComponent(String(args[name] ?? ""))) : entry.name}];
        const button = $("#mcpDetail form [type=submit]").prop("disabled", true);
        const started = performance.now();
        let call;
        try {
            const state = await PalantirMcp.send(method, params);
            const failed = Boolean(state.response?.error) || state.response?.result?.isError === true;
            call = {...state, ok: !failed};
        } catch (error) {
            call = {request: {method, params}, response: null, error: {message: error.message ?? String(error)}, ok: false};
        }
        Object.assign(call, {key: entry.key, name: entry.name, at: new Date(), millis: Math.round(performance.now() - started)});
        PalantirMcp.history = [call, ...PalantirMcp.history].slice(0, 25);
        PalantirMcp.last = call;
        if (!PalantirMcp.connection) {
            PalantirMcp.select(entry.key);
            return;
        }
        button.prop("disabled", false);
        if (PalantirMcp.selected?.key === entry.key) {
            PalantirMcp.act(PalantirMcp.view === "history" ? "view-result" : `view-${PalantirMcp.view}`);
            $("#mcpDetail [data-mcp-action=view-history]").text(`History ${PalantirMcp.history.length}`);
        }
    }
}
