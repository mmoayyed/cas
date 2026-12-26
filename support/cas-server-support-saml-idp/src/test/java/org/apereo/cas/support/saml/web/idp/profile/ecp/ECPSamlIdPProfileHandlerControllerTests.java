package org.apereo.cas.support.saml.web.idp.profile.ecp;

import module java.base;
import org.apereo.cas.support.saml.BaseSamlIdPConfigurationTests;
import org.apereo.cas.support.saml.OpenSamlConfigBean;
import org.apereo.cas.support.saml.SamlIdPConstants;
import org.apereo.cas.support.saml.SamlProtocolConstants;
import org.apereo.cas.support.saml.SamlUtils;
import org.apereo.cas.support.saml.services.SamlRegisteredService;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.spring.RefreshableHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.opensaml.saml.common.SAMLObjectBuilder;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.core.AuthnRequest;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.soap.common.SOAPObjectBuilder;
import org.opensaml.soap.soap11.Body;
import org.opensaml.soap.soap11.Envelope;
import org.opensaml.soap.soap11.FaultString;
import org.opensaml.soap.soap11.Header;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * This is {@link ECPSamlIdPProfileHandlerControllerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("SAML2Web")
class ECPSamlIdPProfileHandlerControllerTests extends BaseSamlIdPConfigurationTests {
    private SamlRegisteredService samlRegisteredService;

    @BeforeEach
    void beforeEach() {
        samlRegisteredService = getSamlRegisteredServiceFor(false, false,
            false, "https://cassp.example.org");
        servicesManager.save(samlRegisteredService);
    }

    @Test
    void verifyOK() throws Exception {
        val headers = HttpUtils.createBasicAuthHeaders("casuser", "casuser");
        val envelope = getEnvelope(openSamlConfigBean, samlRegisteredService.getServiceId());
        val xml = SamlUtils.transformSamlObject(openSamlConfigBean, envelope).toString();
        val result = performEcpRequest(mockMvc, xml, headers);
        assertEquals(HttpStatus.SC_OK, result.getResponse().getStatus());
        assertNull(result.getRequest().getAttribute(SamlIdPConstants.REQUEST_ATTRIBUTE_ERROR));
        assertNull(result.getRequest().getAttribute(FaultString.class.getSimpleName()));
        val content = result.getResponse().getContentAsString();
        assertTrue(content.contains(":Envelope"));
        assertTrue(content.contains("<saml2p:Response"));
        assertTrue(content.contains(StatusCode.SUCCESS));
        assertFalse(content.contains("<form"));
    }

    @Test
    void verifyBadAuthn() throws Exception {
        val headers = HttpUtils.createBasicAuthHeaders("xyz", "123");
        val envelope = getEnvelope(openSamlConfigBean, samlRegisteredService.getServiceId());
        val xml = SamlUtils.transformSamlObject(openSamlConfigBean, envelope).toString();
        val result = performEcpRequest(mockMvc, xml, headers);
        assertEquals(HttpStatus.SC_OK, result.getResponse().getStatus());
        assertNotNull(result.getRequest().getAttribute(SamlIdPConstants.REQUEST_ATTRIBUTE_ERROR));
        assertNotNull(result.getRequest().getAttribute(FaultString.class.getSimpleName()));
        assertTrue(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(result.getRequest()));
    }

    @Test
    void verifyNoCredentials() throws Exception {
        val envelope = getEnvelope(openSamlConfigBean, samlRegisteredService.getServiceId());
        val xml = SamlUtils.transformSamlObject(openSamlConfigBean, envelope).toString();
        val result = performEcpRequest(mockMvc, xml, HttpHeaders.EMPTY);
        assertEquals(HttpStatus.SC_UNAUTHORIZED, result.getResponse().getStatus());
    }

    @Test
    void verifyFailures() throws Exception {
        val headers = HttpUtils.createBasicAuthHeaders("casuser", "casuser");
        val emptyResult = performEcpRequest(mockMvc, StringUtils.EMPTY, headers);
        assertEquals(HttpStatus.SC_OK, emptyResult.getResponse().getStatus());

        val envelope = getEnvelope(openSamlConfigBean, UUID.randomUUID().toString());
        val xml = SamlUtils.transformSamlObject(openSamlConfigBean, envelope).toString();
        val result = performEcpRequest(mockMvc, xml, headers);
        assertEquals(HttpStatus.SC_OK, result.getResponse().getStatus());
        assertNotNull(result.getRequest().getAttribute(SamlIdPConstants.REQUEST_ATTRIBUTE_ERROR));
        assertNotNull(result.getRequest().getAttribute(FaultString.class.getSimpleName()));
        assertFalse(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(result.getRequest()));
    }

    /**
     * With failure throttling on, the throttle sees ECP requests at all, and an ECP login whose HTTP Basic credentials
     * fail counts under the client address and the username of those credentials, and for that username from every
     * client address, as a login does, rather than for the client address alone.
     */
    @Nested
    @TestPropertySource(properties = {
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.failure.range-seconds=60"
    })
    class ThrottledTests extends BaseSamlIdPConfigurationTests {
        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttledSubmissionsStore;

        @Test
        void verifyFailedLoginCountsForUsername() throws Exception {
            val registeredService = getSamlRegisteredServiceFor(false, false, false, "https://cassp.example.org");
            servicesManager.save(registeredService);
            val username = "ecp-" + UUID.randomUUID();
            val xml = SamlUtils.transformSamlObject(openSamlConfigBean, getEnvelope(openSamlConfigBean, registeredService.getServiceId())).toString();
            val result = performEcpRequest(mockMvc, xml, HttpUtils.createBasicAuthHeaders(username, "guess"));
            assertTrue(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(result.getRequest()));
            val account = Objects.requireNonNull(throttledSubmissionsStore.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX + username),
                () -> "Throttled attempts: " + throttledSubmissionsStore.entries().toList());
            assertEquals(1, account.getFailures());
            val records = throttledSubmissionsStore.find(ThrottledRequestFilter.usernameKey(username), null)
                .filter(record -> !Strings.CS.startsWith(record.getKey(), ThrottledSubmission.ACCOUNT_KEY_PREFIX))
                .toList();
            assertEquals(1, records.size());
            assertEquals(1, records.getFirst().getFailures());
            assertEquals(username, records.getFirst().getUsername());
        }

        /**
         * Only the ECP endpoint, the one endpoint of the identity provider that checks credentials, runs the throttle:
         * once failures throttle a client address there, its ECP requests are refused, while a SAML2 POST SSO request
         * and a SOAP attribute query from the same address are not, since the throttle never runs for them.
         */
        @Test
        void verifyOnlyEcpIsThrottled() throws Exception {
            val address = "10.66.0.1";
            val xml = SamlUtils.transformSamlObject(openSamlConfigBean, getEnvelope(openSamlConfigBean, "https://cassp.example.org")).toString();
            for (var i = 0; i < 3; i++) {
                assertEquals(HttpStatus.SC_UNAUTHORIZED, performEcpRequest(mockMvc, xml, HttpHeaders.EMPTY, address).getResponse().getStatus());
            }
            val ecp = performEcpRequest(mockMvc, xml, HttpHeaders.EMPTY, address);
            assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, ecp.getResponse().getStatus());

            val authnRequest = SamlUtils.transformSamlObject(openSamlConfigBean, getAuthnRequestFor(UUID.randomUUID().toString())).toString();
            val sso = mockMvc.perform(post(SamlIdPConstants.ENDPOINT_SAML2_SSO_PROFILE_POST)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .param(SamlProtocolConstants.PARAMETER_SAML_REQUEST, EncodingUtils.encodeBase64(authnRequest))
                    .with(fromAddress(address)))
                .andReturn();
            assertNotEquals(HttpStatus.SC_TOO_MANY_REQUESTS, sso.getResponse().getStatus());
            assertEquals(countRefreshableInterceptors(sso) + 1, countRefreshableInterceptors(ecp));

            val query = mockMvc.perform(post(SamlIdPConstants.ENDPOINT_SAML2_SOAP_ATTRIBUTE_QUERY)
                    .contentType(MediaType.TEXT_XML)
                    .content("<Envelope/>")
                    .with(fromAddress(address)))
                .andReturn();
            assertNotEquals(HttpStatus.SC_TOO_MANY_REQUESTS, query.getResponse().getStatus());
            assertEquals(countRefreshableInterceptors(sso), countRefreshableInterceptors(query));
        }

        private static long countRefreshableInterceptors(final MvcResult result) {
            return Arrays.stream(Objects.requireNonNull(result.getInterceptors()))
                .filter(RefreshableHandlerInterceptor.class::isInstance)
                .count();
        }
    }

    private static RequestPostProcessor fromAddress(final String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private static MvcResult performEcpRequest(final MockMvc mockMvc, final String xml, final HttpHeaders headers) throws Exception {
        return performEcpRequest(mockMvc, xml, headers, "127.0.0.1");
    }

    private static MvcResult performEcpRequest(final MockMvc mockMvc, final String xml, final HttpHeaders headers,
                                               final String address)
            throws Exception {
        val builder = post(SamlIdPConstants.ENDPOINT_SAML2_IDP_ECP_PROFILE_SSO)
            .with(fromAddress(address))
            .contentType(MediaType.TEXT_XML)
            .accept(MediaType.TEXT_XML, MediaType.valueOf(SamlIdPConstants.ECP_SOAP_PAOS_CONTENT_TYPE));
        if (headers != null) {
            headers.forEach((key, values) -> values.forEach(value -> builder.header(key, value)));
        }
        if (StringUtils.isNotBlank(xml)) {
            builder.content(xml.getBytes(StandardCharsets.UTF_8));
        }
        return mockMvc.perform(builder).andReturn();
    }


    private static Envelope getEnvelope(final OpenSamlConfigBean openSamlConfigBean, final String entityId) {
        var builder = (SOAPObjectBuilder) openSamlConfigBean.getBuilderFactory()
            .getBuilder(Envelope.DEFAULT_ELEMENT_NAME);
        var envelope = (Envelope) builder.buildObject();

        builder = (SOAPObjectBuilder) openSamlConfigBean.getBuilderFactory()
            .getBuilder(Header.DEFAULT_ELEMENT_NAME);
        val header = (Header) builder.buildObject();
        envelope.setHeader(header);

        builder = (SOAPObjectBuilder) openSamlConfigBean.getBuilderFactory()
            .getBuilder(Body.DEFAULT_ELEMENT_NAME);
        val body = (Body) builder.buildObject();
        body.getUnknownXMLObjects().add(getAuthnRequest(openSamlConfigBean, entityId));
        envelope.setBody(body);
        return envelope;
    }

    private static AuthnRequest getAuthnRequest(final OpenSamlConfigBean openSamlConfigBean, final String entityId) {
        var builder = (SAMLObjectBuilder) openSamlConfigBean.getBuilderFactory()
            .getBuilder(AuthnRequest.DEFAULT_ELEMENT_NAME);
        var authnRequest = (AuthnRequest) builder.buildObject();
        authnRequest.setProtocolBinding(SAMLConstants.SAML2_PAOS_BINDING_URI);
        builder = (SAMLObjectBuilder) openSamlConfigBean.getBuilderFactory()
            .getBuilder(Issuer.DEFAULT_ELEMENT_NAME);
        val issuer = (Issuer) builder.buildObject();
        issuer.setValue(entityId);
        authnRequest.setIssuer(issuer);
        return authnRequest;
    }

}
