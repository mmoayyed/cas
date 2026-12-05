const path = require("path");
const https = require("https");
const fs = require("fs");
const crypto = require("crypto");
const express = require("express");
const jose = require("jose");
const cas = require("../../cas.js");
const {RELYING_PARTY_TRUST_MARK, issueRelyingPartyTrustMark} = require("./trust-mark.js");

const ORIGIN = "https://localhost:5611";
const UNTRUSTED_ENTITY_ID = `${ORIGIN}/untrusted`;
const FORGED_ENTITY_ID = `${ORIGIN}/forged`;
const ROGUE_TRUST_ANCHOR = `${ORIGIN}/trust-anchor`;
const TRUST_ANCHOR = "https://localhost:8443/cas/oidc";
const ENTITY_STATEMENT_TYPE = "entity-statement+jwt";
const now = () => Math.floor(Date.now() / 1000);

async function newSigningKey(name) {
    const {privateKey, publicKey} = await jose.generateKeyPair("RS256", {extractable: true});
    const kid = `${name}-${crypto.randomUUID()}`;
    return {privateKey, kid, publicJwk: {...await jose.exportJWK(publicKey), kid, use: "sig", alg: "RS256"}};
}

/**
 * Relying parties that are not members of the scenario's federation, served by one Express server with keys of its
 * own: UNTRUSTED_ENTITY_ID is the subordinate of ROGUE_TRUST_ANCHOR, a trust anchor that the OP and the scenario's
 * trust anchor do not trust, so its trust chain is valid but ends elsewhere; FORGED_ENTITY_ID names the scenario's trust
 * anchor as its superior, which does not list it, and sends a trust chain whose statements claim to be issued by that
 * trust anchor but are signed with a key of its own. Both carry a relying party trust mark of the scenario's trust anchor
 * (the trust anchor issues one to them), so that only their trust chains keep them out of the federation.
 */
class UntrustedFederation {
    constructor(scenarioDirectory) {
        this.trustAnchorJwksFile = path.join(scenarioDirectory, "metadata", "ta-federation.jwks");
        this.tlsDirectory = path.join(scenarioDirectory, "..", "..", "overlay", path.basename(scenarioDirectory));
    }

    async start() {
        this.federationKey = await newSigningKey("untrusted-federation");
        this.oidcKey = await newSigningKey("untrusted-oidc");
        this.trustAnchorKey = await newSigningKey("untrusted-trust-anchor");
        this.trustMarks = {
            [UNTRUSTED_ENTITY_ID]: await issueRelyingPartyTrustMark(this.trustAnchorJwksFile, UNTRUSTED_ENTITY_ID),
            [FORGED_ENTITY_ID]: await issueRelyingPartyTrustMark(this.trustAnchorJwksFile, FORGED_ENTITY_ID)
        };
        const app = express();
        const sendStatement = (res, statement) => res.type(`application/${ENTITY_STATEMENT_TYPE}`).send(statement);
        app.get("/untrusted/.well-known/openid-federation", async (req, res) =>
            sendStatement(res, await this.entityConfiguration(UNTRUSTED_ENTITY_ID, ROGUE_TRUST_ANCHOR)));
        app.get("/forged/.well-known/openid-federation", async (req, res) =>
            sendStatement(res, await this.entityConfiguration(FORGED_ENTITY_ID, TRUST_ANCHOR)));
        app.get("/trust-anchor/.well-known/openid-federation", async (req, res) =>
            sendStatement(res, await this.trustAnchorConfiguration(ROGUE_TRUST_ANCHOR)));
        app.get("/trust-anchor/fetch", async (req, res) => {
            if (req.query.sub !== UNTRUSTED_ENTITY_ID) {
                res.status(404).json({error: "not_found"});
                return;
            }
            sendStatement(res, await this.subordinateStatement(ROGUE_TRUST_ANCHOR, UNTRUSTED_ENTITY_ID));
        });
        app.get("/:entity/callback", (req, res) => res.type("text/plain").send(`Untrusted RP callback: ${JSON.stringify(req.query)}`));
        this.server = https.createServer({
            key: fs.readFileSync(path.join(this.tlsDirectory, "tls.key")),
            cert: fs.readFileSync(path.join(this.tlsDirectory, "tls.crt"))
        }, app);
        await new Promise((resolve) => this.server.listen(new URL(ORIGIN).port, resolve));
        await cas.log(`Relying parties outside the federation are listening at ${ORIGIN}`);
    }

    async stop() {
        if (this.server !== undefined) {
            await new Promise((resolve) => this.server.close(resolve));
        }
    }

    static redirectUri(entityId) {
        return `${entityId}/callback`;
    }

    async entityConfiguration(entityId, authorityHint) {
        return new jose.SignJWT({
            iss: entityId,
            sub: entityId,
            iat: now(),
            exp: now() + 3600,
            jwks: {keys: [this.federationKey.publicJwk]},
            authority_hints: [authorityHint],
            trust_marks: [{trust_mark_type: RELYING_PARTY_TRUST_MARK, trust_mark: this.trustMarks[entityId]}],
            metadata: {
                openid_relying_party: {
                    client_name: "Relying party outside the federation",
                    application_type: "web",
                    redirect_uris: [UntrustedFederation.redirectUri(entityId)],
                    response_types: ["code"],
                    grant_types: ["authorization_code"],
                    scope: "openid profile email",
                    client_registration_types: ["automatic"],
                    token_endpoint_auth_method: "private_key_jwt",
                    token_endpoint_auth_signing_alg: "RS256",
                    request_object_signing_alg: "RS256",
                    id_token_signed_response_alg: "RS256",
                    jwks: {keys: [this.oidcKey.publicJwk]}
                }
            }
        }).setProtectedHeader({alg: "RS256", kid: this.federationKey.kid, typ: ENTITY_STATEMENT_TYPE}).sign(this.federationKey.privateKey);
    }

    async trustAnchorConfiguration(entityId) {
        return new jose.SignJWT({
            iss: entityId,
            sub: entityId,
            iat: now(),
            exp: now() + 3600,
            jwks: {keys: [this.trustAnchorKey.publicJwk]},
            metadata: {
                federation_entity: {
                    organization_name: "Untrusted",
                    federation_fetch_endpoint: `${ROGUE_TRUST_ANCHOR}/fetch`
                }
            }
        }).setProtectedHeader({alg: "RS256", kid: this.trustAnchorKey.kid, typ: ENTITY_STATEMENT_TYPE}).sign(this.trustAnchorKey.privateKey);
    }

    async subordinateStatement(issuer, subject) {
        return new jose.SignJWT({
            iss: issuer,
            sub: subject,
            iat: now(),
            exp: now() + 3600,
            jwks: {keys: [this.federationKey.publicJwk]}
        }).setProtectedHeader({alg: "RS256", kid: this.trustAnchorKey.kid, typ: ENTITY_STATEMENT_TYPE}).sign(this.trustAnchorKey.privateKey);
    }

    /**
     * The trust chain of FORGED_ENTITY_ID as it would be if the scenario's trust anchor had it as a subordinate: its
     * entity configuration, a subordinate statement and an entity configuration of the trust anchor, both carrying the
     * trust anchor's entity identifier and signed with the key of this server.
     */
    async forgedTrustChain() {
        return [
            await this.entityConfiguration(FORGED_ENTITY_ID, TRUST_ANCHOR),
            await this.subordinateStatement(TRUST_ANCHOR, FORGED_ENTITY_ID),
            await this.trustAnchorConfiguration(TRUST_ANCHOR)
        ];
    }

    /**
     * The trust chain of UNTRUSTED_ENTITY_ID to ROGUE_TRUST_ANCHOR, fetched and verified as a relying party would, so
     * that a refusal can only come from where the chain ends.
     */
    async verifyUntrustedTrustChain() {
        const fetchStatement = async (url) => cas.doRequest(url, "GET", {}, 200);
        const anchor = await fetchStatement(`${ROGUE_TRUST_ANCHOR}/.well-known/openid-federation`);
        const anchorKeys = jose.createLocalJWKSet(jose.decodeJwt(anchor).jwks);
        await jose.jwtVerify(anchor, anchorKeys, {typ: ENTITY_STATEMENT_TYPE, issuer: ROGUE_TRUST_ANCHOR, subject: ROGUE_TRUST_ANCHOR});
        const leaf = await fetchStatement(`${UNTRUSTED_ENTITY_ID}/.well-known/openid-federation`);
        const statement = await fetchStatement(`${ROGUE_TRUST_ANCHOR}/fetch?${new URLSearchParams({sub: UNTRUSTED_ENTITY_ID})}`);
        const {payload} = await jose.jwtVerify(statement, anchorKeys, {typ: ENTITY_STATEMENT_TYPE, issuer: ROGUE_TRUST_ANCHOR,
            subject: UNTRUSTED_ENTITY_ID});
        await jose.jwtVerify(leaf, jose.createLocalJWKSet(payload.jwks), {typ: ENTITY_STATEMENT_TYPE, issuer: UNTRUSTED_ENTITY_ID});
    }

    /**
     * Authorization request parameters for one of the relying parties, with a request object signed with the key of
     * its metadata, optionally carrying a trust chain in its header.
     */
    async authorizationRequest(op, entityId, trustChain = undefined) {
        const claims = {
            iss: entityId,
            aud: op.issuer,
            client_id: entityId,
            jti: crypto.randomUUID(),
            iat: now(),
            exp: now() + 60,
            response_type: "code",
            redirect_uri: UntrustedFederation.redirectUri(entityId),
            scope: "openid profile email",
            state: crypto.randomUUID(),
            nonce: crypto.randomUUID()
        };
        const header = {alg: "RS256", kid: this.oidcKey.kid, typ: "oauth-authz-req+jwt"};
        if (trustChain !== undefined) {
            header.trust_chain = trustChain;
        }
        const requestObject = await new jose.SignJWT(claims).setProtectedHeader(header).sign(this.oidcKey.privateKey);
        return new URLSearchParams({
            client_id: entityId,
            response_type: "code",
            redirect_uri: UntrustedFederation.redirectUri(entityId),
            scope: "openid profile email",
            request: requestObject
        });
    }

    async clientAssertion(op, entityId) {
        return new jose.SignJWT({iss: entityId, sub: entityId, aud: op.issuer, jti: crypto.randomUUID(), iat: now(), exp: now() + 60})
            .setProtectedHeader({alg: "RS256", kid: this.oidcKey.kid})
            .sign(this.oidcKey.privateKey);
    }
}

module.exports = {UntrustedFederation, UNTRUSTED_ENTITY_ID, FORGED_ENTITY_ID, ROGUE_TRUST_ANCHOR};
