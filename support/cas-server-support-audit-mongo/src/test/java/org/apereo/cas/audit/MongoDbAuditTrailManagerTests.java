package org.apereo.cas.audit;

import module java.base;
import org.apereo.cas.audit.spi.BaseAuditConfigurationTests;
import org.apereo.cas.config.CasSupportMongoDbAuditAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.Getter;
import lombok.val;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.audit.AuditTrailManager;
import org.apereo.inspektr.common.web.ClientInfo;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link MongoDbAuditTrailManagerTests}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@SpringBootTest(classes = {
    BaseAuditConfigurationTests.SharedTestConfiguration.class,
    CasSupportMongoDbAuditAutoConfiguration.class
},
    properties = {
        "cas.audit.mongo.host=localhost",
        "cas.audit.mongo.port=27017",
        "cas.audit.mongo.drop-collection=true",
        "cas.audit.mongo.asynchronous=false",
        "cas.audit.mongo.user-id=root",
        "cas.audit.mongo.password=secret",
        "cas.audit.mongo.database-name=audit",
        "cas.audit.mongo.authentication-database-name=admin"
    })
@Tag("MongoDb")
@ExtendWith(CasTestExtension.class)
@Getter
@EnabledIfListeningOnPort(port = 27017)
class MongoDbAuditTrailManagerTests extends BaseAuditConfigurationTests {

    @Autowired
    @Qualifier("mongoDbAuditTrailManager")
    private AuditTrailManager auditTrailManager;

    /**
     * Refreshing the configuration rebuilds the audit trail manager without dropping its collection, which the
     * configuration asks for at startup, so the audit trail survives the refresh. The refresh runs in a context of its own.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        BaseAuditConfigurationTests.SharedTestConfiguration.class,
        CasSupportMongoDbAuditAutoConfiguration.class
    }, properties = {
        "cas.audit.mongo.host=localhost",
        "cas.audit.mongo.port=27017",
        "cas.audit.mongo.collection=MongoDbCasAuditRefreshRepository",
        "cas.audit.mongo.drop-collection=true",
        "cas.audit.mongo.asynchronous=false",
        "cas.audit.mongo.user-id=root",
        "cas.audit.mongo.password=secret",
        "cas.audit.mongo.database-name=audit",
        "cas.audit.mongo.authentication-database-name=admin"
    })
    @ExtendWith(CasTestExtension.class)
    class RefreshTests {
        @Autowired
        @Qualifier("mongoDbAuditTrailManager")
        private AuditTrailManager auditTrailManager;

        @Autowired
        @Qualifier("refreshScope")
        private RefreshScope refreshScope;

        @Autowired
        private ConfigurableApplicationContext applicationContext;

        @Test
        void verifyAuditTrailSurvivesRefresh() {
            val principal = "refresh-" + UUID.randomUUID();
            val clientInfo = new ClientInfo("1.2.3.4", "1.2.3.4", UUID.randomUUID().toString(), "London");
            auditTrailManager.record(new AuditActionContext(principal, "TEST", "TEST", "CAS",
                LocalDateTime.now(Clock.systemUTC()), clientInfo));
            refreshScope.refreshAll();
            val manager = applicationContext.getBean("mongoDbAuditTrailManager", AuditTrailManager.class);
            assertNotSame(auditTrailManager, manager);
            val criteria = Map.<AuditTrailManager.WhereClauseFields, Object>of(
                AuditTrailManager.WhereClauseFields.DATE, LocalDateTime.now(Clock.systemUTC()).minusDays(1),
                AuditTrailManager.WhereClauseFields.PRINCIPAL, principal);
            assertFalse(manager.getAuditRecords(criteria).isEmpty());
            val definition = (AbstractBeanDefinition) applicationContext.getBeanFactory().getBeanDefinition("mongoDbAuditTemplate");
            assertFalse(definition.isDefaultCandidate());
        }
    }
}
