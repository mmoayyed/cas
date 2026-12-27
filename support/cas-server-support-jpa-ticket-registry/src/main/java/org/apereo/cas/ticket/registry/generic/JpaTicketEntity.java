package org.apereo.cas.ticket.registry.generic;

import module java.base;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.SuperBuilder;
import lombok.experimental.Accessors;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * This is {@link JpaTicketEntity}, the ticket entity of every database without an entity of its own, such as
 * MariaDB and the default in-memory HSQLDB. The attributes column takes the JSON type of the database
 * (JSON on MariaDB and H2, a long character column on HSQLDB), so the table can be created on all of them.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@SuperBuilder
@NoArgsConstructor
@Entity(name = "JpaTicketEntity")
@Table(name = "CasTickets", indexes = {
    @Index(name = "idx_ticket_principal", columnList = "principalId"),
    @Index(name = "idx_ticket_parent", columnList = "parentId"),
    @Index(name = "idx_ticket_expiration", columnList = "expirationTime"),
    @Index(name = "idx_ticket_service", columnList = "service"),
    @Index(name = "idx_type_principal", columnList = "type,principalId")
})
@Setter
@Getter
@Accessors(chain = true)
public class JpaTicketEntity extends BaseTicketEntity {
    @Serial
    private static final long serialVersionUID = 4589814295318995496L;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, List<Object>> attributes;
}
