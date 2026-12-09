---
layout: default
title: CAS - OAuth Protocol Flow - Token/Implicit
category: Authentication
---
{% include variables.html %}

# OAuth Protocol Flow - Token/Implicit

The `token` type used for the implicit flow is made for UI interactions as well as indirect non-interactive (i.e. JavaScript) applications.

| Endpoint              | Parameters                                               | Response                                                       |
|-----------------------|----------------------------------------------------------|----------------------------------------------------------------|
| `/oauth2.0/authorize` | `response_type=token&client_id=ID&redirect_uri=CALLBACK` | The access token as an anchor parameter of the `CALLBACK` url. |

The implicit flow uses OIDC to implement web sign-in that is very similar to the way SAML and WS-Federation operates. 
The client web app requests and obtains access tokens through the front channel, without the need for secrets or extra backend calls. 

Traditionally, the Implicit Flow is used by applications that were incapable of securely storing secrets. Using this flow 
is no longer considered a best practice for requesting access tokens; new implementations should use 
[Authorization Code Flow with PKCE](OAuth-ProtocolFlow-AuthorizationCode.html). 

Tokens returned from the authorization endpoint are never sent in the query of the redirect URI, where browser history
and server logs keep them: a request for `token`, `id_token` or `id_token token` with the `query` or `query.jwt` response
mode, asked for by the request or set for the client, is refused with `invalid_request`. They are sent in the fragment by
default, or with `form_post`, `fragment.jwt` or `form_post.jwt`. A request for an ID token must carry a `nonce`, as
[OpenID Connect](https://openid.net/specs/openid-connect-core-1_0.html#ImplicitAuthRequest) requires, or it is refused
with `invalid_request` as well.
