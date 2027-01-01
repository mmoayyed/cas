package org.apereo.cas.grouper;

import module java.base;
import lombok.Builder;

/**
 * This is {@link GrouperPermissionAssignmentsQuery}.
 *
 * @author Misagh Moayyed
 * @param attributeDefinitionName the attribute definition name
 * @param roleName the role name
 * @param roleUuid the role uuid
 * @param subjectAttributeName the subject attribute name
 * @param subjectId the subject id
 * @param subjectIdentifier the subject identifier
 * @param subjectSourceId the subject source id
 * @since 7.2.0
 */
@Builder
public record GrouperPermissionAssignmentsQuery(String attributeDefinitionName, String roleName, String roleUuid,
    String subjectAttributeName, String subjectId, String subjectIdentifier, String subjectSourceId) {
}
