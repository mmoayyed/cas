package org.apereo.cas.qr.web;

import module java.base;
import org.apereo.cas.qr.QRAuthenticationConstants;
import org.apereo.cas.qr.validation.QRAuthenticationTokenValidationRequest;
import org.apereo.cas.qr.validation.QRAuthenticationTokenValidatorService;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.token.TokenConstants;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.messaging.Message;
import org.springframework.messaging.core.MessageSendingOperations;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * This is {@link QRAuthenticationChannelController}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@RestController
@Slf4j
@RequiredArgsConstructor
@Tag(name = "QR Authentication")
public class QRAuthenticationChannelController {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    private final MessageSendingOperations<String> messageTemplate;

    private final QRAuthenticationTokenValidatorService tokenValidatorService;

    private final TicketRegistry ticketRegistry;

    private final TicketFactory ticketFactory;

    /**
     * Verify the token the mobile device sends for a channel. The token and its device are kept in a transient ticket
     * that is bound to the channel, and the channel only receives the identifier of that ticket, which is only good for
     * the login attempt that displays the channel. The token itself, which the device may use again, is never published.
     *
     * @param message the message
     * @return true/false
     */
    @MessageMapping("/accept")
    public boolean verify(final Message<String> message) {
        val payload = message.getPayload();
        LOGGER.trace("Received payload on the QR channel");
        val nativeHeaders = Objects.requireNonNull(message.getHeaders().get("nativeHeaders", LinkedMultiValueMap.class));
        if (!nativeHeaders.containsKey(QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID)) {
            LOGGER.warn("Unable to locate [{}] in the message header", QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID);
            return false;
        }
        if (!nativeHeaders.containsKey(QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID)) {
            LOGGER.warn("Unable to locate [{}] in the message header", QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID);
            return false;
        }

        val channelId = Objects.requireNonNull(nativeHeaders.get(QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID)).getFirst();
        val endpoint = String.format("%s/%s/verify", QRAuthenticationConstants.QR_SIMPLE_BROKER_DESTINATION_PREFIX, channelId);
        try {
            LOGGER.debug("Current channel id is [{}]", channelId);
            val resultMap = MAPPER.readValue(payload, new TypeReference<Map<String, String>>() {
            });
            val token = resultMap.get(TokenConstants.PARAMETER_NAME_TOKEN);

            val deviceId = Objects.requireNonNull(nativeHeaders.get(QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID)).getFirst().toString();
            val validationRequest = QRAuthenticationTokenValidationRequest.builder()
                .deviceId(deviceId)
                .token(token)
                .registeredService(Optional.empty())
                .build();

            tokenValidatorService.validate(validationRequest);
            LOGGER.debug("Current channel id is [{}]", channelId);
            val body = Map.of("success", Boolean.TRUE.toString(),
                TokenConstants.PARAMETER_NAME_TOKEN, storeToken(channelId.toString(), token, deviceId));

            convertAndSend(endpoint, body);
            return true;
        } catch (final Throwable e) {
            LoggingUtils.error(LOGGER, e);
            convertAndSend(endpoint, Map.of("error", "cas.authn.qr.fail"));
        }
        return false;
    }

    private String storeToken(final String channelId, final String token, final String deviceId) throws Throwable {
        val factory = (TransientSessionTicketFactory<TransientSessionTicket>) ticketFactory.get(TransientSessionTicket.class);
        val ticket = factory.create(CollectionUtils.<String, Serializable>wrap(
            QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID, channelId,
            QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID, deviceId,
            TokenConstants.PARAMETER_NAME_TOKEN, token));
        return Objects.requireNonNull(ticketRegistry.addTicket(ticket), "Unable to store QR authentication token").getId();
    }

    private void convertAndSend(final String endpoint, final Map<String, ?> data) {
        LOGGER.trace("Sending [{}] to endpoint [{}]", data.keySet(), endpoint);
        messageTemplate.convertAndSend(endpoint, data);
    }
}
