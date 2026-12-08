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
