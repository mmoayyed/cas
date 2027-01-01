package org.apereo.cas.authentication;

import module java.base;
import lombok.Builder;
import lombok.With;

/**
 * This is {@link AttributeMappingRequest}.
 *
 * @author Misagh Moayyed
 * @param attributeName the attribute allowed for release
 * @param mappedAttributeName the name, or script, it is mapped to
 * @param resolvedAttributes the attributes resolved so far; none when left out
 * @param attributeValue the values of the attribute; none when left out
 * @since 6.6.0
 */
@Builder
@With
public record AttributeMappingRequest(String attributeName, String mappedAttributeName,
    Map<String, List<Object>> resolvedAttributes, List<Object> attributeValue) {
    public AttributeMappingRequest {
        resolvedAttributes = Objects.requireNonNullElseGet(resolvedAttributes, TreeMap::new);
        attributeValue = Objects.requireNonNullElseGet(attributeValue, ArrayList::new);
    }
}
