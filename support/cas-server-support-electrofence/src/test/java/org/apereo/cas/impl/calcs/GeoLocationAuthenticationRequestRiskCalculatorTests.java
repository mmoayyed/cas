package org.apereo.cas.impl.calcs;

import module java.base;
import org.apereo.cas.api.AuthenticationRequestRiskCalculator;
import org.apereo.cas.api.AuthenticationRiskScore;
import org.apereo.cas.authentication.CasSSLContext;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.adaptive.geo.GeoLocationRequest;
import org.apereo.cas.authentication.adaptive.geo.GeoLocationResponse;
import org.apereo.cas.authentication.adaptive.geo.GeoLocationService;
import org.apereo.cas.impl.engine.DefaultAuthenticationRiskEvaluator;
import org.apereo.cas.impl.mock.MockTicketGrantingTicketCreatedEventProducer;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.support.events.ticket.CasTicketGrantingTicketCreatedEvent;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link GeoLocationAuthenticationRequestRiskCalculatorTests}.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@Import(GeoLocationAuthenticationRequestRiskCalculatorTests.GeoLocationServiceTestConfiguration.class)
@TestPropertySource(properties = "cas.authn.adaptive.risk.geo-location.enabled=true")
@Tag("GeoLocation")
class GeoLocationAuthenticationRequestRiskCalculatorTests extends BaseAuthenticationRequestRiskCalculatorTests {
    
    @Test
    void verifyTestWhenNoAuthnEventsFoundForUser() {
        val authentication = CoreAuthenticationTestUtils.getAuthentication("geoperson");
        val service = RegisteredServiceTestUtils.getRegisteredService("test");
        val request = new MockHttpServletRequest();
        val score = authenticationRiskEvaluator.evaluate(authentication, service, ClientInfo.from(request));
        assertTrue(score.isHighestRisk());
    }

    @Test
    void verifyTestWithGeoLoc() throws Throwable {
        val id = UUID.randomUUID().toString();
        MockTicketGrantingTicketCreatedEventProducer.createEvent(id, casEventRepository);
        val authentication = CoreAuthenticationTestUtils.getAuthentication(id);
        val service = RegisteredServiceTestUtils.getRegisteredService("test");
        val request = new MockHttpServletRequest();
        request.setParameter("geolocation", "40,70,1000,100");
        val score = authenticationRiskEvaluator.evaluate(authentication, service, ClientInfo.from(request));
        assertTrue(score.isHighestRisk());
    }

    @Test
    void verifyTestWhenAuthnEventsFoundForUser() {
        HttpsURLConnection.setDefaultHostnameVerifier(CasSSLContext.disabled().getHostnameVerifier());
        HttpsURLConnection.setDefaultSSLSocketFactory(CasSSLContext.disabled().getSslContext().getSocketFactory());

        val authentication = CoreAuthenticationTestUtils.getAuthentication("casuser");
        val service = RegisteredServiceTestUtils.getRegisteredService("test");
        val request = new MockHttpServletRequest();
        request.setRemoteAddr("172.217.11.174");
        request.setLocalAddr("127.0.0.1");
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        val score = authenticationRiskEvaluator.evaluate(authentication, service, ClientInfo.from(request));
        assertTrue(score.isHighestRisk());
    }

    @Nested
    @TestPropertySource(properties = "cas.authn.adaptive.risk.impossible-travel.enabled=true")
    class ImpossibleTravelTests {
        @Autowired
        @Qualifier("impossibleTravelAuthenticationRequestRiskCalculator")
        private AuthenticationRequestRiskCalculator impossibleTravelCalculator;

        @Test
        void verifyImpossibleTravelIsDecisive() throws Throwable {
            val user = UUID.randomUUID().toString();
            recordLogin(user, Duration.ofHours(10), "48.85", "2.35");
            recordLogin(user, Duration.ofHours(1), "40.71", "-74.005");
            recordLogin(user, Duration.ofMinutes(5), null, null);
            val authentication = CoreAuthenticationTestUtils.getAuthentication(user);
            val service = RegisteredServiceTestUtils.getRegisteredService("test");
            val clientInfo = clientInfoAt("51.507,-0.127,100,100");

            val score = impossibleTravelCalculator.calculate(authentication, service, clientInfo);
            assertTrue(score.isHighestRisk());
            assertTrue(score.isDecisive());
            val evaluator = new DefaultAuthenticationRiskEvaluator(List.of(impossibleTravelCalculator,
                (_, _, _) -> AuthenticationRiskScore.lowestRiskScore()), casProperties, casEventRepository);
            val evaluated = evaluator.evaluate(authentication, service, clientInfo);
            assertTrue(evaluated.isHighestRisk());
            assertTrue(evaluator.isRiskyAuthenticationScore(evaluated, authentication, service));
            assertEquals(2, evaluated.getCalculators().size());
            assertEquals(new AuthenticationRiskScore.CalculatorScore("impossibleTravel", BigDecimal.ONE, 1, true),
                evaluated.getCalculators().getFirst());
            assertFalse(evaluated.getCalculators().getLast().decisive());

            val impossibleTravel = casProperties.getAuthn().getAdaptive().getRisk().getImpossibleTravel();
            impossibleTravel.setDecisive(false);
            try {
                val averaged = impossibleTravelCalculator.calculate(authentication, service, clientInfo);
                assertTrue(averaged.isHighestRisk());
                assertFalse(averaged.isDecisive());
                val evaluatedAverage = evaluator.evaluate(authentication, service, clientInfo);
                assertEquals(0, new BigDecimal("0.50").compareTo(evaluatedAverage.getScore()));
                assertFalse(evaluator.isRiskyAuthenticationScore(evaluatedAverage, authentication, service));

                impossibleTravel.setWeight(3);
                val weighted = evaluator.evaluate(authentication, service, clientInfo);
                assertEquals(0, new BigDecimal("0.75").compareTo(weighted.getScore()));
                assertTrue(evaluator.isRiskyAuthenticationScore(weighted, authentication, service));
                assertEquals(3, weighted.getCalculators().getFirst().weight());
            } finally {
                impossibleTravel.setDecisive(true);
                impossibleTravel.setWeight(1);
            }

            impossibleTravel.setWeight(0);
            try {
                val ignored = evaluator.evaluate(authentication, service, clientInfo);
                assertTrue(ignored.isLowestRisk());
                assertEquals(new AuthenticationRiskScore.CalculatorScore("impossibleTravel", BigDecimal.ONE, 0, false),
                    ignored.getCalculators().getFirst());
                val alone = new DefaultAuthenticationRiskEvaluator(List.of(impossibleTravelCalculator), casProperties, casEventRepository)
                    .evaluate(authentication, service, clientInfo);
                assertTrue(alone.isHighestRisk());
                assertEquals(1, alone.getCalculators().size());
            } finally {
                impossibleTravel.setWeight(1);
            }
        }

        @Test
        void verifyPossibleTravel() throws Throwable {
            val service = RegisteredServiceTestUtils.getRegisteredService("test");
            val traveler = UUID.randomUUID().toString();
            recordLogin(traveler, Duration.ofHours(10), "40.71", "-74.005");
            val travelerScore = impossibleTravelCalculator.calculate(CoreAuthenticationTestUtils.getAuthentication(traveler),
                service, clientInfoAt("51.507,-0.127,100,100"));
            assertTrue(travelerScore.isLowestRisk());
            assertFalse(travelerScore.isDecisive());

            val commuter = UUID.randomUUID().toString();
            recordLogin(commuter, Duration.ofMinutes(1), "40.71", "-74.005");
            assertTrue(impossibleTravelCalculator.calculate(CoreAuthenticationTestUtils.getAuthentication(commuter),
                service, clientInfoAt("40.735,-74.172,100,100")).isLowestRisk());
            assertTrue(impossibleTravelCalculator.calculate(CoreAuthenticationTestUtils.getAuthentication(commuter),
                service, ClientInfo.from(new MockHttpServletRequest())).isLowestRisk());

            val newcomer = UUID.randomUUID().toString();
            recordLogin(newcomer, Duration.ofMinutes(1), "0", "0");
            assertTrue(impossibleTravelCalculator.calculate(CoreAuthenticationTestUtils.getAuthentication(newcomer),
                service, clientInfoAt("51.507,-0.127,100,100")).isLowestRisk());
        }

        private void recordLogin(final String user, final Duration ago,
                                 @Nullable final String latitude, @Nullable final String longitude)
                throws Throwable {
            val event = new CasEvent();
            event.setType(CasTicketGrantingTicketCreatedEvent.class.getName());
            event.setCreationTime(Instant.now().minus(ago));
            event.putTimestamp(event.getCreationTime().toEpochMilli());
            event.putEventId("TGT-" + UUID.randomUUID());
            event.setPrincipalId(user);
            if (latitude != null && longitude != null) {
                val location = new GeoLocationRequest();
                location.setLatitude(latitude);
                location.setLongitude(longitude);
                event.putGeoLocation(location);
            }
            casEventRepository.save(event);
        }

        private static ClientInfo clientInfoAt(final String geoLocation) {
            val request = new MockHttpServletRequest();
            request.setParameter("geolocation", geoLocation);
            return ClientInfo.from(request);
        }
    }

    @TestConfiguration(value = "GeoLocationServiceTestConfiguration", proxyBeanMethods = false)
    static class GeoLocationServiceTestConfiguration {
        @Bean
        public GeoLocationService geoLocationService() throws Throwable {
            val service = mock(GeoLocationService.class);
            val response = new GeoLocationResponse();
            response.addAddress("MSIE");
            when(service.locate(anyString(), any(GeoLocationRequest.class))).thenReturn(response);
            return service;
        }
    }
}
