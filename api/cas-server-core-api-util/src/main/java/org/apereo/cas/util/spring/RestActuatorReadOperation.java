package org.apereo.cas.util.spring;

import module java.base;

/**
 * This is {@link RestActuatorReadOperation}.
 * <p>
 * Marks a mapping of a {@link RestActuatorEndpoint} that changes nothing although it is not a
 * {@code GET}, such as one that validates, checks or computes what its request body carries.
 * Such a mapping is kept when the endpoint's access is {@code READ_ONLY}, as {@code GET} mappings are.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RestActuatorReadOperation {
}
