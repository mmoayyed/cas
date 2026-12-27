package org.apereo.cas.oidc.ticket;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.ticket.OAuth20Token;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * This is {@link OidcCibaRequest}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
public interface OidcCibaRequest extends OAuth20Token {
    /**
     * Ticket prefix.
     */
    String PREFIX = "CIBA";

    /**
     * Authentication attribute that keeps the subject that the {@code id_token_hint} or the {@code login_hint_token} of
     * the request named, as the client knows the user: the subject CAS issued to the client, such as a pairwise
     * identifier. A request named by its {@code login_hint} has none.
     */
    String ATTRIBUTE_HINTED_SUBJECT = "cibaHintedSubject";
    /**
     * Gets encoded id.
     *
     * @return the encoded id
     */
    String getEncodedId();

    /**
     * A copy of this request whose authentication is the one of the user who approved it: the tokens of the request are
     * issued for its principal, whatever user the hint of the request named. This request is left unchanged; the delivery
     * stores the copy when it succeeds.
     *
     * @param authentication the authentication of the approving user
     * @return the copy
     */
    OidcCibaRequest approvedBy(Authentication authentication);

    /**
     * Mark ticket ready.
     */
    OidcCibaRequest markTicketReady();

    /**
     * Is this ticket and authentication request ready for CAS to
     * start issuing tokens? This is most relevant for poll and ping delivery modes.
     *
     * @return true/false
     */
    boolean isReady();
}
