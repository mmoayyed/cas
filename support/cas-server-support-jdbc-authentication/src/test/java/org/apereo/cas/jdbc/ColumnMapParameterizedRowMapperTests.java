package org.apereo.cas.jdbc;

import module java.base;
import module java.sql;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ColumnMapParameterizedRowMapperTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("JDBCAuthentication")
class ColumnMapParameterizedRowMapperTests {
    @Test
    void verifyDriverValuesAreText() throws Exception {
        val metadata = mock(ResultSetMetaData.class);
        when(metadata.getColumnCount()).thenReturn(4);
        when(metadata.getColumnLabel(1)).thenReturn("profile");
        when(metadata.getColumnLabel(2)).thenReturn("age");
        when(metadata.getColumnLabel(3)).thenReturn("photo");
        when(metadata.getColumnLabel(4)).thenReturn("nickname");
        val resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metadata);
        when(resultSet.getObject(1)).thenReturn(new DriverValue("{\"role\":\"admin\"}"));
        when(resultSet.getObject(2)).thenReturn(42);
        when(resultSet.getObject(3)).thenReturn(new byte[]{1, 2});
        when(resultSet.getObject(4)).thenReturn(null);

        val row = new ColumnMapParameterizedRowMapper().mapRow(resultSet, 1);
        assertEquals("{\"role\":\"admin\"}", row.get("profile"));
        assertEquals(42, row.get("age"));
        assertArrayEquals(new byte[]{1, 2}, (byte[]) row.get("photo"));
        assertNull(row.get("nickname"));
    }

    @Test
    void verifyArraysXmlUrlsAndRows() throws Exception {
        val array = mock(java.sql.Array.class);
        when(array.getArray()).thenReturn(new Object[]{"admin", new DriverValue("staff")});
        val xml = mock(SQLXML.class);
        when(xml.getString()).thenReturn("<user/>");
        val row = new LinkedHashMap<String, Object>();
        row.put("roles", array);
        row.put("profile", xml);
        row.put("home", URI.create("https://example.org").toURL());
        row.put("rows", List.of(Map.of("kind", new DriverValue("json"))));

        val values = ColumnMapParameterizedRowMapper.toAttributeValues(row);
        assertArrayEquals(new Object[]{"admin", "staff"}, (Object[]) values.get("roles"));
        assertEquals("<user/>", values.get("profile"));
        assertEquals("https://example.org", values.get("home"));
        assertEquals(List.of(Map.of("kind", "json")), values.get("rows"));
    }

    private record DriverValue(String value) {
        @Override
        public String toString() {
            return value;
        }
    }
}
