package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.RegisteredService;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import lombok.ToString;
import org.jspecify.annotations.Nullable;
import org.springframework.context.MessageSource;

/**
 * What an acceptable usage policy repository is asked about: the user, and, when the question comes from a sign-in,
 * the application being signed in to and what that sign-in remembers. The same request serves a sign-in, where it is
 * built from the webflow, and an administrator looking a user up, where only the user and a locale are known.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Getter
@Builder
@ToString(of = {"principal", "service", "locale"})
public class AcceptableUsagePolicyRequest {
    /**
     * The user whose acceptance is checked, recorded or reset, with their attributes.
     */
    @NonNull
    private final Principal principal;

    /**
     * The service being signed in to, if any.
     */
    private final @Nullable Service service;

    /**
     * The application of {@link #service}, if any, which may define its own policy terms.
     */
    private final @Nullable RegisteredService registeredService;

    /**
     * The locale in which policy terms are shown.
     */
    @Builder.Default
    private final Locale locale = Locale.getDefault();

    /**
     * Resolves the message of a policy terms code, if available.
     */
    private final @Nullable MessageSource messageSource;

    /**
     * What the current sign-in remembers, if the request comes from one; acceptance kept only for one sign-in is
     * recorded here.
     */
    private final @Nullable Map<String, Object> loginAttributes;
}
