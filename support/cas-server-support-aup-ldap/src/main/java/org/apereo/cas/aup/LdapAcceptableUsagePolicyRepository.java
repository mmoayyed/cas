package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties;
import org.apereo.cas.configuration.model.support.aup.LdapAcceptableUsagePolicyProperties;
import org.apereo.cas.configuration.support.TriStateBoolean;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LdapConnectionFactory;
import org.apereo.cas.util.LdapUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.tuple.Triple;
import org.jooq.lambda.Unchecked;
import org.ldaptive.ConnectionFactory;
import org.ldaptive.SearchResponse;
import org.springframework.beans.factory.DisposableBean;

/**
 * This is {@link LdapAcceptableUsagePolicyRepository}.
 * Examines the principal attribute collection to determine if
 * the policy has been accepted, and if not, allows for a configurable
 * way so that user's choice can later be remembered and saved back into
 * the LDAP instance.
 *
 * @author Misagh Moayyed
 * @since 4.2
 */
@Slf4j
public class LdapAcceptableUsagePolicyRepository extends BaseAcceptableUsagePolicyRepository implements DisposableBean {
    @Serial
    private static final long serialVersionUID = 1600024683199961892L;

    private final Map<String, ConnectionFactory> connectionFactoryList;

    public LdapAcceptableUsagePolicyRepository(final AcceptableUsagePolicyProperties aupProperties,
                                               final Map<String, ConnectionFactory> connectionFactoryList) {
        super(aupProperties);
        this.connectionFactoryList = connectionFactoryList;
    }

    @Override
    public AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) throws Throwable {
        var status = super.verify(request);
        if (status.isDenied()) {
            return findEntryFor(request)
                .map(result -> result.getMiddle().getEntry())
                .map(entry -> {
                    val attribute = entry.getAttribute(aupProperties.getCore().getAupAttributeName());
                    return attribute != null && attribute.getStringValues()
                        .stream()
                        .anyMatch(value -> Strings.CI.equals(value, getAcceptedAttributeValue()));
                })
                .map(result -> new AcceptableUsagePolicyStatus(TriStateBoolean.fromBoolean(result), status.getPrincipal()))
                .orElseGet(() -> AcceptableUsagePolicyStatus.denied(status.getPrincipal()));
        }
        return status;
    }

    /**
     * Search ldap for id and return optional.
     *
     * @param ldap the ldap
     * @param id   the id
     * @return the optional
     * @throws Exception the exception
     */
    protected Optional<Triple<ConnectionFactory, SearchResponse, LdapAcceptableUsagePolicyProperties>>
        searchLdapForId(final LdapAcceptableUsagePolicyProperties ldap, final String id) throws Exception {

        val filter = LdapUtils.newLdaptiveSearchFilter(ldap.getSearchFilter(),
            LdapUtils.LDAP_SEARCH_FILTER_DEFAULT_PARAM_NAME,
            CollectionUtils.wrap(id));
        LOGGER.debug("Constructed LDAP filter [{}]", filter);
        val connectionFactory = new LdapConnectionFactory(
            connectionFactoryList.get(ldap.toStableIdentifier()));
        val response = connectionFactory.executeSearchOperation(ldap.getBaseDn(), filter, ldap.getPageSize());
        if (LdapUtils.containsResultEntry(response)) {
            LOGGER.debug("LDAP query located an entry for [{}] and responded with [{}]", id, response);
            return Optional.of(Triple.of(connectionFactory.getConnectionFactory(), response, ldap));
        }
        LOGGER.debug("LDAP query could not locate an entry for [{}]", id);
        return Optional.empty();
    }

    @Override
    public boolean submit(final AcceptableUsagePolicyRequest request) {
        val response = findEntryFor(request);
        if (response.isPresent()) {
            val result = response.get();
            val currentDn = result.getMiddle().getEntry().getDn();
            LOGGER.debug("Updating [{}]", currentDn);
            val attributes = CollectionUtils.<String, Set<String>>wrap(aupProperties.getCore().getAupAttributeName(),
                CollectionUtils.wrapSet(result.getRight().getAupAcceptedAttributeValue()));
            val factory = new LdapConnectionFactory(result.getLeft());
            return factory.executeModifyOperation(currentDn, attributes);
        }
        return false;
    }

    /**
     * Forget the user's acceptance by removing the policy attribute from their entry.
     *
     * @param request the user whose acceptance is forgotten
     * @return true if the entry had the attribute and it is now removed
     */
    @Override
    public boolean reset(final AcceptableUsagePolicyRequest request) {
        val attributeName = aupProperties.getCore().getAupAttributeName();
        return findEntryFor(request)
            .filter(result -> result.getMiddle().getEntry().getAttribute(attributeName) != null)
            .map(result -> new LdapConnectionFactory(result.getLeft())
                .executeModifyOperation(result.getMiddle().getEntry().getDn(), Map.of(attributeName, Set.<String>of())))
            .orElse(Boolean.FALSE);
    }

    /**
     * The user's entry, from the first LDAP server, in the order of their names, that has one.
     *
     * @param request the user
     * @return the connection, the search response with the entry and the settings of the server that has it
     */
    private Optional<Triple<ConnectionFactory, SearchResponse, LdapAcceptableUsagePolicyProperties>> findEntryFor(
        final AcceptableUsagePolicyRequest request) {
        return aupProperties.getLdap()
            .stream()
            .sorted(Comparator.comparing(LdapAcceptableUsagePolicyProperties::getName))
            .map(Unchecked.function(ldap -> searchLdapForId(ldap, request.getPrincipal().getId())))
            .flatMap(Optional::stream)
            .findFirst();
    }

    @Override
    public void destroy() {
        connectionFactoryList.values().forEach(ConnectionFactory::close);
    }
}
