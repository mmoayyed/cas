/* The wizard's sections for multifactor policies, service matching, access strategies and authentication policies. */

function createRegisteredServiceMultifactorPolicy() {
    if (!CasActuatorEndpoints.discoveryProfile()) {
        createInputField({
            labelTitle: "Multifactor Providers",
            name: "registeredServiceMfaProviders",
            paramName: "multifactorPolicy.multifactorAuthenticationProviders",
            paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
            required: false,
            containerId: "editServiceWizardMenuItemMfaPolicy",
            title: "Define the multifactor authentication providers to be used, separated by comma."
        })
            .data("renderer", function (value) {
                return ["java.util.HashSet", value.split(",").filter(v => v != null && v !== "")];
            });
    } else {
        CasDiscoveryProfile.fetchIfNeeded()
            .always(async () => {
                const options = Object.entries(CasDiscoveryProfile.multifactorAuthenticationProviders()).map(([key, _value]) => ({
                    value: key,
                    text: _value
                }));
                createMultiSelectField({
                    containerId: "bypassEnabledSwitchButtonPanel",
                    labelTitle: "Multifactor Providers:",
                    paramName: "multifactorPolicy.multifactorAuthenticationProviders",
                    paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
                    title: "Define the multifactor authentication providers to be used, separated by comma.",
                    options: options,
                    allowCreateOption: options.length === 0,
                    inclusion: "before"
                }).data("renderer", function (value) {
                    return ["java.util.HashSet", value.split(",").filter(v => v != null && v !== "")];
                });
            });
    }

    createSelectField({
        cssClasses: "advanced-option",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
        containerId: "editServiceWizardMenuItemMfaPolicy",
        labelTitle: "Failure Mode:",
        paramName: "multifactorPolicy.failureMode",
        options: [
            {
                value: "",
                text: "UNDEFINED",
                selected: true
            },
            {
                value: "OPEN",
                text: "OPEN"
            },
            {
                value: "CLOSED",
                text: "CLOSED"
            },
            {
                value: "PHANTOM",
                text: "PHANTOM"
            },
            {
                value: "NONE",
                text: "NONE"
            }
        ],
        helpText: "Specifies the failure mode for multifactor authentication."
    });

    CasDiscoveryProfile.fetchIfNeeded()
        .always(async () => {
            const options = CasDiscoveryProfile.availableAttributes().map(attr => ({
                value: attr,
                text: attr
            }));

            createMultiSelectField({
                cssClasses: "hide advanced-option",
                singleSelect: true,
                containerId: "registeredServiceMultifactorPolicyfailureModeSelectContainer",
                labelTitle: "Principal Attribute Name Trigger:",
                paramName: "multifactorPolicy.principalAttributeNameTrigger",
                paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
                title: "Specifies the principal attribute name that triggers multifactor authentication.",
                options: options,
                allowCreateOption: true,
                inclusion: "after"
            });
        });

    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
        cssClasses: "advanced-option",
        labelTitle: "Principal Attribute Value To Match",
        name: "registeredServiceMfaPrincipalAttributeValueToMatch",
        paramName: "multifactorPolicy.principalAttributeValueToMatch",
        required: false,
        containerId: "editServiceWizardMenuItemMfaPolicy",
        title: "Specifies the principal attribute value to match for triggering multifactor authentication."
    });

    createMappedInputField({
        cssClasses: "advanced-option",
        header: "Provider Selection Mappings",
        containerId: "editServiceWizardMenuItemMfaPolicy",
        keyField: "registeredServiceMfaProviderSelectionMappingProvider",
        keyLabel: "Provider ID",
        valueField: "registeredServiceMfaProviderSelectionMappingPattern",
        valueLabel: "Attribute Value Pattern",
        containerField: "multifactorPolicy.multifactorProviderSelectionMappings",
        containerType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
        mapType: "java.util.LinkedHashMap"
    });

    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
        cssClasses: "advanced-option",
        labelTitle: "Principal Attribute Value Bypass",
        name: "registeredServiceMfaBypassPrincipalAttributeValue",
        paramName: "multifactorPolicy.bypassPrincipalAttributeValue",
        required: false,
        containerId: "editServiceWizardMenuItemMfaPolicy",
        title: "Specifies the principal attribute value that bypasses multifactor authentication."
    });

    CasDiscoveryProfile.fetchIfNeeded()
        .always(async () => {
            const options = CasDiscoveryProfile.availableAttributes().map(attr => ({
                value: attr,
                text: attr
            }));
            
            createMultiSelectField({
                cssClasses: "hide advanced-option",
                singleSelect: true,
                containerId: "registeredServiceMfaBypassPrincipalAttributeValueFieldContainer",
                labelTitle: "Principal Attribute Name Bypass:",
                paramName: "multifactorPolicy.bypassPrincipalAttributeName",
                paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
                title: "Specifies the principal attribute name that bypasses multifactor authentication.",
                options: options,
                allowCreateOption: true,
                inclusion: "before"
            });
        });

    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
        cssClasses: "advanced-option",
        labelTitle: "Request IP Pattern Bypass",
        name: "registeredServiceMfaBypassRequestIpPattern",
        paramName: "multifactorPolicy.bypassForRequestIpAddress",
        required: false,
        containerId: "editServiceWizardMenuItemMfaPolicy",
        title: "Specifies the request IP address pattern that bypasses multifactor authentication."
    }).after($(`
       <button class="mdc-button mdc-button--unelevated mdc-input-group-append mdc-icon-button mr-2" 
                type="button">
            <i class="mdi mdi-check-circle" aria-hidden="true"></i>
            <span class="sr-only">Validate</span>
        </button>
    `).on("click", function () {
        validatePattern(this, "#registeredServiceMfaBypassRequestIpPattern");
    }));

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            paramType: "org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy",
            cssClasses: "advanced-option",
            labelTitle: "Groovy Script",
            name: "registeredServiceMfaScript",
            paramName: "multifactorPolicy.script",
            required: false,
            containerId: "editServiceWizardMenuItemMfaPolicy",
            title: "Specifies the Groovy script location, inline or external, to determine multifactor authentication."
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Multifactor Policy Groovy Script"
        });
    }
}

function handleMatchingStrategyChange(select) {
    const type = getLastWord($(select).val());
    $(`#editServiceWizardMenuItemMatchingStrategy .${type}`).show();
    $("#editServiceWizardMenuItemMatchingStrategy [id$='ButtonPanel']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemMatchingStrategy [id$='FieldContainer']")
        .not(`.${type}`)
        .hide();
    if (!PalantirWizard.populating) {
        $("#editServiceWizardMenuItemMatchingStrategy [id$='FieldContainer'] input").val("");
        resetWizardSwitches("#editServiceWizardMenuItemMatchingStrategy");
    }
}

function createRegisteredServiceMatchingStrategy() {
    createSelectField({
        containerId: "editServiceWizardMenuItemMatchingStrategy",
        labelTitle: "Type:",
        paramName: "matchingStrategy",
        options: [
            {
                value: "org.apereo.cas.services.FullRegexRegisteredServiceMatchingStrategy",
                text: "FULL REGEX",
                selected: true
            },
            {
                value: "org.apereo.cas.services.PartialRegexRegisteredServiceMatchingStrategy",
                text: "PARTIAL REGEX",
                data: {
                    markerClass: true
                }
            },
            {
                value: "org.apereo.cas.services.LiteralRegisteredServiceMatchingStrategy",
                text: "LITERAL",
                data: {
                    markerClass: true
                }
            },
            {
                value: "org.apereo.cas.services.StartsWithRegisteredServiceMatchingStrategy",
                text: "STARTS WITH"
            }
        ],
        helpText: "Specifies the strategy to determine how service IDs are matched.",
        changeEventHandlers: "handleMatchingStrategyChange"
    }).data("renderer", function (value) {
        return {"@class": value};
    });

    createInputField({
        cssClasses: "hide StartsWithRegisteredServiceMatchingStrategy",
        labelTitle: "Expected URL",
        name: "registeredServiceMatchingStrategyExpectedUrl",
        paramName: "matchingStrategy.expectedUrl",
        required: false,
        containerId: "editServiceWizardMenuItemMatchingStrategy",
        title: "Define the URL that the requested service must start with."
    });
}

function handleAccessStrategyChange(select) {
    const type = getLastWord($(select).val());
    if (typeof toggleAccessStrategyActivation === "function") {
        toggleAccessStrategyActivation(type);
    }
    $(`#editServiceWizardMenuItemAccessStrategy .${type}`).show();
    $("#editServiceWizardMenuItemAccessStrategy [id$='FieldContainer']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemAccessStrategy [id$='ButtonPanel']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemAccessStrategy [id$='SelectContainer']")
        .not(`.${type}`)
        .not(".always-show")
        .hide();
    $("#editServiceWizardMenuItemAccessStrategy [id$='MapContainer']")
        .not(`.${type}`)
        .hide();

    // Only clear values when not populating from an existing service
    if (!PalantirWizard.populating) {
        $("#editServiceWizardMenuItemAccessStrategy [id$='FieldContainer'] input")
            .val("");
        $("#editServiceWizardMenuItemAccessStrategy [id$='MapContainer'] input")
            .val("");
        resetWizardSwitches("#editServiceWizardMenuItemAccessStrategy");
    }
}

/**
 * The fields of the access strategies that ask an external authorization service, such as Cerbos, Permit.io or
 * Amazon Verified Permissions, and of the strategies that decide whether a surrogate session may access the
 * application.
 */
function createRegisteredServiceExternalAccessStrategies() {
    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "API URL",
        name: "registeredServiceAccessStrategyCerbosApiUrl",
        paramName: "accessStrategy.apiUrl",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the Cerbos policy decision point URL. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Token",
        name: "registeredServiceAccessStrategyCerbosToken",
        paramName: "accessStrategy.token",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the token used to call Cerbos. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Kind",
        name: "registeredServiceAccessStrategyCerbosKind",
        paramName: "accessStrategy.kind",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the kind of resource Cerbos checks. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Scope",
        name: "registeredServiceAccessStrategyCerbosScope",
        paramName: "accessStrategy.scope",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the Cerbos policy scope. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Roles Attribute",
        name: "registeredServiceAccessStrategyCerbosRolesAttribute",
        paramName: "accessStrategy.rolesAttribute",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the attribute that holds the principal's roles. Defaults to <code>memberOf</code>. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Request ID",
        name: "registeredServiceAccessStrategyCerbosRequestId",
        paramName: "accessStrategy.requestId",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the request identifier sent to Cerbos. Supports expression language."
    });

    createInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        labelTitle: "Actions (separated by comma)",
        name: "registeredServiceAccessStrategyCerbosActions",
        paramName: "accessStrategy.actions",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the actions Cerbos must allow, separated by comma."
    }).data("renderer", function (value) {
        return ["java.util.ArrayList", value.split(",").map(v => v.trim()).filter(v => v.length > 0)];
    });

    createMappedInputField({
        cssClasses: "hide CerbosRegisteredServiceAccessStrategy",
        header: "Auxiliary Data",
        containerId: "editServiceWizardMenuItemAccessStrategy",
        keyField: "registeredServiceAccessStrategyCerbosAuxDataName",
        keyLabel: "Name",
        valueField: "registeredServiceAccessStrategyCerbosAuxDataValue",
        valueLabel: "Value",
        containerField: "accessStrategy.auxData"
    });

    createInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        labelTitle: "Access Key",
        name: "registeredServiceAccessStrategyAvpAccessKey",
        paramName: "accessStrategy.credentialAccessKey",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the AWS access key. Supports expression language."
    });

    createInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        labelTitle: "Secret Key",
        name: "registeredServiceAccessStrategyAvpSecretKey",
        paramName: "accessStrategy.credentialSecretKey",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the AWS secret key. Supports expression language."
    });

    createInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        labelTitle: "Region",
        name: "registeredServiceAccessStrategyAvpRegion",
        paramName: "accessStrategy.region",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the AWS region of the policy store. Supports expression language."
    });

    createInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        labelTitle: "Policy Store ID",
        name: "registeredServiceAccessStrategyAvpPolicyStoreId",
        paramName: "accessStrategy.policyStoreId",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the policy store that holds the policies. Supports expression language."
    });

    createInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        labelTitle: "Action ID",
        name: "registeredServiceAccessStrategyAvpActionId",
        paramName: "accessStrategy.actionId",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the action the policies authorize. Supports expression language."
    });

    createMappedInputField({
        cssClasses: "hide AmazonVerifiedPermissionsRegisteredServiceAccessStrategy",
        header: "Context",
        containerId: "editServiceWizardMenuItemAccessStrategy",
        keyField: "registeredServiceAccessStrategyAvpContextName",
        keyLabel: "Name",
        valueField: "registeredServiceAccessStrategyAvpContextValue",
        valueLabel: "Value",
        containerField: "accessStrategy.context"
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "API Key",
        name: "registeredServiceAccessStrategyPermitApiKey",
        paramName: "accessStrategy.apiKey",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the Permit.io API key. Supports expression language."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "PDP Address",
        name: "registeredServiceAccessStrategyPermitPdpAddress",
        paramName: "accessStrategy.pdpAddress",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the Permit.io policy decision point. Defaults to the Permit.io cloud PDP. Supports expression language."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "Action",
        name: "registeredServiceAccessStrategyPermitAction",
        paramName: "accessStrategy.action",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the action Permit.io checks."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "Resource",
        name: "registeredServiceAccessStrategyPermitResource",
        paramName: "accessStrategy.resource",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the resource Permit.io checks."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "Tenant",
        name: "registeredServiceAccessStrategyPermitTenant",
        paramName: "accessStrategy.tenant",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the Permit.io tenant."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "Email Attribute",
        name: "registeredServiceAccessStrategyPermitEmailAttribute",
        paramName: "accessStrategy.emailAttributeName",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the attribute that holds the user's email. Defaults to <code>email</code>."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "First Name Attribute",
        name: "registeredServiceAccessStrategyPermitFirstNameAttribute",
        paramName: "accessStrategy.firstNameAttributeName",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the attribute that holds the user's first name. Defaults to <code>firstname</code>."
    });

    createInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        labelTitle: "Last Name Attribute",
        name: "registeredServiceAccessStrategyPermitLastNameAttribute",
        paramName: "accessStrategy.lastNameAttributeName",
        required: false,
        containerId: "editServiceWizardMenuItemAccessStrategy",
        title: "Specifies the attribute that holds the user's last name. Defaults to <code>lastname</code>."
    });

    createMappedInputField({
        cssClasses: "hide PermitRegisteredServiceAccessStrategy",
        header: "Context",
        containerId: "editServiceWizardMenuItemAccessStrategy",
        keyField: "registeredServiceAccessStrategyPermitContextName",
        keyLabel: "Name",
        valueField: "registeredServiceAccessStrategyPermitContextValue",
        valueLabel: "Value",
        containerField: "accessStrategy.context"
    });

    createMappedInputField({
        cssClasses: "hide SurrogateRegisteredServiceAccessStrategy",
        header: "Surrogate Required Attributes",
        containerId: "editServiceWizardMenuItemAccessStrategy",
        keyField: "registeredServiceAccessStrategySurrogateReqAttrName",
        keyLabel: "Attribute Name",
        valueField: "registeredServiceAccessStrategySurrogateReqAttrValue",
        valueLabel: "Attribute Values",
        containerField: "accessStrategy.surrogateRequiredAttributes",
        multipleValues: true,
        multipleValuesType: "java.util.HashSet"
    });
}

function createRegisteredServiceAccessStrategy() {
    const container = "editServiceWizardMenuItemAccessStrategy";
    const groovy = PalantirDashboardConfiguration.scriptFactoryAvailable();
    const surrogate = CAS_FEATURES.some(feature => feature === "SurrogateAuthentication" || feature.startsWith("SurrogateAuthentication."));
    const input = (strategy, labelTitle, name, param, title, extra = {}) => ({
        cssClasses: `hide ${strategy}`,
        labelTitle,
        name: `registeredServiceAccessStrategy${name}`,
        paramName: `accessStrategy.${param}`,
        title,
        ...extra
    });
    const mapped = (strategy, header, keyField, keyLabel, valueField, valueLabel, param) => ({
        type: "mapped",
        cssClasses: `hide ${strategy}`,
        header,
        keyField: `registeredServiceAccessStrategy${keyField}`,
        keyLabel,
        valueField: `registeredServiceAccessStrategy${valueField}`,
        valueLabel,
        containerField: `accessStrategy.${param}`
    });
    const strategy = (value, text) => ({value, text});

    createWizardFields(container, [
        {
            type: "select",
            cssClasses: "always-show",
            labelTitle: "Type:",
            paramName: "accessStrategy",
            options: [
                {...strategy("org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy", "DEFAULT"), selected: true},
                strategy("org.apereo.cas.services.RemoteEndpointServiceAccessStrategy", "REMOTE"),
                strategy("org.apereo.cas.services.HttpRequestRegisteredServiceAccessStrategy", "HTTP REQUEST"),
                strategy("org.apereo.cas.grouper.services.GrouperRegisteredServiceAccessStrategy", "GROUPER"),
                strategy("org.apereo.cas.services.OpenFGARegisteredServiceAccessStrategy", "OPEN FGA"),
                strategy("org.apereo.cas.services.OpenPolicyAgentRegisteredServiceAccessStrategy", "OPA"),
                strategy("org.apereo.cas.services.PermifyRegisteredServiceAccessStrategy", "PERMIFY"),
                strategy("org.apereo.cas.services.TimeBasedRegisteredServiceAccessStrategy", "TIME BASED"),
                groovy && strategy("org.apereo.cas.services.GroovyRegisteredServiceAccessStrategy", "GROOVY"),
                strategy("org.apereo.cas.services.CerbosRegisteredServiceAccessStrategy", "CERBOS"),
                strategy("org.apereo.cas.permit.PermitRegisteredServiceAccessStrategy", "PERMIT.IO"),
                CAS_FEATURES.some(feature => feature === "Core.aws")
                    && strategy("org.apereo.cas.aws.authz.AmazonVerifiedPermissionsRegisteredServiceAccessStrategy", "AMAZON VERIFIED PERMISSIONS"),
                surrogate && strategy("org.apereo.cas.services.SurrogateRegisteredServiceAccessStrategy", "SURROGATE"),
                surrogate && groovy && strategy("org.apereo.cas.services.GroovySurrogateRegisteredServiceAccessStrategy", "GROOVY SURROGATE"),
                CAS_FEATURES.includes("SCIM") && strategy("org.apereo.cas.scim.v2.access.ScimRegisteredServiceAccessStrategy", "SCIM"),
                CAS_FEATURES.includes("Authorization") && strategy("org.apereo.cas.heimdall.services.HeimdallRegisteredServiceAccessStrategy", "HEIMDALL")
            ].filter(option => option && PalantirDashboardConfiguration.accessStrategyAvailable(option.value)),
            helpText: "Specifies the access strategy for the registered service.",
            changeEventHandlers: "handleAccessStrategyChange",
            renderer: palantirClassRenderer
        },
        input("HttpRequestRegisteredServiceAccessStrategy", "IP Address", "IpAddress", "ipAddress",
            "Specifies the IP address to be used for access strategy."),
        input("HttpRequestRegisteredServiceAccessStrategy", "User Agent", "UserAgent", "userAgent",
            "Specifies the user agent to be used for access strategy."),
        mapped("HttpRequestRegisteredServiceAccessStrategy", "Headers", "HttpRequestHeaderName", "Header Name",
            "HttpRequestHeaderValue", "Header Value", "headers"),
        {
            type: "select",
            cssClasses: "hide GrouperRegisteredServiceAccessStrategy",
            labelTitle: "Group Field:",
            paramName: "accessStrategy.groupField",
            options: [
                {value: "", text: "NAME", selected: true},
                {value: "EXTENSION", text: "EXTENSION"},
                {value: "DISPLAY_NAME", text: "DISPLAY_NAME"},
                {value: "DISPLAY_EXTENSION", text: "DISPLAY_EXTENSION"}
            ],
            helpText: "Specifies the group field to be used when evaluating group membership."
        },
        mapped("GrouperRegisteredServiceAccessStrategy", "Configuration Properties", "GrouperConfigPropName", "Property Name",
            "GrouperConfigPropValue", "Property Value", "configProperties"),
        input("RemoteEndpointServiceAccessStrategy", "URL", "EndpointUrl", "endpointUrl",
            "Specifies the remote endpoint URL to determine access strategy."),
        input("RemoteEndpointServiceAccessStrategy", "Acceptable Response Codes", "EndpointAcceptableResponseCodes", "acceptableResponseCodes",
            "Specifies the acceptable response codes from the remote endpoint to determine access strategy, separated by comma."),
        input("RemoteEndpointServiceAccessStrategy", "HTTP Method", "EndpointHttpMethod", "method",
            "Specifies the HTTP method (i.e. <code>GET, POST, etc</code>) to use when contacting the remote endpoint."),
        mapped("RemoteEndpointServiceAccessStrategy", "Headers", "EndpointHeaderName", "Header Name",
            "EndpointHeaderValue", "Header Value", "headers"),
        groovy && input("GroovyRegisteredServiceAccessStrategy", "Groovy Script", "GroovyScript", "groovyScript",
            "Specifies the Groovy script location, inline or external, to determine access strategy.",
            {groovyEditor: "Access Strategy Groovy Script"}),
        groovy && input("GroovySurrogateRegisteredServiceAccessStrategy", "Groovy Script", "GroovySurrogateScript", "groovyScript",
            "Specifies the Groovy script location, inline or external, that decides whether a surrogate session may access the application.",
            {groovyEditor: "Surrogate Access Strategy Groovy Script"})
    ]);

    createRegisteredServiceExternalAccessStrategies();

    createWizardFields(container, [
        {
            cssClasses: "DefaultRegisteredServiceAccessStrategy",
            labelTitle: "Unauthorized Redirect URL",
            name: "registeredServiceAccessStrategyUnauthorizedRedirectUrl",
            paramName: "accessStrategy.unauthorizedRedirectUrl",
            title: "Specifies the URL to redirect to when access is unauthorized."
        }
    ]);

    CasDiscoveryProfile.fetchIfNeeded()
        .always(async () => {
            const attributes = (cssClasses, header, keyField, valueField, param) => ({
                type: "mapped",
                cssClasses,
                header,
                keyField: `registeredServiceAccessStrategy${keyField}`,
                keyLabel: "Attribute Name",
                valueField: `registeredServiceAccessStrategy${valueField}`,
                valueLabel: "Attribute Value",
                containerField: `accessStrategy.${param}`,
                multipleValues: true,
                multipleValuesType: "java.util.HashSet",
                inclusion: "after"
            });
            createWizardFields("registeredServiceAccessStrategyUnauthorizedRedirectUrlFieldContainer", [
                attributes("DefaultRegisteredServiceAccessStrategy GrouperRegisteredServiceAccessStrategy ScimRegisteredServiceAccessStrategy",
                    "Required Attributes", "ReqAttrName", "ReqAttrValue", "requiredAttributes"),
                attributes("DefaultRegisteredServiceAccessStrategy", "Rejected Attributes", "RejectedAttrName", "RejectedAttrValue", "rejectedAttributes")
            ]);
        });

    const openFga = "OpenFGARegisteredServiceAccessStrategy";
    const opa = "OpenPolicyAgentRegisteredServiceAccessStrategy";
    const permify = "PermifyRegisteredServiceAccessStrategy";
    const timeBased = "TimeBasedRegisteredServiceAccessStrategy";
    createWizardFields(container, [
        input(openFga, "Relation", "OpenFGARelation", "relation",
            "Specifies the OpenFGA relation used to evaluate access permissions."),
        input(openFga, "Object", "OpenFGAObject", "object",
            "Specifies the OpenFGA object against which the relation is evaluated."),
        input(openFga, "API URL", "OpenFGAApiUrl", "apiUrl",
            "Specifies the OpenFGA API endpoint URL. Supports expression language."),
        input(openFga, "Store ID", "OpenFGAStoreId", "storeId",
            "Specifies the OpenFGA store identifier. Supports expression language."),
        input(openFga, "Token", "OpenFGAToken", "token",
            "Specifies the authentication token used to access the OpenFGA API. Supports expression language."),
        input(openFga, "User Type", "OpenFGAUserType", "userType",
            "Specifies the OpenFGA user type to be used when constructing access checks."),
        input(opa, "Decision", "OPADecision", "decision",
            "Specifies the Open Policy Agent decision or policy path used to evaluate access."),
        input(opa, "API URL", "OPAApiUrl", "apiUrl",
            "Specifies the Open Policy Agent API endpoint URL. Supports expression language."),
        input(opa, "Token", "OPAToken", "token",
            "Specifies the authentication token used to access the Open Policy Agent API. Supports expression language."),
        mapped(opa, "Context", "OPAContextAttrName", "Attribute Name", "OPAContextAttrValue", "Attribute Value", "context"),
        input(permify, "API URL", "PermifyApiUrl", "apiUrl",
            "Specifies the Permify API endpoint URL. Supports expression language."),
        input(permify, "Tenant ID", "PermifyTenantId", "tenantId",
            "Specifies the Permify tenant identifier. Supports expression language."),
        input(permify, "Entity Type", "PermifyEntityType", "entityType",
            "Specifies the Permify entity type used in permission evaluation. Supports expression language."),
        input(permify, "Subject Type", "PermifySubjectType", "subjectType",
            "Specifies the Permify subject type used in permission evaluation. Supports expression language."),
        input(permify, "Subject Relation", "PermifySubjectRelation", "subjectRelation",
            "Specifies the relation between the subject and the entity in Permify. Supports expression language."),
        input(permify, "Permission", "PermifyPermission", "permission",
            "Specifies the permission to be evaluated by Permify. Supports expression language."),
        input(permify, "Token", "PermifyToken", "token",
            "Specifies the authentication token used to access the Permify API. Supports expression language."),
        input(`${timeBased} jquery-datepicker`, "Starting Date/Time", "TimeBasedStartingDateTime", "startingDateTime",
            "Specifies the starting date and time from which access is allowed; picking a date starts at midnight. Supports expression language.",
            {data: {dateFormat: "yy-mm-dd'T'00:00:00"}}),
        input(`${timeBased} jquery-datepicker`, "Ending Date/Time", "TimeBasedEndingDateTime", "endingDateTime",
            "Specifies the ending date and time after which access is denied; picking a date ends at the last second of that day. Supports expression language.",
            {data: {dateFormat: "yy-mm-dd'T'23:59:59"}}),
        input(timeBased, "Zone ID", "TimeBasedZoneId", "zoneId",
            "Specifies the time zone identifier used to interpret the starting and ending date/time values. Supports expression language and defaults to UTC.")
    ]);
}

function handleAuthenticationPolicyChange(select) {
    const type = getLastWord($(select).val());
    $(`#editServiceWizardMenuItemAuthenticationPolicy .${type}`).show();
    $("#editServiceWizardMenuItemAuthenticationPolicy [id$='FieldContainer']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemAuthenticationPolicy [id$='ButtonPanel']")
        .not(`.${type}`)
        .hide();
    if (!PalantirWizard.populating) {
        $("#editServiceWizardMenuItemAuthenticationPolicy [id$='FieldContainer'] input")
            .val("");
        resetWizardSwitches("#editServiceWizardMenuItemAuthenticationPolicy");
    }
}

function createRegisteredServiceAuthenticationPolicy() {
    createSelectField({
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        labelTitle: "Type:",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceAuthenticationPolicy",
        paramName: "authenticationPolicy.criteria",
        options: [
            {
                value: "org.apereo.cas.services.AllowedAuthenticationHandlersRegisteredServiceAuthenticationPolicyCriteria",
                text: "ALLOWED",
                selected: true,
                data: {
                    condition: function (value, $input) {
                        return $("#editServiceWizardMenuItemAuthenticationPolicy #registeredServiceAuthenticationPolicyRequiredHandlers").val().length > 0;
                    }
                }
            },
            {
                value: "org.apereo.cas.services.ExcludedAuthenticationHandlersRegisteredServiceAuthenticationPolicyCriteria",
                text: "EXCLUDED",
                data: {
                    condition: function (value, $input) {
                        return $("#editServiceWizardMenuItemAuthenticationPolicy #registeredServiceAuthenticationPolicyExcludedHandlers").val().length > 0;
                    }
                }
            },
            {
                value: "org.apereo.cas.services.AnyAuthenticationHandlerRegisteredServiceAuthenticationPolicyCriteria",
                text: "ANY"
            },
            {
                value: "org.apereo.cas.services.AllAuthenticationHandlersRegisteredServiceAuthenticationPolicyCriteria",
                text: "ALL"
            },
            {
                value: "org.apereo.cas.services.NotPreventedRegisteredServiceAuthenticationPolicyCriteria",
                text: "NOT PREVENTED"
            },
            ...(
                PalantirDashboardConfiguration.scriptFactoryAvailable()
                    ? [{
                        value: "org.apereo.cas.services.GroovyRegisteredServiceAuthenticationPolicyCriteria",
                        text: "GROOVY"
                    }]
                    : []
            ),
            {
                value: "org.apereo.cas.services.RestfulRegisteredServiceAuthenticationPolicyCriteria",
                text: "REST"
            }
        ],
        helpText: "Specifies the authentication strategy for the registered service.",
        changeEventHandlers: "handleAuthenticationPolicyChange"
    }).data("renderer", function (value, $input) {
        const condition = $input.find(`option[value*='${value}']`).data("condition");
        let render = true;
        if (condition && typeof condition === "function") {
            render = condition(value, $input);
        }
        return render ? {"@class": value} : {};
    });

    createInputField({
        cssClasses: "hide RestfulRegisteredServiceAuthenticationPolicyCriteria",
        labelTitle: "URL",
        name: "registeredServiceAuthenticationPolicyRestUrl",
        paramName: "authenticationPolicy.criteria.url",
        required: false,
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        title: "REST Endpoint URL"
    });

    createInputField({
        cssClasses: "hide RestfulRegisteredServiceAuthenticationPolicyCriteria",
        labelTitle: "Basic Auth Username",
        name: "registeredServiceAuthenticationPolicyRestBasicAuthUsername",
        paramName: "authenticationPolicy.criteria.basicAuthUsername",
        required: false,
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        title: "Basic Auth Username"
    });

    createInputField({
        cssClasses: "hide RestfulRegisteredServiceAuthenticationPolicyCriteria",
        labelTitle: "Basic Auth Password",
        name: "registeredServiceAuthenticationPolicyRestBasicAuthPassword",
        paramName: "authenticationPolicy.criteria.basicAuthPassword",
        required: false,
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        title: "Basic Auth Password"
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            cssClasses: "hide GroovyRegisteredServiceAuthenticationPolicyCriteria",
            labelTitle: "Groovy Script",
            name: "registeredServiceAuthenticationPolicyGroovyScript",
            paramName: "authenticationPolicy.criteria.script",
            required: false,
            containerId: "editServiceWizardMenuItemAuthenticationPolicy",
            title: "Groovy Script"
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Authentication Policy Criteria Groovy Script"
        });
    }

    createInputField({
        cssClasses: "AllowedAuthenticationHandlersRegisteredServiceAuthenticationPolicyCriteria",
        labelTitle: "Required Authentication Handler(s)",
        name: "registeredServiceAuthenticationPolicyRequiredHandlers",
        paramName: "authenticationPolicy.requiredAuthenticationHandlers",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceAuthenticationPolicy",
        required: false,
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        title: "Required Authentication Handler(s)"
    })
        .data("renderer", function (value) {
            return ["java.util.HashSet", value.split(",").filter(v => v != null && v !== "")];
        });

    createInputField({
        cssClasses: "hide ExcludedAuthenticationHandlersRegisteredServiceAuthenticationPolicyCriteria",
        labelTitle: "Excluded Authentication Handler(s)",
        name: "registeredServiceAuthenticationPolicyExcludedHandlers",
        paramName: "authenticationPolicy.excludedAuthenticationHandlers",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceAuthenticationPolicy",
        required: false,
        containerId: "editServiceWizardMenuItemAuthenticationPolicy",
        title: "Excluded Authentication Handler(s)"
    })
        .data("renderer", function (value) {
            return ["java.util.HashSet", value.split(",").filter(v => v != null && v !== "")];
        });
}
