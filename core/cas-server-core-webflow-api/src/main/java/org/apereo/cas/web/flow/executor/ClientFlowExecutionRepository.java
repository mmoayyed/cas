package org.apereo.cas.web.flow.executor;

import module java.base;
import org.apereo.cas.configuration.model.core.web.flow.WebflowProperties;
import org.apereo.cas.util.crypto.CipherExecutorResolver;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import org.springframework.webflow.context.ExternalContext;
import org.springframework.webflow.context.ExternalContextHolder;
import org.springframework.webflow.core.collection.MutableAttributeMap;
import org.springframework.webflow.definition.registry.FlowDefinitionLocator;
import org.springframework.webflow.execution.FlowExecution;
import org.springframework.webflow.execution.FlowExecutionFactory;
import org.springframework.webflow.execution.FlowExecutionKey;
import org.springframework.webflow.execution.FlowExecutionKeyFactory;
import org.springframework.webflow.execution.repository.FlowExecutionLock;
import org.springframework.webflow.execution.repository.FlowExecutionRepository;
import org.springframework.webflow.execution.repository.FlowExecutionRepositoryException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Stores all flow execution state in {@link ClientFlowExecutionKey}, which effectively stores execution state on the
 * client in a form parameter when a view is rendered. The details of encoding flow state into a byte stream is handled
 * by a {@link Transcoder} component.
 *
 * @author Marvin S. Addison
 * @see ClientFlowExecutionKey
 * @see Transcoder
 * @since 6.1
 */
@Slf4j
@RequiredArgsConstructor
public class ClientFlowExecutionRepository implements FlowExecutionRepository, FlowExecutionKeyFactory {

    /**
     * Client flow storage has not backing store independent from the flow key, so no locking is required.
     */
    private static final FlowExecutionLock NOOP_LOCK = new FlowExecutionLock() {
        @Override
        public void lock() {
        }

        @Override
        public void unlock() {
        }
    };

    private static final String WEBFLOW_USER_AGENT = ClientFlowExecutionKey.class.getName() + ".userAgent";
    private static final String WEBFLOW_CLIENT_IP_ADDRESS = ClientFlowExecutionKey.class.getName() + ".clientIpAddress";
    private static final String WEBFLOW_TENANT = ClientFlowExecutionKey.class.getName() + ".tenant";

    @Getter
    private final FlowExecutionFactory flowExecutionFactory;

    @Getter
    private final FlowDefinitionLocator flowDefinitionLocator;

    private final CipherExecutorResolver cipherExecutorResolver;

    private final WebflowProperties webflowProperties;

    /**
     * The request attribute that holds the state a reader ahead of the flow decoded, of this repository alone, since
     * another repository may verify executions with other keys.
     */
    private final String decodedStateAttribute = ClientFlowExecutionRepository.class.getName() + ".decodedState." + UUID.randomUUID();

    @Override
    public FlowExecutionKey parseFlowExecutionKey(final String encodedKey) throws FlowExecutionRepositoryException {
        return ClientFlowExecutionKey.parse(encodedKey);
    }

    @Override
    public FlowExecutionLock getLock(final FlowExecutionKey key) throws FlowExecutionRepositoryException {
        return NOOP_LOCK;
    }

    /**
     * Restore the execution the key holds. When a reader restored the same execution earlier in the same request
     * through {@link #getFlowExecutionAheadOfFlow(FlowExecutionKey)}, the state it decoded is taken from the request
     * instead of being verified, decrypted, decompressed and deserialized again, once: the checks of the tenant and of
     * the pinned session run again either way, and any later restore in the request decodes the key afresh.
     *
     * @param key the key
     * @return the flow execution
     * @throws FlowExecutionRepositoryException when the execution cannot be restored
     */
    @Override
    public FlowExecution getFlowExecution(final FlowExecutionKey key) throws FlowExecutionRepositoryException {
        if (key instanceof final ClientFlowExecutionKey clientFlowExecutionKey) {
            try {
                val decoded = takeDecodedState(clientFlowExecutionKey);
                return restore(key, decoded.isPresent() ? decoded.get() : decode(clientFlowExecutionKey));
            } catch (final Exception e) {
                throw new ClientFlowExecutionRepositoryException("Error decoding flow execution", e);
            }
        }
        throw new IllegalArgumentException("Expected instance of ClientFlowExecutionKey but got " + key.getClass().getName());
    }

    /**
     * Restore the execution the key holds for a reader that runs before the flow in the same request, such as
     * authentication throttling, which reads the account a step of the login flow continues, or the security context of
     * a login in progress, and keep the state it decoded on the request, so that other readers ahead of the flow reuse
     * it and the flow's own restore of the same key takes it once instead of decoding the key again (see
     * {@link #getFlowExecution(FlowExecutionKey)}). The flow then works on the very objects the readers were handed, so
     * a reader must only read the execution and must not change it. The state is kept only when the request is known,
     * only for this repository, the exact key and the tenant it was decoded for, and never beyond the request: it lives
     * in a request attribute, which the flow's restore removes. The checks of the tenant and of the pinned session run
     * for every reader.
     *
     * @param key the key
     * @return the flow execution
     * @throws FlowExecutionRepositoryException when the execution cannot be restored
     */
    public FlowExecution getFlowExecutionAheadOfFlow(final FlowExecutionKey key) throws FlowExecutionRepositoryException {
        if (key instanceof final ClientFlowExecutionKey clientFlowExecutionKey) {
            try {
                val decoded = findDecodedState(clientFlowExecutionKey);
                val state = decoded.isPresent() ? decoded.get() : decode(clientFlowExecutionKey);
                val execution = restore(key, state);
                getCurrentRequest().ifPresent(request -> request.setAttribute(decodedStateAttribute,
                    new DecodedFlowExecutionState(clientFlowExecutionKey.toString(), getCurrentTenant(), state)));
                return execution;
            } catch (final Exception e) {
                throw new ClientFlowExecutionRepositoryException("Error decoding flow execution", e);
            }
        }
        throw new IllegalArgumentException("Expected instance of ClientFlowExecutionKey but got " + key.getClass().getName());
    }

    private SerializedFlowExecutionState decode(final ClientFlowExecutionKey key) throws IOException {
        return (SerializedFlowExecutionState) determineTranscoder().decode(key.getData());
    }

    private FlowExecution restore(final FlowExecutionKey key, final SerializedFlowExecutionState state) {
        verifyWebflowTenantMatchesRequest(state);
        if (webflowProperties.getSession().isPinToSession()) {
            verifyWebflowSessionIsCorrectlyPinned(state);
        }
        val conversationScope = state.getConversationScope();
        val flow = flowDefinitionLocator.getFlowDefinition(state.getFlowId());
        return flowExecutionFactory.restoreFlowExecution(state.getExecution(), flow, key, conversationScope, this.flowDefinitionLocator);
    }

    private Optional<SerializedFlowExecutionState> takeDecodedState(final ClientFlowExecutionKey key) {
        val decoded = findDecodedState(key);
        getCurrentRequest().ifPresent(request -> request.removeAttribute(decodedStateAttribute));
        return decoded;
    }

    private Optional<SerializedFlowExecutionState> findDecodedState(final ClientFlowExecutionKey key) {
        return getCurrentRequest()
            .map(request -> request.getAttribute(decodedStateAttribute))
            .filter(DecodedFlowExecutionState.class::isInstance)
            .map(DecodedFlowExecutionState.class::cast)
            .filter(found -> found.key().equals(key.toString()) && Objects.equals(found.tenant(), getCurrentTenant()))
            .map(DecodedFlowExecutionState::state);
    }

    private static Optional<HttpServletRequest> getCurrentRequest() {
        return Optional.ofNullable(ExternalContextHolder.getExternalContext())
            .map(ExternalContext::getNativeRequest)
            .filter(HttpServletRequest.class::isInstance)
            .map(HttpServletRequest.class::cast);
    }

    private static @Nullable String getCurrentTenant() {
        val clientInfo = ClientInfoHolder.getClientInfo();
        return clientInfo != null ? StringUtils.trimToNull(clientInfo.getTenant()) : null;
    }


    @Override
    public void putFlowExecution(final FlowExecution flowExecution) throws FlowExecutionRepositoryException {
    }

    @Override
    public void removeFlowExecution(final FlowExecution flowExecution) throws FlowExecutionRepositoryException {
    }

    @Override
    public FlowExecutionKey getKey(final FlowExecution execution) {
        try {
            if (webflowProperties.getSession().isPinToSession()) {
                recordWebflowSessionPinningInfo(execution);
            }
            recordWebflowTenant(execution);
            val state = new SerializedFlowExecutionState(execution);
            return new ClientFlowExecutionKey(determineTranscoder().encode(state));
        } catch (final Exception e) {
            throw new ClientFlowExecutionRepositoryException("Error encoding flow execution", e);
        }
    }

    @Override
    public void updateFlowExecutionSnapshot(final FlowExecution execution) {
    }

    @Override
    public void removeFlowExecutionSnapshot(final FlowExecution execution) {
    }

    @Override
    public void removeAllFlowExecutionSnapshots(final FlowExecution execution) {
    }

    protected Transcoder determineTranscoder() {
        val clientInfo = Objects.requireNonNull(ClientInfoHolder.getClientInfo(), "Client info cannot be null");
        val cipherExecutor = cipherExecutorResolver.resolve(clientInfo.getTenant());
        return new EncryptedTranscoder(cipherExecutor);
    }

    protected void recordWebflowSessionPinningInfo(final FlowExecution execution) {
        val clientInfo = Objects.requireNonNull(ClientInfoHolder.getClientInfo(), "Client info cannot be null");
        Assert.hasText(clientInfo.getUserAgent(), "User-agent cannot be null or empty");
        Assert.hasText(clientInfo.getClientIpAddress(), "Client IP address cannot be null or empty");
        execution.getConversationScope().put(WEBFLOW_USER_AGENT, clientInfo.getUserAgent());
        execution.getConversationScope().put(WEBFLOW_CLIENT_IP_ADDRESS, clientInfo.getClientIpAddress());
    }

    /**
     * Record with the flow state the first tenant the flow runs in. Steps outside of any tenant leave the recorded
     * tenant in place, so a flow cannot shed its tenant on the way to another one.
     *
     * @param execution the flow execution
     */
    protected void recordWebflowTenant(final FlowExecution execution) {
        val clientInfo = Objects.requireNonNull(ClientInfoHolder.getClientInfo(), "Client info cannot be null");
        val conversationScope = execution.getConversationScope();
        if (StringUtils.isBlank((CharSequence) conversationScope.get(WEBFLOW_TENANT)) && StringUtils.isNotBlank(clientInfo.getTenant())) {
            conversationScope.put(WEBFLOW_TENANT, clientInfo.getTenant());
        }
    }

    /**
     * Refuse to resume a flow that one tenant started in another tenant. A flow that moves between a tenant and
     * the urls outside of any tenant is left alone, since callbacks from external identity and multifactor
     * providers may arrive at the urls outside of any tenant.
     *
     * @param state the flow state
     */
    protected void verifyWebflowTenantMatchesRequest(final SerializedFlowExecutionState state) {
        val currentTenant = ClientInfoHolder.getClientInfo().getTenant();
        val flowTenant = (String) state.getConversationScope().get(WEBFLOW_TENANT);
        if (StringUtils.isNotBlank(currentTenant) && StringUtils.isNotBlank(flowTenant)
            && !Strings.CI.equals(currentTenant, flowTenant)) {
            LOGGER.warn("Webflow execution started in tenant [{}] cannot be resumed in tenant [{}]", flowTenant, currentTenant);
            throw new ClientFlowExecutionRepositoryException("Webflow execution key belongs to another tenant");
        }
    }

    protected void verifyWebflowSessionIsCorrectlyPinned(final SerializedFlowExecutionState state) {
        val currentClientInfo = ClientInfoHolder.getClientInfo();

        val conversationScope = state.getConversationScope();
        val userAgent = (String) conversationScope.get(WEBFLOW_USER_AGENT);
        val clientIpAddress = (String) conversationScope.get(WEBFLOW_CLIENT_IP_ADDRESS);
        Assert.hasText(userAgent, "User-agent cannot be null or empty");
        Assert.hasText(clientIpAddress, "Client IP address cannot be null or empty");

        if (!Strings.CI.equals(currentClientInfo.getUserAgent(), userAgent)
            || !Strings.CI.equals(currentClientInfo.getClientIpAddress(), clientIpAddress)) {
            LOGGER.error("User-agent attached to the webflow [{}] does not match the current user-agent [{}] or "
                    + "client IP address attached to the webflow [{}] does not match the current client IP address [{}]. "
                    + "The flow execution key is invalid or likely tampered with.",
                userAgent, currentClientInfo.getUserAgent(), clientIpAddress, currentClientInfo.getClientIpAddress());
            throw new ClientFlowExecutionRepositoryException("Webflow execution key is invalid");
        }
    }


    /**
     * The state of an execution that a reader ahead of the flow decoded in the request, with the key and the tenant it
     * was decoded for.
     *
     * @param key    the key, as the request sent it
     * @param tenant the tenant of the request when it was decoded, if any
     * @param state  the decoded state
     */
    private record DecodedFlowExecutionState(String key, @Nullable String tenant, SerializedFlowExecutionState state) {
    }

    @Getter
    public static class SerializedFlowExecutionState implements Serializable {
        @Serial
        private static final long serialVersionUID = -4020991769174829876L;

        private final String flowId;

        private final MutableAttributeMap conversationScope;

        private final FlowExecution execution;

        SerializedFlowExecutionState(final FlowExecution execution) {
            this.execution = execution;
            this.flowId = execution.getDefinition().getId();
            this.conversationScope = execution.getConversationScope();
        }
    }
}
