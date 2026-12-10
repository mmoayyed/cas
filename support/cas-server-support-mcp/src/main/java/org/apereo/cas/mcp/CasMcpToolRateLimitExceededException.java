package org.apereo.cas.mcp;

import module java.base;
import lombok.Getter;

/**
 * This is {@link CasMcpToolRateLimitExceededException}, thrown when a caller has called an MCP tool more often in the last
 * minute than CAS allows; the message tells the caller when to try again.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Getter
public class CasMcpToolRateLimitExceededException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = -2398812473928471652L;

    /**
     * How long the caller should wait before calling the tool again.
     */
    private final Duration retryAfter;

    public CasMcpToolRateLimitExceededException(final String tool, final Duration retryAfter) {
        super("Too many calls of %s in the last minute; try again in %d seconds".formatted(tool, retryAfter.toSeconds()));
        this.retryAfter = retryAfter;
    }
}
