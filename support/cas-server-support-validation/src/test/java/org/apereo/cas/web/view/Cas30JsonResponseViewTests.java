package org.apereo.cas.web.view;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.CasViewConstants;
import org.apereo.cas.authentication.DefaultAuthenticationAttributeReleasePolicy;
import org.apereo.cas.authentication.DefaultAuthenticationServiceSelectionPlan;
import org.apereo.cas.authentication.DefaultAuthenticationServiceSelectionStrategy;
import org.apereo.cas.authentication.ProtocolAttributeEncoder;
import org.apereo.cas.authentication.support.NoOpProtocolAttributeEncoder;
import org.apereo.cas.services.web.view.AbstractCasView;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.validation.Assertion;
import org.apereo.cas.web.view.attributes.DefaultCas30ProtocolAttributesRenderer;
import org.apereo.cas.web.view.json.Cas30JsonResponseView;
import org.apereo.cas.web.view.json.CasJsonServiceResponse;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.View;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link Cas30ResponseView}.
 *
 * @author Misagh Moayyed
 * @since 4.0.0
 */
@Tag("CAS")
@ExtendWith(CasTestExtension.class)
class Cas30JsonResponseViewTests extends Cas30ResponseViewTests {
    @Override
    protected AbstractCasView getCasViewToRender(final ProtocolAttributeEncoder encoder, final View viewDelegated) {
        return getCasView(true, encoder, viewDelegated);
    }

    private Cas30JsonResponseView getCasView(final boolean success, final ProtocolAttributeEncoder encoder, final View viewDelegated) {
        return new Cas30JsonResponseView(success,
            encoder,
            servicesManager,
            viewDelegated,
            new DefaultAuthenticationAttributeReleasePolicy("attribute"),
            new DefaultAuthenticationServiceSelectionPlan(new DefaultAuthenticationServiceSelectionStrategy()),
            new DefaultCas30ProtocolAttributesRenderer(),
            getAttributeDefinitionStore());
    }

    @Override
    protected Map getRenderedViewModelMap(final MockHttpServletRequest req) {
        val response = (CasJsonServiceResponse) req.getAttribute(Cas30JsonResponseView.ATTRIBUTE_NAME_MODEL_SERVICE_RESPONSE);
        assertNotNull(response, "Response cannot be null");
        val success = response.getAuthenticationSuccess();
        assertNotNull(response, "Authentication success cannot be null");
        return success.getAttributes();
    }

    @Test
    void verifyFailureView() throws Throwable {
        val response = new MockHttpServletResponse();
        val view = getCasView(false, new NoOpProtocolAttributeEncoder(), getDelegatedView());
        val model = new HashMap<String, Object>();
        model.put(CasViewConstants.MODEL_ATTRIBUTE_NAME_ERROR_CODE, "code");
        model.put(CasViewConstants.MODEL_ATTRIBUTE_NAME_ERROR_DESCRIPTION, "description");
        val request = new MockHttpServletRequest();
        try (val logging = mockStatic(LoggingUtils.class)) {
            view.render(model, request, response);
            logging.verify(() -> LoggingUtils.error(any(), anyString(), any()), never());
        }
        val casResponse = (CasJsonServiceResponse) request.getAttribute(Cas30JsonResponseView.ATTRIBUTE_NAME_MODEL_SERVICE_RESPONSE);
        assertNotNull(casResponse.getAuthenticationFailure().getCode());
        assertNotNull(casResponse.getAuthenticationFailure().getDescription());
    }

    @Test
    void verifyFailureToBuildResponseIsLogged() throws Throwable {
        val failure = new IllegalStateException("Attributes cannot be released");
        val assertion = mock(Assertion.class);
        when(assertion.getPrimaryAuthentication()).thenThrow(failure);
        val model = new HashMap<String, Object>();
        model.put(CasViewConstants.MODEL_ATTRIBUTE_NAME_ASSERTION, assertion);
        val request = new MockHttpServletRequest();
        val view = getCasView(true, new NoOpProtocolAttributeEncoder(), getDelegatedView());
        try (val logging = mockStatic(LoggingUtils.class)) {
            view.render(model, request, new MockHttpServletResponse());
            logging.verify(() -> LoggingUtils.error(any(), anyString(), same(failure)));
        }
        val casResponse = (CasJsonServiceResponse) request.getAttribute(Cas30JsonResponseView.ATTRIBUTE_NAME_MODEL_SERVICE_RESPONSE);
        assertNull(casResponse.getAuthenticationSuccess());
        assertEquals(CasProtocolConstants.ERROR_CODE_INTERNAL_ERROR, casResponse.getAuthenticationFailure().getCode());
        assertNotNull(casResponse.getAuthenticationFailure().getDescription());
    }
}
