package org.apereo.cas.aup.jpa;

import module java.base;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * That a user accepted the acceptable usage policy, and when. A user who has a record has accepted the policy; forgetting
 * the acceptance removes the record.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Entity
@Table(name = "AcceptableUsagePolicyRecord")
@Getter
@Setter
@NoArgsConstructor
public class JpaAcceptableUsagePolicyRecord implements Serializable {
    @Serial
    private static final long serialVersionUID = -6215432618893720914L;

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private long id;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(nullable = false)
    private Instant acceptedDate;
}
