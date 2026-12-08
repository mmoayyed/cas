package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.util.CasVersion;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Names the version of CAS as the version of the MCP server that clients see in its server information, unless the
 * deployment sets one of its own. Spring AI otherwise reports {@code 1.0.0}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class CasMcpServerVersionPostProcessor implements BeanPostProcessor {
    /**
     * The version Spring AI reports when none is set.
     */
    public static final String DEFAULT_VERSION = "1.0.0";

    @Override
    public Object postProcessBeforeInitialization(final Object bean, final String beanName) {
        if (bean instanceof final McpServerProperties properties) {
            val version = CasVersion.getVersion();
            if (StringUtils.isNotBlank(version)
                && (StringUtils.isBlank(properties.getVersion()) || DEFAULT_VERSION.equals(properties.getVersion()))) {
                properties.setVersion(version);
            }
        }
        return bean;
    }
}
