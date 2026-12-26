package org.apereo.cas.web.security;

import module java.base;
import org.apereo.cas.util.spring.SecurityContextUtils;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.web.CasWebSecurityConfigurer;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.DeferredSecurityContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasSecurityContextRepository}, which keeps the security context of a CAS login to the endpoints that need
 * it, declared by {@link CasWebSecurityConfigurer#getLoginEndpoints()}. That context comes from the webflow the request names
 * or from the HTTP session a login page has put it in, and exists as soon as the first step of the login succeeds,
 * so on any other endpoint it must not pass for a user who has signed in. Other security contexts are left alone.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasSecurityContextRepository implements SecurityContextRepository {
    private final SecurityContextRepository delegate;

    private final ObjectProvider<List<CasWebSecurityConfigurer>> webSecurityConfigurers;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final List<RequestMatcher> loginEndpoints = buildLoginEndpoints();

    @Override
    @SuppressWarnings("deprecation")
    public @NonNull SecurityContext loadContext(final HttpRequestResponseHolder requestResponseHolder) {
        val context = delegate.loadContext(requestResponseHolder);
        return isLoginEndpoint(requestResponseHolder.getRequest()) || !SecurityContextUtils.isLoginSecurityContext(context)
            ? context
            : SecurityContextHolder.createEmptyContext();
    }

    @Override
    public @NonNull DeferredSecurityContext loadDeferredContext(final @NonNull HttpServletRequest request) {
        val context = delegate.loadDeferredContext(request);
        return isLoginEndpoint(request) ? context : new NonLoginSecurityContext(context);
    }

    @Override
    public void saveContext(final @NonNull SecurityContext context, final @NonNull HttpServletRequest request, final @NonNull HttpServletResponse response) {
        delegate.saveContext(context, request, response);
    }

    @Override
    public boolean containsContext(final @NonNull HttpServletRequest request) {
        return delegate.containsContext(request)
            && (isLoginEndpoint(request) || !SecurityContextUtils.isLoginSecurityContext(delegate.loadDeferredContext(request).get()));
    }

    private boolean isLoginEndpoint(final HttpServletRequest request) {
        return getLoginEndpoints().stream().anyMatch(matcher -> matcher.matches(request));
    }

    private List<RequestMatcher> buildLoginEndpoints() {
        return webSecurityConfigurers
            .getObject()
            .stream()
            .filter(BeanSupplier::isNotProxy)
            .<CasWebSecurityConfigurer<?>>map(configurer -> configurer)
            .map(CasWebSecurityConfigurer::getLoginEndpoints)
            .flatMap(List::stream)
            .<RequestMatcher>map(endpoint -> PathPatternRequestMatcher.withDefaults().matcher(endpoint))
            .toList();
    }

    @RequiredArgsConstructor
    private static final class NonLoginSecurityContext implements DeferredSecurityContext {
        private final DeferredSecurityContext delegate;

        private final SecurityContext emptyContext = SecurityContextHolder.createEmptyContext();

        @Override
        public SecurityContext get() {
            val context = delegate.get();
            return SecurityContextUtils.isLoginSecurityContext(context) ? emptyContext : context;
        }

        @Override
        public boolean isGenerated() {
            return delegate.isGenerated() || SecurityContextUtils.isLoginSecurityContext(delegate.get());
        }
    }
}
