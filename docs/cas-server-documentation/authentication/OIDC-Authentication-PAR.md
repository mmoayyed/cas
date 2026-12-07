---
layout: default
title: CAS - PAR - OpenID Connect Authentication
category: Protocols
---
{% include variables.html %}

# PAR - OpenID Connect Authentication

[Pushed Authorization Request (PAR)](https://tools.ietf.org/html/draft-ietf-oauth-par) allows clients to push the payload of an OIDC authorization request to CAS via a direct request. The result of this push provides clients with a request URI that is used as reference to the data in a subsequent call to the authorization endpoint via the user-agent.

PAR fosters security by providing clients a simple means for a confidential and integrity protected authorization request. Clients requiring an even higher security level, especially cryptographically confirmed non-repudiation, are able to use JWT-based request objects in conjunction with a pushed authorization request.

PAR allows CAS to authenticate the client before any user interaction happens. The increased confidence in the identity of the client during the authorization process allows the authorization server to refuse illegitimate requests much earlier in the process, which can prevent attempts to spoof clients or otherwise tamper with or misuse an authorization request.

A typical exchange would allow the client to *push* the authorization request via `POST` to the `oidcPushAuthorize` endpoint. The result of this request 
typically would produce a `request_uri` as such:

```json
{
  "expires_in": 30,
  "request_uri": "OPAR-1-..."
}
```

The `request_uri` parameter could then be submitted back to CAS' authorization endpoint to restore and resume the request.
A `request_uri` can only be used by the client it was issued to: an authorization request whose `client_id` names another
client, or that refers to an unknown, expired or already used `request_uri`, is refused with an error page, and nothing is
sent to either client. The `prompt` and `max_age` of the
pushed request, or of its request object, apply to the authorization request as if they were sent there. A fresh login that
the pushed request asks for, with `prompt=login` or `max_age=0`, is met by a login that happens after the authorization
request first reached CAS, so the request resumes after that login without asking again.

A pushed authorization request may bind the authorization code to the client's DPoP key, with the `dpop_jkt` parameter or a
`DPoP` proof header. See [DPoP authorization code binding](OIDC-Authentication-DPoP.html#authorization-code-binding).

## Configuration

{% include_cached casproperties.html properties="cas.authn.oidc.par" %}
