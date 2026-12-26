package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.authentication.principal.attribute.PersonAttributeDao;
import org.apereo.cas.authentication.principal.attribute.PersonAttributes;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.notifications.CommunicationsManager;
import org.apereo.cas.notifications.mail.EmailMessageBodyBuilder;
import org.apereo.cas.notifications.mail.EmailMessageRequest;
import org.apereo.cas.notifications.sms.SmsBodyBuilder;
import org.apereo.cas.notifications.sms.SmsRequest;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionReceiver;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.util.HtmlUtils;

/**
 * This is {@link ThrottledSubmissionNotificationReceiver}, which tells users by email and SMS that their failed
 * attempts turned into a throttle, when the throttle locks a key that carries their username: from a client address,
 * or the count of the username from every client address, which names no client address and is told as unknown. A
 * username is told at most once on each CAS node for as long as its locks are remembered, or the lock window and the
 * failure range when locks do not grow, however many of its keys lock, so that locking a user from many addresses does
 * not flood the user. The email address and phone number are read from the
 * attributes of the user in the attribute repository, and the messages are sent in the background, so that a slow
 * mail or SMS gateway never holds back the throttled request. Nothing is sent unless email or SMS settings are defined.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class ThrottledSubmissionNotificationReceiver implements ThrottledSubmissionReceiver<ThrottledSubmission> {
    private static final int MAX_NOTIFIED_USERNAMES = 100_000;

    private static final String UNKNOWN_CLIENT_ADDRESS = "unknown";

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<CommunicationsManager> communicationsManager;

    private final ObjectProvider<PersonAttributeDao> attributeRepository;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final Cache<String, Boolean> notifiedUsernames = Caffeine.newBuilder()
        .maximumSize(MAX_NOTIFIED_USERNAMES)
        .expireAfterWrite(getNotificationWindow(casProperties))
        .build();

    /**
     * How long a username is told only once: as long as its locks are remembered when locks grow, or otherwise the
     * longer of the lock window and the failure range, and at least a minute.
     *
     * @param casProperties the CAS properties
     * @return the window
     */
    static Duration getNotificationWindow(final CasConfigurationProperties casProperties) {
        return Stream.of(AbstractThrottledSubmissionsStore.getLockHistoryRetention(casProperties),
                Beans.newDuration(casProperties.getAuthn().getThrottle().getFailure().getThrottleWindowSeconds()),
                AbstractThrottledSubmissionsStore.getFailureRange(casProperties),
                Duration.ofMinutes(1))
            .max(Comparator.naturalOrder())
            .orElseThrow();
    }

    /**
     * Tell the user of the locked record that the record turned into a throttle, unless email and SMS settings are
     * both undefined, the record carries no username, or the username was told already within the window. The
     * username is marked as told before the messages go out in the background.
     *
     * @param submission the locked record
     */
    @Override
    public void receive(final ThrottledSubmission submission) {
        val throttle = casProperties.getAuthn().getThrottle();
        if (throttle.getMail().isUndefined() && throttle.getSms().isUndefined()) {
            return;
        }
        val username = submission.getUsername();
        if (StringUtils.isBlank(username)) {
            LOGGER.trace("Throttled submission [{}] carries no username to notify", submission.getKey());
            return;
        }
        val usernameKey = Optional.ofNullable(submission.getUsernameKey())
            .filter(StringUtils::isNotBlank)
            .or(() -> Optional.ofNullable(ThrottledRequestFilter.usernameKey(username)));
        if (usernameKey.isEmpty()) {
            LOGGER.trace("Throttled submission [{}] carries no username to notify", submission.getKey());
            return;
        }
        if (getNotifiedUsernames().asMap().putIfAbsent(usernameKey.get(), Boolean.TRUE) != null) {
            LOGGER.debug("User [{}] was told of a throttle recently; not telling again", username);
            return;
        }
        Thread.ofVirtual().name("cas-throttle-notification").start(() -> notify(submission, username));
    }

    /**
     * Send the email and the SMS to the user, from the attributes of the user, when their settings are defined and
     * CAS can send them. A failure is logged.
     *
     * @param submission the locked record
     * @param username   the username of the record
     */
    protected void notify(final ThrottledSubmission submission, final String username) {
        try {
            val manager = communicationsManager.getIfAvailable();
            val repository = attributeRepository.getIfAvailable();
            if (manager == null || repository == null) {
                LOGGER.debug("No communications manager or attribute repository is available to tell [{}] of a throttle", username);
                return;
            }
            val attributes = Optional.ofNullable(repository.getPerson(username))
                .map(PersonAttributes::getAttributes)
                .filter(Predicate.not(Map::isEmpty));
            if (attributes.isEmpty()) {
                LOGGER.debug("No attributes are found for [{}] to tell of a throttle", username);
                return;
            }
            val principal = Objects.requireNonNull(PrincipalFactoryUtils.newPrincipalFactory().createPrincipal(username, attributes.get()));
            val parameters = getParameters(submission, username);
            sendEmail(manager, principal, parameters, submission.getTenant());
            sendSms(manager, principal, parameters, submission.getTenant());
        } catch (final Throwable e) {
            LoggingUtils.error(LOGGER, e);
        }
    }

    /**
     * The values the email and the SMS may refer to: the username, the client address, the number of failures, the
     * endpoint of the last failure, when it was made and when the lock ends. The client address is given only when it
     * is an IP address, and {@value #UNKNOWN_CLIENT_ADDRESS} otherwise, since an address read from a request header can
     * carry any text the client chose, which must not reach the user as part of a message from CAS.
     *
     * @param submission the locked record
     * @param username   the username of the record
     * @return the values
     */
    protected Map<String, Object> getParameters(final ThrottledSubmission submission, final String username) {
        return Map.of(
            "username", username,
            "clientIpAddress", toClientIpAddress(submission.getClientIpAddress()),
            "failures", submission.getFailures(),
            "endpoint", StringUtils.defaultString(submission.getEndpoint()),
            "lastFailure", Objects.toString(submission.getValue(), StringUtils.EMPTY),
            "lockedUntil", Objects.toString(submission.getExpiration(), StringUtils.EMPTY));
    }

    /**
     * The client address, when it is an IPv4 or IPv6 address, or {@value #UNKNOWN_CLIENT_ADDRESS} otherwise. The
     * address is parsed as a literal, never looked up.
     *
     * @param address the client address as recorded
     * @return the client address to tell
     */
    static String toClientIpAddress(final @Nullable String address) {
        try {
            return InetAddress.ofLiteral(StringUtils.defaultString(address)).getHostAddress();
        } catch (IllegalArgumentException _) {
            return UNKNOWN_CLIENT_ADDRESS;
        }
    }

    /**
     * The values for an HTML email: every text value escaped, so that the username and the endpoint, which the client
     * chose, cannot add markup to the message.
     *
     * @param parameters the values
     * @return the escaped values
     */
    private static Map<String, Object> escaped(final Map<String, Object> parameters) {
        return parameters.entrySet()
            .stream()
            .collect(Collectors.toMap(Map.Entry::getKey,
                entry -> entry.getValue() instanceof final String text ? HtmlUtils.htmlEscape(text) : entry.getValue()));
    }

    private void sendEmail(final CommunicationsManager manager, final Principal principal,
                           final Map<String, Object> parameters, final @Nullable String tenant) {
        val mail = casProperties.getAuthn().getThrottle().getMail();
        if (mail.isDefined() && manager.isMailSenderDefined()) {
            val body = EmailMessageBodyBuilder.builder().properties(mail)
                .parameters(mail.isHtml() ? escaped(parameters) : parameters).build().get();
            mail.getAttributeName()
                .stream()
                .map(attribute -> EmailMessageRequest.builder().emailProperties(mail).principal(principal)
                    .attribute(attribute).body(body).tenant(tenant).build())
                .filter(EmailMessageRequest::hasAttributeValue)
                .forEach(manager::email);
        }
    }

    private void sendSms(final CommunicationsManager manager, final Principal principal,
                         final Map<String, Object> parameters, final @Nullable String tenant) {
        val sms = casProperties.getAuthn().getThrottle().getSms();
        if (sms.isDefined() && manager.isSmsSenderDefined()) {
            val text = SmsBodyBuilder.builder().properties(sms).parameters(parameters).build().get();
            sms.getAttributeName()
                .stream()
                .map(attribute -> SmsRequest.builder().principal(principal).attribute(attribute)
                    .from(sms.getFrom()).text(text).tenant(tenant).build())
                .filter(SmsRequest::hasAttributeValue)
                .forEach(manager::sms);
        }
    }
}
