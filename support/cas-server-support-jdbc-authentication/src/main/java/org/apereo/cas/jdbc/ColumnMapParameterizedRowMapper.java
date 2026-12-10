package org.apereo.cas.jdbc;

import module java.base;
import module java.sql;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.support.JdbcUtils;

/**
 * Clone of {@link ColumnMapRowMapper}
 * that ignores nulls. Values are read as plain attribute values (see {@link #toAttributeValue(Object)}),
 * so they can be stored and read back with the attributes like any other value.
 *
 * @author Eric Dalquist
 * @since 7.1.0
 */
@Slf4j
public class ColumnMapParameterizedRowMapper extends ColumnMapRowMapper {
    @Override
    public final @NonNull Map<String, Object> mapRow(final ResultSet rs, final int rowNum) throws SQLException {
        val rsmd = rs.getMetaData();
        val columnCount = rsmd.getColumnCount();
        val mapOfColValues = createColumnMap(columnCount);

        for (var i = 1; i <= columnCount; i++) {
            val columnName = JdbcUtils.lookupColumnName(rsmd, i);
            val obj = getColumnValue(rs, i);
            val key = getColumnKey(columnName);
            mapOfColValues.put(key, obj);
        }
        return mapOfColValues;
    }

    @Override
    protected Object getColumnValue(final ResultSet rs, final int index) throws SQLException {
        return toAttributeValue(super.getColumnValue(rs, index));
    }

    /**
     * The values of a row or of a procedure's results as attribute values.
     *
     * @param values the values by column or parameter name
     * @return the attribute values by the same names
     */
    public static Map<String, Object> toAttributeValues(final Map<String, Object> values) {
        val result = new LinkedHashMap<String, Object>(values.size());
        values.forEach((name, value) -> result.put(name, toAttributeValue(value)));
        return result;
    }

    /**
     * A value read from the database as an attribute value: SQL arrays become Java arrays, XML its text, rows and
     * large objects their text or bytes, collections plain maps and lists of such values, and values of driver-specific types or URLs their text.
     *
     * @param value the value
     * @return the attribute value
     */
    public static Object toAttributeValue(final Object value) {
        try {
            return switch (value) {
                case null -> null;
                case final java.sql.Array array -> toAttributeValue(array.getArray());
                case final SQLXML xml -> xml.getString();
                case final Clob clob -> clob.getSubString(1, (int) clob.length());
                case final Blob blob -> blob.getBytes(1, (int) blob.length());
                case final Map<?, ?> map -> {
                    val result = new LinkedHashMap<Object, Object>(map.size());
                    map.forEach((key, entry) -> result.put(key, toAttributeValue(entry)));
                    yield result;
                }
                case final Collection<?> collection -> collection.stream().map(ColumnMapParameterizedRowMapper::toAttributeValue)
                    .collect(Collectors.toCollection(ArrayList::new));
                case final Object[] array -> Arrays.stream(array).map(ColumnMapParameterizedRowMapper::toAttributeValue).toArray();
                case final URL url -> url.toExternalForm();
                default -> value.getClass().isArray() || value.getClass().getName().startsWith("java.") ? value : String.valueOf(value);
            };
        } catch (final SQLException e) {
            LOGGER.debug("Unable to read [{}] from the database: [{}]", value.getClass().getName(), e.getMessage());
            return String.valueOf(value);
        }
    }
}
