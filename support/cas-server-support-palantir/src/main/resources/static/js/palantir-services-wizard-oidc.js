function createOidcRegisteredServiceFields() {
    const $registeredServiceUsernameAttributeProvider = $("#registeredServiceUsernameAttributeProvider");
    let value = "org.apereo.cas.services.PairwiseOidcRegisteredServiceUsernameAttributeProvider";
    if ($registeredServiceUsernameAttributeProvider.find(`option[value="${value}"]`).length === 0) {
        appendOptionsToDropDown({
            selectElement: $registeredServiceUsernameAttributeProvider,
            options: [{
                value: value,
                text: "PAIRWISE",
                data: {
                    hideDefaults: true,
                    markerClass: true,
                    serviceClass: "OidcRegisteredService"
                }
            }]
        });
    }
    $registeredServiceUsernameAttributeProvider.selectmenu("refresh");

    const $registeredServiceAttributeReleasePolicy = $("#registeredServiceAttributeReleasePolicy");
    const scopePolicies = {
        OidcOpenIdScopeAttributeReleasePolicy: "OPENID SCOPE",
        OidcProfileScopeAttributeReleasePolicy: "PROFILE SCOPE",
        OidcEmailScopeAttributeReleasePolicy: "EMAIL SCOPE",
        OidcAddressScopeAttributeReleasePolicy: "ADDRESS SCOPE",
        OidcPhoneScopeAttributeReleasePolicy: "PHONE SCOPE",
        OidcOfflineAccessScopeAttributeReleasePolicy: "OFFLINE ACCESS SCOPE",
        OidcAssuranceScopeAttributeReleasePolicy: "ASSURANCE SCOPE",
        OidcCustomScopeAttributeReleasePolicy: "CUSTOM SCOPE",
        OidcScopeFreeAttributeReleasePolicy: "SCOPE FREE"
    };
    Object.entries(scopePolicies)
        .map(([type, text]) => ({
            value: `org.apereo.cas.oidc.claims.${type}`,
            text: text,
            data: {
                markerClass: true,
                serviceClass: "OidcRegisteredService"
            }
        }))
        .filter(option => $registeredServiceAttributeReleasePolicy.find(`option[value="${option.value}"]`).length === 0)
        .forEach(option => appendOptionsToDropDown({
            selectElement: $registeredServiceAttributeReleasePolicy,
            options: [option]
        }));
    $registeredServiceAttributeReleasePolicy.selectmenu("refresh");
}

async function createRegisteredServiceOidcFields() {
    const containerId = "editServiceWizardOAuthOidcContainer";
    const oidc = {serviceClass: "class-OidcRegisteredService"};
    const advanced = (labelTitle, name, paramName, title, extra = {}) => ({
        cssClasses: "advanced-option",
        labelTitle,
        name: `registeredService${name}`,
        paramName,
        title,
        ...extra
    });
    const hashSet = palantirCollectionRenderer("java.util.HashSet");

    createWizardFields(containerId, [
        {
            labelTitle: "Client ID",
            name: "registeredServiceClientId",
            paramName: "clientId",
            required: true,
            title: "Define the client identifier for this OAuth/OpenID Connect relying party.",
            then: field => field.after($(`
        <button class="mdc-button mdc-button--unelevated mdc-input-group-append mdc-icon-button mr-2" 
                type="button">
            <i class="mdi mdi-refresh" aria-hidden="true"></i>
            <span class="sr-only">Generate</span>
        </button>
    `).on("click", () => {
                $("#registeredServiceClientId").val(generateRandom()).focus();
                generateServiceDefinition();
            }))
        }
    ]);

    createRegisteredServiceClientSecretsField(containerId);

    const features = await fetchCasFeatures();
    if (features.includes("OpenIDConnect")) {
        let discovery = {};
        try {
            discovery = await fetchOidcDiscoveryDocument() ?? {};
        } catch (error) {
            console.warn("The OpenID Connect discovery document is not available; its choices are not offered", error);
        }
        const supported = values => (Array.isArray(values) ? values : []).map(value => ({value: value, text: value.toUpperCase()}));
        const multi = (labelTitle, paramName, title, options, extra = {}) => ({
            type: "multi",
            ...extra,
            labelTitle,
            paramName,
            title,
            options,
            allowCreateOption: options.length === 0,
            renderer: hashSet
        });
        createWizardFields(containerId, [
            multi("Scope(s):", "scopes",
                "Define the scope(s) for this OAuth/OpenID Connect relying party.",
                supported(discovery.scopes_supported)),
            multi("Grant Type(s):", "supportedGrantTypes",
                "Define the supported grant type(s) for this OAuth/OpenID Connect relying party, separated by comma (e.g., <code>authorization_code,refresh_token,client_credentials</code>).",
                supported(discovery.grant_types_supported), {cssClasses: "advanced-option"}),
            multi("Response Type(s):", "supportedResponseTypes",
                "Define the supported response type(s) for this OAuth/OpenID Connect relying party, separated by comma (e.g., <code>code,id_token,token</code>).",
                supported(discovery.response_types_supported), {cssClasses: "advanced-option"})
        ]);
    }

    createWizardFields(containerId, [
        advanced("Audience(s)", "Audience", "audience",
            "Define the audience(s) for this OAuth/OpenID Connect relying party, separated by comma.",
            {renderer: hashSet}),
        advanced("Allowed Resources", "AllowedResources", "allowedResources",
            "Define the resource URIs this OAuth/OpenID Connect relying party may request with the <code>resource</code> parameter (RFC 8707), as regular expressions separated by comma. A requested resource must match one in full; requested resources are added to the access token audience.",
            {renderer: palantirCollectionRenderer("java.util.HashSet", true)}),
        advanced("JWKS", "JwksUrl", "jwks",
            "Define the JSON Web Key Set (JWKS) URL for this OpenID Connect relying party.", oidc),
        advanced("JWKS Key ID", "JwksKeyId", "jwksKeyId",
            "Define the JSON Web Key Set (JWKS) Key ID in the keystore for this OpenID Connect relying party.", oidc),
        advanced("JWKS Cache Duration", "CacheDuration", "jwksCacheDuration",
            "Define the cache duration <code>PT5S</code> for the JSON Web Key Set (JWKS) for this OpenID Connect relying party.", oidc),
        advanced("ID Token Issuer", "IdTokenIssuer", "idTokenIssuer",
            "Define the ID token issuer for this OpenID Connect relying party. Override the <code>iss</code> claim in the ID Token, which should only be used in special circumstances. Do NOT use this setting carelessly as the ID token’s issuer MUST ALWAYS match the identity provider’s issuer.", oidc),
        advanced("ID Token Encryption Algorithm", "IdTokenEncryptionAlg", "idTokenEncryptionAlg",
            "Define the ID token encryption algorithm for this OpenID Connect relying party.", oidc),
        advanced("ID Token Encryption Encoding", "IdTokenEncryptionEncoding", "idTokenEncryptionEncoding",
            "Define the ID token encryption encoding for this OpenID Connect relying party.", oidc),
        advanced("ID Token Signing Algorithm", "IdTokenSigningAlg", "idTokenSigningAlg",
            "Define the ID token signing algorithm for this OpenID Connect relying party.", oidc),
        advanced("User Info Signing Algorithm", "UserInfoSigningAlg", "userInfoSigningAlg",
            "Define the user info signing algorithm for this OpenID Connect relying party.", oidc),
        advanced("User Info Encryption Response Algorithm", "UserInfoEncryptionResponseAlg", "userInfoEncryptedResponseAlg",
            "Define the user info encryption response algorithm for this OpenID Connect relying party.", oidc),
        advanced("User Info Encryption Response Encoding", "UserInfoEncryptionResponseEncoding", "userInfoEncryptedResponseEncoding",
            "Define the user info encryption response encoding for this OpenID Connect relying party.", oidc),
        advanced("JWT Access Token Signing Algorithm", "JwtAccessTokenSigningAlg", "jwtAccessTokenSigningAlg",
            "Define the JWT signing algorithm for access tokens issued to this OAuth/OpenID Connect relying party."),
        advanced("Introspection Response Signing Algorithm", "IntrospectionSignedResponseAlg", "introspectionSignedResponseAlg",
            "Define the signing algorithm for introspection responses issued to this OAuth/OpenID Connect relying party."),
        advanced("Introspection Response Encryption Algorithm", "IntrospectionEncryptedResponseAlg", "introspectionEncryptedResponseAlg",
            "Define the encryption algorithm for introspection responses issued to this OAuth/OpenID Connect relying party."),
        advanced("Introspection Response Encryption Encoding", "IntrospectionEncryptedResponseEncoding", "introspectionEncryptedResponseEncoding",
            "Define the encryption encoding for introspection responses issued to this OAuth/OpenID Connect relying party."),
        advanced("Token Endpoint Authentication Method", "TokenEndpointAuthenticationMethod", "tokenEndpointAuthenticationMethod",
            "Define the token endpoint authentication method for this OAuth/OpenID Connect relying party. Examples include <code>client_secret_basic,client_secret_jwt,etc</code>"),
        advanced("Application Type", "ApplicationType", "applicationType",
            "Define the application type for this OpenID Connect relying party (e.g., <code>web, native, user_agent</code>).", oidc),
        advanced("Subject Type", "SubjectType", "subjectType",
            "Define the subject type for this OpenID Connect relying party (e.g., <code>public,pairwise</code>).", oidc),
        advanced("Sector Identifier URI", "SectorIdentifierUri", "sectorIdentifierUri",
            "Define the sector identifier URI for this OpenID Connect relying party.", oidc),
        {
            type: "select",
            cssClasses: "advanced-option",
            labelTitle: "Backchannel Token Delivery Mode:",
            paramName: "backchannelTokenDeliveryMode",
            ...oidc,
            options: [
                {value: "", text: "DEFAULT", selected: true},
                {value: "ping", text: "PING"},
                {value: "push", text: "PUSH"},
                {value: "poll", text: "POLL"}
            ],
            helpText: "Specify the backchannel token delivery mode for this OpenID Connect relying party."
        },
        advanced("Backchannel Client Notification Endpoint", "BackchannelClientNotificationEndpoint", "backchannelClientNotificationEndpoint",
            "Define the backchannel client notification endpoint for this OpenID Connect relying party.", oidc),
        advanced("Backchannel Authentication Request Signing Algorithm", "BackchannelAuthenticationRequestSigningAlg", "backchannelAuthenticationRequestSigningAlg",
            "Define the algorithm this OpenID Connect relying party signs backchannel authentication requests with.", oidc)
    ]);
}

function createRegisteredServiceClientSecretsField(containerId) {
    const sectionId = "registeredServiceClientSecretsContainer";
    const rowsId = "registeredServiceClientSecretsRows";
    const addButtonId = "registeredServiceClientSecretsAddButton";
    const hiddenId = "registeredServiceClientSecrets";

    const html = `
        <section id="${sectionId}" class="registered-service-client-secrets mb-2">
            <h3 class="mt-2 mb-2">Client Secrets</h3>
            <input type="hidden" id="${hiddenId}" value="clientSecrets" data-param-name="clientSecrets"/>
            <div id="${rowsId}"></div>
            <button type="button"
                    id="${addButtonId}"
                    class="palantir-button registered-service-client-secrets-add">
                <i class="mdi mdi-plus" aria-hidden="true"></i>Add Client Secret
            </button>
        </section>`;
    $(`#${containerId}`).append($(html));

    $(`#${hiddenId}`)
        .data("renderer", () => buildRegisteredServiceClientSecretsDefinition())
        .data("beforeGenerate", function ($input, serviceDefinition) {
            const definition = serviceDefinition.clientSecrets;
            if (definition && typeof definition === "object" && !Array.isArray(definition) && Object.keys(definition).length === 0) {
                delete serviceDefinition.clientSecrets;
                return;
            }
            if (definition && definition.legacyClientSecret) {
                serviceDefinition.clientSecret = definition.legacyClientSecret;
                delete serviceDefinition.clientSecrets;
            }
        });

    $(`#${addButtonId}`).on("click", () => addRegisteredServiceClientSecretRow());
    addRegisteredServiceClientSecretRow();
}

/**
 * A text field of a client secret row, with its button, if any, next to the field and lined up with its input.
 *
 * @param options the field's id, label, input type, classes and title, and the markup of its button, made with palantirHtml
 * @returns {string} the markup
 */
function createClientSecretTextField({id, label, type = "text", cssClasses = "", title = "", action = ""}) {
    return palantirHtml`
        <div class="registered-service-client-secret-field">
            <label for="${id}"
                   class="mdc-text-field mdc-text-field--outlined mdc-text-field--with-trailing-icon control-label ${cssClasses}">
                <span class="mdc-notched-outline">
                    <span class="mdc-notched-outline__leading"></span>
                    <span class="mdc-notched-outline__notch">
                        <span class="mdc-floating-label">${label}</span>
                    </span>
                    <span class="mdc-notched-outline__trailing"></span>
                </span>
                <input class="mdc-text-field__input form-control ${cssClasses}"
                       id="${id}"
                       name="${id}"
                       type="${type}"
                       title="${title}"
                       autocomplete="off"/>
            </label>
            ${action}
        </div>`;
}

function initializeRegisteredServiceClientSecretDatePicker($input) {
    $input.datepicker({
        dateFormat: "mm/dd/yy",
        showAnim: "slideDown",
        onSelect: function () {
            generateServiceDefinition();
            cas.attachFields("#registeredServiceClientSecretsContainer");
        }
    });
}

/**
 * The client secret rows of the wizard, counted so that each row's fields get their own ids.
 */
class PalantirClientSecretRows {
    static counter = 0;
}

function addRegisteredServiceClientSecretRow(secret = {}) {
    const rowIndex = PalantirClientSecretRows.counter;
    PalantirClientSecretRows.counter++;
    const rowId = `registeredServiceClientSecretRow${rowIndex}`;
    const secretId = `registeredServiceClientSecretValue${rowIndex}`;
    const expirationDateId = `registeredServiceClientSecretExpirationDate${rowIndex}`;
    const removeButtonId = `registeredServiceClientSecretRemove${rowIndex}`;
    const generateButtonId = `registeredServiceClientSecretGenerate${rowIndex}`;

    const row = $(palantirHtml`
        <div class="registered-service-client-secret-row" id="${rowId}">
            ${createClientSecretTextField({
                id: secretId,
                label: "Client Secret",
                type: "password",
                cssClasses: "registered-service-client-secret-value",
                title: "Define a client secret for this OAuth/OpenID Connect relying party.",
                action: palantirHtml`<button class="mdc-button mdc-input-group-append mdc-icon-button registered-service-client-secret-action"
                                 id="${generateButtonId}"
                                 type="button"
                                 title="Generate a client secret">
                             <i class="mdi mdi-refresh" aria-hidden="true"></i>
                             <span class="sr-only">Generate Client Secret</span>
                         </button>`
            })}
            ${createClientSecretTextField({
                id: expirationDateId,
                label: "Expiration Date",
                cssClasses: "jquery-datepicker registered-service-client-secret-expiration-date",
                title: "Select the client secret expiration date. Leave empty for no expiration.",
                action: palantirHtml`<button class="mdc-button mdc-input-group-append mdc-icon-button registered-service-client-secret-action is-remove"
                                 id="${removeButtonId}"
                                 type="button"
                                 title="Remove this client secret">
                             <i class="mdi mdi-minus" aria-hidden="true"></i>
                             <span class="sr-only">Remove Client Secret</span>
                         </button>`
            })}
        </div>`);

    decoratePalantirInputIcons(row[0]);
    $("#registeredServiceClientSecretsRows").append(row);

    const $secret = $(`#${secretId}`);
    const $expirationDate = $(`#${expirationDateId}`);
    $secret.val(secret.value || "");
    $expirationDate.val(secret.expirationDate || "");
    if (secret.expiration) {
        $expirationDate.data("recorded", {date: secret.expirationDate || "", expiration: String(secret.expiration)});
    }

    row.find("input").on("input change", () => generateServiceDefinition());
    $(`#${generateButtonId}`).on("click", () => {
        $secret.val(generateRandom()).focus();
        generateServiceDefinition();
        cas.attachFields("#registeredServiceClientSecretsContainer");
    });
    $(`#${removeButtonId}`).on("click", () => {
        row.remove();
        if ($(".registered-service-client-secret-row").length === 0) {
            addRegisteredServiceClientSecretRow();
        }
        generateServiceDefinition();
    });
    initializeRegisteredServiceClientSecretDatePicker($expirationDate);
    cas.attachFields("#registeredServiceClientSecretsContainer");
    generateServiceDefinition();
}

function buildRegisteredServiceClientSecretsDefinition() {
    const secrets = getRegisteredServiceClientSecretRows();
    if (secrets.length === 0) {
        return {};
    }
    if (secrets.length === 1 && !secrets[0].expiration) {
        return {legacyClientSecret: secrets[0].value};
    }
    return ["java.util.ArrayList", secrets.map(secret => {
        const record = {
            "@class": "org.apereo.cas.support.oauth.services.OAuthRegisteredServiceClientSecret",
            value: secret.value
        };
        if (secret.expiration) {
            record.expiration = secret.expiration;
        }
        return record;
    })];
}

/**
 * The client secrets the wizard shows, each with its expiration. An expiration CAS recorded keeps its exact time and
 * offset while its date is left as it was, since the date field holds only the day, and so does one the date field
 * cannot show; choosing another date replaces it.
 *
 * @returns {Array<{value: string, expiration: string}>} the secrets
 */
function getRegisteredServiceClientSecretRows() {
    return $(".registered-service-client-secret-row")
        .map(function () {
            const $row = $(this);
            const value = $row.find("input.registered-service-client-secret-value").val()?.trim();
            if (!value) {
                return null;
            }
            const $expirationDate = $row.find("input.registered-service-client-secret-expiration-date");
            const expirationDate = $expirationDate.val()?.trim();
            const recorded = $expirationDate.data("recorded");
            return {
                value,
                expiration: recorded && recorded.date === expirationDate ? recorded.expiration : expirationDate || ""
            };
        })
        .get()
        .filter(Boolean);
}

function resetRegisteredServiceClientSecrets() {
    PalantirClientSecretRows.counter = 0;
    $("#registeredServiceClientSecretsRows").empty();
    $("#registeredServiceClientSecrets").val("clientSecrets");
    addRegisteredServiceClientSecretRow();
}

function populateRegisteredServiceClientSecrets(serviceDefinition) {
    const secrets = extractRegisteredServiceClientSecrets(serviceDefinition);
    $("#registeredServiceClientSecretsRows").empty();
    if (secrets.length === 0) {
        addRegisteredServiceClientSecretRow();
        return;
    }
    secrets.forEach(secret => addRegisteredServiceClientSecretRow(secret));
}

function extractRegisteredServiceClientSecrets(serviceDefinition) {
    if (!serviceDefinition) {
        return [];
    }
    let secrets = [];
    if (Array.isArray(serviceDefinition.clientSecrets)) {
        secrets = serviceDefinition.clientSecrets.length === 2
            && typeof serviceDefinition.clientSecrets[0] === "string"
            && Array.isArray(serviceDefinition.clientSecrets[1])
            ? serviceDefinition.clientSecrets[1]
            : serviceDefinition.clientSecrets;
    } else if (serviceDefinition.clientSecret) {
        secrets = [{
            value: serviceDefinition.clientSecret,
            expiration: serviceDefinition.clientSecretExpiration || ""
        }];
    }
    return secrets
        .filter(secret => secret && secret.value)
        .map(secret => ({
            value: secret.value,
            expiration: secret.expiration,
            ...parseRegisteredServiceClientSecretExpiration(secret.expiration)
        }));
}

function parseRegisteredServiceClientSecretExpiration(expiration) {
    if (!expiration) {
        return {expirationDate: ""};
    }
    const value = String(expiration).trim();
    if (/^\d+$/.test(value)) {
        return formatRegisteredServiceClientSecretExpirationDate(new Date(Number(value) * 1000));
    }
    const instant = value.replace(/\[[^\]]*\]$/, "");
    const isoDate = new Date(/(Z|[+-]\d{2}:?\d{2})$/i.test(instant) ? instant : `${instant}Z`);
    if (!Number.isNaN(isoDate.getTime())) {
        return formatRegisteredServiceClientSecretExpirationDate(isoDate);
    }
    const match = value.match(/^(\d{1,2}\/\d{1,2}\/\d{4})(?:\s+(\d{1,2}):(\d{2})(?:\s*([AP]M))?)?$/i);
    if (match) {
        return {
            expirationDate: match[1]
        };
    }
    return {expirationDate: ""};
}

function formatRegisteredServiceClientSecretExpirationDate(date) {
    const month = String(date.getUTCMonth() + 1).padStart(2, "0");
    const day = String(date.getUTCDate()).padStart(2, "0");
    const year = date.getUTCFullYear();
    return {
        expirationDate: `${month}/${day}/${year}`
    };
}

function createRegisteredServiceIdTokenExpirationPolicy() {
    createInputField({
        paramType: "org.apereo.cas.oidc.services.DefaultRegisteredServiceOidcIdTokenExpirationPolicy",
        labelTitle: "Time to Kill",
        name: "registeredServiceITExpirationPolicyTimeToKill",
        paramName: "idTokenExpirationPolicy.timeToKill",
        required: false,
        containerId: "editServiceWizardMenuItemOAuthOidcITExpirationPolicy",
        title: "Control how long the ticket should be kept alive"
    });
}

function createRegisteredServiceOidcVerifiableCredentialsPolicy() {
    const paramType = "org.apereo.cas.oidc.vc.services.DefaultRegisteredServiceOidcVerifiableCredentialsPolicy";
    const containerId = "editServiceWizardMenuItemOidcVerifiableCredentialsPolicy";

    createInputField({
        paramType: paramType,
        labelTitle: "Allowed Credential Types (separated by comma)",
        name: "registeredServiceOidcAllowedCredentialTypes",
        paramName: "verifiableCredentialsPolicy.allowedCredentialTypes",
        required: false,
        containerId: containerId,
        title: "Define the credential configuration identifiers this relying party may obtain, separated by comma. Leave empty to allow all credential types published by the issuer."
    }).data("renderer", function (value, $input) {
        return ["java.util.HashSet", $input.val().split(",").map(entry => entry.trim()).filter(entry => entry.length > 0)];
    });

    createInputField({
        paramType: paramType,
        labelTitle: "Credential Signing Algorithms (separated by comma)",
        name: "registeredServiceOidcCredentialSigningAlgorithms",
        paramName: "verifiableCredentialsPolicy.credentialSigningAlgValuesSupported",
        required: false,
        containerId: containerId,
        title: "Define the permitted credential signing algorithms (e.g., ES256,RS256), separated by comma. This list can only narrow the algorithms published by the credential configuration. Leave empty to use its defaults."
    }).data("renderer", function (value, $input) {
        return ["java.util.HashSet", $input.val().split(",").map(entry => entry.trim()).filter(entry => entry.length > 0)];
    });
}
