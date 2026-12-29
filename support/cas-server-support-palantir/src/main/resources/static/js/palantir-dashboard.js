/**
 * A page of the dashboard. Its key is how the page is named in links, such as #applications/42, and what the browser
 * remembers as the page last shown; it does not change when pages are added or moved. The index is how the page is
 * wired to its panel and rail item.
 */
class PalantirDashboardTab {
    constructor(name, index, shortcut, key) {
        this.name = name;
        this.index = index;
        this.shortcut = shortcut;
        this.key = key;
    }
}

class Tabs {
    static APPLICATIONS = new PalantirDashboardTab("Applications Tab", 0, "a", "applications");
    static SYSTEM = new PalantirDashboardTab("System Tab", 1, "s", "system");
    static TICKETS = new PalantirDashboardTab("Tickets Tab", 2, "t", "tickets");
    static TASKS = new PalantirDashboardTab("Tasks Tab", 3, "k", "tasks");
    static ACCESS_STRATEGY = new PalantirDashboardTab("Access Strategy Tab", 4, "z", "access");
    static LOGGING = new PalantirDashboardTab("Logging Tab", 5, "l", "logging");
    static SSO_SESSIONS = new PalantirDashboardTab("SSO Sessions Tab", 6, "o", "sessions");
    static CONFIGURATION = new PalantirDashboardTab("Configuration Tab", 7, "c", "configuration");
    static PERSON_DIRECTORY = new PalantirDashboardTab("Person Directory Tab", 8, "d", "attributes");
    static AUTHENTICATION = new PalantirDashboardTab("Authentication Tab", 9, "h", "authentication");
    static CONSENT = new PalantirDashboardTab("Consent Tab", 10, "e", "consent");
    static PROTOCOLS = new PalantirDashboardTab("Protocols Tab", 11, "p", "protocols");
    static THROTTLES = new PalantirDashboardTab("Throttles Tab", 12, "r", "throttles");
    static MFA = new PalantirDashboardTab("MFA Tab", 13, "m", "mfa");
    static MULTITENANCY = new PalantirDashboardTab("Multitenancy Tab", 14, "u", "tenants");
    static CLUSTER = new PalantirDashboardTab("Cluster & High Availability Tab", 15, "v", "cluster");
    static USERS = new PalantirDashboardTab("Users Tab", 16, "i", "users");
    static HOME = new PalantirDashboardTab("Home", 17, "g", "home");
    static MCP_SERVER = new PalantirDashboardTab("MCP Server Tab", 18, "j", "mcp");
    static SETTINGS = new PalantirDashboardTab("Settings Dialog", 100, ",", "settings");
    static LOGOUT = new PalantirDashboardTab("Logout", 200, "x", "logout");

    static values() {
        return Object.values(Tabs).filter(value => value instanceof PalantirDashboardTab);
    }

    static byKey(key) {
        return Tabs.values().find(tab => tab.key === String(key ?? "").toLowerCase()) ?? null;
    }

    static byIndex(index) {
        return Tabs.values().find(tab => tab.index === Number(index)) ?? null;
    }

    /**
     * The page a remembered or linked value names: its key, or the index an older version of Palantir remembered.
     *
     * @param value the key or index
     * @returns {PalantirDashboardTab|null} the page, or null when the value names none
     */
    static of(value) {
        if (value instanceof PalantirDashboardTab) {
            return value;
        }
        const text = String(value ?? "").trim();
        return /^\d+$/.test(text) ? Tabs.byIndex(text) : Tabs.byKey(text);
    }
}

/**
 * Showing pages by what they are rather than by their place.
 */
class PalantirPages {
    static active = Tabs.APPLICATIONS.index;

    static tabBar = null;

    static applicationNavigation = 0;

    static item(tab) {
        return $(`nav.sidebar-navigation ul li[data-page="${Tabs.of(tab)?.key}"]`);
    }

    /**
     * Whether a page is offered here: its rail item is on the page and not put away.
     *
     * @param tab the page
     * @returns {boolean} true when the page can be shown
     */
    static available(tab) {
        const item = PalantirPages.item(tab);
        return item.length > 0 && item.is(":visible");
    }

    /**
     * Show a page, as clicking its rail item does.
     *
     * @param tab the page, or its key
     */
    static open(tab) {
        PalantirPages.item(tab).trigger("click");
    }
}

/**
 * Links to what Palantir shows, to paste into a ticket or a message: #applications for a page, #applications/42 for
 * an application, #users/casuser for a user, #tenants/acme for a tenant and #protocols/oidc/discovery for a panel of a
 * page, one name for each row of tabs on the way to it. Showing a page or an application puts its link in the address
 * bar, as an entry of the browser history, so Back and Forward move between them; switching panels on a page keeps its
 * link up to date without adding entries. Opening a link, or going Back or Forward, shows what it names.
 */
class PalantirLinks {
    static following = null;

    static DETAILS = {
        applications: id => navigateToApplication(id),
        users: username => lookUpPalantirUser(username),
        tenants: id => typeof showPalantirTenant === "function" ? showPalantirTenant(id) : null
    };

    static CLEARED = {
        applications: () => {
            PalantirPages.applicationNavigation++;
            if (typeof PalantirApplicationDetail !== "undefined") {
                PalantirApplicationDetail.close(true);
            }
        },
        users: () => {
            if (typeof PalantirUserLookup !== "undefined") {
                PalantirUserLookup.clear();
            }
        },
        tenants: () => {
            if (typeof showPalantirTenant === "function") {
                showPalantirTenant(null);
            }
        }
    };

    /**
     * What a page puts away when another page is shown, so coming back to it by the rail shows what its link names.
     */
    static LEFT = {
        applications: () => {
            if (typeof PalantirApplicationDetail !== "undefined") {
                PalantirApplicationDetail.close();
            }
        }
    };

    static CANCELLED = {
        applications: () => {
            PalantirPages.applicationNavigation++;
            if (typeof clearApplicationRowSelection === "function") {
                clearApplicationRowSelection();
            }
        }
    };

    /**
     * What a link names: the page and what on it, if anything. On a page that shows something on its own, such as an
     * application, the rest of a link names panels only when every name in it is a tab, and is what the page shows
     * otherwise. Any other page lands on the panels the link names, as far as they are found.
     *
     * @param hash the fragment of the link
     * @returns {{tab: PalantirDashboardTab|null, detail: string|null, panels: Array}} the page, the detail and the
     *          tabs on the way to the panel, each as its row and its tab
     */
    static parse(hash) {
        const text = String(hash ?? "").replace(/^#/, "");
        const separator = text.indexOf("/");
        const page = separator < 0 ? text : text.slice(0, separator);
        const rest = separator < 0 ? "" : text.slice(separator + 1);
        const found = Tabs.byKey(page);
        const tab = found && found.index < Tabs.SETTINGS.index ? found : null;
        const segments = rest.split("/").filter(segment => segment !== "");
        const panels = tab && segments.length > 0 ? PalantirLinks.panelsAt(tab, segments) : [];
        if (tab && panels.length > 0 && (panels.length === segments.length || !PalantirLinks.DETAILS[tab.key])) {
            return {tab, detail: null, panels};
        }
        if (!tab || !PalantirLinks.DETAILS[tab.key]) {
            return {tab, detail: null, panels};
        }
        let detail = rest;
        try {
            detail = decodeURIComponent(detail);
        } catch (error) {
            detail = "";
        }
        return {tab, detail: detail.trim() === "" ? null : detail, panels: []};
    }

    static fragment(tab, detail = null, panels = []) {
        const page = `#${Tabs.of(tab).key}`;
        if (detail !== null && detail !== undefined && detail !== "") {
            return `${page}/${encodeURIComponent(String(detail))}`;
        }
        return [page, ...panels.map(panel => encodeURIComponent(panel))].join("/");
    }

    /**
     * The name of a tab in a link: its <code>data-palantir-link</code>, or its label in lower case with dashes, without
     * the name of the page it is on, so System Metrics on the System page is <code>metrics</code>.
     *
     * @param tab the page
     * @param item the tab, a list item of a row of jQuery UI tabs
     * @returns {string} the name
     */
    static slug(tab, item) {
        const own = item.dataset?.palantirLink;
        if (own) {
            return own.toLowerCase();
        }
        const anchor = $(item).find("a").first();
        const label = String(anchor.data("palantir-search-label") ?? $(item).data("palantir-search-label") ?? anchor.text());
        const slug = label.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "");
        const word = Tabs.of(tab).key.replace(/s$/, "");
        const shorter = slug.replace(new RegExp(`^${word}s?-|-${word}s?$`), "");
        return shorter === "" ? slug : shorter;
    }

    static rows(container) {
        return $(container).find(".jqueryui-tabs").filter((_, row) => $(row).parentsUntil(container, ".jqueryui-tabs").length === 0);
    }

    static panelOf(item) {
        const href = String($(item).find("a").first().attr("href") ?? "");
        return href.startsWith("#") ? document.getElementById(href.slice(1)) : null;
    }

    /**
     * The tabs on the way to the panel a link names, as far as they are found on the page.
     *
     * @param tab the page
     * @param segments the names, one for each row of tabs
     * @returns {Array<{row: HTMLElement, item: HTMLElement}>} the row and the tab of each name found
     */
    static panelsAt(tab, segments) {
        const steps = [];
        let container = document.getElementById(`attribute-tab-${tab.index}`);
        for (const segment of segments) {
            let wanted = segment;
            try {
                wanted = decodeURIComponent(segment);
            } catch (error) {
                return steps;
            }
            wanted = wanted.toLowerCase();
            let step = null;
            PalantirLinks.rows(container).each((_, row) => {
                const item = $(row).find("> ul > li").toArray().find(entry => PalantirLinks.slug(tab, entry) === wanted);
                if (!step && item) {
                    step = {row, item};
                }
            });
            const panel = step ? PalantirLinks.panelOf(step.item) : null;
            if (!panel) {
                return steps;
            }
            steps.push(step);
            container = panel;
        }
        return steps;
    }

    /**
     * The names of the panels shown on a page, for its link: one for each row of tabs on the way down, leaving out the
     * last ones while they are the first tab of their row, which the page shows anyway.
     *
     * @param tab the page
     * @returns {string[]} the names
     */
    static panelsShown(tab) {
        const shown = [];
        let container = document.getElementById(`attribute-tab-${tab.index}`);
        while (container) {
            const row = PalantirLinks.rows(container).filter((_, entry) => Boolean($(entry).data("ui-tabs")) && $(entry).is(":visible")).first();
            if (row.length === 0) {
                break;
            }
            const items = row.find("> ul > li");
            const item = items.eq(row.tabs("option", "active"));
            if (item.length === 0) {
                break;
            }
            shown.push({name: PalantirLinks.slug(tab, item[0]), first: items.filter(":visible").first()[0] === item[0]});
            container = PalantirLinks.panelOf(item);
        }
        while (shown.length > 0 && shown.at(-1).first) {
            shown.pop();
        }
        return shown.map(entry => entry.name);
    }

    /**
     * Show the panels a link names, one row of tabs at a time, stopping at a tab that is not offered here, and the first
     * tab of every row below them, which is what a link that names no more of them was copied from, rather than the
     * panel the browser remembered.
     *
     * @param tab the page
     * @param panels the tabs on the way to the panel
     */
    static showPanels(tab, panels) {
        let container = document.getElementById(`attribute-tab-${tab.index}`);
        for (const {row, item} of panels) {
            const tabs = $(row);
            if (!tabs.data("ui-tabs") || !tabs.is(":visible") || !$(item).is(":visible")) {
                return;
            }
            PalantirLinks.activate(tabs, item);
            container = PalantirLinks.panelOf(item);
        }
        while (container) {
            const tabs = PalantirLinks.rows(container).filter((_, entry) => Boolean($(entry).data("ui-tabs")) && $(entry).is(":visible")).first();
            const item = tabs.find("> ul > li").filter(":visible").first();
            if (item.length === 0) {
                return;
            }
            PalantirLinks.activate(tabs, item[0]);
            container = PalantirLinks.panelOf(item);
        }
    }

    static activate(tabs, item) {
        const index = tabs.find("> ul > li").index(item);
        if (tabs.tabs("option", "active") !== index) {
            tabs.tabs("option", "active", index);
        }
    }

    /**
     * Keep the link of the page shown up to date as its panels are switched, without adding to the browser history;
     * a link that names something on the page, such as an application, is left as it is.
     *
     * @param event the activation of a row of tabs
     */
    static panelChanged(event) {
        const tab = Tabs.byIndex(PalantirPages.active);
        if (event.target !== event.currentTarget || !tab || tab.index >= Tabs.SETTINGS.index
            || $(event.target).closest(`#attribute-tab-${tab.index}`).length === 0) {
            return;
        }
        PalantirLinks.track(tab);
    }

    /**
     * Put the panels shown on a page in its link, when the address names that page and nothing on it, such as when the
     * page is shown again with the panel it was left on.
     *
     * @param tab the page shown
     */
    static track(tab) {
        const current = PalantirLinks.parse(location.hash);
        if (!tab || current.tab !== tab || current.detail !== null) {
            return;
        }
        const fragment = PalantirLinks.fragment(tab, null, PalantirLinks.panelsShown(tab));
        if (location.hash !== fragment) {
            history.replaceState(null, "", fragment);
        }
    }

    /**
     * The full link to a page, or to something on it.
     *
     * @param tab the page
     * @param detail what on the page, such as an application id, if anything
     * @returns {string} the link
     */
    static url(tab, detail = null) {
        return `${location.origin}${location.pathname}${location.search}${PalantirLinks.fragment(tab, detail)}`;
    }

    /**
     * Put what is shown in the address bar, unless it is what a link being followed shows, which is already there. Any
     * other page or detail shown meanwhile, such as the operator opening another page while a user is still being
     * looked up, takes over from that link, so the address follows what is on screen. A page shown again without what
     * was named on it, such as the list of applications after one of them, gets the page's own link.
     *
     * @param tab the page shown
     * @param detail what on it, if anything
     */
    static shown(tab, detail = null) {
        const page = Tabs.of(tab);
        if (!page || page.index >= Tabs.SETTINGS.index) {
            return;
        }
        const following = PalantirLinks.following;
        if (following !== null) {
            if (following.tab === page && (detail === null || String(detail) === following.detail)) {
                return;
            }
            PalantirLinks.following = null;
        }
        const current = PalantirLinks.parse(location.hash);
        if (detail === null && current.tab === page && current.detail === null) {
            return;
        }
        const fragment = PalantirLinks.fragment(page, detail);
        if (location.hash === "" || location.hash === "#") {
            history.replaceState(null, "", fragment);
        } else if (location.hash !== fragment) {
            history.pushState(null, "", fragment);
        }
    }

    /**
     * Show what a link names: its page, then the application or user it names on that page. A link to a page that
     * names nothing on it, such as going Back to #users after looking someone up, leaves nothing named shown, and
     * stops what was still on its way to being shown there, such as an application whose page was still being read,
     * and selects nothing there, such as the application that was selected.
     * A link another navigation took over from while its page was being prepared, such as the operator opening another
     * page, stops there instead of bringing its page back.
     *
     * @param hash the fragment of the link
     * @returns {Promise<boolean>} true when the link named a page that is offered here
     */
    static async follow(hash) {
        const {tab, detail, panels} = PalantirLinks.parse(hash);
        if (!tab || !PalantirPages.available(tab)) {
            return false;
        }
        const following = {tab, detail};
        PalantirLinks.following = following;
        if (detail === null && PalantirLinks.CANCELLED[tab.key]) {
            PalantirLinks.CANCELLED[tab.key]();
        }
        try {
            if (PalantirPages.active !== tab.index || !isDashboardTabInitialized(tab)) {
                PalantirPages.open(tab);
            }
            await initializeDashboardTab(tab);
            if (PalantirLinks.following !== following) {
                return true;
            }
            if (detail !== null && PalantirLinks.DETAILS[tab.key]) {
                await PalantirLinks.DETAILS[tab.key](detail);
            } else if (detail === null && PalantirLinks.CLEARED[tab.key]) {
                PalantirLinks.CLEARED[tab.key]();
            }
            if (PalantirLinks.following === following && detail === null) {
                PalantirLinks.showPanels(tab, panels);
            }
        } finally {
            if (PalantirLinks.following === following) {
                PalantirLinks.following = null;
            }
        }
        return true;
    }

    /**
     * Copy the link to a page, or to something on it, and say so.
     *
     * @param tab the page
     * @param detail what on the page, if anything
     * @returns {Promise<void>} resolved once copied
     */
    static async copy(tab, detail = null) {
        const link = PalantirLinks.url(tab, detail);
        try {
            await navigator.clipboard.writeText(link);
            notyf.success("Link copied.");
        } catch (error) {
            console.debug("The link could not be copied", error);
            await Swal.fire({titleText: "Copy This Link", input: "text", inputValue: link, inputAttributes: {readonly: "true"}});
        }
    }

    static bind() {
        window.removeEventListener("popstate", PalantirLinks.onPopState);
        window.addEventListener("popstate", PalantirLinks.onPopState);
        $(document).off("tabsactivate.palantirLinks").on("tabsactivate.palantirLinks", ".jqueryui-tabs", PalantirLinks.panelChanged);
        PalantirEntityLinks.bind();
    }

    /**
     * Follow Back and Forward, unless a dialog is open over the page, such as an application being edited: the page
     * under it stays, and so does its link.
     */
    static onPopState() {
        const shown = Tabs.byIndex(PalantirPages.active);
        if ($(".ui-dialog:visible").length > 0 && shown) {
            history.pushState(null, "", PalantirLinks.fragment(shown, null, PalantirLinks.panelsShown(shown)));
            return;
        }
        PalantirLinks.follow(location.hash);
    }
}

/**
 * The dashboard's MDC tab bar.
 *
 * A new MDCTabBar used to be constructed on every tab activation, each one attaching its own
 * listeners to the same element. The instance is built once and reused.
 *
 * @returns {MDCTabBar} the dashboard tab bar
 */
function dashboardTabBar() {
    if (!PalantirPages.tabBar) {
        PalantirPages.tabBar = new mdc.tabBar.MDCTabBar(document.querySelector("#dashboardTabBar"));
    }
    return PalantirPages.tabBar;
}

/**
 * Lazy per-tab initialization.
 *
 * Every tab used to be initialized during page load, which built all fifty-odd data tables and
 * fired every tab's actuator requests before the operator had looked at anything. A tab's
 * initializers now run the first time that tab is activated, so the initial load pays only for the
 * tab actually on screen.
 *
 * Registration order within a tab is preserved, and each tab is initialized at most once: the
 * promise for an in-flight initialization is returned to concurrent callers so a fast double click
 * cannot start the same work twice.
 */
const palantirTabInitializers = new Map();
const palantirTabInitialization = new Map();

/**
 * Register initializers to run the first time the given tab is activated.
 *
 * @param dashboardTab the tab, or its numeric index
 * @param initializers the functions to run, in order
 */
function registerDashboardTabInitializers(dashboardTab, ...initializers) {
    const tabIndex = typeof dashboardTab === "number" ? dashboardTab : dashboardTab.index;
    const registered = palantirTabInitializers.get(tabIndex) ?? [];
    palantirTabInitializers.set(tabIndex, registered.concat(initializers));
}

/**
 * Run a tab's registered initializers once.
 *
 * The panel's jQuery UI widgets are built first, because the initializers bind tabsactivate
 * handlers, read tabs("option", "active") and populate selectmenus.
 *
 * Failures are logged rather than rethrown: one tab that cannot initialize -- an actuator endpoint
 * that answers 403, say -- must not stop the operator from using the rest of the dashboard.
 * A tab whose scripts could not be fetched is not initialized at all, and not marked as initialized, so going back to
 * it tries again instead of leaving its controls unbound.
 *
 * @param dashboardTab the tab, or its numeric index
 * @returns {Promise<void>} resolved once the tab's initializers have run
 */
function initializeDashboardTab(dashboardTab) {
    const tabIndex = typeof dashboardTab === "number" ? dashboardTab : dashboardTab.index;
    const inFlight = palantirTabInitialization.get(tabIndex);
    if (inFlight) {
        return inFlight;
    }
    const initializers = palantirTabInitializers.get(tabIndex) ?? [];
    const initialization = (async () => {
        try {
            await PalantirScripts.forPage(tabIndex);
        } catch (e) {
            PalantirScripts.failed(e);
            palantirTabInitialization.delete(tabIndex);
            return;
        }
        initializePalantirWidgets(document.getElementById(`attribute-tab-${tabIndex}`));
        const shownEarly = showStoredTabs();
        for (const initializer of initializers) {
            try {
                await initializer();
            } catch (e) {
                console.error(`Unable to initialize tab ${tabIndex}:`, e);
            }
        }
        await restoreActiveTabs(shownEarly);
        await updateNavigationSidebar();
    })();
    palantirTabInitialization.set(tabIndex, initialization);
    return initialization;
}

/**
 * Whether the given tab has already been initialized or is being initialized.
 *
 * @param dashboardTab the tab, or its numeric index
 * @returns {boolean} true when the tab's initializers have already been started
 */
function isDashboardTabInitialized(dashboardTab) {
    const tabIndex = typeof dashboardTab === "number" ? dashboardTab : dashboardTab.index;
    return palantirTabInitialization.has(tabIndex);
}

function activateDashboardTab(idx) {
    try {
        const tabIndex = Number(idx);
        switch(tabIndex) {
            case Tabs.SETTINGS.index:
                $("#palantirSettingsDialog").dialog({
                    position: {
                        my: "center",
                        at: "center",
                        of: window
                    },
                    autoOpen: false,
                    modal: true,
                    width: Math.min(850, $(window).width() - 32),
                    height: Math.min(760, $(window).height() - 48),
                    buttons: {
                        OK: function () {
                            let palantirSettings = {};
                            try {
                                const stored = JSON.parse(localStorage.getItem(PALANTIR_SETTINGS_KEY) ?? "{}");
                                palantirSettings = stored !== null && typeof stored === "object" && !Array.isArray(stored) ? stored : {};
                            } catch (error) {
                                console.debug("Palantir replaces settings it could not read", error);
                            }
                            palantirSettings.refreshInterval = Number($("#palantirRefreshInterval").val());
                            try {
                                localStorage.setItem(PALANTIR_SETTINGS_KEY, JSON.stringify(palantirSettings));
                            } catch (error) {
                                console.debug("Palantir could not keep the settings", error);
                            }
                            forgetPalantirSettings();
                            PalantirTheme.apply($("#palantirTheme").val());
                            $(this).dialog("close");
                            PalantirPolling.beat();
                        },
                        Cancel: function () {
                            $(this).dialog("close");
                        }
                    },
                    open: function () {
                        initializePalantirWidgets(this);
                        $("#palantir-settings-tabs")
                            .off("tabsactivate.palantirSettings")
                            .on("tabsactivate.palantirSettings", (event, ui) => {
                                if (ui.newPanel.is("#palantirEndpoints-tab")
                                    && $.fn.dataTable.isDataTable("#palantirActuatorsTable")) {
                                    $("#palantirActuatorsTable").DataTable().columns.adjust();
                                }
                            });
                        initializePalantirActuatorsTable();
                        cas.init("#palantirSettingsDialog");
                        try {
                            $("#palantirRefreshInterval").selectmenu("destroy");
                        } catch (e) {
                        } finally {
                            $("#palantirRefreshInterval").selectmenu({
                                appendTo: $(this).closest(".ui-dialog")
                            });
                            $("#palantirRefreshInterval")
                                .val(palantirSettings().refreshInterval / 1000)
                                .selectmenu("refresh");
                        }
                        if ($("#palantirTheme").selectmenu("instance")) {
                            $("#palantirTheme").selectmenu("destroy");
                        }
                        $("#palantirTheme").selectmenu({
                            appendTo: $(this).closest(".ui-dialog")
                        });
                        $("#palantirTheme")
                            .val(PalantirTheme.preference())
                            .selectmenu("refresh");
                    },
                    close: function () {
                        $(this).dialog("destroy");
                    }
                });
                $("#palantirSettingsDialog").dialog("open");
                break;
            case Tabs.LOGOUT.index:
                PalantirSessionSecrets.forgetAll();
                const url = retrieveDashboardUrl();
                const form = document.createElement('form');
                form.method = 'POST';
                form.action = `${url}/logout`;
                PalantirCsrf.addTo(form);
                document.body.appendChild(form);
                form.submit();
                break;
            default:
                dashboardTabBar().activateTab(tabIndex);
                PalantirPages.active = tabIndex;
                updateNavigationSidebar();
                notifyPalantirPollingContextChanged();
                initializeDashboardTab(tabIndex).then(() => {
                    notifyPalantirPollingContextChanged();
                    if (PalantirPages.active === Tabs.CLUSTER.index && typeof refreshActiveClusterTab === "function") {
                        refreshActiveClusterTab();
                    }
                    if (PalantirPages.active === tabIndex) {
                        PalantirLinks.track(Tabs.byIndex(tabIndex));
                        PalantirPanelFocus.into(`#attribute-tab-${tabIndex}`);
                    }
                    if (PalantirPages.active === Tabs.HOME.index && typeof PalantirHome !== "undefined") {
                        PalantirHome.activated();
                    }
                });
                break;
        }
    } catch (e) {
        console.error("An error occurred while activating tab:", e);
    }
}

function retrieveDashboardUrl() {
    let url = new URL(location.href).pathname;
    if (!url.endsWith("/dashboard")) {
        url += "/dashboard";
    }
    return url;
}

/**
 * Marks a rail destination as the current one.
 *
 * The active class stays on the list item, because the stylesheet and several
 * selectors key off it. aria-current moves to the button inside it: the button
 * is the interactive element, so it is what assistive technology reports the
 * current location on. Choosing the page already shown while something on it is
 * shown, such as an application, shows the page itself again, and leaving a page
 * puts away what it showed that its link no longer names (PalantirLinks.LEFT).
 *
 * @param selectedItem the rail list item, or any element inside it
 * @returns {number} the tab index the rail item points at
 */
function selectSidebarMenuButton(selectedItem) {
    const item = $(selectedItem).closest("li");
    const index = item.data("tab-index");
    if (index !== Tabs.SETTINGS.index && index !== Tabs.LOGOUT.index) {
        $("nav.sidebar-navigation ul li").removeClass("active");
        $("nav.sidebar-navigation ul li .sidebar-navigation-button").removeAttr("aria-current");
        item.addClass("active");
        item.find(".sidebar-navigation-button").attr("aria-current", "page");
        const page = Tabs.byIndex(index);
        try {
            window.localStorage.setItem("PalantirSelectedTab", page?.key ?? index);
            window.sessionStorage.setItem("PalantirSelectedTab", page?.key ?? index);
        } catch (error) {
            console.debug("The current page is not kept for a reload", error);
        }
        const current = PalantirLinks.parse(location.hash);
        if (PalantirLinks.following === null && page && current.tab === page && current.detail !== null) {
            PalantirLinks.CLEARED[page.key]?.();
        }
        const left = Tabs.byIndex(PalantirPages.active);
        if (left && left !== page) {
            PalantirLinks.LEFT[left.key]?.();
        }
        PalantirLinks.shown(page);
        updatePalantirNavigationGroups();
    }
    return index;
}

function processNavigationTabs() {
    if (!CasActuatorEndpoints.registeredServices()) {
        hideElements($("#applicationsTabButton"));
        hideElements($(`#attribute-tab-${Tabs.APPLICATIONS.index}`));
    }
    if (!CasActuatorEndpoints.metrics() || !CasActuatorEndpoints.auditEvents()
        || !CasActuatorEndpoints.heapDump() || !CasActuatorEndpoints.health() || !CasActuatorEndpoints.statistics()) {
        hideElements($("#systemTabButton"));
        hideElements($(`#attribute-tab-${Tabs.SYSTEM.index}`));
    }
    if (!CasActuatorEndpoints.httpExchanges()) {
        hideElements($("#httprequeststab").parent());
    }
    if (!CasActuatorEndpoints.startup()) {
        hideElements($("#casstartuptab").parent());
    }
    if (!CasActuatorEndpoints.mcpServer()) {
        hideElements($("#mcpServerTabButton"));
        hideElements($(`#attribute-tab-${Tabs.MCP_SERVER.index}`));
    }
    if (!CasActuatorEndpoints.auditLog()) {
        hideElements($("#mcpaccesstab").parent());
    }
    if (!CasActuatorEndpoints.mcpSessions()) {
        hideElements($("#mcpsessionstab").parent());
    }
    if (!CasActuatorEndpoints.dependencies()) {
        hideElements($("#system-info-tabs"));
        hideElements($("#casdependenciestab").parent());
        hideElements($("#casvulnerabilitiestab").parent());
    }
    if (!CasActuatorEndpoints.metrics()) {
        hideElements($("#systemmetricstab").parent());
    }
    if (!CasActuatorEndpoints.mappings()) {
        hideElements($("#httprequestsmappingstab").parent());
    }
    if (!CasActuatorEndpoints.prometheus()) {
        hideElements($("#prometheusmetricstab").parent());
    }
    if (!CasActuatorEndpoints.springWebflow()) {
        hideElements($("#caswebflowtab").parent());
    }
    if (!CasActuatorEndpoints.ticketRegistry()) {
        hideElements($("#ticketsTabButton"));
        hideElements($(`#attribute-tab-${Tabs.TICKETS.index}`));
    }
    if (!CasActuatorEndpoints.scheduledTasks()) {
        hideElements($("#tasksTabButton"));
        hideElements($(`#attribute-tab-${Tabs.TASKS.index}`));
    }
    if (!CasActuatorEndpoints.personDirectory()) {
        hideElements($("#personDirectoryTabButton"));
        hideElements($(`#attribute-tab-${Tabs.PERSON_DIRECTORY.index}`));
    }
    if (!CasActuatorEndpoints.authenticationHandlers() || !CasActuatorEndpoints.authenticationPolicies()) {
        hideElements($("#authenticationTabButton"));
        hideElements($(`#attribute-tab-${Tabs.AUTHENTICATION.index}`));
    }
    if (!CasActuatorEndpoints.serviceAccess()) {
        hideElements($("#accessStrategyTabButton"));
        hideElements($(`#attribute-tab-${Tabs.ACCESS_STRATEGY.index}`));
    }
    if (!CasActuatorEndpoints.ssoSessions() || !CasActuatorEndpoints.sessions()) {
        hideElements($("#ssoSessionsTabButton"));
        hideElements($(`#attribute-tab-${Tabs.SSO_SESSIONS.index}`));
    }
    if (!CasActuatorEndpoints.ssoSessions()) {
       hideElements($("#ssosessionstab").parent());
    }
    if (!CasActuatorEndpoints.sessions()) {
        hideElements($("#springsessionstab").parent());
    }
    
    if (!CasActuatorEndpoints.auditLog()) {
        hideElements($("#auditEvents").parent());
    }
    if (!CasActuatorEndpoints.events()) {
        hideElements($("#casEvents").parent());
    }
    if ((!CasActuatorEndpoints.loggingConfig() || !CasActuatorEndpoints.loggers()) && !CasActuatorEndpoints.auditLog()) {
        hideElements($("#loggingTabButton"));
        hideElements($(`#attribute-tab-${Tabs.LOGGING.index}`));
    }
    if (!CasActuatorEndpoints.env() || !CasActuatorEndpoints.configProps()) {
        hideElements($("#configurationTabButton"));
        hideElements($(`#attribute-tab-${Tabs.CONFIGURATION.index}`));
    }
    if (!CasActuatorEndpoints.attributeConsent() || !CAS_FEATURES.includes("Consent")) {
        hideElements($("#consentTabButton"));
        hideElements($(`#attribute-tab-${Tabs.CONSENT.index}`));
    }
    if (!CasActuatorEndpoints.casValidate()) {
        $("#casprotocol").parent().remove();
        hideElements($("#casProtocolContainer"));
    }
    if (!CasActuatorEndpoints.samlPostProfileResponse() || !CAS_FEATURES.includes("SAMLIdentityProvider")) {
        $("#saml2protocol").parent().remove();
        hideElements($("#saml2ProtocolContainer"));
    }
    if (!CasActuatorEndpoints.samlValidate() || !CAS_FEATURES.includes("SAML")) {
        hideElements($("#saml1ProtocolContainer"));
        $("#saml1protocol").parent().remove();
    }
    if (!CasActuatorEndpoints.casConfig()) {
        hideElements($("#config-encryption-tab"));
        $("#casConfigSecurity").parent().remove();
    }
    if (!CasActuatorEndpoints.refresh()) {
        hideElements($("#refreshConfigurationButton"));
    }
    if (!CasActuatorEndpoints.configurationMetadata()) {
        hideElements($("#casConfigSearch"));
    }
    if (!CasActuatorEndpoints.beans()) {
        hideElements($("#springBeansTabItem"));
    }
    if (!CasActuatorEndpoints.conditions()) {
        hideElements($("#springConditionsTabItem"));
    }
    const oidcProtocolAvailable = CasActuatorEndpoints.oidcJwks() && CAS_FEATURES.includes("OpenIDConnect");
    if (!oidcProtocolAvailable && !CasActuatorEndpoints.oauthClientSecrets()) {
        $("#oidcprotocol").parent().remove();
        hideElements($("#oidcProtocolContainer"));
    }
    if (!CasActuatorEndpoints.samlValidate() && !CasActuatorEndpoints.casValidate()
        && !CasActuatorEndpoints.samlPostProfileResponse() && !CasActuatorEndpoints.oidcJwks()
        && !CasActuatorEndpoints.oauthClientSecrets()) {
        hideElements($("#protocolsTabButton"));
        hideElements($(`#attribute-tab-${Tabs.PROTOCOLS.index}`));
    }
    if (!CasActuatorEndpoints.throttles()) {
        hideElements($("#throttlesTabButton"));
        hideElements($(`#attribute-tab-${Tabs.THROTTLES.index}`));
    }
    if (!CasActuatorEndpoints.mfaDevices() || PalantirDashboardConfiguration.availableMultifactorProviders().length === 0) {
        hideElements($("#mfaTabButton"));
        hideElements($("#mfaDevicesTab").parent());
        hideElements($(`#attribute-tab-${Tabs.MFA.index}`));
    }
    if (!CasActuatorEndpoints.multifactorTrustedDevices() || PalantirDashboardConfiguration.availableMultifactorProviders().length === 0) {
        hideElements($("#trustedMfaDevicesTab").parent());
    }
    if (!PalantirAvailability.credentialRepositories()) {
        hideElements($("#mfaRepositoriesTab").parent());
    }
    if (!CasActuatorEndpoints.multitenancy() || !CAS_FEATURES.includes("Multitenancy")) {
        hideElements($("#tenantsTabButton"));
    }
    if (!CasActuatorEndpoints.clusterTopology()) {
        hideElements($("#clusterTabButton"));
        hideElements($(`#attribute-tab-${Tabs.CLUSTER.index}`));
    }
    if (!PalantirAvailability.userLookup()) {
        hideElements($("#usersTabButton"));
        hideElements($(`#attribute-tab-${Tabs.USERS.index}`));
    }
    if (!CasActuatorEndpoints.restart()) {
        hideElements($("#restartServerButton"));
    }
    if (!CasActuatorEndpoints.shutdown()) {
        hideElements($("#shutdownServerButton"));
    }
    if (!PalantirDashboardConfiguration.mutablePropertySourcesAvailable()) {
        hideElements($("#mutableConfigSources"));
    }
    if (!PalantirDashboardConfiguration.scriptFactoryAvailable() || !CasActuatorEndpoints.groovyCache()) {
        hideElements($("#groovyScriptingTabItem"));
    }
    return $("nav.sidebar-navigation ul li:visible").length;
}

/**
 * Show the inner jQuery UI tab selections the operator last used as soon as their containers exist, before the page
 * is initialized, so a reload does not show the first entry while the page's data is read. Only entries already on
 * screen are selected, and nothing is reset or written back; restoreActiveTabs finishes the job once the page is
 * initialized.
 *
 * @returns {Set<string>} the ids of the containers whose selection was changed
 */
function showStoredTabs() {
    const shown = new Set();
    let storedTabs;
    try {
        storedTabs = JSON.parse(localStorage.getItem("ActiveTabs") ?? "{}") ?? {};
    } catch (error) {
        console.debug("The last inner pages cannot be read from the browser", error);
        return shown;
    }
    const pending = new Map(Object.entries(storedTabs));
    let progressed = true;
    while (progressed && pending.size > 0) {
        progressed = false;
        for (const [key, value] of [...pending]) {
            const tabs = $(`#${key}`);
            if (tabs.length === 0 || !tabs.data("ui-tabs") || !tabs.is(":visible")) {
                continue;
            }
            pending.delete(key);
            const index = palantirInnerTabIndex(tabs, value);
            if (index >= 0 && tabs.tabs("option", "active") !== index && tabs.find("> ul > li").eq(index).is(":visible")) {
                tabs.tabs("option", "active", index);
                shown.add(key);
                progressed = true;
            }
        }
    }
    return shown;
}

/**
 * Restore the inner jQuery UI tab selections the operator last used.
 *
 * Runs after each dashboard tab is initialized. Only containers on screen are restored: one that is
 * not yet a tabs widget would throw, and one in a hidden panel would have its stored selection reset
 * to the first entry, because none of its entries are :visible and the reset writes itself back to
 * storage. Restoring an outer container can reveal a nested one, so the sweep repeats while it keeps
 * making progress instead of depending on the order the selections were stored in.
 *
 * A container that showStoredTabs already switched, before the page's own handlers were bound, is told again that its
 * entry was activated, so the page loads what that entry shows just as when the selection is restored here.
 *
 * @param {Set<string>} shownEarly the ids of the containers switched before the page was initialized
 * @returns {Promise<void>} resolved once the stored selections have been applied
 */
async function restoreActiveTabs(shownEarly = new Set()) {
    let storedTabs = {};
    try {
        storedTabs = JSON.parse(localStorage.getItem("ActiveTabs") ?? "{}") ?? {};
    } catch (error) {
        console.debug("The last inner pages cannot be read from the browser", error);
    }
    const pending = new Map(Object.entries(storedTabs));

    let restoredAny = true;
    while (restoredAny && pending.size > 0) {
        restoredAny = false;
        for (const [key, value] of [...pending]) {
            const tabs = $(`#${key}`);
            if (tabs.length === 0 || !tabs.data("ui-tabs")) {
                pending.delete(key);
                continue;
            }
            if (!tabs.is(":visible")) {
                continue;
            }
            pending.delete(key);
            const index = palantirInnerTabIndex(tabs, value);
            const entry = index >= 0 ? tabs.find("> ul > li").eq(index) : $();
            if (shownEarly.has(key) && entry.is(":visible") && tabs.tabs("option", "active") === index) {
                const panel = $(`#${entry.attr("aria-controls")}`);
                tabs.trigger("tabsactivate", [{newTab: entry, newPanel: panel, oldTab: $(), oldPanel: $()}]);
            } else if (entry.is(":visible")) {
                tabs.tabs("option", "active", index);
            } else {
                tabs.tabs("option", "active", 0);
            }
            tabs.tabs("refresh");
            restoredAny = true;
        }
    }
    notifyPalantirPollingContextChanged();
}

async function updateNavigationSidebar() {
    updatePalantirNavigationGroups();
}

/**
 * Bring deleted applications back from the service history, as they were just before they were deleted, under their
 * own ids. Deletions are recorded one application at a time, so applications removed with Delete All cannot come back
 * this way.
 */
class PalantirApplicationRestore {
    /**
     * Whether deleted applications can be restored here: the service history is recorded and may be written to.
     *
     * @returns {boolean} true when they can
     */
    static available() {
        return Boolean(CasActuatorEndpoints.entityHistory()) && CasActuatorEndpoints.writable("entityHistory");
    }

    /**
     * Restore deleted applications one by one, then read the applications again if their page was opened.
     *
     * @param ids the ids of the deleted applications
     * @returns {Promise<{restored: string[], failed: string[]}>} the ids restored and those that could not be
     */
    static async restore(ids) {
        const restored = [];
        const failed = [];
        for (const id of ids) {
            try {
                await $.ajax({
                    url: `${CasActuatorEndpoints.entityHistory()}/registeredServices/${encodeURIComponent(id)}/restore`,
                    type: "POST",
                    headers: {"Accept": "application/json"}
                });
                restored.push(String(id));
            } catch (xhr) {
                console.debug(`Application ${id} could not be restored`, xhr);
                failed.push(String(id));
            }
        }
        if (restored.length > 0 && typeof fetchServices === "function") {
            await fetchServices(() => updateNavigationSidebar());
        }
        return {restored, failed};
    }

    /**
     * Say that applications were deleted, with Undo when they can be restored, and restore them if asked.
     *
     * @param options <code>ids</code> and <code>names</code> of the deleted applications, the <code>title</code>,
     *        <code>text</code> and <code>icon</code> of the message
     * @returns {Promise<boolean>} true when applications were restored
     */
    static async deleted({ids, names, title, text = "", icon = "success"}) {
        const undo = ids.length > 0 && PalantirApplicationRestore.available();
        const answer = await PalantirDialogs.confirm({
            icon,
            title: title,
            text: undo ? [text, `Undo brings ${ids.length === 1 ? "it" : "them"} back as ${ids.length === 1 ? "it was" : "they were"} before.`]
                .filter(Boolean).join(" ") : text,
            showDenyButton: undo,
            denyButtonText: "Undo",
            confirmButtonText: "Close"
        });
        if (!answer.isDenied) {
            return false;
        }
        return PalantirApplicationRestore.run(ids, names);
    }

    /**
     * Restore applications and say how it went.
     *
     * @param ids the ids of the deleted applications
     * @param names their names, in the same order
     * @returns {Promise<boolean>} true when applications were restored
     */
    static async run(ids, names) {
        PalantirDialogs.wait(`Restoring ${ids.length === 1 ? names[0] : `${ids.length} Applications`}`,
            "CAS is saving the deleted applications again from the service history…");
        const {restored, failed} = await PalantirApplicationRestore.restore(ids);
        const nameOf = id => names[ids.map(String).indexOf(String(id))] ?? id;
        if (failed.length === 0) {
            await PalantirDialogs.done(`${restored.length === 1 ? nameOf(restored[0]) : `${restored.length} Applications`} Restored`);
        } else {
            await PalantirDialogs.error(restored.length === 0 ? "Nothing Could Be Restored" : `${restored.length} of ${ids.length} Applications Restored`,
                `These could not be restored: ${failed.map(nameOf).join(", ")}. Their deletion may not be recorded in the service history, `
                + "or an application with the same id exists again.");
        }
        return restored.length > 0;
    }
}

/**
 * Links from what one page shows to the page about it: a username opens the Users page and looks the user up, a
 * service URL opens the application it matches, a ticket-granting ticket opens the Tickets page and looks the ticket
 * up, and a tenant opens the Multitenancy page on that tenant. A link is drawn only when the page it opens is offered
 * here, and is plain text otherwise. Users and tenants keep their own address, so their links can be opened in a new
 * tab or copied. A service URL and a ticket are buttons instead: the application a URL matches is known only once CAS
 * is asked, and a ticket never goes into the address, since it signs its user in.
 */
class PalantirEntityLinks {
    static KINDS = {
        user: {
            tab: () => Tabs.USERS,
            available: () => true,
            href: value => PalantirLinks.fragment(Tabs.USERS, value),
            title: value => `Open ${value} on the Users page`
        },
        service: {
            tab: () => Tabs.APPLICATIONS,
            available: () => Boolean(CasActuatorEndpoints.registeredServices()),
            href: null,
            title: value => `Open the application that ${value} matches`
        },
        ticket: {
            tab: () => Tabs.TICKETS,
            available: () => Boolean(CasActuatorEndpoints.ticketRegistry()),
            href: null,
            title: () => "Look this ticket up on the Tickets page"
        },
        tenant: {
            tab: () => Tabs.MULTITENANCY,
            available: () => Boolean(CasActuatorEndpoints.multitenancy()),
            href: value => PalantirLinks.fragment(Tabs.MULTITENANCY, value),
            title: value => `Open tenant ${value} on the Multitenancy page`
        }
    };

    /**
     * Whether a value can be linked: it is there, and the page it opens is offered here.
     *
     * @param kind user, service, ticket or tenant
     * @param value what is linked
     * @returns {boolean} true when it can be linked
     */
    static linkable(kind, value) {
        const text = String(value ?? "").trim();
        const entry = PalantirEntityLinks.KINDS[kind];
        return Boolean(entry) && text !== "" && text !== "N/A" && entry.available() && PalantirPages.available(entry.tab());
    }

    /**
     * A link to the page about a value, around the given markup, or the markup alone when the value cannot be linked.
     *
     * @param kind user, service, ticket or tenant
     * @param value what is linked
     * @param content the markup shown, the value as text when not given
     * @param style more classes for the link, such as to draw it as a chip
     * @returns {string} the markup
     */
    static link(kind, value, content = null, style = "") {
        const shown = palantirHtml.raw(content ?? escapePalantirMarkup(value));
        if (!PalantirEntityLinks.linkable(kind, value)) {
            return palantirHtml`${shown}`;
        }
        const entry = PalantirEntityLinks.KINDS[kind];
        const text = String(value).trim();
        if (entry.href === null) {
            return palantirHtml`<button type="button" class="palantir-entity-link ${style}" data-palantir-open="${kind}"
                   data-palantir-target="${text}" title="${entry.title(text)}">${shown}</button>`;
        }
        return palantirHtml`<a class="palantir-entity-link ${style}" href="${entry.href(text)}" data-palantir-open="${kind}"
                   data-palantir-target="${text}" title="${entry.title(text)}">${shown}</a>`;
    }

    static user(username, content = null) {
        return PalantirEntityLinks.link("user", username, content);
    }

    static service(url, content = null) {
        return PalantirEntityLinks.link("service", url, content);
    }

    static ticket(id, content = null) {
        return PalantirEntityLinks.link("ticket", id, content);
    }

    static tenant(id, content = null) {
        return PalantirEntityLinks.link("tenant", id, content);
    }

    /**
     * Open the page about a value, as its link does.
     *
     * @param kind user, service, ticket or tenant
     * @param value what is linked
     * @returns {Promise<void>} resolved once it is shown
     */
    static async open(kind, value) {
        if (kind === "service") {
            await PalantirEntityLinks.openService(value);
        } else if (kind === "ticket") {
            await PalantirEntityLinks.openTicket(value);
        } else if (kind === "user" || kind === "tenant") {
            const fragment = PalantirEntityLinks.KINDS[kind].href(value);
            if (location.hash !== fragment) {
                history.pushState(null, "", fragment);
            }
            await PalantirLinks.follow(fragment);
        }
    }

    /**
     * Open the application a service URL matches, as CAS would choose it when that service asks for a ticket.
     *
     * @param url the service URL
     * @returns {Promise<void>} resolved once it is shown, or said that nothing matches
     */
    static async openService(url) {
        let answer = null;
        try {
            answer = await $.ajax({
                url: `${CasActuatorEndpoints.registeredServices()}/matches`,
                data: {service: url},
                dataType: "json",
                headers: {"Accept": "application/json"}
            });
        } catch (xhr) {
            console.debug(`The application of ${url} could not be found`, xhr);
            PalantirDialogs.error("The Application Could Not Be Found", xhr);
            return;
        }
        const id = answer?.selected?.id;
        if (id === undefined || id === null) {
            notyf.error(`No registered application matches ${url}.`);
            return;
        }
        if (answer.selected.internal === true) {
            notyf.success(`CAS uses one of its own applications for ${url}.`);
            return;
        }
        await navigateToApplication(String(id));
    }

    /**
     * Open the Tickets page and look a ticket up there, leaving the ticket out of the address.
     *
     * @param id the ticket id
     * @returns {Promise<void>} resolved once it is looked up
     */
    static async openTicket(id) {
        if (PalantirPages.active !== Tabs.TICKETS.index || !isDashboardTabInitialized(Tabs.TICKETS)) {
            PalantirPages.open(Tabs.TICKETS);
        }
        await initializeDashboardTab(Tabs.TICKETS);
        if (PalantirPages.active === Tabs.TICKETS.index && typeof lookUpPalantirTicket === "function") {
            await lookUpPalantirTicket(id);
        }
    }

    /**
     * Follow links with a plain click; a click on a link with a modifier key, or with the middle button, opens what
     * the link names in a new tab, as browsers do. Buttons act on any click.
     */
    static bind() {
        $(document).off("click.palantirEntityLinks").on("click.palantirEntityLinks", "[data-palantir-open]", event => {
            const anchor = event.currentTarget.tagName === "A";
            if (anchor && (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey)) {
                return;
            }
            event.preventDefault();
            event.stopPropagation();
            const target = $(event.currentTarget);
            PalantirEntityLinks.open(String(target.data("palantir-open")), String(target.attr("data-palantir-target") ?? ""));
        });
    }
}

/**
 * Show a registered service on its own page on the applications tab, revealing that tab first, with its row selected
 * in the list behind it. The applications are read again when the service is not among them yet, such as when it was
 * just saved. When the operator moves to another page, or to another application, while the applications are prepared
 * or read, nothing is shown and the address is left to the newer navigation.
 *
 * @param serviceIdToFind the registered service id to look for
 * @param definition its definition as just read from the server, if it was, which the page shows instead of the list's
 */
async function navigateToApplication(serviceIdToFind, definition = null) {
    const navigation = ++PalantirPages.applicationNavigation;
    if (PalantirPages.active !== Tabs.APPLICATIONS.index) {
        PalantirPages.open(Tabs.APPLICATIONS);
    }
    const stillShown = () => PalantirPages.active === Tabs.APPLICATIONS.index && navigation === PalantirPages.applicationNavigation;
    await initializeDashboardTab(Tabs.APPLICATIONS);
    if (!stillShown() || typeof fetchServices !== "function") {
        return;
    }
    const tabs = $("#applications-tabs");
    if (tabs.data("ui-tabs")) {
        tabs.tabs("option", "active", 0);
    }
    const id = String(serviceIdToFind);
    if (!registeredServicesById.has(id)) {
        await fetchServices();
        if (!stillShown()) {
            return;
        }
    }
    if (!revealApplicationRow(id)) {
        displayBanner(`Could not find a registered service with id ${id}`);
        return;
    }
    if (typeof PalantirApplicationDetail !== "undefined") {
        PalantirApplicationDetail.open(id, definition);
    }
    PalantirLinks.shown(Tabs.APPLICATIONS, id);
}

/**
 * The Palantir session. It is checked every so often, and at once when an answer suggests it has ended: a 401, or the
 * login page in place of what was asked for, since a request without a session is sent to the login page. The check
 * asks the server, so an answer that only looks like it is never taken for an expired session. Once the session has
 * expired, the dashboard says so and returns to the login page.
 */
class PalantirSession {
    static LOGIN_PATH = "/adminlogin";

    static ended = false;

    static checking = null;

    /**
     * Ask the server whether the session is still there, one check at a time.
     *
     * @returns {Promise<void>} resolved once the server has answered
     */
    static check() {
        if (PalantirSession.ended) {
            return Promise.resolve();
        }
        if (PalantirSession.checking === null) {
            PalantirSession.checking = PalantirSession.ask().finally(() => PalantirSession.checking = null);
        }
        return PalantirSession.checking;
    }

    /**
     * An expired session answers 401 or 403, or redirects to the login page; the redirect is not followed, since the
     * login page would answer 200. A server that cannot be reached or answers with an error, such as while it restarts,
     * says nothing about the session.
     *
     * @returns {Promise<void>} resolved once the server has answered
     */
    static async ask() {
        let result;
        try {
            result = await fetch(`${retrieveDashboardUrl()}/session`, {credentials: "include", redirect: "manual", headers: {"Accept": "application/json"}});
        } catch (error) {
            console.debug("The session could not be checked just now", error);
            return;
        }
        if (result.type === "opaqueredirect" || result.status === 401 || result.status === 403
            || (result.status >= 300 && result.status < 400)) {
            PalantirSession.end();
        }
    }

    /**
     * Say that the session has expired, then return to the login page.
     */
    static end() {
        if (PalantirSession.ended) {
            return;
        }
        PalantirSession.ended = true;
        Swal.close();
        Swal.fire({
            title: "Session Expired",
            text: "Your Palantir session has expired. The dashboard will reload shortly.",
            icon: "info",
            timer: 3000,
            timerProgressBar: true,
            showConfirmButton: false
        }).then(result => {
            if (result.dismiss === Swal.DismissReason.timer) {
                activateDashboardTab(Tabs.LOGOUT.index);
            }
        });
    }

    /**
     * Whether an answer may mean that the session has ended.
     *
     * @param status the status of the answer
     * @param url the address that answered, after any redirect
     * @returns {boolean} true for a 401 or an answer from the login page
     */
    static suspicious(status, url) {
        if (status === 401) {
            return true;
        }
        try {
            return Boolean(url) && new URL(url, window.location.href).pathname.endsWith(PalantirSession.LOGIN_PATH);
        } catch (error) {
            return false;
        }
    }

    /**
     * Log a promise that failed without anyone handling it, with what the request was when it is one. A request held
     * back by a read-only endpoint, or cancelled, has been dealt with already and is not reported again.
     *
     * @param event the unhandled rejection
     */
    static unhandled(event) {
        const reason = event.reason;
        if (reason?.statusText === PALANTIR_READ_ONLY || reason?.statusText === "abort") {
            event.preventDefault();
            return;
        }
        if (reason !== null && typeof reason === "object" && typeof reason.getAllResponseHeaders === "function") {
            console.warn(`A request failed without being handled: ${reason.status} ${reason.statusText}`,
                reason.responseJSON ?? String(reason.responseText ?? "").slice(0, 200));
            return;
        }
        console.warn("A task failed without being handled", reason);
    }

    /**
     * Watch every answer the dashboard gets, through jQuery or fetch, for one that suggests the session has ended,
     * and log the promises nobody handles. jQuery does not tell where a request was redirected, so the browser's own
     * request is kept with the request's settings.
     */
    static install() {
        const createXhr = $.ajaxSettings.xhr;
        $.ajaxSettings.xhr = function () {
            const xhr = createXhr.call(this);
            this.palantirXhr = xhr;
            return xhr;
        };
        $(document).ajaxComplete((event, xhr, settings) => {
            if (PalantirSession.suspicious(xhr.status, settings.palantirXhr?.responseURL)) {
                PalantirSession.check();
            }
        });
        const send = window.fetch.bind(window);
        window.fetch = async (input, init) => {
            const response = await send(input, init);
            if (response.type !== "opaqueredirect" && PalantirSession.suspicious(response.status, response.url)) {
                PalantirSession.check();
            }
            return response;
        };
        window.addEventListener("unhandledrejection", event => PalantirSession.unhandled(event));
    }
}

/**
 * Watch the Palantir session: check it every 15 seconds, and whenever an answer suggests it has ended.
 */
async function initializePalantirSession() {
    PalantirSession.install();
    PalantirPolling.every("session", () => PalantirSession.check(), {every: 15000});
}

/**
 * Open the Users page and look up the given user, as the command palette does.
 *
 * @param username the user to look up
 * @returns {Promise<void>} resolved once the lookup has finished
 */
async function lookUpPalantirUser(username) {
    if (PalantirPages.active !== Tabs.USERS.index || !isDashboardTabInitialized(Tabs.USERS)) {
        PalantirPages.open(Tabs.USERS);
    }
    await initializeDashboardTab(Tabs.USERS);
    if (typeof PalantirUserLookup === "undefined") {
        return;
    }
    $("#userLookupUsername").val(username);
    await PalantirUserLookup.lookUp(username);
}

const palantirApplicationNames = new Map();

const palantirApplicationSightings = new Map();

/**
 * When the applications were last listed, and the clock that orders what reading one application found.
 */
class PalantirApplicationSightings {
    static listedAt = 0;

    static clock = 0;
}

/**
 * Note what reading one application on its own found: whether it exists, and when, so the newest observation decides.
 *
 * @param {string} id the id of the application
 * @param {boolean} exists whether the server had it
 */
function palantirSawApplication(id, exists) {
    palantirApplicationSightings.set(String(id), {exists, at: ++PalantirApplicationSightings.clock});
}

/**
 * Note that the applications were listed just now; what an earlier reading on its own found counts for less.
 */
function palantirListedApplications() {
    PalantirApplicationSightings.listedAt = ++PalantirApplicationSightings.clock;
}

/**
 * The name of an application by its id: from the applications Palantir already listed, or read once and kept.
 *
 * @param {string} id the id of the application
 * @returns {Promise<string>} its name, or one made of its id when it is gone or cannot be read
 */
async function palantirApplicationName(id) {
    const known = typeof registeredServicesById !== "undefined" ? registeredServicesById.get(String(id))?.name : null;
    if (known) {
        return known;
    }
    if (!palantirApplicationNames.has(id)) {
        palantirApplicationNames.set(id, new Promise(resolve => {
            if (!CasActuatorEndpoints.registeredServices()) {
                resolve(`Application ${id}`);
                return;
            }
            $.get(`${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(id)}`)
                .done(service => {
                    palantirSawApplication(id, true);
                    resolve((Array.isArray(service) ? service[1]?.name : service?.name) || `Application ${id}`);
                })
                .fail(xhr => {
                    if (xhr.status === 404) {
                        palantirSawApplication(id, false);
                    }
                    resolve(`Application ${id}`);
                });
        }));
    }
    return palantirApplicationNames.get(id);
}

/**
 * Whether an application counted in the audit trail is gone. Only reading it on its own can say so, with a 404: the
 * list of applications leaves out some that exist, such as CAS's own, so not being listed is no evidence. The newest
 * observation wins: a deletion found after the list was read stands until the applications are listed again with it,
 * and an application listed again after an earlier 404 is no longer reported gone.
 *
 * @param {string} id the id of the application
 * @returns {boolean} true when it no longer exists
 */
function palantirApplicationIsGone(id) {
    const sighting = palantirApplicationSightings.get(String(id));
    const listed = typeof registeredServicesById !== "undefined" && registeredServicesById.has(String(id));
    if (listed && (!sighting || PalantirApplicationSightings.listedAt > sighting.at)) {
        return false;
    }
    return sighting !== undefined && !sighting.exists;
}

/**
 * Open an application on its own page, from the Top applications chart, its list, the audit log or Home, closing an
 * enlarged copy of the chart first. Whether the application still exists is decided by reading it, not by the list of
 * applications read earlier: one CAS no longer has says so instead, and one that does is shown as just read. The
 * operator moving on while it is read, to another page, application or link, stops it.
 *
 * @param {string} id the id of the application
 */
async function openTopApplication(id) {
    if (!CasActuatorEndpoints.registeredServices()) {
        return;
    }
    $(".palantir-magnifier.ui-dialog-content").dialog("close");
    const navigation = ++PalantirPages.applicationNavigation;
    const tab = PalantirPages.active;
    const hash = location.hash;
    const {response, xhr} = await Promise.resolve($.get(`${CasActuatorEndpoints.registeredServices()}/${encodeURIComponent(id)}`))
        .then(answer => ({response: answer}), failed => ({xhr: failed}));
    if (navigation !== PalantirPages.applicationNavigation || tab !== PalantirPages.active || hash !== location.hash) {
        return;
    }
    if (response !== null && typeof response === "object") {
        palantirSawApplication(id, true);
    } else if (!xhr || xhr.status === 404) {
        palantirSawApplication(id, false);
        PalantirDialogs.info(
            "This Application No Longer Exists",
            `Application ${id} was deleted; what the audit log recorded about it is kept.`
        );
        return;
    }
    if (xhr) {
        displayBanner(xhr);
        return;
    }
    await navigateToApplication(id, response);
}

/**
 * What an audit record was for: an application, by name, that opens its definition, or another target, such as a
 * multifactor provider, as it is recorded. Shared by the audit log and the activity of a user on the Users page.
 *
 * @param {string} target the target, or nothing
 * @returns {string} the cell
 */
function palantirAuditTarget(target) {
    if (!target) {
        return "<span class=\"audit-target-none\" aria-label=\"None\">—</span>";
    }
    const value = String(target);
    if (/^\d+$/.test(value) && CasActuatorEndpoints.registeredServices()) {
        const name = typeof registeredServicesById !== "undefined" ? registeredServicesById.get(value)?.name : null;
        return `<button type="button" class="audit-target-application" data-audit-application="${escapePalantirMarkup(value)}"
                    title="Open application ${escapePalantirMarkup(value)}">
                    <i class="mdi mdi-application-outline" aria-hidden="true"></i>
                    <span>${escapePalantirMarkup(name ?? `Application ${value}`)}</span>
                </button>`;
    }
    return `<code class="audit-target-value">${escapePalantirMarkup(value)}</code>`;
}

/**
 * Name the applications of the audit targets shown in a table that Palantir has not listed yet, reading each once, and
 * mark the ones that no longer exist.
 *
 * @param {string} table the table
 */
function namePalantirAuditTargetApplications(table) {
    if (typeof palantirApplicationName !== "function") {
        return;
    }
    $(table).find("[data-audit-application]").each((index, button) => {
        const id = button.dataset.auditApplication;
        palantirApplicationName(id).then(name => {
            $(button).find("span").text(name);
            if (typeof palantirApplicationIsGone === "function" && palantirApplicationIsGone(id)) {
                $(button).addClass("is-gone").attr("title", "This application no longer exists");
            }
        });
    });
}

/**
 * Open the application an audit target names, from any table that shows audit targets.
 *
 * @param {Event} event the click on the target
 */
function openPalantirAuditTargetApplication(event) {
    event.stopPropagation();
    const id = event.currentTarget.dataset.auditApplication;
    if (typeof openTopApplication === "function") {
        openTopApplication(id);
    } else if (typeof navigateToApplication === "function") {
        navigateToApplication(id);
    }
}
