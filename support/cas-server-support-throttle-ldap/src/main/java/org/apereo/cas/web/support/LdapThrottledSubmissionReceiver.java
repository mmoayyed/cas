package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.throttle.ThrottledSubmissionHandlerConfigurationContext;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LdapConnectionFactory;
import org.apereo.cas.util.LdapUtils;
import org.apereo.cas.util.ResourceUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.ldaptive.ReturnAttributes;

/**
 * This is {@link LdapThrottledSubmissionReceiver}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@RequiredArgsConstructor
@Slf4j
public class LdapThrottledSubmissionReceiver implements ThrottledSubmissionReceiver {
    private static final DateTimeFormatter GENERALIZED_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC);
    private final LdapConnectionFactory connectionFactory;

    private final ThrottledSubmissionHandlerConfigurationContext context;

    /**
     * Lock the directory account of the throttled submission's username by writing the account-locked value into
     * the account-locked attribute, or the current time as a generalized time when no value is defined. The search filter is used as configured when it is already enclosed in
     * parentheses or names a script, and enclosed in parentheses otherwise.
     *
     * @param submission the submission
     * @throws Exception the exception
     */
    @Override
    public void receive(final ThrottledSubmission submission) throws Exception {
        val ldapProperties = context.getCasProperties().getAuthn().getThrottle().getLdap();
        if (StringUtils.isBlank(submission.getUsername())) {
            LOGGER.debug("Throttled submission [{}] carries no username to lock in LDAP", submission.getKey());
            return;
        }
        val configuredFilter = StringUtils.trimToEmpty(ldapProperties.getSearchFilter());
        val searchFilter = configuredFilter.startsWith("(") || ResourceUtils.doesResourceExist(configuredFilter)
            ? configuredFilter
            : '(' + configuredFilter + ')';
        val filter = LdapUtils.newLdaptiveSearchFilter(searchFilter, CollectionUtils.wrapList(submission.getUsername()));
        val response = connectionFactory.executeSearchOperation(ldapProperties.getBaseDn(),
            filter, ldapProperties.getPageSize(), ReturnAttributes.NONE.value());
        if (LdapUtils.containsResultEntry(response)) {
            val entry = response.getEntry();
            LOGGER.debug("Locating LDAP entry [{}]", entry);
            val attrMap = new HashMap<String, Set<String>>();
            val lockedValue = StringUtils.defaultIfBlank(ldapProperties.getAccountLockedValue(),
                GENERALIZED_TIME.format(Instant.now(Clock.systemUTC())));
            attrMap.put(ldapProperties.getAccountLockedAttribute(), Set.of(lockedValue));
            connectionFactory.executeModifyOperation(entry.getDn(), CollectionUtils.wrap(attrMap));
        }
    }
}
