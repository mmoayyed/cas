package org.apereo.cas.ticket.registry;

import module java.base;
import lombok.val;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

/**
 * Runs the JPA ticket registry on its default database, the in-memory HSQLDB, with no database settings at all,
 * so the registry must create its own table there.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("JDBC")
class HsqlDbJpaTicketRegistryTests extends BaseJpaTicketRegistryTests {

    @RepeatedTest(1)
    void verifyTicketTableIsCreated() {
        val jdbcTemplate = new JdbcTemplate(dataSourceTicket);
        val columns = jdbcTemplate.queryForList("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
            + "WHERE TABLE_NAME = 'CAS_TICKETS'", String.class);
        assertTrue(columns.contains("ATTRIBUTES"), columns::toString);
    }

    /**
     * HSQLDB has no JSON functions, so the registry cannot search sessions by their attributes there.
     */
    @Override
    @RepeatedTest(1)
    void verifyTicketsWithAuthnAttributes() {
        abort("HSQLDB cannot search tickets by attributes");
    }

    /**
     * HSQLDB has no JSON functions, so the registry cannot search sessions by their attributes there.
     */
    @Override
    @RepeatedTest(1)
    void verifySessionsWithQuotedAttributeValue() {
        abort("HSQLDB cannot search tickets by attributes");
    }
}
