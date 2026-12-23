---
layout: default
title: CAS - OpenID Connect - JWT Authorization Grant
category: Protocols
---
{% include variables.html %}

# OpenID Connect - JWT Authorization Grant

The JWT Authorization grant (also known as JWT Bearer Token grant identified as `urn:ietf:params:oauth:grant-type:jwt-bearer`)
is a grant type that allows a client application to obtain an access token by presenting a JWT assertion to the CAS server, 
instead of using a username/password or client credentials. In the JWT Bearer flow, the client application creates 
and signs a JWT that asserts its identity and then exchanges that token for an access token by sending a `POST`
request to the CAS token endpoint URL passing the JWT under the `assertion` parameter.

A few considerations:

1. The JWT **MUST** be signed. CAS must be able to verify the signature using the public key associated with the client.
2. The JWT **MUST** include claims such as `client_id`, `iss`, `sub`, `aud`, and `exp`.
3. The `aud` claim **MUST** match the token endpoint URL of the CAS server.
4. The client application **MUST** ensure the JWT is valid and has not expired.
5. CAS may optionally be configured to also create and share ID tokens and refresh tokens as part of the response.

## Configuration

{% include_cached casproperties.html properties="cas.authn.oidc.id-token" %}

## Applications

Applications that wish to take advantage of this capability can be registered with CAS as such:

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client-id",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/oidc",
  "name": "MyApplication",
  "id": 1,
  "generateRefreshToken": true,
  "jwks": "file:/path/to/application-keystore.jwks",
  "supportedGrantTypes": [ "java.util.HashSet", [ "urn:ietf:params:oauth:grant-type:jwt-bearer" ] ]
}
```

An application that lists its supported grant types must include this grant to use it; otherwise its requests are refused
with `unauthorized_client`. The assertion names any user as its subject and is trusted on the strength of the application's
own keys, so applications registered from a client ID metadata document, which may only use the authorization code and
refresh token grants, can never obtain tokens this way.
  
Note that JWT validation operations may also be performed via public keys that are 
[dynamically registered](OIDC-Authentication-JWKS-Clients.html) with CAS.
In doing so, it is recommended that the provided JWT here contains a `kid` field that points to the registered public key 
that should be used for validation. Alternatively, the JWT may have a `jwk` header whose thumbprint matches the 
registered public key. Without the appropriate `kid` or `jwk` CAS may not be able to determine which public key to 
use for validation.

Please [see this guide](OIDC-Authentication-JWKS-Clients.html) for more info.

## Identity Assertion Grants

An application can also present an Identity Assertion JWT Authorization Grant (ID-JAG) that a trusted identity provider
issued for CAS, often in another trust domain, to obtain an access token of CAS for its user without a redirect or a
consent screen
([OAuth Identity Assertion Authorization Grant](https://datatracker.ietf.org/doc/draft-ietf-oauth-identity-assertion-authz-grant/)).
The assertion is told apart from the application's own by its type, `oauth-id-jag+jwt`, and the identity provider must
be one of the [trusted issuers](OAuth-ProtocolFlow-TokenExchange.html#trusted-issuers) that CAS settings define and that
the token exchange policy of the application lists.

Unlike the application's own assertions, an ID-JAG is redeemed only by an application that authenticates as it
otherwise does at the token endpoint; a public application, which proves nothing about itself, only redeems an ID-JAG
bound to its request. The ID-JAG must be signed by its issuer, unexpired, carry its identifier (`jti`) and issue time
(`iat`), and be issued for CAS alone, naming the issuer of CAS as its only audience, for the authenticated application,
as its `client_id`, and for no actor. An ID-JAG bound to a DPoP key or a client certificate, with `cnf`, is redeemed only
along with a proof of that key or with that certificate; other binding methods are not supported. A DPoP-bound ID-JAG is
presented with the JWT bearer grant, `urn:ietf:params:oauth:grant-type:jwt-bearer`, along with its DPoP proof; the grant
type `urn:ietf:params:oauth:grant-type:jwt-dpop` that the specification also names is not supported yet. The resources
it names must be absolute URIs; when the application lists the resources it may ask for, the access token is issued for
those of them the ID-JAG names. Its subject names the user, resolved as CAS resolves any user, and none of its other
claims are carried over; the user never signed in to CAS, so the access strategy of the application is enforced for
them. The access token is granted the scopes the ID-JAG names, without the privileged scopes the application is not
registered with, and neither an ID token, as CAS issues those only within its own single sign-on sessions, nor a refresh
token is issued.

Each ID-JAG is redeemed once: CAS remembers the issuer and identifier of a redeemed ID-JAG until it expires and refuses
it if presented again, so the application obtains a new ID-JAG from its identity provider whenever it needs a new access
token. With a [stateless ticket registry](../ticketing/Stateless-Ticket-Registry.html), which keeps no records, an ID-JAG
may be presented again until it expires.

| Error            | Reason                                                                                                                                                                       |
|------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `invalid_grant`  | The ID-JAG is not issued by an issuer the application's policy lists, cannot be verified, has expired, lacks its identifier or issue time, was redeemed before, is not issued for CAS or for the application, names an actor, is bound to a key or certificate the request does not prove possession of, or names a resource that is not an absolute URI without a fragment. |
| `invalid_client` | The application does not authenticate, or is public and presents an ID-JAG that is not bound to its request.                                                                |
| `access_denied`  | The ID-JAG is valid, but the access strategy of the application refuses its user, or it names no resource the application may ask for.                                     |

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/oidc",
  "name": "MyApplication",
  "id": 1,
  "supportedGrantTypes": [ "java.util.HashSet", [ "urn:ietf:params:oauth:grant-type:jwt-bearer" ] ],
  "tokenExchangePolicy": {
    "@class": "org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy",
    "allowedSubjectIssuers": [ "java.util.HashSet", [ "https://idp.example.org" ] ]
  }
}
```

When trusted issuers are defined and the JWT bearer grant is supported, the discovery document of CAS lists
`urn:ietf:params:oauth:grant-profile:id-jag` among its `authorization_grant_profiles_supported`, without naming the
issuers CAS trusts.
