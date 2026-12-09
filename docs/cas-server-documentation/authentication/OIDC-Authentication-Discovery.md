---
layout: default
title: CAS - Discovery - OpenID Connect Authentication
category: Protocols
---
{% include variables.html %}

# Discovery - OpenID Connect Authentication

OpenID connect discovery is the process of determining the location of the provider. Discovery returns a 
JSON listing of the OpenID/OAuth endpoints, supported scopes and claims, 
public keys used to sign the tokens, and other details. The clients can use 
this information to construct a request to the CAS OpenID connect server.

{% include_cached casproperties.html properties="cas.authn.oidc.discovery" %}

By default, authorization responses, including error responses, carry the `iss` parameter of
[RFC 9207](https://www.rfc-editor.org/rfc/rfc9207) so that clients can tell which authorization server answered them,
and the discovery document says so with `authorization_response_iss_parameter_supported`. The discovery document lists
only `S256` among the PKCE code challenge methods by default.

The discovery document lists `device_code` among the grant types, with the device authorization endpoint, but never as a
response type, since the authorization endpoint does not answer with it. `RSA1_5`, which is open to padding oracle
attacks, is not listed among the encryption algorithms of ID tokens, user info and introspection responses by default; a
deployment that still needs it can list it. The algorithms of [JWT authorization responses](OIDC-Authentication-JARM.html)
are listed with `authorization_signing_alg_values_supported`, `authorization_encryption_alg_values_supported` and
`authorization_encryption_enc_values_supported` when a JWT response mode is supported, and
`revocation_endpoint_auth_methods_supported` lists the client authentication methods of the token endpoint, which the
revocation endpoint accepts as well.
