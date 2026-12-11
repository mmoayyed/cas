function generateAuthnHandlerConfiguration() {
    const editor = ace.edit("authnHandlerEditor");
    if (!editor) {
        return;
    }
    const currentType = $("#authenticationHandlerType").val();
    if (currentType !== "LDAP" && currentType !== "JDBC") {
        return;
    }

    let prefix;
    const lines = [];

    if (currentType === "LDAP") {
        const subtype = $("#ldapAuthenticationHandlerType").val();
        prefix = $("#ldapAuthenticationHandlerType option:selected").data("prefix");
        lines.push(`${prefix}.type=${subtype}`);
    } else {
        prefix = $("#jdbcAuthenticationHandlerType option:selected").data("prefix");
    }

    $("#addAuthenticationHandlerDialog input[data-param-name]").each(function () {
        const $el = $(this);
        const $container = $el.closest("[id$='FieldContainer'], [id$='SwitchButtonPanel']");
        if ($container.length > 0 && !$container.is(":visible")) {
            return;
        }
        if ($el.attr("type") === "hidden" && $el.attr("data-switch-btn")) {
            return;
        }
        const paramName = $el.attr("data-param-name");
        if (!paramName) {
            return;
        }
        const val = $el.val();
        const defaultVal = $el.data("default-value");
        if (val !== undefined && val !== null && val.toString().trim().length > 0
            && val.toString() !== (defaultVal !== undefined ? defaultVal.toString() : "")) {
            lines.push(`${prefix}.${paramName}=${val}`);
        }
    });

    $("#addAuthenticationHandlerDialog input[data-switch-btn]").each(function () {
        const $el = $(this);
        const $panel = $el.closest("[id$='SwitchButtonPanel']");
        if ($panel.length > 0 && !$panel.is(":visible")) {
            return;
        }
        const paramName = $el.attr("data-param-name");
        if (paramName) {
            const val = $el.val();
            const defaultVal = $el.data("default-value");
            if (val !== undefined && val.toString() !== (defaultVal !== undefined ? defaultVal.toString() : "")) {
                lines.push(`${prefix}.${paramName}=${val}`);
            }
        }
    });

    $("#addAuthenticationHandlerDialog select.jqueryui-selectmenu").each(function () {
        const $el = $(this);
        const elId = $el.attr("id");
        if (elId === "authenticationHandlerType" || elId === "ldapAuthenticationHandlerType" || elId === "jdbcAuthenticationHandlerType") {
            return;
        }
        const $container = $el.closest("[id$='SelectContainer']");
        if ($container.length > 0 && !$container.is(":visible")) {
            return;
        }
        const paramName = $el.attr("data-param-name");
        if (!paramName) {
            return;
        }
        const val = $el.val();
        const defaultVal = $el.data("default-value");
        if (val !== undefined && val !== null && val.toString().trim().length > 0
            && val.toString() !== (defaultVal !== undefined ? defaultVal.toString() : "")) {
            lines.push(`${prefix}.${paramName}=${val}`);
        }
    });

    $("#addAuthenticationHandlerDialog select.jqueryui-multiselectmenu").each(function () {
        const $el = $(this);
        const $container = $el.closest("[id$='SelectContainer']");
        if ($container.length > 0 && !$container.is(":visible")) {
            return;
        }
        const paramName = $el.attr("data-param-name");
        if (!paramName) {
            return;
        }
        const tomSelectInstance = $el[0].tomselect;
        if (tomSelectInstance) {
            const values = tomSelectInstance.getValue();
            if (values && values.length > 0) {
                const valStr = Array.isArray(values) ? values.join(",") : values;
                lines.push(`${prefix}.${paramName}=${valStr}`);
            }
        }
    });

    editor.setValue(lines.join("\n"), -1);
}

function toggleAuthnHandlerEditorVisibility() {
    const showEditor = $("#showAuthnHandlerEditor").val();
    const $editorContainer = $("#authnHandlerEditorContainer");
    const $controlsPanel = $("#authnHandlerControlsPanel");

    localStorage.setItem("showAuthnHandlerEditorPreference", showEditor);

    if (showEditor === "true" || showEditor === true) {
        showElements($editorContainer);
        $controlsPanel.removeClass("w-100").addClass("mmw-45");
        const editor = ace.edit("authnHandlerEditor");
        if (editor) {
            editor.resize();
        }
    } else {
        hideElements($editorContainer);
        $controlsPanel.removeClass("mmw-45").addClass("w-100");
    }
}

/**
 * Show the accounts a user may impersonate as cards, with a line that says how many there are, or that the user may
 * impersonate any account or none. When attribute resolution is available, each card can fetch the attributes of its
 * account.
 *
 * @param username the user who impersonates
 * @param accounts the accounts the impersonation endpoint answered with
 */
function renderSurrogateAccounts(username, accounts) {
    const anyAccount = accounts.length === 1 && accounts[0] === "*";
    const listed = anyAccount ? [] : accounts.map(String);
    $("#surrogateAccountsSummary").text(anyAccount
        ? `${username} may impersonate any account.`
        : listed.length === 0
            ? `${username} may not impersonate any account.`
            : `${username} may impersonate ${listed.length} account${listed.length === 1 ? "" : "s"}.`);
    const resolvable = Boolean(CasActuatorEndpoints.personDirectory());
    const cards = $("#surrogateAccountsCards").empty();
    listed.forEach(account => {
        const card = $("<article>", {class: "palantir-application-card palantir-surrogate-account", "data-surrogate-account": account})
            .append($("<header>", {class: "palantir-application-card-header"})
                .append($("<span>", {class: "palantir-surrogate-account__avatar", "aria-hidden": "true", text: account.charAt(0).toUpperCase()}))
                .append($("<div>", {class: "palantir-application-card-title"})
                    .append($("<h4>", {text: account, title: account}))
                    .append($("<p>", {text: `May be impersonated by ${username}`}))));
        if (resolvable) {
            card.append($("<footer>", {class: "palantir-application-card-actions"})
                .append($("<button>", {
                    type: "button",
                    class: "palantir-button is-primary",
                    "data-surrogate-attributes": account,
                    title: `Open attribute resolution and fetch the attributes of ${account}`
                })
                    .append($("<i>", {class: "mdi mdi-account-search", "aria-hidden": "true"}))
                    .append(document.createTextNode("Fetch Attributes"))));
        }
        cards.append(card);
    });
    showElements($("#surrogateAccountsContainer"));
}

/**
 * Open attribute resolution on the person directory page and fetch the attributes of an account.
 *
 * @param account the username of the account
 * @returns {Promise<void>} resolved once the lookup is asked for
 */
async function resolveSurrogateAccountAttributes(account) {
    PalantirPages.open(Tabs.PERSON_DIRECTORY);
    await initializeDashboardTab(Tabs.PERSON_DIRECTORY);
    const tabs = $("#attributes-tab");
    if (tabs.data("ui-tabs")) {
        tabs.tabs("option", "active", tabs.find("> ul > li").index($("#attributeResolutionTab").parent()));
    }
    const field = $("#personUsername").val(account).trigger("input").trigger("change");
    const textField = field.closest(".mdc-text-field");
    textField.addClass("mdc-text-field--label-floating");
    textField.find(".mdc-floating-label").addClass("mdc-floating-label--float-above");
    textField.find(".mdc-notched-outline").addClass("mdc-notched-outline--notched");
    $("#personDirectoryButton").trigger("click");
}

function toggleAuthnHandlerAdvancedOptions() {
    const showAdvanced = $("#showAuthnHandlerAdvancedOptions").val();
    localStorage.setItem("showAuthnHandlerAdvancedOptionsPreference", showAdvanced);

    const currentType = $("#authenticationHandlerType").val();
    if (!currentType) {
        return;
    }

    let currentSubtype = null;
    if (currentType === "LDAP") {
        currentSubtype = $("#ldapAuthenticationHandlerType").val();
    } else if (currentType === "JDBC") {
        currentSubtype = $("#jdbcAuthenticationHandlerType").val();
    }
    const combo = currentSubtype ? `${currentType}-${currentSubtype}` : null;

    const advancedElements = $("#addAuthenticationHandlerDialog .advanced-option").filter(function () {
        const classes = $(this).attr("class").split(/\s+/);
        const belongsToType = classes.includes(currentType);
        const belongsToCombo = combo && classes.includes(combo);
        const isSubtypeSpecific = classes.some(cls => cls.startsWith(`${currentType}-`));
        return belongsToType || belongsToCombo || (isSubtypeSpecific && !belongsToType);
    });

    if (showAdvanced === "true" || showAdvanced === true) {
        advancedElements.each(function () {
            const classes = $(this).attr("class").split(/\s+/);
            const isSubtypeSpecific = classes.some(cls => cls.startsWith(`${currentType}-`));
            if (!isSubtypeSpecific || (combo && classes.includes(combo))) {
                showElements($(this));
            }
        });
    } else {
        hideElements(advancedElements);
    }
}

function openNewAuthenticationHandlerDialog() {
    const dialogContainer = $("<div>", {
        id: "addAuthenticationHandlerDialog"
    });

    const flexContainer = $("<div>", {
        id: "authnHandlerDialogContainer",
        class: "d-flex"
    });

    const controlsPanel = $("<div>", {
        id: "authnHandlerControlsPanel",
        class: "mr-2 mmw-45"
    });

    const editorContainer = $("<div>", {
        id: "authnHandlerEditorContainer",
        class: "flex-grow-1"
    });

    editorContainer.append(`<pre class="ace-editor ace-relative w-100 h-100 mb-0 mt-0 ace-absolute" id="authnHandlerEditor"></pre>`);

    flexContainer.append(controlsPanel, editorContainer);
    dialogContainer.append(flexContainer);

    createAuthenticationHandlerFields(controlsPanel);
    restorePalantirSwitch("#addAuthenticationHandlerDialogFields", "showAuthnHandlerEditor", "showAuthnHandlerEditorPreference");
    restorePalantirSwitch("#addAuthenticationHandlerDialogFields", "showAuthnHandlerAdvancedOptions", "showAuthnHandlerAdvancedOptionsPreference");

    const alwaysShowClones = [];
    $("#addAuthenticationHandlerDialogFields").children().each(function () {
        const $clone = $(this).clone(true);
        hideElements($clone.find("[id$='checkBoxPanel']"));
        $clone.find("[id$='checkBoxPanel']").empty();
        if ($clone.find(".always-show").length > 0 || $clone.hasClass("always-show")) {
            showElements($clone.find("[id$='SwitchButtonPanel']"));
            alwaysShowClones.push($clone);
        } else {
            controlsPanel.append($clone);
        }
    });
    const $detachedFields = $("#addAuthenticationHandlerDialogFields").detach();

    dialogContainer.appendTo("body");

    createAuthenticationHandlerDiscoveryFields();

    dialogContainer.dialog({
        position: {
            my: "center top",
            at: "center top+100",
            of: window
        },
        autoOpen: false,
        modal: true,
        width: 1500,
        height: "auto",
        title: "New Authentication Handler",
        buttons: {
            "Add Authentication Handler": function () {
                const $dialog = $(this);
                const editor = ace.edit("authnHandlerEditor");
                const editorContent = editor ? editor.getValue().trim() : "";
                function submitAuthenticationHandler(propertySource) {
                    const payload = [];
                    editorContent.split(/\r?\n/).forEach(line => {
                        line = line.trim();
                        if (!line || line.startsWith("#") || line.startsWith("!")) {
                            return;
                        }
                        const idx = line.indexOf("=");
                        if (idx === -1) {
                            return;
                        }
                        const entry = {
                            name: line.substring(0, idx).trim(),
                            value: line.substring(idx + 1).trim()
                        };
                        if (propertySource) {
                            entry.propertySource = propertySource;
                        }
                        payload.push(entry);
                    });

                    $.ajax({
                        url: `${CasActuatorEndpoints.casConfig()}/update`,
                        method: "POST",
                        contentType: "application/json",
                        data: JSON.stringify(payload),
                        success: response => {
                            $dialog.dialog("close");
                            $.get(CasActuatorEndpoints.env(), async res => {
                                reloadPalantirConfigurationTable(res);
                                refreshCasServerConfiguration(`New Authentication Handler Created`);
                            })
                                .fail((xhr) => {
                                    displayBanner(xhr);
                                });
                        },
                        error: (xhr, status, error) => {
                            console.error(`Error: ${status} / ${error} / ${xhr.responseText}`);
                            displayBanner(xhr);
                        }
                    });
                }

                if (PalantirDashboardConfiguration.mutablePropertySources().length === 1) {
                    submitAuthenticationHandler(PalantirDashboardConfiguration.mutablePropertySources()[0]);
                } else {
                    PalantirDialogs.confirm({
                        title: "Which Property Source Should Receive the Configuration?",
                        input: "select",
                        icon: "question",
                        inputOptions: PalantirDashboardConfiguration.mutablePropertySources(),
                        inputPlaceholder: "Choose a property source...",
                        showCancelButton: true
                    }).then((result) => {
                        if (result.isConfirmed) {
                            submitAuthenticationHandler(PalantirDashboardConfiguration.mutablePropertySources()[Number(result.value)]);
                        }
                    });
                }
            },
            Cancel: function () {
                $(this).dialog("close");
            }
        },
        open: function () {
            const maxHeight = $(window).height() - 250;
            $(this).css({
                "max-height": maxHeight + "px",
                "overflow-y": "auto",
                "overflow-x": "visible"
            });
            $(this).closest(".ui-dialog").css("overflow", "visible");

            const $buttonPane = $(this).closest(".ui-dialog").find(".ui-dialog-buttonpane");
            $buttonPane.css({"display": "flex", "align-items": "center"});
            const $togglesContainer = $("<div>", {
                css: {"display": "flex", "align-items": "center", "margin-right": "auto"}
            });
            for (const $clone of alwaysShowClones) {
                $togglesContainer.append($clone);
            }
            $buttonPane.prepend($togglesContainer);

            $("#addAuthenticationHandlerDialog .jqueryui-selectmenu").selectmenu({
                width: "70%",
                change: function (event, ui) {
                    if ($(this).attr("id") === "authenticationHandlerType") {
                        handleAuthenticationHandlerTypeChange(ui.item.value);
                    } else if ($(this).attr("id") === "ldapAuthenticationHandlerType") {
                        const handlerType = $("#authenticationHandlerType").val();
                        handleAuthenticationHandlerSubtypeChange(handlerType, ui.item.value);
                    } else if ($(this).attr("id") === "jdbcAuthenticationHandlerType") {
                        const handlerType = $("#authenticationHandlerType").val();
                        handleAuthenticationHandlerSubtypeChange(handlerType, ui.item.value);
                    }
                    generateAuthnHandlerConfiguration();
                }
            });
            cas.init("#addAuthenticationHandlerDialog");
            cas.init(".ui-dialog-buttonpane");
            $("#addAuthenticationHandlerDialog .jqueryui-selectmenu").each(function () {
                $(this).closest("label").css({
                    "display": "flex",
                    "align-items": "center",
                    "white-space": "nowrap"
                }).contents().filter(function () {
                    return this.nodeType === 3;
                }).wrap("<span style='min-width: 200px; width: 200px; display: inline-block;'></span>");
            });
            $("#addAuthenticationHandlerDialog .jqueryui-multiselectmenu").each(function () {
                $(this).closest("[id$='SelectContainer']").css({
                    "display": "flex",
                    "align-items": "center"
                });
                $(this).closest("[id$='SelectContainer']").find("label").css({
                    "min-width": "200px",
                    "width": "200px"
                });
                $(this).next(".ts-wrapper").css("flex", "1");
            });
            const currentType = $("#authenticationHandlerType").val();
            handleAuthenticationHandlerTypeChange(currentType);

            const authnEditor = initializeAceEditor("authnHandlerEditor", "properties");
            authnEditor.setReadOnly(true);

            $("#addAuthenticationHandlerDialog").on("input", "input[data-param-name]", function () {
                generateAuthnHandlerConfiguration();
            });
            $("#addAuthenticationHandlerDialog").on("change", "input[data-switch-btn]", function () {
                generateAuthnHandlerConfiguration();
            });

            $("#addAuthenticationHandlerDialog input[data-param-name]").each(function () {
                $(this).data("default-value", $(this).val() || "");
            });
            $("#addAuthenticationHandlerDialog select.jqueryui-selectmenu").each(function () {
                $(this).data("default-value", $(this).val() || "");
            });

            toggleAuthnHandlerEditorVisibility();
            toggleAuthnHandlerAdvancedOptions();
            generateAuthnHandlerConfiguration();
        },
        close: function () {
            $("#authenticationhandlers-tab").append($detachedFields);
            $(this).dialog("destroy").remove();
        }
    });
    dialogContainer.dialog("open");
}

/**
 * Add the fields of the authentication handler dialog for each source this server supports: the source and its type,
 * then the settings of LDAP and of JDBC handlers, each marked with the sources and types it applies to.
 *
 * @param controlsPanel the panel the fields go in
 */
function createAuthenticationHandlerFields(controlsPanel) {
    const availableHandlers = [];
    if (CAS_FEATURES.includes("LDAP.authentication")) {
        availableHandlers.push({value: "LDAP", text: "LDAP & ACTIVE DIRECTORY"});
    }
    if (CAS_FEATURES.includes("Authentication.jdbc")) {
        availableHandlers.push({value: "JDBC", text: "RELATIONAL (SQL) DATABASE"});
    }

    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Authentication Source:",
        id: "authenticationHandlerType",
        options: availableHandlers,
        cssClasses: "always-show",
        labelCssClasses: "display-flex"
    });

    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Authentication Type:",
        id: "ldapAuthenticationHandlerType",
        options: [
            {value: "AUTHENTICATED", text: "AUTHENTICATED", data: {prefix: "cas.authn.ldap[]"}},
            {value: "AD", text: "ACTIVE DIRECTORY", data: {prefix: "cas.authn.ldap[]"}},
            {value: "DIRECT", text: "DIRECT", data: {prefix: "cas.authn.ldap[]"}}
        ],
        cssClasses: "LDAP",
        labelCssClasses: "display-flex"
    });

    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Authentication Type:",
        id: "jdbcAuthenticationHandlerType",
        options: [
            {value: "BIND", text: "BIND", data: {prefix: "cas.authn.jdbc.bind[]"}},
            {value: "QUERY", text: "QUERY", data: {prefix: "cas.authn.jdbc.query[]"}},
            {value: "QUERY_ENCODE", text: "QUERY & ENCODE", data: {prefix: "cas.authn.jdbc.encode[]"}},
            {value: "SEARCH", text: "SEARCH", data: {prefix: "cas.authn.jdbc.search[]"}},
            {value: "STORED_PROCEDURE", text: "STORED PROCEDURE", data: {prefix: "cas.authn.jdbc.procedure[]"}}
        ],
        cssClasses: "JDBC",
        labelCssClasses: "display-flex"
    });

    createInputField({
        labelTitle: "Name",
        name: "authnHandlerName",
        required: true,
        containerId: controlsPanel,
        title: "Define a unique name for this authentication handler.",
        cssClasses: "LDAP JDBC hide",
        paramName: "name"
    }).val(randomWord().replace(/_/g, "-"));

    createInputField({
        labelTitle: "LDAP URL",
        name: "authnHandlerLdapUrl",
        required: true,
        containerId: controlsPanel,
        title: "Define the LDAP URL to connect to.",
        cssClasses: "LDAP hide",
        paramName: "ldap-url"
    });
    createInputField({
        labelTitle: "Base DN",
        name: "authnHandlerBaseDn",
        required: true,
        containerId: controlsPanel,
        title: "Define the base DN to use for LDAP searches.",
        cssClasses: "LDAP-AD LDAP-AUTHENTICATED hide",
        paramName: "base-dn"
    });
    createInputField({
        labelTitle: "Bind DN",
        name: "authnHandlerBindDn",
        required: true,
        containerId: controlsPanel,
        title: "Define the bind DN used to connect to LDAP.",
        cssClasses: "LDAP-AUTHENTICATED hide",
        paramName: "bind-dn"
    });
    createInputField({
        labelTitle: "Bind Credential",
        name: "authnHandlerBindCredential",
        required: true,
        dataType: "password",
        containerId: controlsPanel,
        title: "Define the bind credential/password used to connect to LDAP.",
        cssClasses: "LDAP-AUTHENTICATED hide",
        paramName: "bind-credential"
    });
    createInputField({
        labelTitle: "Search Filter",
        name: "authnHandlerSearchFilter",
        required: true,
        containerId: controlsPanel,
        title: "Define the search filter for LDAP authentication.",
        cssClasses: "LDAP-AD LDAP-AUTHENTICATED hide",
        paramName: "search-filter"
    });
    createInputField({
        labelTitle: "DN Format",
        name: "authnHandlerDnFormat",
        required: true,
        containerId: controlsPanel,
        title: "Define the DN format for LDAP authentication.",
        cssClasses: "LDAP-AD LDAP-DIRECT hide",
        paramName: "dn-format"
    });
    createInputField({
        labelTitle: "Credential Criteria",
        name: "authnHandlerCredentialCriteria",
        required: false,
        containerId: controlsPanel,
        title: "Define the credential criteria pattern for authentication.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "credential-criteria"
    });
    createInputField({
        labelTitle: "Principal Attribute ID",
        name: "authnHandlerPrincipalAttributeId",
        required: false,
        containerId: controlsPanel,
        title: "Define the attribute to use as the principal identifier.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "principal-attribute-id"
    });
    createInputField({
        labelTitle: "Principal DN Attribute Name",
        name: "authnHandlerPrincipalDnAttributeName",
        required: false,
        containerId: controlsPanel,
        title: "Define the LDAP DN attribute name to use for the principal.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "principal-dn-attribute-name"
    }).val("principalLdapDn");

    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Deref Aliases:",
        id: "authnHandlerDerefAliases",
        paramName: "deref-aliases",
        options: [
            {value: "NEVER", text: "NEVER"},
            {value: "SEARCHING", text: "SEARCHING"},
            {value: "FINDING", text: "FINDING"},
            {value: "ALWAYS", text: "ALWAYS"}
        ],
        cssClasses: "LDAP advanced-option",
        labelCssClasses: "display-flex"
    });

    createInputField({
        labelTitle: "Connection Timeout",
        name: "authnHandlerLdapConnectionTimeout",
        required: false,
        containerId: controlsPanel,
        title: "Define the LDAP connection timeout.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "connection-timeout"
    }).val("PT5S");
    createInputField({
        labelTitle: "Response Timeout",
        name: "authnHandlerLdapResponseTimeout",
        required: false,
        containerId: controlsPanel,
        title: "Define the LDAP response timeout.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "response-timeout"
    }).val("PT5S");
    createInputField({
        labelTitle: "Idle Time",
        name: "authnHandlerLdapIdleTime",
        required: false,
        containerId: controlsPanel,
        title: "Define the LDAP connection idle time.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "idle-time"
    }).val("PT10M");
    createInputField({
        labelTitle: "Min Pool Size",
        name: "authnHandlerLdapMinPoolSize",
        required: false,
        dataType: "number",
        containerId: controlsPanel,
        title: "Define the minimum LDAP connection pool size.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "min-pool-size"
    }).val("3");
    createInputField({
        labelTitle: "Max Pool Size",
        name: "authnHandlerLdapMaxPoolSize",
        required: false,
        dataType: "number",
        containerId: controlsPanel,
        title: "Define the maximum LDAP connection pool size.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "max-pool-size"
    }).val("10");

    createInputField({
        labelTitle: "Validate Timeout",
        name: "authnHandlerLdapValidateTimeout",
        required: false,
        containerId: controlsPanel,
        title: "Define the timeout for connection validation.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "validate-timeout"
    }).val("PT5S");
    createInputField({
        labelTitle: "Validate Period",
        name: "authnHandlerLdapValidatePeriod",
        required: false,
        containerId: controlsPanel,
        title: "Define the period for periodic connection validation.",
        cssClasses: "LDAP hide advanced-option",
        paramName: "validate-period"
    }).val("PT5M");
    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Pool Passivator:",
        id: "authnHandlerLdapPoolPassivator",
        paramName: "pool-passivator",
        options: [
            {value: "BIND", text: "BIND"},
            {value: "NONE", text: "NONE"}
        ],
        cssClasses: "LDAP advanced-option",
        labelCssClasses: "display-flex"
    });
    createSelectField({
        containerId: controlsPanel,
        labelTitle: "Hostname Verifier:",
        id: "authnHandlerLdapHostnameVerifier",
        paramName: "hostname-verifier",
        options: [
            {value: "DEFAULT", text: "DEFAULT"},
            {value: "ANY", text: "ANY"}
        ],
        cssClasses: "LDAP advanced-option",
        labelCssClasses: "display-flex"
    });

    createInputField({
        labelTitle: "URL",
        name: "authnHandlerJdbcUrl",
        required: true,
        containerId: controlsPanel,
        title: "Define the JDBC connection URL.",
        cssClasses: "JDBC hide",
        paramName: "url"
    });
    createSelectField({
        containerId: controlsPanel,
        labelTitle: "State:",
        id: "authnHandlerJdbcState",
        options: [
            {value: "ACTIVE", text: "ACTIVE"},
            {value: "STANDBY", text: "STANDBY"}
        ],
        cssClasses: "JDBC advanced-option",
        labelCssClasses: "display-flex"
    });
    createInputField({
        labelTitle: "Default Catalog",
        name: "authnHandlerJdbcDefaultCatalog",
        required: false,
        containerId: controlsPanel,
        title: "Define the default catalog for the JDBC connection.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "default-catalog"
    });
    createInputField({
        labelTitle: "Default Schema",
        name: "authnHandlerJdbcDefaultSchema",
        required: false,
        containerId: controlsPanel,
        title: "Define the default schema for the JDBC connection.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "default-schema"
    });
    createInputField({
        labelTitle: "Health Query",
        name: "authnHandlerJdbcHealthQuery",
        required: false,
        containerId: controlsPanel,
        title: "Define the SQL query used to validate the health of the connection.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "health-query"
    });
    createInputField({
        labelTitle: "Connection Timeout",
        name: "authnHandlerJdbcConnectionTimeout",
        required: false,
        containerId: controlsPanel,
        title: "Define the connection timeout in milliseconds.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "connection-timeout"
    });
    createInputField({
        labelTitle: "Leak Threshold",
        name: "authnHandlerJdbcLeakThreshold",
        required: false,
        containerId: controlsPanel,
        title: "Define the connection leak detection threshold in milliseconds.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "leak-threshold"
    }).val("PT6S");
    createInputField({
        labelTitle: "SQL",
        name: "authnHandlerJdbcSql",
        required: true,
        containerId: controlsPanel,
        title: "Define the SQL query for authentication.",
        cssClasses: "JDBC-QUERY JDBC-QUERY_ENCODE hide",
        paramName: "sql"
    });
    createInputField({
        labelTitle: "User",
        name: "authnHandlerJdbcUser",
        required: true,
        containerId: controlsPanel,
        title: "Define the database user for the JDBC connection.",
        cssClasses: "JDBC-BIND JDBC-QUERY JDBC-QUERY_ENCODE JDBC-STORED_PROCEDURE hide",
        paramName: "user"
    });
    createInputField({
        labelTitle: "Password",
        name: "authnHandlerJdbcPassword",
        required: true,
        dataType: "password",
        containerId: controlsPanel,
        title: "Define the database password for the JDBC connection.",
        cssClasses: "JDBC-BIND JDBC-QUERY JDBC-QUERY_ENCODE JDBC-STORED_PROCEDURE hide",
        paramName: "password"
    });
    createInputField({
        labelTitle: "Field Password",
        name: "authnHandlerJdbcFieldPassword",
        required: true,
        containerId: controlsPanel,
        title: "Define the database column name that holds the password.",
        cssClasses: "JDBC-QUERY JDBC-SEARCH hide",
        paramName: "field-password"
    });
    createInputField({
        labelTitle: "Field User",
        name: "authnHandlerJdbcFieldUser",
        required: true,
        containerId: controlsPanel,
        title: "Define the database column name that holds the username.",
        cssClasses: "JDBC-SEARCH hide",
        paramName: "field-user"
    });
    createInputField({
        labelTitle: "Table Users",
        name: "authnHandlerJdbcTableUsers",
        required: true,
        containerId: controlsPanel,
        title: "Define the database table name that holds user accounts.",
        cssClasses: "JDBC-SEARCH hide",
        paramName: "table-users"
    });
    createInputField({
        labelTitle: "Password Field Name",
        name: "authnHandlerJdbcPasswordFieldName",
        required: true,
        containerId: controlsPanel,
        title: "Define the column name that stores the encoded password.",
        cssClasses: "JDBC-QUERY_ENCODE hide",
        paramName: "password-field-name"
    });
    createInputField({
        labelTitle: "Algorithm Name",
        name: "authnHandlerJdbcAlgorithmName",
        required: false,
        containerId: controlsPanel,
        title: "Define the encoding algorithm name (e.g. MD5, SHA-256).",
        cssClasses: "JDBC-QUERY_ENCODE hide advanced-option",
        paramName: "algorithm-name"
    });
    createInputField({
        labelTitle: "Number of Iterations",
        name: "authnHandlerJdbcNumIterations",
        required: false,
        dataType: "number",
        containerId: controlsPanel,
        title: "Define the number of hashing iterations.",
        cssClasses: "JDBC-QUERY_ENCODE hide advanced-option",
        paramName: "number-of-iterations"
    });
    createInputField({
        labelTitle: "Static Salt",
        name: "authnHandlerJdbcStaticSalt",
        required: false,
        containerId: controlsPanel,
        title: "Define the static salt value used for encoding.",
        cssClasses: "JDBC-QUERY_ENCODE hide advanced-option",
        paramName: "static-salt"
    });
    createInputField({
        labelTitle: "Expired Field Name",
        name: "authnHandlerJdbcExpiredFieldName",
        required: false,
        containerId: controlsPanel,
        title: "Define the column name that indicates an expired account.",
        cssClasses: "JDBC-QUERY_ENCODE hide advanced-option",
        paramName: "expired-field-name"
    });
    createInputField({
        labelTitle: "Disabled Field Name",
        name: "authnHandlerJdbcDisabledFieldName",
        required: false,
        containerId: controlsPanel,
        title: "Define the column name that indicates a disabled account.",
        cssClasses: "JDBC-QUERY_ENCODE hide advanced-option",
        paramName: "disabled-field-name"
    });
    createInputField({
        labelTitle: "Procedure Name",
        name: "authnHandlerJdbcProcedureName",
        required: true,
        containerId: controlsPanel,
        title: "Define the stored procedure name for authentication.",
        cssClasses: "JDBC-STORED_PROCEDURE hide",
        paramName: "procedure-name"
    });
    createInputField({
        labelTitle: "Credential Criteria",
        name: "authnHandlerJdbcCredentialCriteria",
        required: false,
        containerId: controlsPanel,
        title: "Define the credential criteria pattern for authentication.",
        cssClasses: "JDBC hide advanced-option",
        paramName: "credential-criteria"
    });
}

/**
 * Add the fields of the authentication handler dialog whose choices come from the discovery profile: the JDBC driver
 * and dialect, and the attributes to retrieve. A choice not offered can be typed in.
 */
function createAuthenticationHandlerDiscoveryFields() {
    CasDiscoveryProfile.fetchIfNeeded()
        .done(() => {
            const attrOptions = CasDiscoveryProfile.availableAttributes().map(attr => ({
                value: attr,
                text: attr
            }));

            const driverOptions = CasDiscoveryProfile.jdbcDrivers().map(driver => ({
                value: driver,
                text: driver
            }));
            const dialectOptions = CasDiscoveryProfile.jdbcDialects().map(dialect => ({
                value: dialect,
                text: dialect
            }));

            createMultiSelectField({
                id: "authnHandlerJdbcDriver",
                containerId: "authnHandlerControlsPanel",
                labelTitle: "Driver:",
                paramName: "driver",
                options: driverOptions,
                allowCreateOption: true,
                singleSelect: true,
                cssClasses: "JDBC hide"
            });

            createMultiSelectField({
                id: "authnHandlerJdbcDialect",
                containerId: "authnHandlerControlsPanel",
                labelTitle: "Dialect:",
                paramName: "dialect",
                options: dialectOptions,
                allowCreateOption: true,
                singleSelect: true,
                cssClasses: "JDBC hide"
            });

            createMultiSelectField({
                id: "authnHandlerPrincipalAttributeList",
                containerId: "authnHandlerControlsPanel",
                labelTitle: "Principal Attribute List:",
                paramName: "principal-attribute-list",
                options: attrOptions,
                allowCreateOption: true,
                cssClasses: "LDAP JDBC hide"
            });

            createMultiSelectField({
                id: "authnHandlerAdditionalAttributes",
                containerId: "authnHandlerControlsPanel",
                labelTitle: "Additional Attributes:",
                paramName: "additional-attributes",
                options: attrOptions,
                allowCreateOption: true,
                cssClasses: "LDAP hide advanced-option"
            });

            hideElements($("#authnHandlerPrincipalAttributeListSelectContainer"));
            hideElements($("#authnHandlerAdditionalAttributesSelectContainer"));
            hideElements($("#authnHandlerJdbcDriverSelectContainer"));
            hideElements($("#authnHandlerJdbcDialectSelectContainer"));

            ["authnHandlerPrincipalAttributeList", "authnHandlerAdditionalAttributes",
             "authnHandlerJdbcDriver", "authnHandlerJdbcDialect"].forEach(selectId => {
                const el = document.getElementById(selectId);
                if (el && el.tomselect) {
                    el.tomselect.on("item_add", () => generateAuthnHandlerConfiguration());
                    el.tomselect.on("item_remove", () => generateAuthnHandlerConfiguration());
                }
            });

            const currentType = $("#authenticationHandlerType").val();
            if (currentType === "LDAP" || currentType === "JDBC") {
                showElements($("#authnHandlerPrincipalAttributeListSelectContainer"));
            }
            if (currentType === "LDAP") {
                showElements($("#authnHandlerAdditionalAttributesSelectContainer"));
            }
            if (currentType === "JDBC") {
                showElements($("#authnHandlerJdbcDriverSelectContainer"));
                showElements($("#authnHandlerJdbcDialectSelectContainer"));
            }
        });
}

function handleAuthenticationHandlerSubtypeChange(handlerType, subtype) {
    const combo = `${handlerType}-${subtype}`;
    hideElements($("#addAuthenticationHandlerDialog [id$='FieldContainer'], #addAuthenticationHandlerDialog [id$='SwitchButtonPanel']")
        .not(`.${handlerType}`)
        .not(`.${combo}`)
        .not(".always-show"));
    showElements($(`#addAuthenticationHandlerDialog .${combo}`));
    showElements($(`#addAuthenticationHandlerDialog [id$='FieldContainer'].${handlerType}`));
    showElements($(`#addAuthenticationHandlerDialog [id$='SwitchButtonPanel'].${handlerType}`));
    showElements($(`#addAuthenticationHandlerDialog [id$='SelectContainer'].${handlerType}`));
    toggleAuthnHandlerAdvancedOptions();
    generateAuthnHandlerConfiguration();
}

function handleAuthenticationHandlerTypeChange(type) {
    showElements($(`#addAuthenticationHandlerDialog .${type}`));
    hideElements($("#addAuthenticationHandlerDialog [id$='SelectContainer']")
        .not(`.${type}`)
        .not(".always-show"));
    hideElements($("#addAuthenticationHandlerDialog [id$='FieldContainer']"));
    hideElements($("#addAuthenticationHandlerDialog [id$='SwitchButtonPanel']")
        .not(".always-show"));

    if (type === "LDAP") {
        showElements($(`#addAuthenticationHandlerDialog [id$='FieldContainer'].${type}`));
        showElements($(`#addAuthenticationHandlerDialog [id$='SwitchButtonPanel'].${type}`));
        showElements($(`#addAuthenticationHandlerDialog [id$='SelectContainer'].${type}`));
        const subtype = $("#ldapAuthenticationHandlerType").val();
        if (subtype) {
            handleAuthenticationHandlerSubtypeChange(type, subtype);
        }
    } else if (type === "JDBC") {
        showElements($(`#addAuthenticationHandlerDialog [id$='FieldContainer'].${type}`));
        showElements($(`#addAuthenticationHandlerDialog [id$='SwitchButtonPanel'].${type}`));
        showElements($(`#addAuthenticationHandlerDialog [id$='SelectContainer'].${type}`));
        const subtype = $("#jdbcAuthenticationHandlerType").val();
        if (subtype) {
            handleAuthenticationHandlerSubtypeChange(type, subtype);
        }
    }
    toggleAuthnHandlerAdvancedOptions();
    generateAuthnHandlerConfiguration();
}


function reloadAuthenticationHandlersTable() {
    const authenticationHandlersTable = $("#authenticationHandlersTable").DataTable();
    authenticationHandlersTable.clear();
    if (CasActuatorEndpoints.authenticationHandlers()) {
        $.get(CasActuatorEndpoints.authenticationHandlers(), response => {
            for (const handler of response) {
                authenticationHandlersTable.row.add({
                    0: escapePalantirMarkup(handler.name),
                    1: escapePalantirMarkup(handler.type),
                    2: escapePalantirMarkup(handler.state),
                    3: escapePalantirMarkup(handler.order),
                    handler
                });
            }
            $("#authenticationHandlersCards").data("loaded", true);
            authenticationHandlersTable.draw();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            $("#authenticationHandlersCards").html("<p class=\"palantir-empty-state\">Authentication handlers could not be read just now.</p>");
            displayBanner(xhr);
        });
    }
}

/**
 * The icon that stands for an authentication handler, by the kind of store or protocol its type names.
 *
 * @param {string} type the handler's class name
 * @returns {string} the icon class
 */
function authenticationHandlerIcon(type) {
    const name = getLastWord(String(type ?? "")).toLowerCase();
    const icons = [
        [/ldap/, "mdi-folder-account-outline"],
        [/jdbc|jpa|database|mongo|couchdb|dynamo|redis|cassandra|sql/, "mdi-database-outline"],
        [/rest|http|api/, "mdi-api"],
        [/x509|certificate/, "mdi-certificate-outline"],
        [/radius|duo|totp|google|authenticator|webauthn|yubikey|token|mfa|multifactor/, "mdi-shield-key-outline"],
        [/spnego|kerberos|ntlm/, "mdi-microsoft-windows"],
        [/delegat|pac4j|client|saml|oidc|oauth|wsfed/, "mdi-transit-connection-variant"],
        [/surrogate|trust|passwordless|groovy|script/, "mdi-script-text-outline"]
    ];
    return icons.find(([pattern]) => pattern.test(name))?.[1] ?? "mdi-account-key-outline";
}

/**
 * One authentication handler as a card: its name and type, whether it is active, and its order.
 *
 * @param {object} handler the authentication handler, as the authentication handlers endpoint reports it
 * @returns {string} the card markup
 */
function authenticationHandlerCard(handler) {
    const escape = escapePalantirMarkup;
    const type = String(handler.type ?? "");
    const state = String(handler.state ?? "");
    const active = state.toUpperCase() === "ACTIVE";
    return `
        <article class="palantir-record-card is-authn-handler" data-authn-handler="${escape(handler.name)}" aria-label="${escape(handler.name)}">
            <header class="palantir-record-card__head">
                <span class="palantir-protocol-badge is-authn-handler" title="${escape(type)}">
                    <i class="mdi ${authenticationHandlerIcon(type)}" aria-hidden="true"></i>
                </span>
                <div class="palantir-record-card__title">
                    <h4 title="${escape(handler.name)}">${escape(handler.name)}</h4>
                    <p title="${escape(type)}">${escape(getLastWord(type) || type)}</p>
                </div>
            </header>
            <ul class="palantir-record-card__flags">
                <li class="${active ? "is-on" : ""}">
                    <i class="mdi ${active ? "mdi-check-circle" : "mdi-pause-circle-outline"}" aria-hidden="true"></i>${escape(camelcaseToTitleCase(state.toLowerCase()) || "Unknown")}
                </li>
                <li class="is-on"><i class="mdi mdi-sort-numeric-ascending" aria-hidden="true"></i>Order ${escape(handler.order ?? "")}</li>
            </ul>
            <dl class="palantir-record-card__details">
                <div><dt>Type</dt><dd class="is-wrap" title="${escape(type)}">${escape(type)}</dd></div>
            </dl>
            <footer class="palantir-record-card__actions">
                ${palantirRecordCardMenuButton(handler.name)}
            </footer>
        </article>`;
}

/**
 * Draw one card per authentication handler on the current page of the table.
 *
 * @param {object} table the authentication handlers table
 */
function renderAuthenticationHandlerCards(table) {
    const container = $("#authenticationHandlersCards");
    if (container.length === 0) {
        return;
    }
    if (container.data("loaded") !== true) {
        container.html("<p class=\"palantir-empty-state\">Loading authentication handlers…</p>");
        return;
    }
    const cards = palantirRowCards(table, row => row?.handler, authenticationHandlerCard);
    if (cards.length > 0) {
        container.empty().append(cards);
    } else {
        container.html(palantirHtml`<p class="palantir-empty-state">${table.search() === ""
            ? "No authentication handlers are registered."
            : "No authentication handler matches that search."}</p>`);
    }
}

let passwordlessAccountAttributesTable = null;

function passwordlessAccountDisplayValue(value, fallback = "Not provided") {
    if (value === null || value === undefined) {
        return fallback;
    }
    if (Array.isArray(value)) {
        const values = value.map(entry => passwordlessAccountDisplayValue(entry, "")).filter(entry => entry.length > 0);
        return values.length > 0 ? values.join(", ") : fallback;
    }
    if (typeof value === "object") {
        try {
            return JSON.stringify(value);
        } catch (error) {
            return String(value);
        }
    }
    const text = String(value).trim();
    return text || fallback;
}

function passwordlessAccountState(value) {
    if (value === true || String(value).toUpperCase() === "TRUE") {
        return "enabled";
    }
    if (value === false || String(value).toUpperCase() === "FALSE") {
        return "disabled";
    }
    return "unknown";
}

function updatePasswordlessAccountState(selector, value, labels) {
    const state = passwordlessAccountState(value);
    const icons = {
        enabled: "mdi-check-circle",
        disabled: "mdi-minus-circle-outline",
        unknown: "mdi-help-circle-outline"
    };
    const $state = $(selector);
    $state
        .removeClass("passwordless-account-state-enabled passwordless-account-state-disabled passwordless-account-state-unknown")
        .addClass(`passwordless-account-state-${state}`)
        .empty()
        .append($("<i>", {class: `mdi ${icons[state]}`, "aria-hidden": "true"}))
        .append($("<span>").text(labels[state]));
}

function showPasswordlessAccountMessage(type, message) {
    const icons = {
        info: "mdi-information-outline",
        warning: "mdi-account-question-outline",
        danger: "mdi-alert-circle-outline"
    };
    const $message = $("#passwordlessAccountLookupMessage");
    $message
        .removeClass("banner-info banner-warning banner-danger")
        .addClass(`banner-${type}`);
    $message.find(".mdi").attr("class", `mdi ${icons[type]}`);
    $message.find(".passwordless-account-message-text").text(message);
    showElements($message);
}

function showPasswordlessAccountProgress(username) {
    Swal.fire({
        title: "Passwordless Account Lookup",
        html: `
            <div class="passwordless-account-swal-progress">
                <div class="passwordless-account-swal-progress-message"></div>
                <div class="passwordless-account-swal-progress-track"
                     role="progressbar" aria-label="Looking up passwordless account"
                     aria-valuetext="Lookup in progress">
                    <span></span>
                </div>
            </div>`,
        allowOutsideClick: false,
        allowEscapeKey: false,
        showConfirmButton: false,
        didOpen: () => {
            const container = Swal.getHtmlContainer();
            container.querySelector(".passwordless-account-swal-progress-message").textContent =
                `Looking up the passwordless account for ${username}...`;
        }
    });
}

function renderPasswordlessAccount(account) {
    const username = passwordlessAccountDisplayValue(account.username, "Unknown username");
    const name = passwordlessAccountDisplayValue(account.name, username);
    const email = passwordlessAccountDisplayValue(account.email, "");
    const phone = passwordlessAccountDisplayValue(account.phoneNumber, "");
    const source = passwordlessAccountDisplayValue(account.source, "");

    $("#passwordlessAccountName").text(name);
    $("#passwordlessAccountUsername").text(username);

    [
        ["#passwordlessAccountEmail", email],
        ["#passwordlessAccountPhone", phone],
        ["#passwordlessAccountSource", source]
    ].forEach(([selector, value]) => {
        $(selector)
            .text(value || "Not provided")
            .toggleClass("passwordless-account-empty-value", !value);
    });

    const hasContactInformation = email.length > 0 || phone.length > 0;
    const $contactStatus = $("#passwordlessAccountContactStatus");
    $contactStatus
        .toggleClass("passwordless-account-contact-missing", !hasContactInformation)
        .empty()
        .append($("<i>", {
            class: `mdi ${hasContactInformation ? "mdi-check-circle-outline" : "mdi-alert-circle-outline"}`,
            "aria-hidden": "true"
        }))
        .append($("<span>").text(hasContactInformation ? "Contact channel available" : "No contact channel"));

    updatePasswordlessAccountState(
        "#passwordlessAccountMfaEligibility",
        account.multifactorAuthenticationEligible,
        {enabled: "Eligible", disabled: "Not eligible", unknown: "Unspecified"}
    );
    updatePasswordlessAccountState(
        "#passwordlessAccountDelegatedEligibility",
        account.delegatedAuthenticationEligible,
        {enabled: "Eligible", disabled: "Not eligible", unknown: "Unspecified"}
    );
    updatePasswordlessAccountState(
        "#passwordlessAccountRequestPassword",
        account.requestPassword,
        {enabled: "Requested", disabled: "Not requested", unknown: "Unspecified"}
    );
    updatePasswordlessAccountState(
        "#passwordlessAccountSelectionMenu",
        account.allowSelectionMenu,
        {enabled: "Enabled", disabled: "Disabled", unknown: "Unspecified"}
    );

    const $clients = $("#passwordlessAccountDelegatedClients").empty();
    const delegatedClients = Array.isArray(account.allowedDelegatedClients)
        ? account.allowedDelegatedClients
        : account.allowedDelegatedClients
            ? [account.allowedDelegatedClients]
            : [];
    if (delegatedClients.length > 0) {
        delegatedClients.forEach(client => {
            const chip = $("<span>", {class: "passwordless-account-chip"});
            chip.append($("<i>", {class: "mdi mdi-shield-account-outline", "aria-hidden": "true"}));
            chip.append($("<span>").text(passwordlessAccountDisplayValue(client)));
            $clients.append(chip);
        });
    } else {
        $clients.append($("<span>", {class: "passwordless-account-empty-value"})
            .text("No delegated clients are explicitly configured."));
    }

    const attributeEntries = account.attributes && typeof account.attributes === "object" && !Array.isArray(account.attributes)
        ? Object.entries(account.attributes)
        : [];
    passwordlessAccountAttributesTable.clear();
    for (const [attributeName, values] of attributeEntries) {
        passwordlessAccountAttributesTable.row.add([
            attributeName,
            passwordlessAccountDisplayValue(values)
        ]);
    }
    passwordlessAccountAttributesTable.draw();

    showElements($("#passwordlessAccountResult"));
    passwordlessAccountAttributesTable.columns.adjust();
}

/**
 * The Authentication page: the authentication handlers, the authentication policies, the external identity providers,
 * password management, impersonation, passwordless accounts, interrupts and verifiable credentials.
 */
async function initializeAuthenticationOperations() {
    PalantirAuthenticationHandlers.initialize();
    PalantirAuthenticationPolicies.read();
    PalantirExternalIdentityProviders.toolbar();
    await loadExternalIdentityProvidersTable();
    if (CasActuatorEndpoints.passwordManagement()) {
        PalantirPasswordManagement.initialize();
    }
    if (CasActuatorEndpoints.impersonation()) {
        PalantirSurrogateLookup.initialize();
    }
    if (CasActuatorEndpoints.passwordless()) {
        PalantirPasswordlessLookup.initialize();
    } else {
        hideElements($("#passwordless").parent());
        hideElements($("#passwordlessauthn-tab"));
    }
    initializeInterruptInquiry();
    PalantirCredentialStatus.initialize();
    PalantirDeferredIssuance.initialize();
}

/**
 * Whether new authentication handlers and external identity providers can be added: CAS must have a property source it
 * can change and the endpoint that changes it.
 *
 * @returns {boolean} true when they can be added
 */
function palantirAuthenticationConfigurable() {
    return Boolean(PalantirDashboardConfiguration.mutablePropertySourcesAvailable() && CasActuatorEndpoints.casConfig());
}

/**
 * The authentication handlers: a table with a card per handler, a New button where handlers can be added, and a row
 * menu that copies a handler's name or type.
 */
class PalantirAuthenticationHandlers {
    static initialize() {
        const toolbar = document.createElement("div");
        if (palantirAuthenticationConfigurable()) {
            toolbar.innerHTML = palantirHtml`
                <button type="button" data-palantir-write="casConfig" id="newAuthenticationHandlerButton"
                        title="Add a new authentication handler"
                        class="mdc-button mdc-button--raised">
                    <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-plus-thick" aria-hidden="true"></i>New</span>
                </button>`;
            $(toolbar).find("button").on("click", () => openNewAuthenticationHandlerDialog());
        }
        const table = palantirDataTable($("#authenticationHandlersTable"), {
            layout: {
                topStart: toolbar
            },
            order: [],
            drawCallback: function () {
                renderAuthenticationHandlerCards(this.api());
            }
        });
        const row = $("#authenticationHandlersTable").closest(".dt-layout-row");
        if (row.length > 0) {
            $("#authenticationHandlersCards").insertAfter(row);
        }
        initializeDataTableContextMenu({
            table,
            selector: "#authenticationHandlersTable tbody tr",
            cards: "authenticationHandlersCards",
            items: {
                name: {name: "Copy Handler Name", icon: contextMenuIcon("mdi-content-copy")},
                type: {name: "Copy Handler Type", icon: contextMenuIcon("mdi-code-braces")}
            },
            callback: (key, context) => copyToClipboard(String(key === "type" ? context.rowData.handler.type : context.rowData.handler.name))
        });
        reloadAuthenticationHandlersTable();
    }
}

/**
 * The authentication policies, in order, each as a card; a policy with properties shows them in a dialog.
 */
class PalantirAuthenticationPolicies {
    /**
     * Read the policies and show them, or say that there are none or that they could not be read.
     */
    static read() {
        if (!CasActuatorEndpoints.authenticationPolicies()) {
            return;
        }
        $.get(CasActuatorEndpoints.authenticationPolicies(), response => {
            const policies = Array.isArray(response)
                ? [...response].sort((first, second) =>
                    (first?.order ?? Number.MAX_SAFE_INTEGER) - (second?.order ?? Number.MAX_SAFE_INTEGER)
                    || String(first?.name ?? "").localeCompare(String(second?.name ?? "")))
                : [];
            const cards = $("#authenticationPoliciesCards").empty();
            $("#authenticationPoliciesCount").text(policies.length);
            $("#authenticationPoliciesSummary").removeClass("d-none");
            if (policies.length === 0) {
                PalantirAuthenticationPolicies.status("mdi-shield-off-outline", "No authentication policies are available.");
                return;
            }
            PalantirAuthenticationPolicies.status("", "");
            policies.forEach(policy => cards.append(PalantirAuthenticationPolicies.card(policy)));
            cas.init("#authenticationPoliciesCards");
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            $("#authenticationPoliciesCards").empty();
            $("#authenticationPoliciesSummary").addClass("d-none");
            PalantirAuthenticationPolicies.status("mdi-alert-circle", "Unable to load authentication policies.");
            displayBanner(xhr);
        });
    }

    static properties(policy) {
        const properties = policy?.properties;
        return properties && typeof properties === "object" && !Array.isArray(properties) && Object.keys(properties).length > 0
            ? properties
            : null;
    }

    static propertyValue(value) {
        if (value === null) {
            return "null";
        }
        if (value === undefined) {
            return "Not available";
        }
        if (typeof value === "object") {
            try {
                return JSON.stringify(value, null, 2);
            } catch (e) {
                return String(value);
            }
        }
        return String(value);
    }

    static status(icon, message) {
        const status = $("#authenticationPoliciesStatus").empty();
        if (!message) {
            status.addClass("d-none");
            return;
        }
        status.append($("<i>", {class: `mdi ${icon}`, "aria-hidden": "true"}));
        status.append(document.createTextNode(message));
        status.removeClass("d-none");
    }

    /**
     * One policy as a card: its name, its order, how many properties it has, and a button to view them.
     *
     * @param policy the policy as the endpoint answers it
     * @returns {jQuery} the card
     */
    static card(policy) {
        const policyName = String(policy?.name ?? "Unnamed policy");
        const policyOrder = policy?.order ?? "N/A";
        const cardData = {policyName, order: policyOrder, properties: policy?.properties};
        const properties = PalantirAuthenticationPolicies.properties(cardData);
        const propertyCount = properties ? Object.keys(properties).length : 0;
        const card = $("<article>", {
            class: "mdc-card ticket-item-card ticket-item-card-catalog authentication-policy-card",
            "aria-label": `Authentication policy: ${policyName}`
        });
        const identity = $("<div>", {class: "ticket-item-identity"})
            .append($("<i>", {class: "mdi mdi-shield-account", "aria-hidden": "true"}))
            .append($("<div>", {class: "ticket-item-title-group"})
                .append($("<code>", {class: "ticket-item-title"}).text(policyName))
                .append($("<p>", {class: "ticket-item-subtitle"}).text("Authentication Policy")));
        card.append($("<div>", {class: "ticket-item-card-header"})
            .append(identity)
            .append($("<span>", {class: "ticket-item-badge ticket-item-badge-catalog"})
                .append($("<i>", {class: "mdi mdi-numeric", "aria-hidden": "true"}))
                .append(document.createTextNode(`Order ${policyOrder}`))));
        card.append($("<section>", {class: "ticket-card-fields"})
            .append($("<div>", {class: "ticket-card-fields-title"})
                .append($("<i>", {class: "mdi mdi-information-outline", "aria-hidden": "true"}))
                .append(document.createTextNode(`${propertyCount} ${propertyCount === 1 ? "property" : "properties"}`)))
            .append($("<p>", {class: "ticket-card-no-fields"})
                .text(properties ? "Policy configuration details are available." : "No policy details are available.")));
        if (properties) {
            const button = $("<button>", {
                type: "button",
                class: "mdc-button mdc-button--raised authentication-policy-details-button",
                title: `View details for ${policyName}`
            }).append($("<span>", {class: "mdc-button__label"})
                .append($("<i>", {class: "mdc-tab__icon mdi mdi-eye", "aria-hidden": "true"}))
                .append(document.createTextNode("View Details")))
                .on("click", () => PalantirAuthenticationPolicies.showDetails(cardData));
            card.append($("<div>", {class: "authentication-policy-card-actions"}).append(button));
        }
        return card;
    }

    /**
     * Show the properties of a policy in a dialog, as a table.
     *
     * @param policy the policy, with its name and properties
     */
    static showDetails(policy) {
        const properties = PalantirAuthenticationPolicies.properties(policy);
        if (!properties) {
            return;
        }
        const dialog = $("<div>", {class: "authentication-policy-details-dialog"});
        const detailsTable = $(palantirHtml`<table class="mdc-data-table__table table table-striped noborder authentication-policy-details-table">
                <thead>
                    <tr class="mdc-data-table__header-row">
                        <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Property</th>
                        <th class="mdc-data-table__header-cell" role="columnheader" scope="col">Value</th>
                    </tr>
                </thead>
                <tbody class="mdc-data-table__content"></tbody>
            </table>`);
        const body = detailsTable.find("tbody");
        for (const [name, value] of Object.entries(properties)) {
            body.append($("<tr>", {class: "mdc-data-table__row"})
                .append($("<td>", {class: "mdc-data-table__cell authentication-policy-property-name"}).append($("<code>").text(name)))
                .append($("<td>", {class: "mdc-data-table__cell authentication-policy-property-value"})
                    .append($("<code>").text(PalantirAuthenticationPolicies.propertyValue(value)))));
        }
        dialog.append(detailsTable);
        $("body").append(dialog);
        let detailsDataTable;
        dialog.dialog({
            title: `Authentication Policy: ${policy.policyName}`,
            modal: true,
            width: Math.min($(window).width() - 40, 760),
            maxHeight: Math.min($(window).height() - 80, 720),
            position: {my: "center top", at: "center top+60", of: window},
            buttons: {
                Close: function () {
                    $(this).dialog("close");
                }
            },
            open: () => {
                dialog.closest(".ui-dialog").addClass("authentication-policy-details-dialog-shell");
                detailsDataTable = palantirDataTable(detailsTable, {
                    paging: false,
                    searching: false,
                    ordering: true,
                    info: false,
                    columns: [
                        {width: "35%"},
                        {width: "65%"}
                    ]
                });
                cas.init(".authentication-policy-details-dialog-shell .ui-dialog-buttonpane");
            },
            close: () => {
                detailsDataTable?.destroy();
                dialog.dialog("destroy").remove();
            }
        });
    }
}

/**
 * The toolbar of the external identity providers: Reload, and New where providers can be added.
 */
class PalantirExternalIdentityProviders {
    static toolbar() {
        const toolbar = $("#delegatedClientsToolbar").html(palantirHtml`
            <button type="button" id="loadExternalIdentityProvidersTableButton"
                    title="Reload external identity providers from sources"
                    class="mdc-button mdc-button--raised mr-2">
                <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-refresh" aria-hidden="true"></i>Reload</span>
            </button>
            ${palantirAuthenticationConfigurable() && palantirHtml`
            <button type="button" data-palantir-write="casConfig" id="newExternalIdentityProvider"
                    title="Create a new external identity provider"
                    class="mdc-button mdc-button--raised">
                <span class="mdc-button__label"><i class="mdc-tab__icon mdi mdi-plus-thick" aria-hidden="true"></i>New</span>
            </button>`}`);
        toolbar.find("#loadExternalIdentityProvidersTableButton").on("click", () => loadExternalIdentityProvidersTable());
        toolbar.find("#newExternalIdentityProvider").on("click", () => newExternalIdentityProvider());
        cas.init("#delegatedClientsToolbar");
    }
}

/**
 * Password management: send a user password reset instructions, or read a user's password history.
 */
class PalantirPasswordManagement {
    static historyTable = null;

    static historyShown = null;

    static initialize() {
        showElements($("#passwordmanagement").parent());
        $("#pmInitiateButton").on("click", () => PalantirPasswordManagement.sendReset());
        PalantirPasswordManagement.historyTable = palantirDataTable($("#pmPasswordHistoryTable"), {
            order: [[0, "asc"]]
        });
        $("#pmFetchHistoryButton").on("click", () => PalantirPasswordManagement.readHistory());
    }

    static sendReset() {
        if (!document.getElementById("fmPasswordReset").reportValidity()) {
            return;
        }
        const username = $("#pmUsername").val().trim();
        const service = $("#pmService").val().trim();
        $.ajax({
            url: `${CasActuatorEndpoints.passwordManagement()}/reset/requests/${encodeURIComponent(username)}`,
            method: "POST",
            data: {service},
            statusCode: {
                200: () => PalantirDialogs.done("Password Reset Sent", `Password reset instructions have been sent for ${username}.`)
            },
            error: xhr => {
                if (xhr?.statusText !== PALANTIR_READ_ONLY) {
                    PalantirDialogs.error("Password Reset Could Not Be Sent",
                        `Failed to send password reset for ${username}. ${xhr.responseText || "An unknown error occurred."}`);
                }
            }
        });
    }

    /**
     * Read the password history of the username in the form and show it.
     */
    static async readHistory() {
        if (!document.getElementById("fmPasswordHistory").reportValidity()) {
            return;
        }
        const username = $("#pmHistoryUsername").val().trim();
        const {answered, value: records} = await PalantirBusy.during({
            region: "#passwordmanagement-tab",
            after: "#fmPasswordHistory",
            button: "#pmFetchHistoryButton",
            label: `Reading the password history of ${username}`,
            failure: `The password history of ${username} could not be read`,
            showing: () => PalantirPasswordManagement.historyShown === null ? null : `the password history of ${PalantirPasswordManagement.historyShown}`,
            request: () => $.get(`${CasActuatorEndpoints.passwordManagement()}/history/${encodeURIComponent(username)}`)
        });
        if (!answered) {
            return;
        }
        const table = PalantirPasswordManagement.historyTable;
        PalantirPasswordManagement.historyShown = username;
        table.clear();
        table.rows.add((Array.isArray(records) ? records : []).map(record => [
            palantirCode(record.id),
            escapePalantirMarkup(record.username),
            palantirCode(record.password),
            escapePalantirMarkup(record.recordDate)
        ]));
        table.draw();
    }
}

/**
 * Impersonation: the accounts a user may sign in as, and the attributes of one of them.
 */
class PalantirSurrogateLookup {
    static initialize() {
        showElements($("#surrogacy").parent());
        $("#surrogateAccountsCards").off("click").on("click", "[data-surrogate-attributes]", event => {
            resolveSurrogateAccountAttributes(String($(event.currentTarget).attr("data-surrogate-attributes")));
        });
        $("#fetchSurrogateAccountsButton").on("click", () => PalantirSurrogateLookup.read());
    }

    static read() {
        if (!document.getElementById("fmSurrogateAccounts").reportValidity()) {
            return;
        }
        const username = $("#surrogateUsername").val().trim();
        $.ajax({
            url: `${CasActuatorEndpoints.impersonation()}/${encodeURIComponent(username)}`,
            method: "GET",
            contentType: "application/json",
            success: accounts => renderSurrogateAccounts(username, Array.isArray(accounts) ? accounts : []),
            error: xhr => {
                console.error("Error fetching surrogate accounts:", xhr.responseText);
                hideElements($("#surrogateAccountsContainer"));
                displayBanner(xhr);
            }
        });
    }
}

/**
 * Passwordless accounts: look an account up by username and show it with its resolved attributes.
 */
class PalantirPasswordlessLookup {
    static LOOKING = palantirHtml`<i class="mdc-tab__icon mdi mdi-loading mdi-spin" aria-hidden="true"></i>Looking Up...`;

    static LOOK_UP = palantirHtml`<i class="mdc-tab__icon mdi mdi-magnify" aria-hidden="true"></i>Look Up Account`;

    static initialize() {
        showElements($("#passwordless").parent());
        passwordlessAccountAttributesTable = palantirDataTable($("#passwordlessAccountAttributesTable"), {
            pageLength: 5,
            lengthMenu: [5, 10, 25, 50],
            order: [[0, "asc"]],
            language: {
                emptyTable: "The account store did not return resolved attributes."
            },
            columnDefs: [
                {
                    targets: 0,
                    width: "30%"
                },
                {
                    targets: [0, 1],
                    render: palantirTextColumn
                }
            ]
        });
        $("#fmPasswordlessAccount").off("submit.passwordless").on("submit.passwordless", event => {
            event.preventDefault();
            PalantirPasswordlessLookup.read();
        });
    }

    /**
     * Look up the account of the username in the form, with the button busy until CAS answers.
     */
    static read() {
        if (!document.getElementById("fmPasswordlessAccount").reportValidity()) {
            return;
        }
        const username = $("#passwordlessUsername").val().trim();
        const button = $("#fetchPasswordlessAccountButton");
        const label = button.find(".mdc-button__label");
        button.prop("disabled", true);
        label.html(PalantirPasswordlessLookup.LOOKING);
        hideElements($("#passwordlessAccountResult"));
        hideElements($("#passwordlessAccountLookupMessage"));
        showPasswordlessAccountProgress(username);
        const missing = `No passwordless account was found for ${username}.`;
        $.ajax({
            url: CasActuatorEndpoints.passwordless(),
            method: "GET",
            data: {username},
            dataType: "json",
            success: account => {
                if (account) {
                    hideElements($("#passwordlessAccountLookupMessage"));
                    renderPasswordlessAccount(account);
                } else {
                    showPasswordlessAccountMessage("warning", missing);
                }
            },
            error: xhr => {
                if (xhr.status === 404) {
                    showPasswordlessAccountMessage("warning", missing);
                } else {
                    console.error("Error fetching passwordless account:", xhr.responseText);
                    showPasswordlessAccountMessage("danger", `Unable to retrieve the passwordless account for ${username}.`);
                }
            },
            complete: () => {
                Swal.close();
                button.prop("disabled", false);
                label.html(PalantirPasswordlessLookup.LOOK_UP);
            }
        });
    }
}
