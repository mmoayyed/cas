package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.Ticket;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.SuperBuilder;
import lombok.ToString;
import lombok.With;
import lombok.experimental.Accessors;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link TicketRegistryQueryCriteria}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@With
@SuperBuilder
@ToString
@Accessors(chain = true)
public class TicketRegistryQueryCriteria implements Serializable {
    @Serial
    private static final long serialVersionUID = 3295014227993873566L;

    private String type;

    private String id;

    private String principal;

    private boolean decode;

    private long count;

    /**
     * Whether the principal must match the principal id of a ticket exactly, case included, rather than regardless of
     * case. Callers that hand the tickets, or their ids, to a user or a client ask for it, so that one account never
     * sees the tickets of another spelled in another case; counting and removing the tickets of a principal match every
     * spelling. It is checked on the decoded tickets, so asking for it decodes them.
     */
    private boolean exactPrincipal;

    /**
     * Whether tickets are returned decoded: as asked, and always when the principal must match exactly, which only a
     * decoded ticket can tell.
     *
     * @return true if tickets are decoded
     */
    public boolean isDecode() {
        return decode || exactPrincipal;
    }

    /**
     * Whether the decoded ticket belongs to the principal asked for: any ticket when none is asked for, otherwise a ticket
     * whose authentication names the principal, exactly when {@link #isExactPrincipal()} asks for it and regardless of
     * case otherwise.
     *
     * @param ticket the decoded ticket
     * @return true if the ticket matches the principal criterion
     */
    public boolean matchesPrincipal(final @Nullable Ticket ticket) {
        if (StringUtils.isBlank(principal)) {
            return true;
        }
        if (ticket instanceof final AuthenticationAwareTicket aware && aware.getAuthentication() != null) {
            val principalId = aware.getAuthentication().getPrincipal().getId();
            return exactPrincipal ? Strings.CS.equals(principal, principalId) : Strings.CI.equals(principal, principalId);
        }
        return false;
    }
}
