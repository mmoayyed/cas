package org.apereo.cas.qr.web;

import module java.base;
import org.apereo.cas.qr.QRAuthenticationConstants;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ChannelInterceptor;

/**
 * This is {@link QRAuthenticationChannelInterceptor}, which decides what clients may do with the channels on which CAS
 * announces the outcome of QR code logins. The web socket endpoint is open to all, so a client may only subscribe to one
 * channel that it names in full, never to a pattern that matches the channels of others, and only CAS may publish to a
 * channel.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class QRAuthenticationChannelInterceptor implements ChannelInterceptor {
    private static final Pattern CHANNEL_DESTINATION = Pattern.compile(
        Pattern.quote(QRAuthenticationConstants.QR_SIMPLE_BROKER_DESTINATION_PREFIX) + "/[A-Za-z0-9-]+/verify");

    @Override
    public @Nullable Message<?> preSend(final Message<?> message, final MessageChannel channel) {
        val destination = StringUtils.defaultString(SimpMessageHeaderAccessor.getDestination(message.getHeaders()));
        val messageType = SimpMessageHeaderAccessor.getMessageType(message.getHeaders());
        val subscribing = messageType == SimpMessageType.SUBSCRIBE;
        if ((subscribing || messageType == SimpMessageType.MESSAGE)
            && Strings.CI.contains(destination, QRAuthenticationConstants.QR_SIMPLE_BROKER_DESTINATION_PREFIX)
            && !(subscribing && CHANNEL_DESTINATION.matcher(destination).matches())) {
            LOGGER.debug("Refusing [{}] message sent to [{}]", messageType, destination);
            return null;
        }
        return message;
    }
}
