---
layout: default
title: CAS - OAuth Protocol Flow - Authorization Code
category: Authentication
---
{% include variables.html %}

# OAuth Protocol Flow - Authorization Code

The authorization code type is made for UI interactions: the user will enter credentials, shall receive a code and 
will exchange that code for an access token.

| Endpoint                | Parameters                                                                                               | Response                                         |
|-------------------------|----------------------------------------------------------------------------------------------------------|--------------------------------------------------|
| `/oauth2.0/authorize`   | `response_type=code&client_id=<ID>&redirect_uri=<CALLBACK>`                                              | OAuth code as a parameter of the `CALLBACK` url. |
| `/oauth2.0/accessToken` | `grant_type=authorization_code&client_id=ID`<br/>`&client_secret=SECRET&code=CODE&redirect_uri=CALLBACK` | The access token.                                |

The authorization code remembers the redirect URI of the authorization request, and the token request must name that same
redirect URI, as [RFC 6749](https://www.rfc-editor.org/rfc/rfc6749#section-4.1.3) requires; another redirect URI the
client may use is refused with `invalid_grant`.

## Proof Key Code Exchange (PKCE)

The [Proof Key for Code Exchange](https://tools.ietf.org/html/rfc7636) (PKCE, pronounced pixie) extension describes a 
technique for public clients to mitigate the threat of having the authorization code intercepted. The technique involves 
the client first creating a secret, and then using that secret again when exchanging the authorization code for an access 
token. This way if the code is intercepted, it will not be useful since the token request relies on the initial secret.

The authorization code type at the authorization endpoint `/oauth2.0/authorize` is able to accept the following parameters to activate PKCE:

| Parameter               | Description                                                                                                                      |
|-------------------------|----------------------------------------------------------------------------------------------------------------------------------|
| `code_challenge`        | The code challenge generated using the method below.                                                                             |
| `code_challenge_method` | `S256`, or `plain` when enabled. Public clients must send `S256`; confidential clients may leave it out, which asks for `plain`. |

The `/oauth2.0/accessToken`  endpoint is able to accept the following parameters to activate PKCE:

| Parameter       | Description                                                                                                          |
|-----------------|----------------------------------------------------------------------------------------------------------------------|
| `code_verifier` | The original code verifier for the PKCE request, that the app originally generated before the authorization request. |

If the method is `plain`, then the CAS needs only to check that the provided `code_verifier` matches the expected `code_challenge` string.
If the method is `S256`, then the CAS should take the provided `code_verifier` and transform it using the same method the client will have used initially. This means calculating the SHA256 hash of the verifier and base64-url-encoding it, then comparing it to the stored `code_challenge`.

If the verifier matches the expected value, then the CAS can continue on as normal, issuing an access token and responding appropriately.
A verifier that does not match is refused with `invalid_grant`.

A public client defines no client secret, and names no token endpoint authentication method, `none`, or a method based
on a client secret it does not have, since it cannot authenticate at the token endpoint; it sends its `client_id` and
`code_verifier` without a secret, and uses its refresh tokens the same way.

As OAuth 2.1 requires, a public client **must** use PKCE with `S256`: an authorization request, or a pushed authorization
request, from a public client without a `code_challenge` made with `S256` is refused with `invalid_request`. Confidential
clients may still leave PKCE out. CAS advertises only `S256` as a supported method by default; `plain` can be added back
for older confidential clients. An authorization request that names a method CAS does not advertise, such as `plain` by
default, is refused with `invalid_request` rather than accepted as `plain`. A `code_challenge` sent without a method asks
for `plain`, as RFC 7636 defines it, and is refused the same way unless `plain` is advertised.

The refresh tokens of a public client always rotate: every refresh returns a new refresh token, and the one that was used
stops working, whatever the client's own refresh token settings say. Under a stateless ticket registry a used refresh
token cannot be marked as consumed, so it stays valid until it expires; such deployments should keep refresh tokens of
public clients short-lived or bind them to the client with DPoP.

