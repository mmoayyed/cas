package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.model.support.email.EmailProperties;
import org.apereo.cas.configuration.model.support.quartz.SchedulingProperties;
import org.apereo.cas.configuration.model.support.sms.SmsProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

/**
 * Configuration properties class for cas.throttle.
 *
 * @author Dmitriy Kopylenko
 * @since 5.0.0
 */
@RequiresModule(name = "cas-server-support-throttle")
@Getter
@Setter
@Accessors(chain = true)
public class ThrottleProperties implements Serializable {

    @Serial
    private static final long serialVersionUID = 6813165633105563813L;

    /**
     * Throttling failure events.
     */
    @NestedConfigurationProperty
    private ThrottleFailureProperties failure = new ThrottleFailureProperties();

    /**
     * Keep failed authentication attempts and throttling locks in a relational database.
     */
    @NestedConfigurationProperty
    private JdbcThrottleProperties jdbc = new JdbcThrottleProperties();

    /**
     * Keep failed authentication attempts and throttling locks in MongoDb.
     */
    @NestedConfigurationProperty
    private MongoDbThrottleProperties mongo = new MongoDbThrottleProperties();

    /**
     * Keep failed authentication attempts and throttling locks in Redis.
     */
    @NestedConfigurationProperty
    private RedisThrottleProperties redis = new RedisThrottleProperties();

    /**
     * Settings related to throttling requests using bucket4j.
     */
    @NestedConfigurationProperty
    private Bucket4jThrottleProperties bucket4j = new Bucket4jThrottleProperties();

    /**
     * Settings related to throttling requests using hazelcast.
     */
    @NestedConfigurationProperty
    private HazelcastThrottleProperties hazelcast = new HazelcastThrottleProperties();

    /**
     * Settings related to throttling requests using LDAP.
     */
    @NestedConfigurationProperty
    private LdapThrottleProperties ldap = new LdapThrottleProperties();

    /**
     * Core throttling settings.
     */
    @NestedConfigurationProperty
    private ThrottleCoreProperties core = new ThrottleCoreProperties();

    /**
     * Scheduler settings to clean up throttled attempts.
     */
    @NestedConfigurationProperty
    private SchedulingProperties schedule = new SchedulingProperties();

    /**
     * Email settings to tell users that their failed attempts turned into a throttle, sent to the address found
     * in the attributes of the user.
     */
    @NestedConfigurationProperty
    private EmailProperties mail = new EmailProperties();

    /**
     * SMS settings to tell users that their failed attempts turned into a throttle, sent to the phone number found
     * in the attributes of the user.
     */
    @NestedConfigurationProperty
    private SmsProperties sms = new SmsProperties();

    public ThrottleProperties() {
        schedule.setEnabled(true);
        schedule.setStartDelay("PT10S");
        schedule.setRepeatInterval("PT30S");
    }
}
