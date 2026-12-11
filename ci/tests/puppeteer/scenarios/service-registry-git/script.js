const assert = require("assert");
const fs = require("fs");
const path = require("path");
const {execFileSync} = require("child_process");
const cas = require("../../cas.js");

const ROOT = "/tmp/cas-service-registry-git";
const REMOTE = `${ROOT}/remote.git`;
const OFFLINE_REMOTE = `${ROOT}/remote-offline.git`;
const SEED = `${ROOT}/seed`;
const CLONE = `${ROOT}/clone`;
const SERVICES_URL = "https://localhost:8443/cas/actuator/registeredServices";
const UNCOMMITTED = path.join(CLONE, "production", "GitUncommitted-3004.json");
const PUSHED = "production/GitPushed-3005.json";
const BRANCH_SERVICES = ["GitProductionOne", "GitProductionTwo"];

function git(...args) {
    return execFileSync("git", args).toString().trim();
}

function serviceDefinition(name, id) {
    return JSON.stringify({
        "@class": "org.apereo.cas.services.CasRegisteredService",
        "serviceId": `^https://localhost:9859/anything/${name}`,
        "name": name,
        "id": id
    }, null, 2);
}

async function serviceNames() {
    const body = JSON.parse(await cas.doRequest(SERVICES_URL, "GET", {"Accept": "application/json"}));
    const names = body[1].map((service) => service.name).sort();
    await cas.log(`Registered services: ${names}`);
    return names;
}

function restoreRepositories() {
    if (fs.existsSync(OFFLINE_REMOTE)) {
        fs.renameSync(OFFLINE_REMOTE, REMOTE);
    }
    fs.rmSync(UNCOMMITTED, {force: true});
}

(async () => {
    restoreRepositories();
    const pushed = git("--git-dir", REMOTE, "ls-tree", "-r", "--name-only", "refs/heads/production").split("\n").includes(PUSHED);
    const expected = pushed ? [...BRANCH_SERVICES, "GitPushed"].sort() : BRANCH_SERVICES;

    await cas.logg("Services come from the committed tree of the production branch, not from the tag of the same name");
    assert(git("--git-dir", REMOTE, "ls-tree", "-r", "--name-only", "refs/tags/production").includes("GitTagged-3003.json"));
    git("-C", CLONE, "fetch", "--quiet", "origin", "refs/tags/production:refs/tags/production");
    assert(git("-C", CLONE, "tag", "--list").split("\n").includes("production"), "The clone holds the production tag");
    assert.deepStrictEqual(await serviceNames(), expected);
    assert.equal(git("-C", CLONE, "symbolic-ref", "HEAD"), "refs/heads/production");

    await cas.logg("A service definition written into the clone but never committed is not loaded");
    fs.writeFileSync(UNCOMMITTED, serviceDefinition("GitUncommitted", 3004));
    try {
        assert.deepStrictEqual(await serviceNames(), expected);
        assert(git("-C", CLONE, "status", "--porcelain", "--untracked-files=all").includes("GitUncommitted-3004.json"));
    } finally {
        fs.rmSync(UNCOMMITTED, {force: true});
    }

    if (!pushed) {
        await cas.logg("A service committed and pushed to the branch is pulled and loaded");
        git("-C", SEED, "pull", "--quiet", "--ff-only", "origin", "refs/heads/production");
        fs.writeFileSync(path.join(SEED, PUSHED), serviceDefinition("GitPushed", 3005));
        git("-C", SEED, "add", PUSHED);
        git("-C", SEED, "-c", "user.name=CAS", "-c", "user.email=cas@apereo.org", "-c", "commit.gpgsign=false",
            "commit", "--quiet", "-m", "Add GitPushed");
        git("-C", SEED, "push", "--quiet", "origin", "refs/heads/production:refs/heads/production");
    }
    const withPushed = [...BRANCH_SERVICES, "GitPushed"].sort();
    assert.deepStrictEqual(await serviceNames(), withPushed);

    await cas.logg("Services still load from the clone while the remote repository is unreachable");
    fs.renameSync(REMOTE, OFFLINE_REMOTE);
    try {
        assert.deepStrictEqual(await serviceNames(), withPushed);
    } finally {
        restoreRepositories();
    }
    assert.deepStrictEqual(await serviceNames(), withPushed);
})();
