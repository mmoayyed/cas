/* The wizard's other sections: properties, contacts, public key, acceptable usage, single sign-on, interrupts, delegated authentication, activation, usernames and expiration. */

function createRegisteredServiceProperties() {
    createMappedInputField({
        containerId: "editServiceWizardMenuItemProperties",
        keyField: "registeredServicePropertyName",
        keyLabel: "Property Name",
        valueField: "registeredServicePropertyValue",
        valueLabel: "Property Value(s) Separated by Comma",
        containerField: "properties",
        valueFieldRenderer: function ($inputKey, $inputValue) {
            return {
                "@class": "org.apereo.cas.services.DefaultRegisteredServiceProperty",
                "values": ["java.util.HashSet", $inputValue.val().split(",")]
            };
        }
    });
}

function createRegisteredServiceContacts(index) {
    const details = ["name", "email", "phone", "department", "type"];
    details.forEach(detail => {
        createInputField({
            labelTitle: capitalize(detail),
            name: `registeredServiceContact${capitalize(detail)}${index}`,
            paramName: `contacts`,
            required: false,
            containerId: `registeredServiceContact${index}-tab`,
            title: `Specify the contact's ${detail}`
        })
            .data("renderer", function (value, $input, serviceDefinition) {
                return ["java.util.ArrayList", []];
            })
            .data("beforeGenerate", function ($input, serviceDefinition) {
                if ($input.val().length > 0) {
                    const slots = wizardContactSlots.get(serviceDefinition) ?? new Map();
                    wizardContactSlots.set(serviceDefinition, slots);
                    const contact = slots.get(index) ?? {"@class": "org.apereo.cas.services.DefaultRegisteredServiceContact"};
                    contact[detail] = $input.val();
                    slots.set(index, contact);
                }
            })
        ;
    });

}

function createRegisteredServicePublicKey() {
    createInputField({
        paramType: "org.apereo.cas.services.RegisteredServicePublicKeyImpl",
        labelTitle: "Public Key Location",
        name: "registeredServicePublicKeyLocation",
        paramName: "publicKey.location",
        required: false,
        containerId: "editServiceWizardMenuItemPublicKey",
        title: "Specifies the location of the public key used for encrypting attributes or the username."
    });

    createInputField({
        paramType: "org.apereo.cas.services.RegisteredServicePublicKeyImpl",
        labelTitle: "Algorithm",
        name: "registeredServicePublicKeyAlgorithm",
        paramName: "publicKey.algorithm",
        required: false,
        containerId: "editServiceWizardMenuItemPublicKey",
        title: "Specifies the algorithm used with the public key (i.e. <code>RSA</code>)."
    });
}

function createRegisteredServiceAcceptableUsagePolicy() {
    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceAcceptableUsagePolicy",
        labelTitle: "Message Code",
        name: "registeredServiceAUPMessageCode",
        paramName: "acceptableUsagePolicy.messageCode",
        required: false,
        containerId: "editServiceWizardMenuItemAUP",
        title: "Specifies the message code to be shown to the user for the acceptable usage policy."
    });
    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceAcceptableUsagePolicy",
        labelTitle: "Text",
        name: "registeredServiceAUPText",
        paramName: "acceptableUsagePolicy.text",
        required: false,
        containerId: "editServiceWizardMenuItemAUP",
        title: "Specifies the text to be shown to the user for the acceptable usage policy."
    });
}

function handleSsoParticipationPolicyChange(select) {
    let type = getLastWord($(select).val());
    if (type.length === 0) {
        type = "DefaultRegisteredServiceSingleSignOnParticipationPolicy";
    }
    $(`#editServiceWizardMenuItemSSOParticipationPolicy .${type}`).show();
    $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='FieldContainer']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='MapContainer']")
        .not(`.${type}`)
        .hide();
    $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='SelectContainer']")
        .not(`.${type}`)
        .not(".always-show")
        .hide();
    $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='ButtonPanel']")
        .not(`.${type}`)
        .hide();

    // Only clear values when not populating from an existing service
    if (!PalantirWizard.populating) {
        $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='FieldContainer'] input")
            .val("");
        $("#editServiceWizardMenuItemSSOParticipationPolicy [id$='MapContainer'] input")
            .val("");
        resetWizardSwitches("#editServiceWizardMenuItemSSOParticipationPolicy");
    }
}

function createRegisteredServiceSsoParticipationPolicy() {
    createSelectField({
        cssClasses: "always-show",
        containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
        labelTitle: "SSO Participation Policy:",
        paramName: "singleSignOnParticipationPolicy",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceSingleSignOnParticipationPolicy",
        options: [
            {value: "", text: "DEFAULT", selected: true},
            {
                value: "org.apereo.cas.services.AttributeBasedRegisteredServiceSingleSignOnParticipationPolicy",
                text: "ATTRIBUTES"
            },
            {
                value: "org.apereo.cas.services.LastUsedTimeRegisteredServiceSingleSignOnParticipationPolicy",
                text: "LAST USED"
            },
            {
                value: "org.apereo.cas.services.AuthenticationDateRegisteredServiceSingleSignOnParticipationPolicy",
                text: "AUTHENTICATION DATE"
            },
            {
                value: "org.apereo.cas.services.NeverRegisteredServiceSingleSignOnParticipationPolicy",
                text: "NEVER",
                data: {
                    markerClass: true
                }
            },
            ...(
                PalantirDashboardConfiguration.scriptFactoryAvailable()
                    ? [{
                        value: "org.apereo.cas.services.GroovyRegisteredServiceSingleSignOnParticipationPolicy",
                        text: "GROOVY"
                    }]
                    : []
            )
        ],
        helpText: "Specifies the single sign-on participation policy for the registered service.",
        changeEventHandlers: "handleSsoParticipationPolicyChange"
    }).data("renderer", function (value) {
        return {"@class": value};
    });

    createInputField({
        cssClasses: "hide LastUsedTimeRegisteredServiceSingleSignOnParticipationPolicy AuthenticationDateRegisteredServiceSingleSignOnParticipationPolicy",
        labelTitle: "Time Unit (i.e. SECONDS, MINUTES, HOURS, DAYS)",
        name: "registeredServiceSSOParticipationTimeUnit",
        paramName: "singleSignOnParticipationPolicy.timeUnit",
        required: false,
        containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
        title: "Specifies the time unit for the SSO participation policy (i.e <code>SECONDS, MINUTES, HOURS, DAYS</code>)."
    });

    createInputField({
        cssClasses: "hide LastUsedTimeRegisteredServiceSingleSignOnParticipationPolicy AuthenticationDateRegisteredServiceSingleSignOnParticipationPolicy",
        labelTitle: "Time Value",
        dataType: "number",
        name: "registeredServiceSSOParticipationTimeValue",
        paramName: "singleSignOnParticipationPolicy.timeValue",
        required: false,
        containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
        title: "Specifies the time value for the SSO participation policy."
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            cssClasses: "hide GroovyRegisteredServiceSingleSignOnParticipationPolicy",
            labelTitle: "Groovy Script",
            name: "registeredServiceSSOParticipationGroovyValue",
            paramName: "singleSignOnParticipationPolicy.groovyScript",
            required: false,
            containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
            title: "Specifies the Groovy script location, inline or external, to be used to generate the username."
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Single Sign-On Participation Policy Groovy Script"
        });
    }

    createSelectField({
        cssClasses: "DefaultRegisteredServiceSingleSignOnParticipationPolicy",
        containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
        labelTitle: "Create Cookie on Renewed Authentications:",
        paramName: "singleSignOnParticipationPolicy.createCookieOnRenewedAuthentication",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceSingleSignOnParticipationPolicy",
        options: [
            {value: "", text: "UNDEFINED", selected: true},
            {value: "TRUE", text: "TRUE"},
            {value: "FALSE", text: "FALSE"}
        ],
        helpText: "Specifies whether to create the SSO cookie on renewed authentications for non-SSO-participating applications"
    });

    createMappedInputField({
        cssClasses: "hide AttributeBasedRegisteredServiceSingleSignOnParticipationPolicy",
        header: "Attributes",
        containerId: "editServiceWizardMenuItemSSOParticipationPolicy",
        keyField: "registeredServiceSSOParticipationAttrName",
        keyLabel: "Attribute Name",
        valueField: "registeredServiceSSOParticipationAttrValue",
        valueLabel: "Attribute Value",
        containerField: "singleSignOnParticipationPolicy.attributes",
        multipleValues: true
    });
}

function createRegisteredServiceWebflowInterruptPolicy() {
    createSelectField({
        containerId: "editServiceWizardMenuItemWebflowInterruptPolicy",
        labelTitle: "Force Execution:",
        paramName: "webflowInterruptPolicy.forceExecution",
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceWebflowInterruptPolicy",
        options: [
            {value: "", text: "UNDEFINED", selected: true},
            {value: "TRUE", text: "TRUE"},
            {value: "FALSE", text: "FALSE"}
        ],
        helpText: "Specifies whether to force execution of the webflow interrupt policy."
    });

    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceWebflowInterruptPolicy",
        labelTitle: "Only for Users with Attribute (pattern)",
        name: "registeredServiceWebflowInterruptPolicyAttributeName",
        paramName: "webflowInterruptPolicy.attributeName",
        required: false,
        containerId: "editServiceWizardMenuItemWebflowInterruptPolicy",
        title: "Interrupt only users with an attribute whose name matches this pattern, and whose value matches the value pattern."
    });

    createInputField({
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceWebflowInterruptPolicy",
        labelTitle: "And Attribute Value (pattern)",
        name: "registeredServiceWebflowInterruptPolicyAttributeValue",
        paramName: "webflowInterruptPolicy.attributeValue",
        required: false,
        containerId: "editServiceWizardMenuItemWebflowInterruptPolicy",
        title: "Interrupt only users with a value of the attribute that matches this pattern; both the name and the value must be set."
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            paramType: "org.apereo.cas.services.DefaultRegisteredServiceWebflowInterruptPolicy",
            labelTitle: "Groovy Script",
            name: "registeredServiceWebflowInterruptPolicyGroovyScript",
            paramName: "webflowInterruptPolicy.groovyScript",
            required: false,
            containerId: "editServiceWizardMenuItemWebflowInterruptPolicy",
            title: "A Groovy script, inline or external, given the attributes, username, application and service; the user is not interrupted when it returns false."
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Webflow Interrupt Policy Groovy Script"
        });
    }
}

/**
 * Show the fields of the chosen type of a policy and hide those of the other types. When the operator chooses the
 * type, rather than a definition filling it in, the fields are also emptied and the switches put back, so the
 * settings of another type are not saved with it.
 *
 * @param containerSelector the section that holds the policy's fields
 * @param select the list that chooses the policy's type
 */
function showWizardPolicyType(containerSelector, select) {
    const container = $(containerSelector);
    const type = getLastWord($(select).val()) || "UNDEFINED";
    hideElements(container.find("[id$='FieldContainer'], [id$='SelectContainer'], [id$='SwitchButtonPanel'], [id$='MapContainer']")
        .not(".always-show")
        .not(`.${type}`));
    showElements(container.find(`.${type}`));
    if (!PalantirWizard.populating) {
        container.find("[id$='FieldContainer'] input, [id$='MapContainer'] input").val("");
        resetWizardSwitches(container);
    }
}

function handleDelegatedAuthenticationPolicyChange(select) {
    showWizardPolicyType("#editServiceWizardMenuItemDelegatedAuthenticationPolicy", select);
}

/**
 * The delegated authentication policy of the access strategy: which external identity providers the application's
 * users may sign in with, whether any may be used when none is listed, whether the listed provider is used
 * exclusively, and a Groovy script that picks the provider.
 */
function createRegisteredServiceDelegatedAuthenticationPolicy() {
    const containerId = "editServiceWizardMenuItemDelegatedAuthenticationPolicy";
    const policy = "org.apereo.cas.services.DefaultRegisteredServiceDelegatedAuthenticationPolicy";
    createSelectField({
        cssClasses: "always-show",
        containerId: containerId,
        labelTitle: "Policy:",
        id: "registeredServiceDelegatedAuthenticationPolicyType",
        paramName: "accessStrategy.delegatedAuthenticationPolicy",
        options: [
            {value: "", text: "UNDEFINED", selected: true},
            {value: policy, text: "DEFAULT"}
        ],
        helpText: "Choose DEFAULT to limit the external identity providers this application may use.",
        changeEventHandlers: "handleDelegatedAuthenticationPolicyChange"
    }).data("renderer", function (value) {
        return {"@class": value};
    });

    createInputField({
        cssClasses: "hide DefaultRegisteredServiceDelegatedAuthenticationPolicy",
        paramType: policy,
        labelTitle: "Allowed Identity Providers (separated by comma)",
        name: "registeredServiceDelegatedAuthenticationAllowedProviders",
        paramName: "accessStrategy.delegatedAuthenticationPolicy.allowedProviders",
        required: false,
        containerId: containerId,
        title: "The names of the external identity providers this application's users may sign in with."
    }).data("renderer", function (value) {
        return ["java.util.ArrayList", value.split(",").map(entry => entry.trim()).filter(entry => entry.length > 0)];
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            cssClasses: "hide DefaultRegisteredServiceDelegatedAuthenticationPolicy",
            paramType: policy,
            labelTitle: "Provider Selection Groovy Script",
            name: "registeredServiceDelegatedAuthenticationSelectionStrategy",
            paramName: "accessStrategy.delegatedAuthenticationPolicy.selectionStrategy",
            required: false,
            containerId: containerId,
            title: "A Groovy script, inline or external, given the request, service, application and the available providers, that returns the provider to redirect to."
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Delegated Authentication Provider Selection Groovy Script"
        });
    }
}

function handleAccessStrategyActivationCriteriaChange(select) {
    showWizardPolicyType("#editServiceWizardMenuItemAccessStrategyActivation", select);
}

/**
 * Whether the access strategy's activation can be chosen: only the default access strategy checks required and
 * rejected attributes, so only it has activation criteria. Choosing another type of access strategy puts the
 * activation back to undefined.
 *
 * @param type the short name of the chosen access strategy type
 */
function toggleAccessStrategyActivation(type) {
    const header = $("#registeredServiceAccessStrategyActivation");
    if (type === "DefaultRegisteredServiceAccessStrategy") {
        showElements(header);
    } else {
        hideElements(header);
        if (!PalantirWizard.populating) {
            const select = $("#editServiceWizardMenuItemAccessStrategyActivation select[data-param-name='accessStrategy.activationCriteria']");
            select.val("");
            if (select.selectmenu("instance")) {
                select.selectmenu("refresh");
            }
            handleAccessStrategyActivationCriteriaChange(select);
        }
    }
    RegisteredServiceSections.refresh?.();
}

/**
 * The activation criteria of the default access strategy: when it checks its required and rejected attributes, by
 * the user's attributes or a Groovy script, and whether access is granted when it does not.
 */
function createRegisteredServiceAccessStrategyActivationCriteria() {
    const containerId = "editServiceWizardMenuItemAccessStrategyActivation";
    const byAttributes = "org.apereo.cas.services.AttributeBasedRegisteredServiceAccessStrategyActivationCriteria";
    const byScript = "org.apereo.cas.services.GroovyRegisteredServiceAccessStrategyActivationCriteria";
    createSelectField({
        cssClasses: "always-show",
        containerId: containerId,
        labelTitle: "Activation:",
        id: "registeredServiceAccessStrategyActivationCriteria",
        paramName: "accessStrategy.activationCriteria",
        options: [
            {value: "", text: "ALWAYS", selected: true},
            {value: byAttributes, text: "ATTRIBUTES"},
            ...(PalantirDashboardConfiguration.scriptFactoryAvailable() ? [{value: byScript, text: "GROOVY"}] : [])
        ],
        helpText: "Specifies when the access strategy checks its required and rejected attributes.",
        changeEventHandlers: "handleAccessStrategyActivationCriteriaChange"
    }).data("renderer", function (value) {
        return {"@class": value};
    });

    createSelectField({
        cssClasses: "hide AttributeBasedRegisteredServiceAccessStrategyActivationCriteria",
        containerId: containerId,
        labelTitle: "Operator:",
        id: "registeredServiceAccessStrategyActivationOperator",
        paramName: "accessStrategy.activationCriteria.operator",
        options: [
            {value: "AND", text: "AND: Every Attribute Must Match", selected: true},
            {value: "OR", text: "OR: Any Attribute May Match"}
        ],
        helpText: "Specifies how the attributes below are combined."
    });

    createMappedInputField({
        cssClasses: "hide AttributeBasedRegisteredServiceAccessStrategyActivationCriteria",
        header: "Activating Attributes",
        containerId: containerId,
        keyField: "registeredServiceAccessStrategyActivationAttrName",
        keyLabel: "Attribute Name",
        valueField: "registeredServiceAccessStrategyActivationAttrValue",
        valueLabel: "Attribute Values (separated by comma)",
        containerField: "accessStrategy.activationCriteria.requiredAttributes",
        multipleValues: true
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            cssClasses: "hide GroovyRegisteredServiceAccessStrategyActivationCriteria",
            paramType: byScript,
            labelTitle: "Groovy Script",
            name: "registeredServiceAccessStrategyActivationGroovyScript",
            paramName: "accessStrategy.activationCriteria.groovyScript",
            required: false,
            containerId: containerId,
            title: "A Groovy script, inline or external, that returns true when the access strategy should check its attributes."
        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Access Strategy Activation Groovy Script"
        });
    }
}

function handleUsernameAttributeProviderChange(select) {
    const type = getLastWord($(select).val());
    showElements($(`#editServiceWizardMenuItemUsernameAttribute .${type}`));
    hideElements($("#editServiceWizardMenuItemUsernameAttribute [id$='FieldContainer']")
        .not(`.${type}`)
        .not(".always-show")
        .not(".DefaultRegisteredServiceUsernameProvider"));
    hideElements($("#editServiceWizardMenuItemUsernameAttribute [id$='SelectContainer']")
        .not(`.${type}`)
        .not(".always-show")
        .not(".DefaultRegisteredServiceUsernameProvider"));

    if (!PalantirWizard.populating) {
        $("#editServiceWizardMenuItemUsernameAttribute [id$='FieldContainer'] input")
            .val("");
        PalantirWizardPersistentId.generatorType = null;
    }

    const hideDefaults = $(select).find(":selected").data("hideDefaults");
    if (hideDefaults) {
        hideElements($("#editServiceWizardMenuItemUsernameAttribute .DefaultRegisteredServiceUsernameProvider"));
    } else {
        showElements($("#editServiceWizardMenuItemUsernameAttribute .DefaultRegisteredServiceUsernameProvider"));
    }
}

/**
 * The persistent identifier generator of the application the wizard opened.
 */
class PalantirWizardPersistentId {
    /**
     * The type of the persistent identifier generator of the application the wizard opened, so that saving keeps it
     * rather than replacing it with the default type of the username provider. It is forgotten when the operator
     * chooses another username provider, and when the wizard opens.
     */
    static generatorType = null;
}

/**
 * One setting of the username provider's persistent identifier generator, with the generator's type: the type of the
 * opened application's generator, otherwise the pairwise generator for OpenID Connect pairwise identifiers and the
 * Shibboleth-compatible generator for anonymous ones.
 *
 * @param property the generator's setting
 * @param value the field's text
 * @returns {object} the generator, holding that setting
 */
function renderWizardPersistentIdGenerator(property, value) {
    const provider = getLastWord($("#registeredServiceUsernameAttributeProvider").val());
    const type = PalantirWizardPersistentId.generatorType ?? (provider === "PairwiseOidcRegisteredServiceUsernameAttributeProvider"
        ? "org.apereo.cas.authentication.principal.OidcPairwisePersistentIdGenerator"
        : "org.apereo.cas.authentication.principal.ShibbolethCompatiblePersistentIdGenerator");
    return {"@class": type, [property]: value.trim()};
}

/**
 * Read one setting of the opened application's persistent identifier generator, noting the generator's type.
 *
 * @param property the generator's setting
 * @param generator the generator, if the application has one
 * @returns {string|undefined} the setting's value
 */
function readWizardPersistentIdGenerator(property, generator) {
    PalantirWizardPersistentId.generatorType = generator?.["@class"] ?? null;
    return generator?.[property];
}

function createRegisteredServiceUsernameAttributeProvider() {
    createSelectField({
        cssClasses: "always-show",
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        labelTitle: "Type:",
        paramName: "usernameAttributeProvider",
        options: [
            {
                value: "org.apereo.cas.services.DefaultRegisteredServiceUsernameProvider",
                text: "DEFAULT",
                selected: true
            },
            {
                value: "org.apereo.cas.services.StaticRegisteredServiceUsernameProvider",
                text: "STATIC",
                data: {
                    hideDefaults: true
                }
            },
            {
                value: "org.apereo.cas.services.AnonymousRegisteredServiceUsernameAttributeProvider",
                text: "ANONYMOUS",
                data: {
                    hideDefaults: true,
                    markerClass: true
                }
            },
            ...(
                PalantirDashboardConfiguration.scriptFactoryAvailable()
                    ? [{
                        value: "org.apereo.cas.services.GroovyRegisteredServiceUsernameProvider",
                        text: "GROOVY"
                    }]
                    : []
            ),

            {
                value: "org.apereo.cas.services.PrincipalAttributeRegisteredServiceUsernameProvider",
                text: "PRINCIPAL ATTRIBUTE"
            }
        ],
        helpText: "Specifies the strategy to determine the username attribute.",
        changeEventHandlers: "handleUsernameAttributeProviderChange"
    }).data("renderer", function (value) {
        return {"@class": value};
    });

    createInputField({
        cssClasses: "hide StaticRegisteredServiceUsernameProvider",
        labelTitle: "Value",
        name: "registeredServiceUsernameAttributeStaticValue",
        paramName: "usernameAttributeProvider.value",
        required: false,
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        title: "Specifies the static value to be used as the username."
    });

    if (PalantirDashboardConfiguration.scriptFactoryAvailable()) {
        const scriptInput = createInputField({
            cssClasses: "hide GroovyRegisteredServiceUsernameProvider",
            labelTitle: "Groovy Script",
            name: "registeredServiceUsernameAttributeGroovyValue",
            paramName: "usernameAttributeProvider.groovyScript",
            required: false,
            containerId: "editServiceWizardMenuItemUsernameAttribute",
            title: "Specifies the Groovy script location, inline or external, to be used to generate the username."

        });
        attachPalantirGroovyEditorButton({
            target: scriptInput,
            title: "Username Attribute Provider Groovy Script"
        });
    }

    createInputField({
        cssClasses: "DefaultRegisteredServiceUsernameProvider",
        labelTitle: "Scope",
        name: "registeredServiceUsernameAttributeScope",
        paramName: "usernameAttributeProvider.scope",
        required: false,
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        title: "Specifies the scope to be appended to the username."
    });

    CasDiscoveryProfile.fetchIfNeeded()
        .always(async () => {
            const options = CasDiscoveryProfile.availableAttributes().map(attr => ({
                value: attr,
                text: attr
            }));
            createMultiSelectField({
                cssClasses: "hide PrincipalAttributeRegisteredServiceUsernameProvider",
                singleSelect: true,
                containerId: "registeredServiceUsernameAttributeScopeFieldContainer",
                labelTitle: "Username Attribute:",
                paramName: "usernameAttributeProvider.usernameAttribute",
                title: "Specifies the principal attribute to be used as the username.",
                options: options,
                allowCreateOption: true,
                inclusion: "before"
            });

        });

    createInputField({
        cssClasses: "DefaultRegisteredServiceUsernameProvider",
        labelTitle: "Remove Pattern",
        name: "registeredServiceUsernameAttributeRemovePattern",
        paramName: "usernameAttributeProvider.removePattern",
        required: false,
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        title: "Specifies a regex pattern to remove from the username."
    }).after($(`
       <button class="mdc-button mdc-button--unelevated mdc-input-group-append mdc-icon-button mr-2" 
                type="button">
            <i class="mdi mdi-check-circle" aria-hidden="true"></i>
            <span class="sr-only">Validate</span>
        </button>
    `).on("click", function () {
        validatePattern(this, "#registeredServiceUsernameAttributeRemovePattern");
    }));

    createSelectField({
        cssClasses: "DefaultRegisteredServiceUsernameProvider",
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        labelTitle: "Canonicalization Mode:",
        paramName: "usernameAttributeProvider.canonicalizationMode",
        options: [
            {
                value: "",
                text: "NONE",
                selected: true
            },
            {
                value: "UPPER",
                text: "UPPER"
            },
            {
                value: "LOWER",
                text: "LOWER"
            }
        ],
        helpText: "Specifies the canonicalization mode for the username."
    });

    const generatorProviders = "PairwiseOidcRegisteredServiceUsernameAttributeProvider AnonymousRegisteredServiceUsernameAttributeProvider";
    createInputField({
        cssClasses: `hide ${generatorProviders}`,
        labelTitle: "Salt",
        name: "registeredServiceUsernameAttributeGeneratorSalt",
        paramName: "usernameAttributeProvider.persistentIdGenerator",
        required: false,
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        title: "Specifies the salt used to generate persistent or pairwise identifiers. A random salt is used when left blank."
    }).data("renderer", value => renderWizardPersistentIdGenerator("salt", value))
        .data("reader", generator => readWizardPersistentIdGenerator("salt", generator));

    createInputField({
        cssClasses: `hide ${generatorProviders}`,
        labelTitle: "Attribute",
        name: "registeredServiceUsernameAttributeGeneratorAttribute",
        paramName: "usernameAttributeProvider.persistentIdGenerator",
        required: false,
        containerId: "editServiceWizardMenuItemUsernameAttribute",
        title: "Specifies the attribute whose value, instead of the principal id, the identifier is computed from."
    }).data("renderer", value => renderWizardPersistentIdGenerator("attribute", value))
        .data("reader", generator => readWizardPersistentIdGenerator("attribute", generator));
}

function createRegisteredServiceExpirationPolicy() {
    createInputField({
        cssClasses: "jquery-datepicker",
        data: {dateFormat: "yy-mm-dd"},
        paramType: "org.apereo.cas.services.DefaultRegisteredServiceExpirationPolicy",
        labelTitle: "Expiration Date",
        name: "registeredServiceExpirationPolicyExpirationDate",
        paramName: "expirationPolicy.expirationDate",
        required: false,
        containerId: "editServiceWizardMenuItemExpirationPolicy",
        title: "Specifies the expiration date for the registered service in the format YYYY-MM-DD."
    });
}

/**
 * The SCIM Provisioning section: the SCIM server an application provisions its users to, and its credentials, kept
 * as the application's SCIM properties, with a check that CAS can reach and sign in to the server. The section owns
 * those properties: they are written from its fields and left out of the Properties section.
 */
class PalantirWizardScim {
    static FIELDS = Object.freeze([
        {property: "scimTarget", name: "registeredServiceScimTarget", label: "SCIM Server URL", type: "url",
            title: "The address of the SCIM server users of this application are provisioned to, such as https://scim.example.org/scim/v2."},
        {property: "scimUsername", name: "registeredServiceScimUsername", label: "Username", type: "text",
            title: "The user name CAS signs in to the SCIM server with, using basic authentication."},
        {property: "scimPassword", name: "registeredServiceScimPassword", label: "Password", type: "password",
            title: "The password CAS signs in to the SCIM server with, using basic authentication."},
        {property: "scimOAuthToken", name: "registeredServiceScimOAuthToken", label: "OAuth Token", type: "password",
            title: "The bearer token CAS sends to the SCIM server. Leave the fields empty to use the global SCIM settings."}
    ]);

    static PROPERTY_CLASS = "org.apereo.cas.services.DefaultRegisteredServiceProperty";

    /**
     * Draw the section's fields, the Test Connection button and the place its result goes.
     */
    static create() {
        PalantirWizardScim.FIELDS.forEach(field => {
            createInputField({
                labelTitle: field.label,
                name: field.name,
                required: false,
                dataType: field.type,
                containerId: "editServiceWizardMenuItemScim",
                title: field.title
            }).data("beforeGenerate", ($input, serviceDefinition) =>
                PalantirWizardScim.write(serviceDefinition, field.property, String($input.val() ?? "").trim()));
        });
        $("#editServiceWizardMenuItemScim").append(palantirHtml`
            <div class="palantir-scim-connection">
                <button type="button" class="palantir-button" id="registeredServiceScimTestConnection" data-palantir-write="scim">
                    <i class="mdi mdi-lan-connect" aria-hidden="true"></i>Test Connection
                </button>
                <div id="registeredServiceScimConnectionResult" role="status" aria-live="polite"></div>
            </div>`);
        $("#registeredServiceScimTestConnection").off("click").on("click", () => PalantirWizardScim.testConnection());
    }

    /**
     * Put one SCIM property into the definition, or take it out when its field is empty.
     *
     * @param serviceDefinition the definition being generated
     * @param property the property name
     * @param value the field's value
     */
    static write(serviceDefinition, property, value) {
        if (value.length > 0) {
            serviceDefinition.properties ??= {"@class": "java.util.TreeMap"};
            serviceDefinition.properties[property] = {
                "@class": PalantirWizardScim.PROPERTY_CLASS,
                "values": ["java.util.HashSet", [value]]
            };
        } else if (serviceDefinition.properties) {
            delete serviceDefinition.properties[property];
            if (Object.keys(serviceDefinition.properties).every(key => key === "@class")) {
                delete serviceDefinition.properties;
            }
        }
    }

    /**
     * Fill the section's fields from a definition and hand back the definition without the SCIM properties, so the
     * Properties section does not show them a second time.
     *
     * @param serviceDefinition the definition the wizard opens
     * @returns {object} the definition, without the SCIM properties
     */
    static take(serviceDefinition) {
        const properties = serviceDefinition?.properties;
        PalantirWizardScim.FIELDS.forEach(field => {
            const values = properties?.[field.property]?.values;
            const value = Array.isArray(values) ? [].concat(values[1] ?? []).join(",") : "";
            const $input = $(`#${field.name}`).val(value);
            if (value.length > 0) {
                PalantirWizardFieldValues.floatMdcTextFieldLabel($input);
            }
        });
        $("#registeredServiceScimConnectionResult").empty();
        if (!properties || typeof properties !== "object") {
            return serviceDefinition;
        }
        const kept = Object.fromEntries(Object.entries(properties)
            .filter(([key]) => !PalantirWizardScim.FIELDS.some(field => field.property === key)));
        const copy = {...serviceDefinition, properties: kept};
        if (Object.keys(kept).every(key => key === "@class")) {
            delete copy.properties;
        }
        return copy;
    }

    /**
     * Ask CAS whether it can reach and sign in to the SCIM server with the values as typed, and show what the server
     * supports. Fields left empty use the global SCIM settings; global credentials are only used with the global server.
     *
     * @returns {Promise<void>} resolved once the result is shown
     */
    static async testConnection() {
        const result = $("#registeredServiceScimConnectionResult")
            .html("<p class=\"palantir-scim-connection__note\">Testing the connection…</p>");
        const button = $("#registeredServiceScimTestConnection").prop("disabled", true);
        const value = name => String($(`#${name}`).val() ?? "").trim() || null;
        try {
            const report = await $.ajax({
                url: `${CasActuatorEndpoints.scim()}/connection`,
                type: "POST",
                contentType: "application/json",
                dataType: "json",
                data: JSON.stringify({
                    target: value("registeredServiceScimTarget"),
                    username: value("registeredServiceScimUsername"),
                    password: value("registeredServiceScimPassword"),
                    oauthToken: value("registeredServiceScimOAuthToken")
                })
            });
            result.html(PalantirWizardScim.render(report));
        } catch (xhr) {
            result.html(palantirHtml`<p class="palantir-scim-connection__note is-error">${
                xhr?.status ? `CAS could not test the connection: the endpoint answered ${xhr.status}.` : "CAS could not be reached."}</p>`);
        } finally {
            button.prop("disabled", false);
        }
    }

    /**
     * Draw the outcome of a connection test: whether CAS reached and signed in to the server, and what it supports.
     *
     * @param report the outcome as the SCIM endpoint reports it
     * @returns {string} the markup
     */
    static render(report) {
        const connected = report.reachable && report.authenticated;
        const headline = !report.reachable
            ? `Could Not Reach ${report.target || "the SCIM Server"}`
            : report.authenticated ? "Connected and Authenticated" : "Reached, but Not Signed In";
        const detail = [report.latency === undefined ? null : `${report.latency} ms`,
            report.status ? `status ${report.status}` : null].filter(Boolean).join(" · ");
        const capabilities = report.capabilities;
        const features = capabilities ? [
            ["Patch", capabilities.patch],
            ["Filter", capabilities.filter, capabilities.filterMaxResults ? `max ${capabilities.filterMaxResults}` : null],
            ["Bulk", capabilities.bulk],
            ["Sort", capabilities.sort],
            ["ETag", capabilities.etag],
            ["Cursor Paging", capabilities.cursorPagination, "RFC 9865"]
        ] : [];
        const caps = features.map(([name, supported, note]) => palantirHtml`
            <div class="palantir-scim-connection__cap">
                <b>${name}</b><span class="${supported ? "is-yes" : "is-no"}">${supported ? "Supported" : "Not Supported"}</span>${
                    supported && note && palantirHtml` · ${note}`}
            </div>`);
        const summary = [
            report.resourceTypes?.length > 0 ? `Resource types: ${report.resourceTypes.join(", ")}` : null,
            capabilities?.authenticationSchemes?.length > 0 ? `Authentication schemes: ${capabilities.authenticationSchemes.join(", ")}` : null
        ].filter(Boolean).join(" · ");
        return palantirHtml`
            <div class="palantir-scim-connection__result ${connected ? "is-connected" : "is-failed"}">
                <div class="palantir-scim-connection__head">
                    <i class="mdi ${connected ? "mdi-check-circle-outline" : "mdi-alert-circle-outline"}" aria-hidden="true"></i>
                    <span>${headline}</span>
                    ${detail && palantirHtml`<small>${detail}</small>`}
                </div>
                ${report.error && palantirHtml`<p class="palantir-scim-connection__note is-error">${report.error}</p>`}
                ${features.length > 0 && palantirHtml`<div class="palantir-scim-connection__caps">${caps}</div>`}
                ${summary.length > 0 && palantirHtml`<p class="palantir-scim-connection__note">${summary}</p>`}
            </div>`;
    }
}

function createRegisteredServiceScim() {
    PalantirWizardScim.create();
}
