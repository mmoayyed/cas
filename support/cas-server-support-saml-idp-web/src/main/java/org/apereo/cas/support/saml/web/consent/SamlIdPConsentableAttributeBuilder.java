package org.apereo.cas.support.saml.web.consent;

import module java.base;
import org.apereo.cas.authentication.attribute.AttributeDefinitionStore;
import org.apereo.cas.consent.CasConsentableAttribute;
import org.apereo.cas.consent.ConsentableAttributeBuilder;
import org.apereo.cas.support.saml.web.idp.profile.builders.attr.SamlIdPAttributeDefinition;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.opensaml.core.xml.schema.XSString;
import org.opensaml.core.xml.schema.XSURI;

/**
 * This is {@link SamlIdPConsentableAttributeBuilder}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@RequiredArgsConstructor
public class SamlIdPConsentableAttributeBuilder implements ConsentableAttributeBuilder {
    private final AttributeDefinitionStore attributeDefinitionStore;

    @Override
    public CasConsentableAttribute build(final CasConsentableAttribute attribute) {
        val result = attributeDefinitionStore.locateAttributeDefinition(defn -> {
            if (defn instanceof final SamlIdPAttributeDefinition samlAttr) {
                return (Strings.CI.equals(samlAttr.getKey(), attribute.getName())
                       || Strings.CI.equals(samlAttr.getUrn(), attribute.getName()))
                          && StringUtils.isNotBlank(samlAttr.getFriendlyName());
            }
            return false;
        });
        if (result.isPresent()) {
            val samlAttr = (SamlIdPAttributeDefinition) result.get();
            attribute.setFriendlyName(samlAttr.getFriendlyName());
        }
        val attributeValues = ObjectUtils.getIfNull(attribute.getValues(), new ArrayList<>());
        attributeValues.replaceAll(attrValue -> switch (attrValue) {
            case final XSString value -> value.getValue();
            case final XSURI value -> value.getURI();
            case final Serializable value -> value;
            default -> attrValue.toString();
        });
        return attribute;
    }
}
