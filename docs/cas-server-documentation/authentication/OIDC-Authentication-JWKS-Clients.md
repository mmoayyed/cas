---
layout: default
title: CAS - Application JWKS Management - OpenID Connect Authentication
category: Protocols
---
{% include variables.html %}

#  Application JWKS Management - OpenID Connect Authentication

CAS operations that require access to an applications's JSON web keystore (i.e. JWKS) typically need to 
reference an endpoint or resource to retrieve the public keys for validation, etc. This is done inside
the application registration entry.

{% tabs clientjwks %}

{% tab clientjwks Static Resource %}
   
The JWKS can be stored as a static resource on the file system 
or classpath and referenced in the application registration entry as follows:

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client-id",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/oidc",
  "name": "MyApplication",
  "id": 1,
  "jwks": "file:/path/to/application-keystore.jwks"
}
```

{% endtab %}

{% tab clientjwks URL Resource %}

CAS requires a direct route to a remote JWKS URL. It resolves the hostname once and connects to an address from the
validated set. Private and loopback addresses are allowed. A key set larger than 1 MiB is not read. A key set at an `https` URL
is requested with the TLS settings of the [HTTP client of CAS](../authentication/Configuring-Proxy-Authentication.html#handling-ssl-enabled-proxy-urls),
such as its trust store and host name verification. When those settings trust every certificate, as they do when host
name verification is turned off, keys are not requested with them: the server certificate is checked against the trust of
the Java runtime instead, and CAS logs a warning. The application registration entry can reference a remote key set as
follows:

```json
{
  "@class": "org.apereo.cas.services.OidcRegisteredService",
  "clientId": "client-id",
  "clientSecret": "secret",
  "serviceId": "^https://app.example.org/oidc",
  "name": "MyApplication",
  "id": 1,
  "jwks": "https://app.example.org/keystore.jwks"
}
```

{% endtab %}

{% endtabs %}

## Request Objects

A signed request object is verified with the keys of the application, as defined above. A request object signed with
`HS256`, `HS384` or `HS512` is verified with the client secret of the application instead, as
[OpenID Connect](https://openid.net/specs/openid-connect-core-1_0.html#Signing) describes: each client secret that has
not expired is tried, provided it is at least as long as the hash output of the algorithm, that is 32, 48 or 64 bytes.
Client secrets are checked for expiry and decoded the same way as when the application authenticates with them.
Request objects must be signed: an unsigned request object, whose algorithm is `none`, carries no proof of who sent it
and is refused with `invalid_request_object`, and discovery does not advertise `none` for request objects.

A request object sent to the authorization or the pushed authorization endpoint must also say who issued it, to whom,
and until when, as [RFC 9101](https://www.rfc-editor.org/rfc/rfc9101#section-4) and
[FAPI 2.0](https://openid.net/specs/fapi-message-signing-2_0.html) ask; otherwise it is refused with
`invalid_request_object`, whose description says why:

- `iss` must be the client id of the application.
- `aud` must name the issuer of CAS.
- `exp` must be present and not passed, and no more than 60 minutes after `nbf`, else `iat`, else the time CAS receives
  the request object.
- `nbf` and `iat`, when present, must not lie in the future.
- A request object with a `jti` can be used once: once an authorization response is sent for it, or a `request_uri` is
  issued for it, the same request object is refused. It may still come back to CAS while the user signs in or approves
  the request.

The allowed clock skew applies to every time. For example:

```json
{
  "iss": "client",
  "aud": "https://sso.example.org/cas/oidc",
  "client_id": "client",
  "response_type": "code",
  "scope": "openid profile",
  "redirect_uri": "https://app.example.org/callback",
  "iat": 1798650000,
  "exp": 1798650300,
  "jti": "7f6a1c0e-2b65-4f3e-9b2a-8a3c1d5e9f10"
}
```

## Dynamic JWKS Registration

CAS does allow client applications and relying parties to register their JWKS dynamically separately and outside
the [OpenID Connect Dynamic Client Registration protocol](../authentication/OIDC-Authentication-Dynamic-Registration.html). 
This is useful in scenarios where the application may not have a static JWKS, or can only generate it dynamically at runtime,
or that the application is registered with CAS already and yet the *real client* is
in fact a mobile device whose keys are tied to the device and not the application itself. 

{% include_cached featuretoggles.html features="OpenIDConnect.client-jwks-registration" %}
      
Once the feature is enabled, clients that wish to use this API must first obtain an access token that contains
the scope `client_jwks_registration_scope`. This scope need to be enabled and registered with the CAS server. Once the token 
is obtained, to register public keys the client can then submit a `POST` request to the endpoint `/oidc/jwks/clients`, passing 
the access token as a `Bearer` token or a request parameter under `token` with the following payload:

```json
{
  "proof": "..."
}
```

The `proof` field **MUST** be a JWT whose header contains the public key information and is signed by the client. The contents
of the JWT itself are not relevant or used. The JWT is required to record its public key information inside the `jwk` header field.
Once the proof and the public key are successfully verified, CAS will store the public key in its own datastore
and remember it by its thumbprint for future lookup operations.

### JWKS Storage

By default public keys registered dynamically are stored inside a simple *in-memory* datastore. Production 
deployments of this feature should consider implementing a more robust and persistent storage mechanism by implementing 
the following bean definition:

```java
@Bean
public ClientJwksRegistrationStore clientJwksRegistrationStore() {
    return new MyFancyStore();
}
```

[See this guide](../configuration/Configuration-Management-Extensions.html) to learn
more about how to register configurations into the CAS runtime.
