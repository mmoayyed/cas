package org.apereo.inspektr.audit.support;

import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.audit.AuditTrailManager;
import lombok.Getter;
import lombok.Setter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import module java.base;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.util.MinimalPrettyPrinter;

/**
 * Abstract AuditTrailManager that turns the AuditActionContext into a printable String.
 *
 * @author Scott Battaglia
 * @since 1.0.1
 */
@Setter
@Getter
public abstract class AbstractStringAuditTrailManager implements AuditTrailManager {
    private static final String ESCAPE_LETTERS = "rnu";

    /**
     * what format should the audit log entry use.
     */
    private AuditFormats auditFormat = AuditFormats.DEFAULT;

    /**
     * Use multi-line output by default.
     **/
    private boolean useSingleLine;

    /**
     * Separator for single line log entries. It never holds a backslash, which starts every escape in a value.
     */
    private String entrySeparator = ",";

    private List<AuditableFields> auditableFields = new ArrayList<>();

    /**
     * Separate the fields of single-line entries with the given separator. A separator that holds a backslash is refused:
     * every escape in a value starts with one, so a line could no longer be split into its fields.
     *
     * @param entrySeparator the separator
     */
    public void setEntrySeparator(final String entrySeparator) {
        if (Strings.CS.contains(entrySeparator, "\\")) {
            throw new IllegalArgumentException("The separator of single-line audit entries cannot hold a backslash");
        }
        this.entrySeparator = entrySeparator;
    }

    protected String toString(final AuditActionContext auditActionContext) {
        if (auditFormat == AuditFormats.JSON) {
            val builder = new StringBuilder();
            try {
                var writer = useSingleLine
                    ? MAPPER.writer().with(new MinimalPrettyPrinter())
                    : MAPPER.writerWithDefaultPrettyPrinter();
                builder.append(writer.writeValueAsString(getMappedAuditActionContext(auditActionContext)));
                
                if (!useSingleLine) {
                    builder.append('\n');
                }
            } catch (final Exception e) {
                throw new IllegalArgumentException(e.getMessage(), e);
            }
            return builder.toString();
        }
        return getAuditLineString(auditActionContext);
    }

    /**
     * Write the field's value into the audit entry, escaped by {@link #escapeLineValue(Object, String)}: on a single
     * line, every character of the entry separator in the value is escaped as well.
     *
     * @param field   the field
     * @param value   the value, written only when present and the field is audited
     * @param builder the audit entry
     */
    protected void buildSingleAuditLineForField(final AuditableFields field,
                                                @Nullable final Object value, final StringBuilder builder) {
        if (isFieldAuditable(field) && value != null) {
            if (useSingleLine) {
                builder.append(escapeLineValue(value, getEntrySeparator()));
                builder.append(getEntrySeparator());
            } else {
                builder.append("%s: ".formatted(field.name()));
                builder.append(escapeLineValue(value, StringUtils.EMPTY));
                builder.append('\n');
            }
        }
    }

    /**
     * The value as written into a line of the audit log, so that a value a client supplies, such as a username, can
     * neither end its line nor forge fields or entries of its own: a backslash is written as two backslashes, carriage
     * returns and line feeds as a backslash followed by {@code r} or {@code n}, other control characters and Unicode
     * line and paragraph separators as a backslash, {@code u} and their four hexadecimal digits, and every character of
     * the separator of the fields, when given, wherever it occurs, as a backslash followed by the character, or, for the
     * letters that follow a backslash in the other escapes, as a backslash, {@code u} and its four hexadecimal digits.
     * A value then holds no character of the separator outside an escape, so a line splits into its fields at each
     * separator found outside an escape, however the separator starts or ends.
     *
     * @param value     the value
     * @param separator the separator of the fields on the line, or empty when each field has a line of its own
     * @return the escaped value
     */
    protected static String escapeLineValue(final Object value, final String separator) {
        val text = value.toString();
        val escaped = new StringBuilder(text.length());
        text.codePoints().forEach(character -> escaped.append(escapeCharacter(character, separator)));
        return escaped.toString();
    }

    private static String escapeCharacter(final int character, final String separator) {
        if (isEscapedCharacter(character) || separator.indexOf(character) < 0) {
            return escapeCharacter(character);
        }
        return ESCAPE_LETTERS.indexOf(character) >= 0 ? "\\u%04X".formatted(character) : "\\" + Character.toString(character);
    }

    private static String escapeCharacter(final int character) {
        if (character == '\\') {
            return "\\\\";
        }
        if (character == '\r') {
            return "\\r";
        }
        if (character == '\n') {
            return "\\n";
        }
        return isEscapedCharacter(character) ? "\\u%04X".formatted(character) : Character.toString(character);
    }

    private static boolean isEscapedCharacter(final int character) {
        val type = Character.getType(character);
        return character == '\\' || Character.isISOControl(character)
            || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
    
    protected String getAuditLineString(final AuditActionContext auditActionContext) {
        val builder = new StringBuilder();

        if (!useSingleLine) {
            builder.append("Audit trail record BEGIN\n");
            builder.append("=============================================================\n");
        }

        val clientInfo = auditActionContext.getClientInfo();
        buildSingleAuditLineForField(AuditableFields.WHEN, auditActionContext.getWhenActionWasPerformed(), builder);
        buildSingleAuditLineForField(AuditableFields.WHO, auditActionContext.getPrincipal(), builder);
        buildSingleAuditLineForField(AuditableFields.WHAT, auditActionContext.getResourceOperatedUpon(), builder);
        buildSingleAuditLineForField(AuditableFields.ACTION, auditActionContext.getActionPerformed(), builder);
        buildSingleAuditLineForField(AuditableFields.APPLICATION, auditActionContext.getApplicationCode(), builder);
        buildSingleAuditLineForField(AuditableFields.USER_AGENT, clientInfo.getUserAgent(), builder);
        buildSingleAuditLineForField(AuditableFields.CLIENT_IP, clientInfo.getClientIpAddress(), builder);
        buildSingleAuditLineForField(AuditableFields.SERVER_IP, clientInfo.getServerIpAddress(), builder);
        buildSingleAuditLineForField(AuditableFields.DEVICE_FINGERPRINT, clientInfo.getDeviceFingerprint(), builder);
        buildSingleAuditLineForField(AuditableFields.HEADERS, clientInfo.getHeaders(), builder);
        buildSingleAuditLineForField(AuditableFields.TENANT, clientInfo.getTenant(), builder);
        buildSingleAuditLineForField(AuditableFields.TARGET, auditActionContext.getTarget(), builder);

        if (!useSingleLine) {
            builder.append("=============================================================");
            builder.append("\n\n");
        }

        return builder.toString();
    }

    /**
     * The resource operated upon, as an object when CAS wrote it as JSON, else as it is. Only the resource is read
     * this way: other fields, such as the principal or the user agent, are values a client supplies, which would
     * otherwise turn into structured data of their own choosing.
     *
     * @param value the resource
     * @return the object, or the value
     */
    private static Object readResourceValue(final String value) {
        try {
            return MAPPER.readValue(value, Map.class);
        } catch (final Exception e) {
            return value;
        }
    }

    protected Map<String, ?> getMappedAuditActionContext(final AuditActionContext auditActionContext) {
        var map = new LinkedHashMap<String, Object>();
        if (isFieldAuditable(AuditableFields.WHO)) {
            map.put("who", auditActionContext.getPrincipal());
        }
        if (isFieldAuditable(AuditableFields.WHAT)) {
            map.put("what", readResourceValue(auditActionContext.getResourceOperatedUpon()));
        }
        if (isFieldAuditable(AuditableFields.ACTION)) {
            map.put("action", auditActionContext.getActionPerformed());
        }
        if (isFieldAuditable(AuditableFields.APPLICATION)) {
            map.put("application", auditActionContext.getApplicationCode());
        }
        if (isFieldAuditable(AuditableFields.WHEN)) {
            map.put("when", auditActionContext.getWhenActionWasPerformed().toString());
        }
        
        val clientInfo = auditActionContext.getClientInfo();
        if (isFieldAuditable(AuditableFields.CLIENT_IP)) {
            map.put("clientIpAddress", clientInfo.getClientIpAddress());
        }
        if (isFieldAuditable(AuditableFields.SERVER_IP)) {
            map.put("serverIpAddress", clientInfo.getServerIpAddress());
        }
        if (isFieldAuditable(AuditableFields.USER_AGENT)) {
            map.put("userAgent", clientInfo.getUserAgent());
        }
        if (isFieldAuditable(AuditableFields.HEADERS)) {
            map.put("headers", clientInfo.getHeaders());
        }
        if (isFieldAuditable(AuditableFields.GEO_LOCATION)) {
            map.put("geoLocation", clientInfo.getGeoLocation());
        }
        if (isFieldAuditable(AuditableFields.DEVICE_FINGERPRINT)) {
            map.put("deviceFingerprint", clientInfo.getDeviceFingerprint());
        }
        if (isFieldAuditable(AuditableFields.TENANT) && StringUtils.isNotBlank(clientInfo.getTenant())) {
            map.put("tenant", clientInfo.getTenant());
        }
        if (isFieldAuditable(AuditableFields.TARGET) && StringUtils.isNotBlank(auditActionContext.getTarget())) {
            map.put("target", auditActionContext.getTarget());
        }
        return map;
    }

    private boolean isFieldAuditable(final AuditableFields field) {
        return auditableFields.isEmpty() || auditableFields.contains(field);
    }
}
