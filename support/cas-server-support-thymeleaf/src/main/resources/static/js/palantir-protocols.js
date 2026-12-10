let oidcDiscoveryDocument = null;

/**
 * Read the OpenID Connect discovery document, once.
 *
 * Several panels need the same document -- the issuer label, the OP configuration dialog and the
 * token request form -- and each of them used to fetch it separately.
 *
 * @returns {Promise<object>} the discovery document
 */
function fetchOidcDiscoveryDocument() {
    if (!oidcDiscoveryDocument) {
        oidcDiscoveryDocument = Promise.resolve(
            $.get(`${PalantirDashboardConfiguration.casServerPrefix()}/oidc/.well-known/openid-configuration`))
            .catch(error => {
                oidcDiscoveryDocument = null;
                throw error;
            });
    }
    return oidcDiscoveryDocument;
}

async function initializeCasProtocolOperations() {
    async function buildCasProtocolPayload(endpoint, format, button) {
        const form = document.getElementById("fmCasProtocol");
        if (!form.reportValidity()) {
            return false;
        }
        const username = $("#casProtocolUsername").val();
        const password = $("#casProtocolPassword").val();
        const service = $("#casProtocolService").val();

        const {answered, value: data} = await PalantirBusy.during({
            region: "#casprotocol-tab",
            after: "#fmCasProtocol",
            button: `button[name=${button}]`,
            busy: "Validating",
            label: `Signing ${username} in to ${service} and validating the ticket`,
            failure: `CAS could not sign ${username} in to ${service}`,
            request: () => $.post(`${CasActuatorEndpoints.casValidate()}/${endpoint}`, {username, password, service})
        });
        if (!answered) {
            hideElements("#casProtocolEditorContainer");
            hideElements("#casProtocolServiceEditorContainer");
            return false;
        }
        const casProtocolEditor = initializeAceEditor("casProtocolEditor", format);
        casProtocolEditor.setReadOnly(true);
        casProtocolEditor.setValue(data.response);
        casProtocolEditor.gotoLine(1);

        const casProtocolServiceEditor = initializeAceEditor("casProtocolServiceEditor", "json");
        casProtocolServiceEditor.setReadOnly(true);
        casProtocolServiceEditor.setValue(JSON.stringify(data.registeredService, null, 2));
        casProtocolServiceEditor.gotoLine(1);

        showElements("#casProtocolEditorContainer");
        showElements("#casProtocolServiceEditorContainer");

        updateNavigationSidebar();
        $("#casProtocolServiceNavigation").off().on("click", () => navigateToApplication(data.registeredService.id));
        return true;
    }

    $("button[name=casProtocolV1Button]").off().on("click", () => buildCasProtocolPayload("validate", "text", "casProtocolV1Button"));
    $("button[name=casProtocolV2Button]").off().on("click", () => buildCasProtocolPayload("serviceValidate", "xml", "casProtocolV2Button"));
    $("button[name=casProtocolV3Button]").off().on("click", () => buildCasProtocolPayload("p3/serviceValidate", "xml", "casProtocolV3Button"));
}

function protocolConfigurationPropertiesMutable() {
    return PalantirDashboardConfiguration.mutablePropertySourcesAvailable() && CasActuatorEndpoints.casConfig();
}

/**
 * Move to the configuration tab, waiting for it to initialize.
 *
 * The tab is built on first activation, so its search and override controls do not exist until
 * that finishes.
 *
 * @returns {Promise<void>} resolved once the configuration tab is ready
 */
async function switchToConfigurationDynamicSourcesTabFromProtocol() {
    PalantirPages.open(Tabs.CONFIGURATION);
    await initializeDashboardTab(Tabs.CONFIGURATION);
}

let pendingSamlMetadataManager = null;

/**
 * Open the SAML2 service provider metadata management section under Protocols, with the metadata manager whose
 * source, such as <code>mongodb://</code>, is given selected once the managers are known.
 *
 * @param sourceId the source of the metadata manager
 */
async function showSamlMetadataManager(sourceId) {
    pendingSamlMetadataManager = sourceId;
    PalantirPages.open(Tabs.PROTOCOLS);
    await initializeDashboardTab(Tabs.PROTOCOLS);
    const outer = $("#protocols-tabs");
    const protocol = outer.find("> ul > li").index($("#saml2protocol").closest("li"));
    if (outer.data("ui-tabs") && protocol >= 0) {
        outer.tabs("option", "active", protocol);
    }
    const inner = $("#saml2-inner-tabs");
    const section = inner.find("> ul > li").index($("#saml2metadatamgmt-li"));
    if (inner.data("ui-tabs") && section >= 0 && !$("#saml2metadatamgmt-li").hasClass("d-none")) {
        inner.tabs("option", "active", section);
    }
    $("#saml2metadatamgmt-tab")[0]?.scrollIntoView({block: "start", behavior: "smooth"});
    selectPendingSamlMetadataManager();
}

/**
 * How SAML2 metadata names what it describes, shared by the metadata upload here and the wizard's metadata import, so
 * an uploaded document is named without fetching the wizard.
 */
class PalantirSamlMetadataNames {
    static NAMESPACES = {
        md: "urn:oasis:names:tc:SAML:2.0:metadata",
        mdui: "urn:oasis:names:tc:SAML:metadata:ui",
        mdattr: "urn:oasis:names:tc:SAML:metadata:attribute",
        saml: "urn:oasis:names:tc:SAML:2.0:assertion",
        xml: "http://www.w3.org/XML/1998/namespace"
    };

    /**
     * Parse metadata XML.
     *
     * @param text the XML
     * @returns {Document} the document
     */
    static parse(text) {
        const document = new DOMParser().parseFromString(text, "application/xml");
        if (document.getElementsByTagName("parsererror").length > 0) {
            throw new Error("This is not well-formed XML.");
        }
        return document;
    }

    /**
     * The entities of a metadata document that are SAML2 service providers.
     *
     * @param document the metadata document
     * @returns {Element[]} their EntityDescriptor elements
     */
    static serviceProviders(document) {
        const ns = PalantirSamlMetadataNames.NAMESPACES;
        return Array.from(document.getElementsByTagNameNS(ns.md, "EntityDescriptor"))
            .filter(entity => entity.getElementsByTagNameNS(ns.md, "SPSSODescriptor").length > 0);
    }

    /**
     * The name a service provider gives itself in its metadata: its display name, else the display name or the name of
     * its organization, else a readable form of its entity id.
     *
     * @param entity the provider's EntityDescriptor
     * @returns {string} the name, or an empty string
     */
    static nameOf(entity) {
        const ns = PalantirSamlMetadataNames.NAMESPACES;
        const children = (parent, namespace, name) => Array.from(parent?.children ?? [])
            .filter(child => child.namespaceURI === namespace && child.localName === name);
        const provider = entity.getElementsByTagNameNS(ns.md, "SPSSODescriptor")[0];
        const uiInfo = provider?.getElementsByTagNameNS(ns.mdui, "UIInfo")[0];
        const displayNames = uiInfo ? Array.from(uiInfo.getElementsByTagNameNS(ns.mdui, "DisplayName")) : [];
        const organization = children(entity, ns.md, "Organization")[0];
        return PalantirSamlMetadataNames.localized(displayNames)
            || PalantirSamlMetadataNames.localized(children(organization, ns.md, "OrganizationDisplayName"))
            || PalantirSamlMetadataNames.localized(children(organization, ns.md, "OrganizationName"))
            || PalantirSamlMetadataNames.readableEntityId(entity.getAttribute("entityID"));
    }

    /**
     * The text of the element in the operator's language, else in English, else the first one.
     *
     * @param elements the elements, one per language
     * @returns {string} the text, or an empty string
     */
    static localized(elements) {
        const ns = PalantirSamlMetadataNames.NAMESPACES;
        const languages = [String(navigator.language ?? "en").toLowerCase().split("-")[0], "en"];
        const language = element => String(element.getAttributeNS(ns.xml, "lang") || element.getAttribute("xml:lang") || "").toLowerCase();
        const chosen = languages.map(code => elements.find(element => language(element).split("-")[0] === code)).find(Boolean)
            ?? elements[0];
        return String(chosen?.textContent ?? "").trim();
    }

    /**
     * A readable form of an entity id: the host of a URL, without www, or the last part of a URN.
     *
     * @param entityId the entity id
     * @returns {string} the readable form, or the entity id as it is
     */
    static readableEntityId(entityId) {
        const value = String(entityId ?? "").trim();
        if (/^urn:/i.test(value)) {
            return value.split(":").filter(Boolean).pop() ?? value;
        }
        try {
            return new URL(value).hostname.replace(/^www\./i, "") || value;
        } catch (error) {
            return value;
        }
    }

    /**
     * The name to keep uploaded metadata under: the name of its one service provider, else the name the aggregate
     * gives itself, else the name of its first service provider.
     *
     * @param text the metadata XML
     * @returns {string} the name, or an empty string when the metadata names no service provider
     */
    static documentName(text) {
        try {
            const document = PalantirSamlMetadataNames.parse(String(text ?? ""));
            const providers = PalantirSamlMetadataNames.serviceProviders(document);
            const root = document.documentElement;
            const aggregate = root?.localName === "EntitiesDescriptor" ? String(root.getAttribute("Name") ?? "").trim() : "";
            if (providers.length === 1) {
                return PalantirSamlMetadataNames.nameOf(providers[0]);
            }
            return aggregate || (providers.length > 0 ? PalantirSamlMetadataNames.nameOf(providers[0]) : "");
        } catch (error) {
            return "";
        }
    }
}

/**
 * Upload SAML2 service provider metadata to a metadata manager: a name, the metadata XML file and, optionally, its
 * signature, shown side by side once chosen. The same dialog serves the metadata management section under Protocols
 * and the application wizard; when there are several managers to choose from, it asks which one.
 */
class PalantirSamlMetadataUpload {
    static managers = null;

    /**
     * Whether metadata can be uploaded from this page: the metadata endpoint is exposed and can be written to, and its
     * upload dialog is on the page.
     *
     * @returns {boolean} true when uploading is possible
     */
    static available() {
        return Boolean(CasActuatorEndpoints.samlIdpRegisteredServiceMetadata())
            && $("#saml2MetadataUploadDialog").length > 0
            && CasActuatorEndpoints.writable("samlIdPRegisteredServiceMetadata");
    }

    /**
     * The metadata managers registered with CAS, read once.
     *
     * @returns {Promise<{name: string, sourceId: string}[]>} the managers, or none when they cannot be read
     */
    static async loadManagers() {
        if (PalantirSamlMetadataUpload.managers === null) {
            try {
                const managers = await $.get(`${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers`);
                PalantirSamlMetadataUpload.managers = Array.isArray(managers) ? managers : [];
            } catch (error) {
                console.debug("The SAML2 metadata managers could not be read", error);
                return [];
            }
        }
        return PalantirSamlMetadataUpload.managers;
    }

    /**
     * Open the upload dialog.
     *
     * @param managers the metadata managers to upload to; the first is chosen, and a choice is offered when there are several
     * @param name the name to start with; while it is empty or still the one suggested, choosing the metadata file
     *        suggests the name of the service provider it describes
     * @param onUploaded called with the manager and the uploaded document once the metadata is stored
     */
    static open({managers, name = "", onUploaded = () => {}}) {
        hideBanner();
        const dialog = $("#saml2MetadataUploadDialog");
        const metadataXmlEditor = initializeAceEditor("saml2MetadataUploadXmlEditor", "xml", {useWorker: false});
        metadataXmlEditor.setReadOnly(true);
        const signatureEditor = initializeAceEditor("saml2MetadataUploadSignatureEditor", "text");
        signatureEditor.setReadOnly(true);

        const managerSelect = $("#saml2MetadataUploadManager").empty();
        managers.forEach((manager, index) => managerSelect.append($("<option>", {value: index, text: manager.name})));
        $("#saml2MetadataUploadManagerRow").toggleClass("d-none", managers.length < 2);

        const adjustUploadEditorLayout = () => {
            const xmlVisible = !$("#saml2MetadataUploadXmlEditorContainer").hasClass("d-none");
            const sigVisible = !$("#saml2MetadataUploadSignatureEditorContainer").hasClass("d-none");
            if (xmlVisible && sigVisible) {
                $("#saml2MetadataUploadXmlEditorContainer").css("width", "50%");
                $("#saml2MetadataUploadSignatureEditorContainer").css("width", "50%");
            } else if (xmlVisible) {
                $("#saml2MetadataUploadXmlEditorContainer").css("width", "100%");
            } else if (sigVisible) {
                $("#saml2MetadataUploadSignatureEditorContainer").css("width", "100%");
            }
            metadataXmlEditor.resize();
            signatureEditor.resize();
        };
        const reading = {count: 0, latest: new Map(), closed: false};
        let suggested = "";
        const suggestName = content => {
            const field = $("#saml2MetadataUploadName");
            const typed = String(field.val() ?? "").trim();
            const found = PalantirSamlMetadataNames.documentName(content);
            if (found !== "" && (typed === "" || typed === suggested)) {
                suggested = found;
                field.val(found).trigger("input");
                field.closest(".mdc-text-field").find(".mdc-floating-label").addClass("mdc-floating-label--float-above");
            }
        };
        const current = (editor, read) => !reading.closed && reading.latest.get(editor) === read;
        const uploadButton = () => dialog.closest(".ui-dialog").find(".ui-dialog-buttonpane button").first();
        const readInto = (editor, container, onRead = () => {}) => function () {
            if (this.files.length === 0) {
                return;
            }
            const read = Symbol("read");
            reading.latest.set(editor, read);
            reading.count++;
            editor.setValue("");
            uploadButton().prop("disabled", true);
            this.files[0].text()
                .then(content => {
                    if (current(editor, read)) {
                        editor.setValue(content);
                        editor.gotoLine(1);
                        onRead(content);
                        showElements($(container));
                        adjustUploadEditorLayout();
                    }
                })
                .catch(error => {
                    if (current(editor, read)) {
                        PalantirDialogs.error("The File Could Not Be Read", String(error?.message ?? error));
                    }
                })
                .finally(() => {
                    reading.count--;
                    if (!reading.closed) {
                        uploadButton().prop("disabled", reading.count > 0);
                    }
                });
        };
        $("#saml2MetadataUploadXmlFileButton").off().on("click", () => $("#saml2MetadataUploadXmlFile").click());
        $("#saml2MetadataUploadXmlFile").off().on("change", readInto(metadataXmlEditor, "#saml2MetadataUploadXmlEditorContainer", suggestName));
        $("#saml2MetadataUploadSignatureFileButton").off().on("click", () => $("#saml2MetadataUploadSignatureFile").click());
        $("#saml2MetadataUploadSignatureFile").off().on("change", readInto(signatureEditor, "#saml2MetadataUploadSignatureEditorContainer"));

        dialog.dialog({
            autoOpen: false,
            modal: true,
            width: Math.min(1150, $(window).width() - 32),
            height: Math.min(880, $(window).height() - 32),
            position: {my: "center", at: "center", of: window},
            buttons: {
                Upload: function () {
                    if (reading.count > 0 || !$("#saml2MetadataUploadForm")[0].reportValidity()) {
                        return;
                    }
                    const xmlText = metadataXmlEditor.getValue().trim();
                    if (!xmlText) {
                        Swal.fire({
                            title: "Missing File",
                            text: "Please select a metadata XML file to upload.",
                            icon: "warning"
                        });
                        return;
                    }
                    const manager = managers[Number(managerSelect.val())] ?? managers[0];
                    const payload = {
                        name: $("#saml2MetadataUploadName").val(),
                        value: xmlText,
                        signature: signatureEditor.getValue().trim()
                    };
                    $.ajax({
                        url: `${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers/${encodeURIComponent(manager.name)}`,
                        type: "POST",
                        contentType: "application/json",
                        data: JSON.stringify(payload),
                        success: response => {
                            dialog.dialog("close");
                            PalantirDialogs.done("Metadata Uploaded", "The service provider metadata is uploaded.");
                            onUploaded(manager, response ?? payload);
                        },
                        error: (xhr, status, error) => {
                            console.error("Error uploading metadata:", error);
                            displayBanner(xhr);
                        }
                    });
                },
                Cancel: function () {
                    $(this).dialog("close");
                }
            },
            open: function () {
                $("#saml2MetadataUploadName").val(name);
                $("#saml2MetadataUploadXmlFile").val("");
                $("#saml2MetadataUploadSignatureFile").val("");
                metadataXmlEditor.setValue("");
                signatureEditor.setValue("");
                hideElements("#saml2MetadataUploadXmlEditorContainer");
                hideElements("#saml2MetadataUploadSignatureEditorContainer");
                $("#saml2MetadataUploadName").focus();
            },
            close: function () {
                reading.closed = true;
                $(this).dialog("destroy");
            }
        });
        dialog.dialog("open");
    }
}

/**
 * Select the metadata manager asked for by <code>showSamlMetadataManager</code> once its option exists.
 *
 * @returns {boolean} whether a manager was selected
 */
function selectPendingSamlMetadataManager() {
    const sourceId = pendingSamlMetadataManager;
    const select = $("#saml2MetadataManagersSelect");
    if (sourceId === null || select.find("option").length === 0) {
        return false;
    }
    pendingSamlMetadataManager = null;
    const option = select.find("option").filter((index, element) => String(element.value).toLowerCase() === String(sourceId).toLowerCase());
    if (option.length === 0) {
        notyf.error(`No SAML2 metadata manager handles ${sourceId} locations.`);
        return false;
    }
    select.val(option.val());
    if (select.selectmenu("instance")) {
        select.selectmenu("refresh");
    }
    select.trigger("palantir:managerselected");
    return true;
}

async function showProtocolConfigurationPropertyHelp(propertyName) {
    if (CasActuatorEndpoints.configurationMetadata()) {
        await switchToConfigurationDynamicSourcesTabFromProtocol();
        searchForConfigPropertyButton(propertyName);
    }
}

async function overrideProtocolConfigurationPropertyValue(propertyName, propertyValue) {
    if (protocolConfigurationPropertiesMutable()) {
        await switchToConfigurationDynamicSourcesTabFromProtocol();
        overrideConfigPropertyValue(propertyName, propertyValue);
    }
}

function initializeProtocolConfigurationPropertiesContextMenu(table, selector) {
    initializeDataTableContextMenu({
        table: table,
        selector: selector,
        items: {
            help: {
                name: "Configuration Property Help",
                icon: contextMenuIcon("mdi-help"),
                visible: () => CasActuatorEndpoints.configurationMetadata()
            },
            override: {
                name: "Override Configuration Property Value",
                icon: contextMenuIcon("mdi-arrow-left-circle"),
                visible: () => protocolConfigurationPropertiesMutable()
            }
        },
        callback: (key, context) => {
            const {propertyName, propertyValue} = context.rowData;
            if (key === "help") {
                showProtocolConfigurationPropertyHelp(propertyName);
            } else if (key === "override") {
                overrideProtocolConfigurationPropertyValue(propertyName, propertyValue);
            }
        }
    });
}

async function initializeSAML1ProtocolOperations() {
    $("button[name=saml1ProtocolButton]").off().on("click", async () => {
        const form = document.getElementById("fmSaml1Protocol");
        if (!form.reportValidity()) {
            return false;
        }
        const username = $("#saml1ProtocolUsername").val();
        const password = $("#saml1ProtocolPassword").val();
        const service = $("#saml1ProtocolService").val();

        const {answered, value: data} = await PalantirBusy.during({
            region: "#saml1protocol-tab",
            after: "#fmSaml1Protocol",
            button: "button[name=saml1ProtocolButton]",
            busy: "Validating",
            label: `Signing ${username} in to ${service} and building the SAML1 response`,
            failure: `CAS could not build a SAML1 response for ${username}`,
            request: () => $.post(`${CasActuatorEndpoints.samlValidate()}`, {username, password, service})
        });
        if (!answered) {
            hideElements("#saml1ProtocolEditorContainer");
            return false;
        }
        showElements("#saml1ProtocolEditorContainer");
        const editor = initializeAceEditor("saml1ProtocolEditor", "xml", {useWorker: false});
        editor.setReadOnly(true);
        editor.setValue(data.assertion);
        editor.gotoLine(1);

        const serviceEditor = initializeAceEditor("saml1ProtocolServiceEditor", "json");
        serviceEditor.setReadOnly(true);
        serviceEditor.setValue(JSON.stringify(data.registeredService, null, 2));
        serviceEditor.gotoLine(1);
        return true;
    });

}

function showSaml2IdPMetadata() {
    $.get(`${PalantirDashboardConfiguration.casServerPrefix()}/idp/metadata`, response => {
        showPalantirCodeDialog("saml2MetadataDialog", "SAML2 Identity Provider Metadata",
            new XMLSerializer().serializeToString(response), "xml");
    }).fail((xhr, status, error) => {
        console.error("Error fetching data:", error);
        displayBanner(xhr);
    });
}

function showOidcJwks() {
    $.get(`${PalantirDashboardConfiguration.casServerPrefix()}/oidc/jwks`, response => {
        showPalantirCodeDialog("oidcOpConfigurationDialog", "OpenID Connect JSON Web Keystore",
            JSON.stringify(response, null, 2), "json");
    }).fail((xhr, status, error) => {
        console.error("Error fetching data:", error);
        displayBanner(xhr);
    });
}

function buildOidcClientSecretRotationEndpoint() {
    return PalantirAvailability.clientSecretsUrl($("#oidcClientSecretRotationClientId").val()?.trim(), {
        expiredOnly: $("#oidcClientSecretRotationExpiredOnly").val() === "true",
        expireIn: $("#oidcClientSecretRotationExpireIn").val()?.trim()
    });
}

function renderOidcClientSecretRotationResult(response) {
    const editor = initializeAceEditor("oidcClientSecretRotationEditor", "json");
    editor.setReadOnly(true);
    editor.setValue(JSON.stringify(response, null, 2));
    editor.gotoLine(1);
    showElements("#oidcClientSecretRotationEditorContainer");
}

function refreshOidcInnerTabs() {
    const $tabs = $("#oidc-inner-tabs");
    if ($tabs.hasClass("ui-tabs")) {
        $tabs.tabs("refresh");
    }
}

function hideOidcProtocolOnlyTabs() {
    [
        "oidctokenexchange",
        "oidckeyrotation",
        "oidcclientjwks",
        "oidcdiscovery",
        "oidcconfigprops"
    ].forEach(tabId => {
        hideElements($(`#${tabId}`).parent());
        hideElements($(`#${tabId}-tab`));
    });
    refreshOidcInnerTabs();
}

function initializeOidcClientSecretRotationOperations() {
    if (CasActuatorEndpoints.oauthClientSecrets()) {
        showElements($("#oidcclientsecretrotation-li"));
        showElements($("#oidcclientsecretrotation-tab"));
        refreshOidcInnerTabs();

        $("button[name=oidcClientSecretRotationButton]").off().on("click", () => {
            hideBanner();
            const form = document.getElementById("fmOidcClientSecretRotation");
            if (!form.reportValidity()) {
                return false;
            }

            PalantirDialogs.confirm({
                title: "Are you sure you want to rotate client secrets?",
                text: "Once rotated, the change will take effect immediately."
            }).then((result) => {
                if (result.isConfirmed) {
                    $("#oidcClientSecretRotationButton").prop("disabled", true);
                    $.ajax({
                        url: buildOidcClientSecretRotationEndpoint(),
                        type: "POST",
                        headers: {
                            "Content-Type": "application/json"
                        },
                        success: (response) => {
                            renderOidcClientSecretRotationResult(response);
                            PalantirDialogs.done("Client Secrets Rotated", "The client secrets are rotated.");
                            $("#oidcClientSecretRotationButton").prop("disabled", false);
                        },
                        error: (xhr, textStatus, errorThrown) => {
                            console.error("Error rotating client secrets:", errorThrown);
                            displayBanner(xhr);
                            hideElements("#oidcClientSecretRotationEditorContainer");
                            $("#oidcClientSecretRotationButton").prop("disabled", false);
                        }
                    });
                }
            });
        });
    } else {
        hideElements($("#oidcclientsecretrotation-li"));
        hideElements($("#oidcclientsecretrotation-tab"));
        refreshOidcInnerTabs();
    }
}

/**
 * The discovery profile of CAS as an OpenID Connect provider at a glance, so the issuer, its endpoints, scopes, claims,
 * flows and security choices need not be looked for in the whole document: each shows only when the document holds
 * it, with the issuer and the endpoints ready to copy. View JSON shows the whole document.
 */
class PalantirOidcDiscovery {
    static ENDPOINTS = [
        ["issuer", "Issuer"],
        ["authorization_endpoint", "Authorization"],
        ["token_endpoint", "Token"],
        ["userinfo_endpoint", "User Info"],
        ["jwks_uri", "JSON Web Key Set"],
        ["end_session_endpoint", "End Session"],
        ["introspection_endpoint", "Introspection"],
        ["revocation_endpoint", "Revocation"],
        ["registration_endpoint", "Client Registration"],
        ["pushed_authorization_request_endpoint", "Pushed Authorization Requests"],
        ["device_authorization_endpoint", "Device Authorization"],
        ["backchannel_authentication_endpoint", "Backchannel Authentication"],
        ["challenge_endpoint", "Attestation Challenge"],
        ["status_list_aggregation_endpoint", "Status List Aggregation"],
        ["check_session_iframe", "Check Session"]
    ];

    static FLOWS = [
        ["response_types_supported", "Response Types"],
        ["response_modes_supported", "Response Modes"],
        ["grant_types_supported", "Grant Types"],
        ["code_challenge_methods_supported", "PKCE Methods"],
        ["prompt_values_supported", "Prompt Values"],
        ["acr_values_supported", "Authentication Context Classes"],
        ["claim_types_supported", "Claim Types"],
        ["backchannel_token_delivery_modes_supported", "Backchannel Token Delivery"],
        ["identity_chaining_requested_token_types_supported", "Identity Chaining Token Types"],
        ["authorization_grant_profiles_supported", "Authorization Grant Profiles"]
    ];

    static SECURITY = [
        ["token_endpoint_auth_methods_supported", "Client Authentication"],
        ["token_endpoint_auth_signing_alg_values_supported", "Client Authentication Signing"],
        ["subject_types_supported", "Subject Types"],
        ["id_token_signing_alg_values_supported", "ID Token Signing"],
        ["id_token_encryption_alg_values_supported", "ID Token Encryption"],
        ["id_token_encryption_enc_values_supported", "ID Token Content Encryption"],
        ["userinfo_signing_alg_values_supported", "User Info Signing"],
        ["userinfo_encryption_alg_values_supported", "User Info Encryption"],
        ["userinfo_encryption_enc_values_supported", "User Info Content Encryption"],
        ["request_object_signing_alg_values_supported", "Request Object Signing"],
        ["request_object_encryption_alg_values_supported", "Request Object Encryption"],
        ["request_object_encryption_enc_values_supported", "Request Object Content Encryption"],
        ["authorization_signing_alg_values_supported", "Authorization Response Signing"],
        ["authorization_encryption_alg_values_supported", "Authorization Response Encryption"],
        ["authorization_encryption_enc_values_supported", "Authorization Response Content Encryption"],
        ["introspection_endpoint_auth_methods_supported", "Introspection Authentication"],
        ["introspection_signing_alg_values_supported", "Introspection Signing"],
        ["introspection_encryption_alg_values_supported", "Introspection Encryption"],
        ["introspection_encryption_enc_values_supported", "Introspection Content Encryption"],
        ["revocation_endpoint_auth_methods_supported", "Revocation Authentication"],
        ["revocation_endpoint_auth_signing_alg_values_supported", "Revocation Authentication Signing"],
        ["backchannel_authentication_request_signing_alg_values_supported", "Backchannel Request Signing"],
        ["client_attestation_signing_alg_values_supported", "Client Attestation Signing"],
        ["client_attestation_pop_signing_alg_values_supported", "Client Attestation Proof Signing"],
        ["dpop_signing_alg_values_supported", "DPoP Signing"]
    ];

    static FEATURES = [
        ["claims_parameter_supported", "Claims Parameter"],
        ["request_parameter_supported", "Request Objects"],
        ["request_uri_parameter_supported", "Request URIs"],
        ["require_pushed_authorization_requests", "Pushed Authorization Required"],
        ["require_request_uri_registration", "Request URI Registration Required"],
        ["frontchannel_logout_supported", "Front-Channel Logout"],
        ["frontchannel_logout_session_supported", "Front-Channel Logout Sessions"],
        ["backchannel_logout_supported", "Back-Channel Logout"],
        ["backchannel_logout_session_supported", "Back-Channel Logout Sessions"],
        ["native_sso_supported", "Native Single Sign-On"],
        ["verified_claims_supported", "Verified Claims"],
        ["pre-authorized_grant_anonymous_access_supported", "Anonymous Pre-Authorized Grants"],
        ["client_id_metadata_document_supported", "Client ID Metadata Documents"],
        ["tls_client_certificate_bound_access_tokens", "Certificate-Bound Access Tokens"],
        ["authorization_response_iss_parameter_supported", "Issuer in Authorization Responses"],
        ["backchannel_user_code_parameter_supported", "Backchannel User Codes"]
    ];

    /**
     * Show the discovery profile.
     *
     * @param profile the discovery document
     */
    static render(profile) {
        const endpoints = PalantirOidcDiscovery.ENDPOINTS.filter(([key]) => typeof profile[key] === "string" && profile[key] !== "");
        $("#oidcDiscoveryEndpoints").empty().append(endpoints.flatMap(([key, label]) => [
            $("<dt>", {text: label, title: key}),
            $("<dd>").append(
                $("<code>", {text: profile[key]}),
                $("<button>", {type: "button", class: "palantir-icon-button", "data-discovery-copy": profile[key],
                    "aria-label": `Copy the ${label} address`, title: "Copy"})
                    .append($("<i>", {class: "mdi mdi-content-copy", "aria-hidden": "true"})))
        ]));
        PalantirOidcDiscovery.chips("#oidcDiscoveryScopes", profile.scopes_supported, "Scopes");
        PalantirOidcDiscovery.chips("#oidcDiscoveryClaims", profile.claims_supported, "Claims");
        PalantirOidcDiscovery.groups("#oidcDiscoveryFlows", profile, PalantirOidcDiscovery.FLOWS);
        PalantirOidcDiscovery.groups("#oidcDiscoverySecurity", profile, PalantirOidcDiscovery.SECURITY);
        const features = PalantirOidcDiscovery.FEATURES.filter(([key]) => typeof profile[key] === "boolean");
        $("#oidcDiscoveryFeatures").empty().append(features.map(([key, label]) => $("<li>", {
            class: `palantir-discovery__feature ${profile[key] ? "is-on" : "is-off"}`, title: key
        }).append($("<i>", {class: `mdi ${profile[key] ? "mdi-check-circle-outline" : "mdi-minus-circle-outline"}`, "aria-hidden": "true"}),
            document.createTextNode(`${label}: ${profile[key] ? "Supported" : "Not Supported"}`))));
        $("#oidcDiscoveryFeaturesTitle").closest("section").prop("hidden", features.length === 0);
        $("#oidcDiscoveryEndpointsTitle").closest("section").prop("hidden", endpoints.length === 0);
        $("#oidcDiscoveryStatus").prop("hidden", true);
        $("#oidcDiscoveryCards").prop("hidden", false);
    }

    /**
     * Show the values of a list as chips, with their count in the card's title, or hide the card when the document
     * does not list them.
     *
     * @param selector the list
     * @param values the values
     * @param title the title of the card
     */
    static chips(selector, values, title) {
        const list = Array.isArray(values) ? [...values].map(String).sort((first, second) => first.localeCompare(second)) : [];
        $(selector).empty().append(list.map(value => $("<li>", {class: "palantir-tag", text: value})));
        const card = $(selector).closest("section");
        card.prop("hidden", list.length === 0);
        card.find("h4").text(`${title} (${list.length})`);
    }

    /**
     * Show the lists of a card, each by its name with its values as chips, leaving out those the document does not hold.
     *
     * @param selector the card's list of groups
     * @param profile the discovery document
     * @param entries the keys of the document and their names
     */
    static groups(selector, profile, entries) {
        const present = entries.filter(([key]) => Array.isArray(profile[key]) && profile[key].length > 0);
        $(selector).empty().append(present.flatMap(([key, label]) => [
            $("<dt>", {text: label, title: key}),
            $("<dd>").append($("<ul>", {class: "palantir-discovery__chips"})
                .append(profile[key].map(value => $("<li>", {class: "palantir-tag", text: String(value)}))))
        ]));
        $(selector).closest("section").prop("hidden", present.length === 0);
    }

    /**
     * Say that the discovery profile could not be read.
     */
    static failed() {
        $("#oidcDiscoveryCards").prop("hidden", true);
        $("#oidcDiscoveryStatus").prop("hidden", false).text("The discovery profile could not be read just now.");
    }

    /**
     * Wire the copy buttons of the endpoints.
     */
    static initialize() {
        $("#oidcDiscoverySummary").off("click.discovery").on("click.discovery", "[data-discovery-copy]", async event => {
            try {
                await navigator.clipboard.writeText(event.currentTarget.dataset.discoveryCopy);
                notyf.success("Copied.");
            } catch (error) {
                console.debug("The endpoint could not be copied", error);
            }
        });
    }
}

async function initializeOidcProtocolOperations() {
    initializeOidcClientSecretRotationOperations();
    if (CAS_FEATURES.includes("OpenIDConnect")) {
        PalantirOidcDiscovery.initialize();
        fetchOidcDiscoveryDocument().then(response => {
            highlightElements(`#attribute-tab-${Tabs.PROTOCOLS.index}`);
            $("#oidcIssuer").text(response.issuer);
            PalantirOidcDiscovery.render(response);
        }).catch(error => {
            console.error("Error fetching data:", error);
            PalantirOidcDiscovery.failed();
        });

        $("button[name=oidcOpConfigurationButton]").off().on("click", () => {
            hideBanner();
            fetchOidcDiscoveryDocument().then(response => {
                showPalantirCodeDialog("oidcOpConfigurationDialog", "OpenID Connect Configuration",
                    JSON.stringify(response, null, 2), "json");
            }).catch(xhr => {
                console.error("Error fetching data:", xhr);
                displayBanner(xhr);
            });
        });

        $("button[name=oidcKeyRotationButton]").off().on("click", () => {
            hideBanner();
            PalantirDialogs.confirm({
                title: "Are You Sure You Want to Rotate Keys?",
                text: "Once rotated, the change will take effect immediately."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $("#oidcKeyRotationButton").prop("disabled", true);
                        $.post(`${CasActuatorEndpoints.oidcJwks()}/rotate`, response => {
                            PalantirDialogs.done("Signing Keys Rotated", "The keys in the OpenID Connect keystore are rotated.");
                            $("#oidcKeyRotationButton").prop("disabled", false);
                        }).fail((xhr, status, error) => {
                            console.error("Error fetching data:", error);
                            displayBanner(xhr);
                            $("#oidcKeyRotationButton").prop("disabled", false);
                        });
                    }
                });
        });

        $("button[name=oidcKeyRevocationButton]").off().on("click", () => {
            hideBanner();
            PalantirDialogs.confirm({
                title: "Are You Sure You Want to Revoke Keys?",
                text: "Once revoked, the change will take effect immediately."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $("#oidcKeyRevocationButton").prop("disabled", true);
                        $.post(`${CasActuatorEndpoints.oidcJwks()}/revoke`, response => {
                            PalantirDialogs.done("Signing Keys Revoked", "The keys in the OpenID Connect keystore are revoked.");
                            $("#oidcKeyRevocationButton").prop("disabled", false);
                        }).fail((xhr, status, error) => {
                            console.error("Error fetching data:", error);
                            displayBanner(xhr);
                            $("#oidcKeyRevocationButton").prop("disabled", false);
                        });
                    }
                });
        });

        $("button[name=oidcProtocolButton]").off().on("click", async () => {
            hideBanner();
            const oidcForm = document.getElementById("fmOidcProtocol");
            if (!oidcForm.checkValidity()) {
                oidcForm.reportValidity();
                return false;
            }

            function decodeJWT(token) {
                const parts = token.split(".");
                if (parts.length !== 3) {
                    return {};
                }
                const decode = part => {
                    const base64 = part.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(part.length / 4) * 4, "=");
                    const bytes = Uint8Array.from(atob(base64), character => character.charCodeAt(0));
                    return JSON.parse(new TextDecoder().decode(bytes));
                };
                try {
                    return {header: decode(parts[0]), payload: decode(parts[1]), signature: parts[2]};
                } catch (error) {
                    console.debug("The ID token could not be decoded", error);
                    return {};
                }
            }

            const clientId = String($("#oidcProtocolClientId").val() ?? "");
            const clientSecret = String($("#oidcProtocolClientSecret").val() ?? "");
            const scopes = String($("#oidcProtocolScopes").val() ?? "").trim();
            let oidcConfiguration = null;
            const {answered, value: response} = await PalantirBusy.during({
                region: "#oidctokenexchange-tab",
                after: "#fmOidcProtocol",
                button: "button[name=oidcProtocolButton]",
                busy: "Requesting",
                label: `Requesting tokens for ${clientId}`,
                failure: `CAS gave no tokens to ${clientId}`,
                request: async () => {
                    oidcConfiguration = await fetchOidcDiscoveryDocument();
                    return $.ajax({
                        url: oidcConfiguration.token_endpoint,
                        type: "POST",
                        data: scopes === "" ? {grant_type: "client_credentials"} : {grant_type: "client_credentials", scope: scopes},
                        headers: {
                            "Authorization": palantirBasicCredentials(clientId, clientSecret)
                        }
                    });
                }
            });
            if (!answered) {
                hideElements("#oidcProtocolEditorContainer");
                return false;
            }

            const oidcProtocolEditorTokens = initializeAceEditor("oidcProtocolEditorTokens", "json");
            oidcProtocolEditorTokens.setReadOnly(true);
            oidcProtocolEditorTokens.setValue(JSON.stringify(response, null, 2));
            oidcProtocolEditorTokens.gotoLine(1);

            const oidcProtocolEditorIdTokenClaims = initializeAceEditor("oidcProtocolEditorIdTokenClaims", "json");
            oidcProtocolEditorIdTokenClaims.setReadOnly(true);
            const decodedIdToken = decodeJWT(String(response.id_token ?? ""));
            oidcProtocolEditorIdTokenClaims.setValue(JSON.stringify(decodedIdToken.payload ?? {}, null, 2));
            oidcProtocolEditorIdTokenClaims.gotoLine(1);

            const oidcProtocolEditorProfile = initializeAceEditor("oidcProtocolEditorProfile", "json");
            oidcProtocolEditorProfile.setReadOnly(true);
            $.post(`${oidcConfiguration.userinfo_endpoint}`, {
                access_token: response.access_token
            }, data => {
                oidcProtocolEditorProfile.setValue(JSON.stringify(data, null, 2));
                oidcProtocolEditorProfile.gotoLine(1);
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            });
            showElements("#oidcProtocolEditorContainer");
            return true;
        });

        if (CasActuatorEndpoints.env()) {
            const oidcConfigurationPropsTable = $("#oidcConfigurationPropsTable").DataTable({
                deferRender: true,
                lengthChange: false,
                columnDefs: [
                    {
                        targets: 1,
                        className: "dt-left"
                    }
                ],
                drawCallback: () => decoratePalantirTableRows("#oidcConfigurationPropsTable")
            });
            oidcConfigurationPropsTable.clear();
            initializeProtocolConfigurationPropertiesContextMenu(
                oidcConfigurationPropsTable,
                "#oidcConfigurationPropsTable tbody tr");

            $.get(`${CasActuatorEndpoints.env()}?pattern=cas.authn.oidc`, response => {
                response.propertySources.forEach(source => {
                    let properties = source.properties && Object.entries(source.properties || {});
                    properties.forEach(([propKey, propValue]) => {
                        oidcConfigurationPropsTable.row.add({
                            0: `${palantirCode(propKey)}`,
                            1: `${palantirCode(propValue.value)}`,
                            propertyName: propKey,
                            propertyValue: propValue.value
                        });
                    });
                });
                oidcConfigurationPropsTable.draw(false);
                updateNavigationSidebar();
                showElements("#oidcConfigurationPropsPanel");
            }).fail(xhr => {
                console.error("The OpenID Connect settings could not be read", xhr);
                displayBanner(xhr);
            });
        } else {
            hideElements("#oidcConfigurationPropsPanel");
        }

        if (CasActuatorEndpoints.oidcJwks() && CAS_FEATURES.includes("OpenIDConnect.client-jwks-registration")) {
            showElements($("#oidcclientjwks-li"));

            const oidcClientJwksTable = $("#oidcClientJwksTable").DataTable({
                pageLength: 10,
                autoWidth: false,
                drawCallback: () => decoratePalantirTableRows("#oidcClientJwksTable")
            });

            function deleteOidcClientJwksEntry(context) {
                const {jkt, clientId} = context.rowData;
                PalantirDialogs.confirm({
                    title: "Are you sure you want to delete this client JWKS entry?",
                    text: "Once deleted, the change will take effect immediately."
                }).then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.oidcJwks()}/clients/${encodeURIComponent(clientId)}/${encodeURIComponent(jkt)}`,
                            type: "DELETE",
                            success: (response, textStatus, jqXHR) => {
                                PalantirDialogs.done("Client Key Set Deleted", "The relying party key set is deleted.");
                                removePalantirRows(context.row);
                            },
                            error: (jqXHR, textStatus, errorThrown) => {
                                console.error("Error deleting client JWKS entry:", errorThrown);
                                displayBanner(jqXHR);
                            }
                        });
                    }
                });
            }

            initializeDataTableContextMenu({
                table: oidcClientJwksTable,
                selector: "#oidcClientJwksTable tbody tr",
                items: {
                    delete: {name: "Delete", write: "oidcJwks", icon: contextMenuIcon("mdi-delete")}
                },
                callback: (key, context) => {
                    if (key === "delete") {
                        deleteOidcClientJwksEntry(context);
                    }
                }
            });

            $.get(`${CasActuatorEndpoints.oidcJwks()}/clients`, response => {
                oidcClientJwksTable.clear();
                for (const entry of response) {
                    oidcClientJwksTable.row.add({
                        0: `${palantirCode(entry.clientId)}`,
                        1: `${palantirCode(entry.jkt)}`,
                        2: `${palantirCode(entry.createdAt)}`,
                        3: `${palantirCode(entry.jwk)}`,
                        jkt: entry.jkt,
                        clientId: entry.clientId
                    });
                }
                oidcClientJwksTable.draw();
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            });
        } else {
            hideElements($("#oidcclientjwks-li"));
        }
    } else {
        hideOidcProtocolOnlyTabs();
    }
}

async function initializeSAML2ProtocolOperations() {
    if (CAS_FEATURES.includes("SAMLIdentityProvider")) {
        if (CasActuatorEndpoints.info()) {
            $.get(CasActuatorEndpoints.info(), response => {
                highlightElements(`#attribute-tab-${Tabs.PROTOCOLS.index}`);
                $("#saml2EntityId").text(response.saml2.entityId);
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            });
        }

        $("button[name=saml2ProtocolPostButton]").off().on("click", async () => {
            const form = document.getElementById("fmSaml2Protocol");
            if (!form.reportValidity()) {
                return false;
            }
            const username = $("#saml2ProtocolUsername").val();
            const password = $("#saml2ProtocolPassword").val();
            const entityId = $("#saml2ProtocolEntityId").val();
            const {answered, value: data} = await PalantirBusy.during({
                region: "#saml2requests-tab",
                after: "#fmSaml2Protocol",
                button: "button[name=saml2ProtocolPostButton]",
                busy: "Building",
                label: `Signing ${username} in to ${entityId} and building the SAML2 response`,
                failure: `CAS could not build a SAML2 response for ${username}`,
                request: () => $.post(`${CasActuatorEndpoints.samlPostProfileResponse()}`, {username, password, entityId})
            });
            if (!answered) {
                hideElements("#saml2ProtocolEditorContainer");
                return false;
            }
            const editor = initializeAceEditor("saml2ProtocolEditor", "xml", {useWorker: false});
            editor.setReadOnly(true);
            editor.setValue(new XMLSerializer().serializeToString(data));
            editor.gotoLine(1);
            showElements("#saml2ProtocolEditorContainer");
            hideElements("#saml2ProtocolLogoutEditor");
            return true;
        });

        $("button[name=saml2ProtocolLogoutButton]").off().on("click", async () => {
            const entityId = document.getElementById("saml2ProtocolEntityId");
            if (!entityId.checkValidity()) {
                entityId.reportValidity();
                return false;
            }
            let answer = null;
            const {answered, value: response} = await PalantirBusy.during({
                region: "#saml2requests-tab",
                after: "#fmSaml2Protocol",
                button: "button[name=saml2ProtocolLogoutButton]",
                busy: "Building",
                label: `Building a SAML2 logout request for ${entityId.value}`,
                failure: `CAS could not build a SAML2 logout request for ${entityId.value}`,
                request: () => {
                    answer = $.ajax({
                        url: `${CasActuatorEndpoints.samlPostProfileResponse()}/logout/post`,
                        type: "POST",
                        data: {entityId: entityId.value}
                    });
                    return answer;
                }
            });
            if (!answered) {
                hideElements("#saml2ProtocolEditorContainer");
                hideElements("#saml2ProtocolLogoutEditor");
                return false;
            }
            const saml2ProtocolEditor = initializeAceEditor("saml2ProtocolEditor", "html");
            saml2ProtocolEditor.setReadOnly(true);
            saml2ProtocolEditor.setValue(response);
            saml2ProtocolEditor.gotoLine(1);

            const logoutRequest = atob(answer.getResponseHeader("LogoutRequest") ?? "");
            const saml2ProtocolLogoutEditor = initializeAceEditor("saml2ProtocolLogoutEditor", "xml", {useWorker: false});
            saml2ProtocolLogoutEditor.setReadOnly(true);
            saml2ProtocolLogoutEditor.setValue(logoutRequest);
            saml2ProtocolLogoutEditor.gotoLine(1);

            showElements("#saml2ProtocolEditorContainer");
            showElements("#saml2ProtocolLogoutEditor");
            return true;
        });

        $("button[name=saml2MetadataCacheInvalidateButton]").off().on("click", () => {
            hideBanner();
            hideElements("#saml2MetadataCacheEditorContainer");

            PalantirDialogs.confirm({
                title: "Are you sure you want to invalidate the cache entry?",
                text: "Once deleted, the change will take effect immediately."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: CasActuatorEndpoints.samlIdpRegisteredServiceMetadataCache(),
                            type: "DELETE",
                            data: {
                                entityId: $("#saml2MetadataCacheEntityId").val(),
                                serviceId: $("#saml2MetadataCacheService").val()
                            },
                            success: (response, textStatus, jqXHR) =>
                                PalantirDialogs.done("Cached Metadata Removed", "The cached metadata entry is removed."),
                            error: (jqXHR, textStatus, errorThrown) => displayBanner(jqXHR)
                        });
                    }
                });
        });

        $("button[name=saml2MetadataCacheFetchButton]").off().on("click", async () => {
            hideBanner();
            const entityId = $("#saml2MetadataCacheEntityId").val();
            const {answered, value: response} = await PalantirBusy.during({
                region: "#saml2metadata-tab",
                after: "#fmSaml2MetadataCache",
                button: "button[name=saml2MetadataCacheFetchButton]",
                label: `Reading the cached metadata of ${entityId}`,
                failure: `The cached metadata of ${entityId} could not be read`,
                request: () => $.ajax({
                    url: CasActuatorEndpoints.samlIdpRegisteredServiceMetadataCache(),
                    type: "GET",
                    data: {entityId, serviceId: $("#saml2MetadataCacheService").val()}
                })
            });
            if (!answered) {
                hideElements("#saml2MetadataCacheEditorContainer");
                hideElements("#saml2MetadataCacheDetails");
                return;
            }
            const editor = initializeAceEditor("saml2MetadataCacheEditor", "xml", {useWorker: false});
            editor.setReadOnly(true);
            for (const entry of Object.values(response ?? {})) {
                editor.setValue(entry.metadata);
                $("#saml2MetadataCacheDetails").html(`<i class="mdc-tab__icon mdi mdi-clock" aria-hidden="true"></i> Cache Instant: ${palantirCode(entry.cachedInstant)}`);
            }
            editor.gotoLine(1);
            showElements("#saml2MetadataCacheEditorContainer");
            showElements("#saml2MetadataCacheDetails");
        });


        if (CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()) {
            showElements($("#saml2metadatamgmt-li"));

            const saml2MetadataManagerEntriesTable = $("#saml2MetadataManagerEntriesTable").DataTable({
                pageLength: 10,
                autoWidth: false,
                drawCallback: () => decoratePalantirTableRows("#saml2MetadataManagerEntriesTable")
            });

            const saml2MetadataManagerEntryEditor = initializeAceEditor("saml2MetadataManagerEntryDialogEditor", "xml", {useWorker: false});
            saml2MetadataManagerEntryEditor.setReadOnly(true);

            function parseEntityIdFromMetadata(xmlValue) {
                try {
                    const parser = new DOMParser();
                    const doc = parser.parseFromString(xmlValue, "application/xml");
                    const entityDescriptor = doc.querySelector("EntityDescriptor") || doc.documentElement;
                    return entityDescriptor.getAttribute("entityID") || "N/A";
                } catch (e) {
                    console.error("Error parsing entity ID from metadata:", e);
                    return "N/A";
                }
            }

            function viewSaml2MetadataManagerEntry(entryId, managerName) {
                $.get(`${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers/${encodeURIComponent(managerName)}/${encodeURIComponent(entryId)}`, entry => {
                    saml2MetadataManagerEntryEditor.setValue(entry.value);
                    saml2MetadataManagerEntryEditor.gotoLine(1);
                    const dialog = window.mdc.dialog.MDCDialog.attachTo(document.getElementById("saml2MetadataManagerEntryDialog"));
                    dialog["open"]();
                }).fail((xhr, status, error) => {
                    console.error("Error fetching data:", error);
                    displayBanner(xhr);
                });
            }

            function copySaml2MetadataEntityId(entityIdValue) {
                copyToClipboard(entityIdValue).then(() => {
                    notyf.success(`Entity ID ${entityIdValue} copied.`);
                }).catch(err => {
                    console.error("Failed to copy entity ID to clipboard:", err);
                    displayBanner({responseJSON: {message: "Failed to copy entity ID to clipboard."}});
                });
            }

            function registerSaml2MetadataManagerEntry(entryName, entityIdValue) {
                const saml2ServiceClass = Object.keys(PalantirDashboardConfiguration.supportedServiceTypes()).find(cls => cls.includes("SamlRegisteredService"));
                if (saml2ServiceClass) {
                    const partialService = {
                        "@class": saml2ServiceClass,
                        "name": entryName,
                        "serviceId": entityIdValue,
                        "metadataLocation": "mongodb://"
                    };
                    PalantirPages.open(Tabs.APPLICATIONS);
                    setTimeout(() => openPalantirWizard(partialService), 150);
                } else {
                    displayBanner("CAS is unable to register this entry as a SAML2 Service Provider");
                }
            }

            function deleteSaml2MetadataManagerEntry(entryId, managerName) {
                PalantirDialogs.confirm({
                    title: "Are you sure you want to delete this metadata entry?",
                    text: "Once deleted, the change will take effect immediately."
                }).then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers/${encodeURIComponent(managerName)}/${encodeURIComponent(entryId)}`,
                            type: "DELETE",
                            contentType: "application/x-www-form-urlencoded",
                            success: (response, textStatus, jqXHR) => {
                                PalantirDialogs.done("Metadata Entry Deleted", "The metadata entry is deleted.");
                                fetchMetadataManagerEntries(managerName);
                            },
                            error: (jqXHR, textStatus, errorThrown) => {
                                console.error("Error deleting metadata entry:", errorThrown);
                                displayBanner(jqXHR);
                            }
                        });
                    }
                });
            }

            initializeDataTableContextMenu({
                table: saml2MetadataManagerEntriesTable,
                selector: "#saml2MetadataManagerEntriesTable tbody tr",
                items: {
                    view: {name: "View Metadata", icon: contextMenuIcon("mdi-eye")},
                    copyEntityId: {name: "Copy Entity ID", icon: contextMenuIcon("mdi-content-copy")},
                    register: {name: "Register as SAML2 Service Provider", write: "registeredServices", icon: contextMenuIcon("mdi-plus-circle")},
                    delete: {name: "Delete Metadata", write: "samlIdPRegisteredServiceMetadata", icon: contextMenuIcon("mdi-delete")}
                },
                callback: (key, context) => {
                    const {entryId, managerName, entityId, entryName} = context.rowData;
                    if (key === "view") {
                        viewSaml2MetadataManagerEntry(entryId, managerName);
                    } else if (key === "copyEntityId") {
                        copySaml2MetadataEntityId(entityId);
                    } else if (key === "register") {
                        registerSaml2MetadataManagerEntry(entryName, entityId);
                    } else if (key === "delete") {
                        deleteSaml2MetadataManagerEntry(entryId, managerName);
                    }
                }
            });

            function fetchMetadataManagerEntries(managerName) {
                saml2MetadataManagerEntriesTable.clear().draw();
                $.get(`${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers/${encodeURIComponent(managerName)}`, response => {
                    for (const entry of response) {
                        const entityId = parseEntityIdFromMetadata(entry.value);
                        saml2MetadataManagerEntriesTable.row.add({
                            0: `${palantirCode(entry.id)}`,
                            1: `${palantirCode(entry.name)}`,
                            2: `${palantirCode(entityId)}`,
                            entryId: entry.id,
                            managerName: managerName,
                            entityId: entityId,
                            entryName: entry.name
                        });
                    }
                    saml2MetadataManagerEntriesTable.draw();
                }).fail((xhr, status, error) => {
                    console.error("Error fetching data:", error);
                    displayBanner(xhr);
                });
            }

            $("button[name=saml2MetadataUploadButton]").off().on("click", () => {
                const selected = $("#saml2MetadataManagersSelect option:selected");
                PalantirSamlMetadataUpload.open({
                    managers: [{name: selected.text(), sourceId: selected.val()}],
                    onUploaded: manager => fetchMetadataManagerEntries(manager.name)
                });
            });

            $("#saml2MetadataManagersSelect").empty().selectmenu({
                width: "500px",
                change: function (event, ui) {
                    fetchMetadataManagerEntries(ui.item.label);
                }
            });
            $("#saml2MetadataManagersSelect")
                .off("palantir:managerselected")
                .on("palantir:managerselected", () => fetchMetadataManagerEntries($("#saml2MetadataManagersSelect option:selected").text()));
            $.get(`${CasActuatorEndpoints.samlIdpRegisteredServiceMetadata()}/managers`, response => {
                response.forEach((manager, idx) => {
                    $("#saml2MetadataManagersSelect").append(
                        $("<option>", {
                            value: manager.sourceId,
                            text: manager.name,
                            selected: idx === 0
                        })
                    );
                });
                $("#saml2MetadataManagersSelect").selectmenu("refresh");
                if (!selectPendingSamlMetadataManager() && response.length > 0) {
                    fetchMetadataManagerEntries(response[0].name);
                }
            }).fail((xhr, status, error) => {
                console.error("Error fetching data:", error);
                displayBanner(xhr);
            });
        } else {
            hideElements("#saml2metadatamgmt-li");
        }

        if (CasActuatorEndpoints.env()) {
            const saml2ConfigurationPropsTable = $("#saml2ConfigurationPropsTable").DataTable({
                deferRender: true,
                lengthChange: false,
                columnDefs: [
                    {
                        targets: 1,
                        className: "dt-left"
                    }
                ],
                drawCallback: () => decoratePalantirTableRows("#saml2ConfigurationPropsTable")
            });
            saml2ConfigurationPropsTable.clear();
            initializeProtocolConfigurationPropertiesContextMenu(
                saml2ConfigurationPropsTable,
                "#saml2ConfigurationPropsTable tbody tr");

            $.get(`${CasActuatorEndpoints.env()}?pattern=cas.authn.saml-idp`, response => {
                response.propertySources.forEach(source => {
                    let properties = source.properties && Object.entries(source.properties || {});
                    properties.forEach(([propKey, propValue]) => {
                        saml2ConfigurationPropsTable.row.add({
                            0: `${palantirCode(propKey)}`,
                            1: `${palantirCode(propValue.value)}`,
                            propertyName: propKey,
                            propertyValue: propValue.value
                        });
                    });
                });
                saml2ConfigurationPropsTable.draw(false);
                updateNavigationSidebar();
                showElements("#saml2ConfigurationPropsPanel");
            }).fail(xhr => {
                console.error("The SAML2 identity provider settings could not be read", xhr);
                displayBanner(xhr);
            });
        } else {
            hideElements("#saml2ConfigurationPropsPanel");
        }
    }
}

/**
 * The Basic authorization header of an OAuth client, as RFC 6749 (section 2.3.1) asks: the client id and secret are
 * form-encoded before they are joined and encoded in Base64, so characters outside Latin-1 and the colon survive.
 *
 * @param clientId the client id
 * @param clientSecret the client secret
 * @returns {string} the header value
 */
function palantirBasicCredentials(clientId, clientSecret) {
    const encode = value => encodeURIComponent(value).replace(/%20/g, "+");
    return `Basic ${btoa(`${encode(clientId)}:${encode(clientSecret)}`)}`;
}
