package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties;
import org.apereo.cas.configuration.model.support.aup.InMemoryAcceptableUsagePolicyProperties;
import org.apereo.cas.configuration.support.TriStateBoolean;
import lombok.val;
import org.apache.commons.lang3.tuple.Pair;

/**
 * This is {@link DefaultAcceptableUsagePolicyRepository}.
 *
 * @author Misagh Moayyed
 * @since 4.2
 */
public class DefaultAcceptableUsagePolicyRepository extends BaseAcceptableUsagePolicyRepository {
    @Serial
    private static final long serialVersionUID = -3059445754626980894L;

    private static final String AUP_ACCEPTED = "AUP_ACCEPTED";

    private final Map<String, Boolean> policyMap = new ConcurrentHashMap<>();

    public DefaultAcceptableUsagePolicyRepository(final AcceptableUsagePolicyProperties aupProperties) {
        super(aupProperties);
    }

    @Override
    public AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) throws Throwable {
        val status = super.verify(request);
        if (status.isDenied()) {
            val storageInfo = getKeyAndMap(request);
            val key = storageInfo.getLeft();
            val map = storageInfo.getRight();
            val principal = request.getPrincipal();
            if (map.containsKey(key)) {
                val accepted = Boolean.TRUE.equals(map.get(key)) || isUsagePolicyAcceptedBy(principal);
                return new AcceptableUsagePolicyStatus(TriStateBoolean.fromBoolean(accepted), principal);
            }
            return AcceptableUsagePolicyStatus.denied(principal);
        }
        return status;
    }

    @Override
    public boolean submit(final AcceptableUsagePolicyRequest request) {
        if (!keepsAcceptancePerUser() && request.getLoginAttributes() == null) {
            return false;
        }
        val storageInfo = getKeyAndMap(request);
        val key = storageInfo.getLeft();
        val map = storageInfo.getRight();
        map.put(key, Boolean.TRUE);
        return map.containsKey(key);
    }

    @Override
    public boolean reset(final AcceptableUsagePolicyRequest request) {
        val storageInfo = getKeyAndMap(request);
        return storageInfo.getRight().remove(storageInfo.getLeft()) != null;
    }

    @Override
    public boolean keepsAcceptancePerUser() {
        return aupProperties.getInMemory().getScope() == InMemoryAcceptableUsagePolicyProperties.Scope.GLOBAL;
    }

    /**
     * Where an acceptance is kept: under the user's id for everyone, or, when it lasts one sign-in, in what that sign-in
     * remembers; outside a sign-in, nothing is remembered for one.
     *
     * @param request the user and what the sign-in remembers
     * @return the key and the map that keeps it
     */
    private Pair<String, Map> getKeyAndMap(final AcceptableUsagePolicyRequest request) {
        if (keepsAcceptancePerUser()) {
            return Pair.of(request.getPrincipal().getId(), policyMap);
        }
        val loginAttributes = request.getLoginAttributes();
        return Pair.of(AUP_ACCEPTED, loginAttributes == null ? new HashMap<String, Object>() : loginAttributes);
    }
}
