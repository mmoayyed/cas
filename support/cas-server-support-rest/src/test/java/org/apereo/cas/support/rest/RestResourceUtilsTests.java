package org.apereo.cas.support.rest;

import module java.base;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.adaptive.UnauthorizedAuthenticationException;
import org.apereo.cas.support.rest.resources.RestResourceUtils;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.core.JacksonException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link RestResourceUtilsTests}.
 *
 * @author john.j.cool
 * @since 6.1.6
 */
@Tag("RestfulApi")
class RestResourceUtilsTests {
    @Test
    void verifyCreateResponseEntityForAuthnFailure() {
        val request = new MockHttpServletRequest();
        val map = CollectionUtils.<String, Throwable>wrap(
            UnauthorizedAuthenticationException.class.getSimpleName(),
            new UnauthorizedAuthenticationException("test")
        );
        val applicationContext = new StaticApplicationContext();
        applicationContext.refresh();
        val response = RestResourceUtils.createResponseEntityForAuthnFailure(
            new AuthenticationException("test", map, new HashMap<>()),
            request, applicationContext);

        assertTrue(response.getStatusCode().isError());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().contains(UnauthorizedAuthenticationException.class.getSimpleName()));
    }

    @Test
    void verifyFailureToWriteResponseIsLogged() {
        val failure = new JacksonException("Unable to write") {
        };
        val handlerError = mock(Exception.class);
        when(handlerError.getMessage()).thenThrow(failure);
        val exception = new AuthenticationException("test", CollectionUtils.<String, Throwable>wrap("handler", handlerError), new HashMap<>());
        try (val logging = mockStatic(LoggingUtils.class)) {
            val response = RestResourceUtils.createResponseEntityForAuthnFailure(exception,
                new MockHttpServletRequest(), new StaticApplicationContext());
            assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
            logging.verify(() -> LoggingUtils.error(any(), same(failure)));
        }
    }
}
