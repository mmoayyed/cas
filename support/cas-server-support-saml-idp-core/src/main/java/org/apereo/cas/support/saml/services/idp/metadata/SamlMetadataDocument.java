package org.apereo.cas.support.saml.services.idp.metadata;

import module java.base;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.SuperBuilder;
import org.springframework.data.annotation.Id;
import tools.jackson.databind.ObjectMapper;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

/**
 * This is {@link SamlMetadataDocument}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Entity
@Table(name = "SamlMetadataDocument",
    indexes = @Index(name = "idx_saml_metadata_entity_id", columnList = "entityId"))
@Getter
@Setter
@NoArgsConstructor
@SuperBuilder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SamlMetadataDocument implements Serializable {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();
    
    @Serial
    private static final long serialVersionUID = -721955605616455236L;

    private static final long MAX_ASSIGNED_ID = 1L << 53;
    
    @JsonProperty("id")
    @jakarta.persistence.Id
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO, generator = "native")
    private long id;

    @JsonProperty("name")
    @Column(nullable = false)
    private String name;

    @JsonProperty("entityId")
    @Column(name = "entityId", length = 512)
    private String entityId;

    @JsonProperty("value")
    @Lob
    @Column(name = "value", length = Integer.MAX_VALUE)
    private String value;

    @JsonProperty("signature")
    @Lob
    @Column(name = "signature", length = Integer.MAX_VALUE)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String signature;

    /**
     * Gets base-64 decoded value if needed, or the value itself.
     *
     * @return the decoded value
     */
    @JsonIgnore
    public String getDecodedValue() {
        if (EncodingUtils.isBase64(value)) {
            return EncodingUtils.decodeBase64ToString(value);
        }
        return value;
    }

    /**
     * Assign an id if the document has none: a random number, so that documents that different CAS nodes store, or that
     * one node stores at the same moment from different threads or after a restart, do not share an id and overwrite or
     * remove each other. Ids stay below {@value #MAX_ASSIGNED_ID}, so that JSON clients written in JavaScript read them
     * exactly.
     *
     * @return the saml metadata document
     */
    @CanIgnoreReturnValue
    public SamlMetadataDocument assignIdIfNecessary() {
        if (id <= 0) {
            id = RandomUtils.nextLong(1, MAX_ASSIGNED_ID);
        }
        return this;
    }

    /**
     * To json string.
     *
     * @return the string
     */
    @JsonIgnore
    public String toJson() {
        return MAPPER.writeValueAsString(this);
    }
}
