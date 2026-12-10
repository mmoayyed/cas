package org.apereo.cas.mcp.oauth;

import module java.base;

/**
 * The OAuth client CAS registers for Palantir, so that an administrator signed in to Palantir can sign in to the MCP
 * server with CAS and call it with an access token, as any MCP client would: a public client that uses PKCE, returns to
 * Palantir and asks for the MCP scopes, with the consent page of CAS.
 *
 * @author Misagh Moayyed
 * @param clientId     the client id
 * @param redirectUri  where CAS returns the authorization code
 * @param scopes       the scopes it asks for
 * @param resource     the MCP endpoint, as the resource the token is issued for
 * @param discoveryUrl where Palantir finds the authorization and token endpoints
 * @since 8.2.0
 */
public record CasMcpPalantirClient(String clientId, String redirectUri, List<String> scopes, String resource, String discoveryUrl) {
    /**
     * The client id.
     */
    public static final String CLIENT_ID = "cas-palantir-mcp";

    /**
     * The path of Palantir, under the CAS prefix, that CAS returns the authorization code to.
     */
    public static final String CALLBACK_PATH = "/palantir/mcp-callback";

    /**
     * The bean name.
     */
    public static final String BEAN_NAME = "casMcpPalantirClient";
}
