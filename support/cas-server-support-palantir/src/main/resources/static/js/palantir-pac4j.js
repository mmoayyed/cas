function removeIdentityProvider(idp, type) {
    if (PalantirDashboardConfiguration.mutablePropertySourcesAvailable() && CasActuatorEndpoints.casConfig()) {
        PalantirDialogs.confirm({
            title: `Are You Sure You Want to Delete ${idp}?`,
            text: `
                Removing this identity provider is only possible if it's owned and managed by a dynamic configuration source.
                Once removed, you may not be able to revert this.
            `
        })
            .then((result) => {
                if (result.isConfirmed) {
                    $.ajax({
                        url: `${CasActuatorEndpoints.casConfig()}/retrieve`,
                        method: "POST",
                        contentType: "application/json",
                        data: JSON.stringify(
                            {
                                name: `cas.authn.pac4j.${type}\\[\\d+\\].*`,
                                value: idp
                            }
                        )
                    })
                        .done(function (data, textStatus, jqXHR) {
                            const providers = [...new Map((Array.isArray(data) ? data : []).map(entry => {
                                const prefix = String(entry.name ?? "").match(/^(.*?\[\d+\])/)?.[1] ?? "";
                                return [`${prefix}|${entry.propertySource}`, {prefix, propertySource: entry.propertySource}];
                            }).filter(([, provider]) => provider.prefix !== "")).values()];
                            if (providers.length === 0) {
                                PalantirDialogs.error("Identity Provider Not Found", `No configuration entries could be found for the identity provider ${idp}. `
                                    + "Is it managed through a dynamic configuration source?");
                                return;
                            }
                            if (providers.length > 1) {
                                PalantirDialogs.error("Identity Provider Defined More Than Once", `The identity provider ${idp} is defined by `
                                    + `${providers.length} configuration groups (${providers.map(provider => provider.prefix).join(", ")}); remove it from the configuration instead.`);
                                return;
                            }
                            if (providers.length === 1) {
                                const group = `${providers[0].prefix.replace("[", "\\[").replace("]", "\\]")}.*`;
                                $.ajax({
                                    url: `${CasActuatorEndpoints.casConfig()}/retrieve`,
                                    method: "POST",
                                    contentType: "application/json",
                                    data: JSON.stringify(
                                        {
                                            name: group,
                                            propertySource: providers[0].propertySource
                                        }
                                    )
                                })
                                    .done(function (data, textStatus, jqXHR) {
                                        const payloadFor = (entry) => JSON.stringify({
                                            name: entry.name,
                                            propertySource: entry.propertySource
                                        });

                                        const requests = data.map(entry =>
                                            Promise.resolve(
                                                $.ajax({
                                                    url: CasActuatorEndpoints.casConfig(),
                                                    method: "DELETE",
                                                    contentType: "application/json",
                                                    data: payloadFor(entry)
                                                })
                                            )
                                        );
                                        Promise.all(requests)
                                            .then(() => {
                                                $.get(CasActuatorEndpoints.env(), res => {
                                                    reloadPalantirConfigurationTable(res);
                                                    refreshCasServerConfiguration(`The identity provider ${idp} has been removed.`);
                                                })
                                                    .fail((xhr) => {
                                                        displayBanner(xhr);
                                                    });
                                            })
                                            .catch(jqXHR => {
                                                displayBanner(jqXHR);
                                                PalantirDialogs.error("Identity Provider Not Fully Removed", "At least one delete request failed.");
                                            });
                                    })
                                    .fail(function (jqXHR, textStatus, errorThrown) {
                                        console.error("Error:", textStatus, errorThrown);
                                        displayBanner(jqXHR);
                                    });

                            }
                        })
                        .fail(function (jqXHR, textStatus, errorThrown) {
                            console.error("Error:", textStatus, errorThrown);
                            displayBanner(jqXHR);
                        });
                }
            });
    }
}

function configureSaml2ClientMetadataButtons() {
    async function showSamlMetadata(payload) {
        const saml2Editor = initializeAceEditor("delegatedClientsSaml2Editor", "xml", {useWorker: false});
        saml2Editor.setReadOnly(true);

        function simplePrettyXml(xml) {
            let pad = 0;
            return xml
                .replace(/(>)(<)(\/*)/g, "$1\n$2$3")
                .split("\n")
                .map(line => {
                    let indent = 0;
                    if (line.match(/^<\/\w/)) {
                        pad--;
                    } else if (line.match(/^<\w([^>]*[^/])?>$/)) {
                        indent = 1;
                    }
                    const result = "  ".repeat(pad) + line;
                    pad += indent;
                    return result;
                })
                .join("\n");
        }

        saml2Editor.setValue(simplePrettyXml(new XMLSerializer().serializeToString(payload)));
        saml2Editor.gotoLine(1);

        const beautify = ace.require("ace/ext/beautify");
        beautify.beautify(saml2Editor.session);

    const dialog = window.mdc.dialog.MDCDialog.attachTo(document.getElementById("delegatedClientsSaml2Dialog"));
    dialog["open"]();
    }

    async function showSaml2ClientSpMetadata(clientName) {
        const url = `${PalantirDashboardConfiguration.casServerPrefix()}/sp/${encodeURIComponent(clientName)}/metadata`;
        const {answered, value: payload} = await PalantirBusy.during({
            region: "#delegatedClientsCards",
            label: `Reading the service provider metadata of ${clientName}`,
            failure: `The service provider metadata of ${clientName} could not be read`,
            request: () => $.get(url)
        });
        if (answered) {
            await showSamlMetadata(payload);
        }
    }

    async function showSaml2ClientIdpMetadata(clientName) {
        const url = `${PalantirDashboardConfiguration.casServerPrefix()}/sp/${encodeURIComponent(clientName)}/idp/metadata`;
        const {answered, value: payload} = await PalantirBusy.during({
            region: "#delegatedClientsCards",
            label: `Reading the identity provider metadata of ${clientName}`,
            failure: `The identity provider metadata of ${clientName} could not be read`,
            request: () => $.get(url)
        });
        if (answered) {
            await showSamlMetadata(payload);
            await updateNavigationSidebar();
        }
    }

    initializeContextMenu({
        selector: "#delegatedClientsCards .external-identity-provider-card",
        build: $trigger => ({
            clientName: $trigger.data("client-name"),
            type: $trigger.data("type")
        }),
        items: {
            remove: {
                name: "Remove Identity Provider",
                icon: contextMenuIcon("mdi-delete"),
                write: "casConfig",
                visible: context => PalantirDashboardConfiguration.mutablePropertySourcesAvailable()
                    && CasActuatorEndpoints.casConfig()
                    && context.clientName
                    && context.type
            },
            spMetadata: {
                name: "Service Provider Metadata",
                icon: contextMenuIcon("mdi-text-box"),
                visible: context => context.type === "saml2"
            },
            idpMetadata: {
                name: "Identity Provider Metadata",
                icon: contextMenuIcon("mdi-file-xml-box"),
                visible: context => context.type === "saml2"
            }
        },
        callback: (key, options) => {
            const {clientName, type} = options.context;
            if (key === "remove") {
                removeIdentityProvider(clientName, type);
            } else if (key === "spMetadata") {
                showSaml2ClientSpMetadata(clientName);
            } else if (key === "idpMetadata") {
                showSaml2ClientIdpMetadata(clientName);
            }
        }
    });
}

function externalIdentityProviderValue(value) {
    if (typeof value === "object") {
        try {
            return JSON.stringify(value);
        } catch (e) {
            return String(value);
        }
    }
    return String(value);
}

function setExternalIdentityProviderStatus(icon, message) {
    const status = $("#delegatedClientsStatus").empty();
    if (!message) {
        status.addClass("d-none");
        return;
    }
    status.append($("<i>", {class: `mdi ${icon}`, "aria-hidden": "true"}));
    status.append(document.createTextNode(message));
    status.removeClass("d-none");
}

function createExternalIdentityProviderCard(name, identityProvider) {
    const type = String(identityProvider?.type ?? "Unknown");
    const flattened = flattenJSON(identityProvider ?? {});
    const properties = Object.entries(flattened)
        .filter(([field, value]) => field !== "type"
            && value !== null
            && value !== undefined
            && (typeof value !== "string" || value.trim().length > 0));
    const card = $("<article>", {
        class: "mdc-card ticket-item-card ticket-item-card-catalog external-identity-provider-card",
        "aria-label": `${type} external identity provider: ${name}`,
        "data-client-name": name,
        "data-type": identityProvider?.type ?? ""
    });
    const header = $("<div>", {class: "ticket-item-card-header"});
    const identity = $("<div>", {class: "ticket-item-identity"});
    identity.append($("<i>", {class: "mdi mdi-account-key", "aria-hidden": "true"}));
    const titleGroup = $("<div>", {class: "ticket-item-title-group"});
    titleGroup.append($("<code>", {class: "ticket-item-title"}).text(name));
    titleGroup.append($("<p>", {class: "ticket-item-subtitle"}).text("External Identity Provider"));
    identity.append(titleGroup);
    header.append(identity);
    header.append($("<span>", {class: "ticket-item-badge ticket-item-badge-catalog"})
        .append($("<i>", {class: "mdi mdi-shield-key", "aria-hidden": "true"}))
        .append(document.createTextNode(type)));
    card.append(header);

    const fields = $("<section>", {class: "ticket-card-fields"});
    fields.append($("<div>", {class: "ticket-card-fields-title"})
        .append($("<i>", {class: "mdi mdi-tag-multiple", "aria-hidden": "true"}))
        .append(document.createTextNode(`${properties.length} ${properties.length === 1 ? "field" : "fields"}`)));
    if (properties.length === 0) {
        fields.append($("<p>", {class: "ticket-card-no-fields"}).text("No Additional Fields"));
    } else {
        const fieldList = $("<dl>", {class: "ticket-card-field-list"});
        for (const [fieldName, value] of properties) {
            const field = $("<div>", {class: "ticket-card-field"});
            field.append($("<dt>").text(toKebabCase(fieldName)));
            field.append($("<dd>").append($("<code>").text(externalIdentityProviderValue(value))));
            fieldList.append(field);
        }
        fields.append(fieldList);
    }
    card.append(fields);
    return card;
}

async function loadExternalIdentityProvidersTable() {
    const delegatedClientsCards = $("#delegatedClientsCards").empty();
    $("#delegatedClientsSummary").addClass("d-none");
    if (CasActuatorEndpoints.delegatedClients()) {
        setExternalIdentityProviderStatus("mdi-loading mdi-spin", "Loading external identity providers...");
        $.get(CasActuatorEndpoints.delegatedClients(), response => {
            const identityProviders = response && typeof response === "object" && !Array.isArray(response)
                ? Object.entries(response).sort(([first], [second]) => first.localeCompare(second))
                : [];
            $("#delegatedClientsCount").text(identityProviders.length);
            $("#delegatedClientsSummary").removeClass("d-none");
            if (identityProviders.length === 0) {
                setExternalIdentityProviderStatus("mdi-account-off-outline",
                    "No external identity providers are available.");
            } else {
                setExternalIdentityProviderStatus("", "");
                for (const [name, identityProvider] of identityProviders) {
                    delegatedClientsCards.append(createExternalIdentityProviderCard(name, identityProvider));
                }
            }
            showElements("#delegatedClientsContainer");
            showElements($("#delegatedclients").parent());
            updateNavigationSidebar();
            configureSaml2ClientMetadataButtons();
        }).fail((xhr, status, error) => {
            console.error("Error fetching data:", error);
            delegatedClientsCards.empty();
            $("#delegatedClientsSummary").addClass("d-none");
            setExternalIdentityProviderStatus("mdi-alert-circle", "Unable to load external identity providers.");
            hideElements("#delegatedClientsContainer");
            hideElements($("#delegatedclients").parent());
            displayBanner(xhr);
        });
    } else {
        delegatedClientsCards.empty();
        $("#delegatedClientsSummary").addClass("d-none");
        hideElements("#delegatedClientsContainer");
        hideElements($("#delegatedclients").parent());
    }
}

function newExternalIdentityProvider() {
    if (PalantirDashboardConfiguration.mutablePropertySourcesAvailable() && CasActuatorEndpoints.casConfig()) {
        PalantirNewExternalIdentityProvider.open();
    }
}

/**
 * The New External Identity Provider dialog: pick a provider type, fill in its settings and save them as CAS
 * properties through the configuration endpoint, then reload the configuration.
 */
class PalantirNewExternalIdentityProvider {
    static DIALOG = "#newExternalIdentityProviderDialog";

    static PROPERTY_GROUPS = Object.freeze({
        CAS: "cas.authn.pac4j.cas[]",
        KEYCLOAK: "cas.authn.pac4j.oidc[].keycloak",
        OIDC: "cas.authn.pac4j.oidc[].generic",
        OAUTH2: "cas.authn.pac4j.oauth2[]",
        SAML2: "cas.authn.pac4j.saml[]"
    });

    /**
     * Build the dialog, add its fields and open it.
     */
    static open() {
        const dialogContainer = $("<div>", {
            id: "newExternalIdentityProviderDialog"
        });
        PalantirNewExternalIdentityProvider.fields(dialogContainer);
        dialogContainer.dialog({
            position: {
                my: "center top",
                at: "center top+100",
                of: window
            },
            autoOpen: false,
            modal: true,
            width: 600,
            height: "auto",
            title: "New External Identity Provider",
            buttons: {
                OK: async function () {
                    PalantirNewExternalIdentityProvider.save($(this));
                },
                Cancel: function () {
                    $(this).dialog("close");
                }
            },
            open: () => PalantirNewExternalIdentityProvider.opened(),
            close: function () {
                $(this).dialog("destroy");
            }
        });
        dialogContainer.dialog("open");
    }

    /**
     * The provider types this server can delegate to, from the delegated authentication features it includes.
     *
     * @returns {{value: string, text: string}[]} the type choices
     */
    static providers() {
        return [
            ["DelegatedAuthentication.cas", [["CAS", "CAS Server"]]],
            ["DelegatedAuthentication.oidc", [["OIDC", "OpenID Connect Provider"], ["OAUTH2", "OAuth2 Identity Provider"],
                ["KEYCLOAK", "Keycloak"]]],
            ["DelegatedAuthentication.saml", [["SAML2", "SAML2 Identity Provider"]]]
        ]
            .filter(([feature]) => CAS_FEATURES.includes(feature))
            .flatMap(([, providers]) => providers.map(([value, text]) => ({value, text})));
    }

    /**
     * Add the type select, the settings of each type, and the settings every type shares.
     *
     * @param dialogContainer the dialog element
     */
    static fields(dialogContainer) {
        const input = (labelTitle, name, title, cssClasses, paramName, required = true) => ({
            labelTitle,
            name: `externalIdentityProvider${name}`,
            required,
            title,
            cssClasses,
            paramName
        });
        const select = (labelTitle, id, options, cssClasses, paramName) => ({
            type: "select",
            labelTitle,
            id,
            options,
            cssClasses,
            paramName
        });
        const oauth = "OAUTH2 OIDC KEYCLOAK hide";
        createWizardFields(dialogContainer, [
            select("Identity Provider Type:", "externalIdPTypeSelect", PalantirNewExternalIdentityProvider.providers(),
                "always-show"),
            input("Login URL", "CasLoginUrl",
                "Define the CAS server's login URL for redirecting authentication requests.", "CAS hide", "login-url"),
            select("Protocol:", "externalIdentityProviderCasProtocol", [
                {value: "", text: "CAS 3.0", selected: true},
                {value: "CAS20", text: "CAS 2.0"},
                {value: "CAS10", text: "CAS 1.0"},
                {value: "SAML", text: "SAML"}
            ], "CAS hide", "protocol"),
            input("Client ID", "OAuthOidcClientId",
                "Define the Client ID provided by the OAuth2/OIDC identity provider.", oauth, "id"),
            input("Client Secret", "OAuthOidcClientSecret",
                "Define the Client secret provided by the OAuth2/OIDC identity provider.", oauth, "secret"),
            input("Authorize URL", "OAuthAuthorizeUrl",
                "Define the authorization URL of the OAuth2 identity provider.", "OAUTH2 hide", "auth-url"),
            input("Token URL", "OAuthTokenUrl",
                "Define the token URL of the OAuth2 identity provider.", "OAUTH2 hide", "token-url"),
            input("Profile URL", "OAuthProfileUrl",
                "Define the profile URL of the OAuth2 identity provider.", "OAUTH2 hide", "profile-url"),
            input("Discovery URL", "OidcDiscoveryUrl",
                "Define the discovery URL of the OIDC identity provider.", "OIDC KEYCLOAK hide", "discovery-uri"),
            input("Realm", "KeycloakRealm",
                "Keycloak realm used to construct metadata discovery URI.", "KEYCLOAK hide", "realm"),
            input("Base URI", "KeycloakBaseUri",
                "Keycloak base URL used to construct metadata discovery URI.", "KEYCLOAK hide", "base-uri"),
            input("Scope", "OAuthScope",
                "Define the scope of the OAuth2 identity provider.", oauth, "scope"),
            input("Keystore Password", "Saml2KeystorePassword",
                "Define the keystore password for the SAML2 identity provider.", "SAML2 hide", "keystore-password"),
            input("Private Key Password", "Saml2PrivateKeyPassword",
                "Define the private key password for the SAML2 identity provider.", "SAML2 hide", "private-key-password"),
            input("Keystore Path", "Saml2KeystorePath",
                "Define the keystore path for the SAML2 identity provider.", "SAML2 hide", "keystore-path"),
            input("Service Provider Entity ID", "Saml2SpEntityId",
                "Define the service provider entity ID for the SAML2 identity provider.", "SAML2 hide",
                "service-provider-entity-id"),
            input("Service Provider Metadata Location", "Saml2SpMetadataLocation",
                "Define the service provider metadata location for the SAML2 identity provider.", "SAML2 hide",
                "metadata.service-provider.file-system.location"),
            input("Identity Provider Metadata Location", "Saml2IdpMetadataLocation",
                "Define the identity provider metadata location for the SAML2 identity provider.", "SAML2 hide",
                "metadata.identity-provider-metadata-path"),
            input("Destination Binding", "Saml2DestinationBinding",
                "Define the destination binding for the SAML2 identity provider.", "SAML2 hide", "destination-binding"),
            input("Client Name", "ClientName",
                "Define a unique name for the external identity provider client.", "always-show", "client-name", false),
            input("Display Name", "DisplayName",
                "Define the display name for the external identity provider.", "always-show", "display-name", false),
            input("Principal ID Attribute", "PrincipalIdAttribute",
                "Define the attribute that contains the principal ID from the identity provider.", "always-show",
                "principal-id-attribute", false),
            select("Auto Redirect:", "externalIdentityProviderAutoRedirectType", [
                {value: "", text: "NONE", selected: true},
                {value: "CLIENT", text: "CLIENT"},
                {value: "SERVER", text: "SERVER"}
            ], "always-show", "auto-redirect-type")
        ]);
    }

    /**
     * Once the dialog is open, build its widgets, switch fields when the type changes, and show the first type.
     */
    static opened() {
        const dialog = PalantirNewExternalIdentityProvider.DIALOG;
        cas.init(dialog);
        $(`${dialog} .jqueryui-selectmenu`).selectmenu({
            width: "330px",
            change: function (event, ui) {
                if (this.id === "externalIdPTypeSelect") {
                    PalantirNewExternalIdentityProvider.showType(ui.item.value);
                }
            }
        });
        PalantirNewExternalIdentityProvider.showType($("#externalIdPTypeSelect").val());
    }

    /**
     * Show the fields of a provider type and the shared ones, hide the rest, clear every field and focus the first.
     *
     * @param type the provider type
     */
    static showType(type) {
        const dialog = PalantirNewExternalIdentityProvider.DIALOG;
        $(`${dialog} .${type}`).show();
        for (const suffix of ["SelectContainer", "FieldContainer", "ButtonPanel"]) {
            $(`${dialog} [id$='${suffix}']`)
                .not(`.${type}`)
                .not(".always-show")
                .hide();
        }
        $(`${dialog} [id$='FieldContainer'] input`).val("");
        $(`${dialog} input:visible`).first().focus();
    }

    /**
     * Report the first visible field that is not valid.
     *
     * @returns {boolean} true when every visible field is valid
     */
    static valid() {
        const invalid = $(`${PalantirNewExternalIdentityProvider.DIALOG} input:visible`).toArray()
            .find(input => !input.checkValidity());
        if (invalid) {
            invalid.reportValidity?.();
            invalid.focus();
        }
        return !invalid;
    }

    /**
     * The CAS properties of the chosen type: each filled visible field and each select of the type or shared by
     * every type, named after the type's property group.
     *
     * @param type the provider type
     * @returns {{name: string, value: string}[]} the properties
     */
    static payload(type) {
        const dialog = PalantirNewExternalIdentityProvider.DIALOG;
        const group = PalantirNewExternalIdentityProvider.PROPERTY_GROUPS[type] ?? "";
        return $(
            `
            ${dialog} input:visible,
            ${dialog} label.${type} > select[data-param-name],
            ${dialog} label.always-show > select[data-param-name]
            `
        ).toArray()
            .filter(input => {
                const value = $(input).val();
                return value !== null && value !== "";
            })
            .map(input => ({
                name: `${group}.${$(input).data("param-name")}`,
                value: $(input).val()
            }));
    }

    /**
     * Save the provider's properties when every visible field is valid, then close the dialog and reload the
     * configuration.
     *
     * @param dialog the dialog element
     */
    static save(dialog) {
        if (!PalantirNewExternalIdentityProvider.valid()) {
            return;
        }
        $.ajax({
            url: `${CasActuatorEndpoints.casConfig()}/update`,
            method: "POST",
            contentType: "application/json",
            data: JSON.stringify(PalantirNewExternalIdentityProvider.payload($("#externalIdPTypeSelect").val())),
            success: () => {
                dialog.dialog("close");
                $.get(CasActuatorEndpoints.env(), async res => {
                    reloadPalantirConfigurationTable(res);
                    refreshCasServerConfiguration("New External Identity Provider Created");
                })
                    .fail(xhr => displayBanner(xhr));
            },
            error: (xhr, status, error) => {
                console.error(`Error: ${status} / ${error} / ${xhr.responseText}`);
                displayBanner(xhr);
            }
        });
    }
}
