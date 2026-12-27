package org.apereo.cas.web.support;

import module java.base;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * This is {@link JpaThrottledSubmission}, the record of failed authentication attempts and of the lock that a
 * throttle places on them, kept in a relational database. It is identified by a digest of its key, since the key
 * carries a username of any length.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Entity
@Table(name = "CasThrottledSubmission", indexes = {
    @Index(name = "idx_throttle_username_key", columnList = "USERNAME_KEY"),
    @Index(name = "idx_throttle_client_ip", columnList = "CLIENT_IP_ADDRESS")
})
@Getter
@Setter
@ToString
@NoArgsConstructor
@Accessors(chain = true)
public class JpaThrottledSubmission implements Serializable {
    @Serial
    private static final long serialVersionUID = 1906457315374263429L;

    @Id
    @Column(name = "ID", length = 64, nullable = false)
    private String id;

    @Column(name = "SUBMISSION_KEY", nullable = false, length = Integer.MAX_VALUE)
    private String submissionKey;

    @Column(name = "SUBMISSION_ID")
    private String submissionId;

    @Column(name = "USERNAME", length = 512)
    private String username;

    @Column(name = "CLIENT_IP_ADDRESS", length = 512)
    private String clientIpAddress;

    @Column(name = "TENANT", length = 512)
    private String tenant;

    @Column(name = "USERNAME_KEY", length = 512)
    private String usernameKey;

    @Column(name = "ATTEMPTED_USERNAME", length = 512)
    private String attemptedUsername;

    @Column(name = "FAILURES")
    private int failures;

    @Column(name = "FIRST_FAILURE_DATE")
    private Instant firstFailureDate;

    @Column(name = "LOCKS")
    private int locks;

    @Column(name = "PENDING")
    private int pending;

    @Column(name = "PREVIOUS_PENDING")
    private int previousPending;

    @Column(name = "RESERVATION_BUCKET_DATE")
    private Instant reservationBucketDate;

    @Column(name = "ENDPOINT", length = 512)
    private String endpoint;

    @Column(name = "NODE", length = 512)
    private String node;

    @Column(name = "SUBMISSION_DATE", nullable = false)
    private Instant submissionDate;

    @Column(name = "EXPIRATION_DATE")
    private Instant expirationDate;
}
