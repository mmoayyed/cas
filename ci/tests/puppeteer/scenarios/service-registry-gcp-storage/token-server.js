const express = require("express");

/*
 * Stands in for Google's OAuth token endpoint. The Cloud Storage client asks for an access token before every call,
 * and the storage emulator (fake-gcs-server) accepts any token, so CAS is given a throwaway service account key whose
 * token_uri points here (init.sh). GET /health answers once the server is up.
 */
const app = express();
app.use(express.urlencoded({extended: false}));
app.get("/health", (req, res) => res.sendStatus(200));
app.post("/token", (req, res) => {
    console.log(`Issuing an access token for grant type ${req.body.grant_type}`);
    res.json({"access_token": "cas-scenario-access-token", "expires_in": 3600, "token_type": "Bearer"});
});
app.listen(5620, () => console.log("Token endpoint is listening on port 5620"));
