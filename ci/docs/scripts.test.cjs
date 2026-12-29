// Usage: node --test ci/docs/scripts.test.cjs (after npm --prefix ci/docs install)
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const {execFileSync} = require("node:child_process");
const {parseHtml, pageMarkdown, sidebarSections, llmsIndex, publishedVersions, writeIndex} = require("./markdown.js");
const {compare, settingKey, sameDefault} = require("./settings-changes.js");
const {buildCatalog} = require("./catalog.js");

const page = body => `<!DOCTYPE html><html><head><title>CAS - Sample Page · Apereo CAS Documentation</title>
<meta name="description" content="A sample &amp; its description."></head><body><nav>Skip</nav>
<article id="cas-docs-container" tabindex="-1">${body}</article><footer>Footer</footer></body></html>`;

test("parses unclosed list items and paragraphs", () => {
    const root = parseHtml("<ul><li>one<li>two</ul><p>first<p>second");
    const list = root.children[0];
    assert.equal(list.children.filter(child => child.tag === "li").length, 2);
    assert.equal(root.children.filter(child => child.tag === "p").length, 2);
});

test("converts headings, links, code, tables and alerts", () => {
    const html = page(`<h1 id="x">Sample Page</h1><p>See <a href="../other/Page.html">the page</a> and <code>a|b</code>.</p>
<div class="alert alert-info"><strong>Usage</strong><p>Keep it short.</p></div>
<table><thead><tr><th>Name</th><th>Value</th></tr></thead><tbody><tr><td><code>x|y</code></td><td>1</td></tr></tbody></table>
<div class="language-json highlighter-rouge"><div class="highlight"><pre class="highlight"><code><table class="rouge-table"><tbody><tr>
<td class="rouge-gutter gl"><pre class="lineno">1
</pre></td><td class="rouge-code"><pre><span class="p">{</span> &quot;a&quot;: 1 <span class="p">}</span>
</pre></td></tr></tbody></table></code></pre></div></div>`);
    const result = pageMarkdown(html, "https://apereo.github.io/cas/development/planning/Sample.html");
    assert.equal(result.title, "Sample Page");
    assert.equal(result.description, "A sample & its description.");
    const markdown = result.markdown;
    assert.match(markdown, /^# Sample Page\n\nSource: https:\/\/apereo\.github\.io\/cas\/development\/planning\/Sample\.html\n/);
    assert.match(markdown, /\[the page]\(https:\/\/apereo\.github\.io\/cas\/development\/other\/Page\.html\)/);
    assert.match(markdown, /> \*\*Usage\*\*\n>\n> Keep it short\./);
    assert.match(markdown, /\| `x\\\|y` \| 1 \|/);
    assert.match(markdown, /```json\n\{ "a": 1 \}\n```/);
    assert.doesNotMatch(markdown, /Skip|Footer|lineno/);
});

test("lists settings with their kind, type and default", () => {
    const html = page(`<div class="cas-properties"><div class="cas-properties-list">
<div class="cas-property" data-kind="required" data-name="cas.server.name" data-default="https://cas.example.org:8443">
<div class="cas-property-head"><div class="cas-property-key"><code class="cas-property-name">cas.server.name</code></div></div>
<div class="cas-property-detail"><div class="cas-property-info"><div class="cas-property-description"><p>The CAS server name.</p></div>
<dl class="cas-property-meta"><dt>Type</dt><dd><code>String</code></dd><dt>Default</dt><dd><code>https://cas.example.org:8443</code></dd></dl>
</div></div></div></div><p class="cas-properties-legend">Legend</p></div>`);
    const markdown = pageMarkdown(html, "https://apereo.github.io/cas/development/Sample.html").markdown;
    assert.match(markdown, /- `cas\.server\.name` \(Required; type `String`; default `https:\/\/cas\.example\.org:8443`\): The CAS server name\./);
    assert.doesNotMatch(markdown, /Legend/);
});

test("labels tab panes and keeps the active module pane only", () => {
    const html = page(`<ul class="tab" data-name="x"><li class="active"><a href="#">Groovy</a></li><li><a href="#">REST</a></li></ul>
<ul class="tab-content" data-name="x"><li><p>Script</p></li><li><p>Endpoint</p></li></ul>
<div class="cas-module-tabs"><div class="tab-pane fade" id="maven"><p>Maven</p></div><div class="tab-pane fade show active" id="gradle"><p>Gradle</p></div></div>`);
    const markdown = pageMarkdown(html, "https://apereo.github.io/cas/development/Sample.html").markdown;
    assert.match(markdown, /\*\*Groovy\*\*\n\nScript\n\n\*\*REST\*\*\n\nEndpoint/);
    assert.match(markdown, /Gradle/);
    assert.doesNotMatch(markdown, /Maven/);
});

test("reads sidebar sections and names nested entries after their parents", () => {
    const sections = sidebarSections(`<ul><li><a href="#planning">Planning</a><ul>
<li><a href="/cas/development/planning/Architecture.html">Architecture</a></li>
<li><a href="#war">WAR Overlays</a><ul><li><a href="/cas/development/installation/WAR.html">Overview</a></li>
<li><a href="/cas/development/installation/BOM.html">Bill of Materials</a></li></ul></li></ul></li></ul>`, "development");
    assert.deepEqual(sections, [{title: "Planning", links: [
        {name: "Architecture", href: "/cas/development/planning/Architecture.html"},
        {name: "WAR Overlays", href: "/cas/development/installation/WAR.html"},
        {name: "WAR Overlays: Bill of Materials", href: "/cas/development/installation/BOM.html"}]}]);
});

test("indexes the llms.txt of every version, development first and newest release next", () => {
    const index = llmsIndex("https://apereo.github.io/cas", ["7.3.x", "development", "8.0.x", "7.10.x"]);
    assert.match(index, /^# Apereo CAS documentation\n\n> /);
    const links = [...index.matchAll(/^- \[([^\]]+)]\(([^)]+)\)/gm)].map(match => [match[1], match[2]]);
    assert.deepEqual(links.map(([version]) => version), ["development", "8.0.x", "7.10.x", "7.3.x"]);
    assert.equal(links[1][1], "https://apereo.github.io/cas/8.0.x/llms.txt");
});

test("indexes the versions of a sparse gh-pages checkout from its git tree as well as from disk", t => {
    const site = fs.mkdtempSync(path.join(os.tmpdir(), "cas-llms-index-"));
    t.after(() => fs.rmSync(site, {recursive: true, force: true}));
    const git = (...args) => execFileSync("git", ["-C", site, "-c", "user.name=CAS", "-c", "user.email=cas@example.org",
        "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", ...args], {stdio: "ignore"});
    const write = (file, text) => {
        fs.mkdirSync(path.dirname(path.join(site, file)), {recursive: true});
        fs.writeFileSync(path.join(site, file), text);
    };
    git("init", "--quiet");
    ["development/llms.txt", "8.0.x/llms.txt", "7.3.x/llms.txt", "7.3.x/sub/llms.txt", "6.6.x/index.html", "_layouts/llms.txt",
        "images/logo.png", "llms.txt"].forEach(file => write(file, file));
    git("add", "--all");
    git("commit", "--quiet", "--message", "Published docs");
    git("sparse-checkout", "set", "--no-cone", "/*", "!/*/", "/development/");
    assert.ok(!fs.existsSync(path.join(site, "8.0.x")));
    write("8.2.x/llms.txt", "new version, not committed yet");

    const versions = publishedVersions(site);
    assert.deepEqual(versions, ["development", "8.2.x", "8.0.x", "7.3.x"]);
    writeIndex(site, "https://apereo.github.io/cas", versions);
    const links = [...fs.readFileSync(path.join(site, "llms.txt"), "utf8").matchAll(/^- \[([^\]]+)]\(([^)]+)\)/gm)].map(match => match[2]);
    assert.deepEqual(links, ["development", "8.2.x", "8.0.x", "7.3.x"].map(version => `https://apereo.github.io/cas/${version}/llms.txt`));
});

test("indexes the versions on disk when the site is not a git checkout", t => {
    const site = fs.mkdtempSync(path.join(os.tmpdir(), "cas-llms-index-"));
    t.after(() => fs.rmSync(site, {recursive: true, force: true}));
    ["development", "8.0.x", "_site"].forEach(folder => {
        fs.mkdirSync(path.join(site, folder));
        fs.writeFileSync(path.join(site, folder, "llms.txt"), folder);
    });
    fs.mkdirSync(path.join(site, "images"));
    assert.deepEqual(publishedVersions(site), ["development", "8.0.x"]);
});

test("compares catalogs while ignoring collection notation and equal durations", () => {
    const setting = (name, defaultValue, extra = {}) => ({name, type: "String", defaultValue, kind: "optional", description: "Text. More.", ...extra});
    const baseline = new Map([
        ["cas.a.list.name", setting("cas.a.list.name", "")],
        ["cas.a.timeout", setting("cas.a.timeout", "5000")],
        ["cas.a.size", setting("cas.a.size", "10")],
        ["cas.a.gone", setting("cas.a.gone", "")]
    ]);
    const current = new Map([
        [settingKey("cas.a.list[0].name"), setting("cas.a.list[0].name", "")],
        ["cas.a.timeout", setting("cas.a.timeout", "PT5S")],
        ["cas.a.size", setting("cas.a.size", "100")],
        ["cas.a.old", setting("cas.a.old", "", {deprecated: "warning", replacement: "cas.a.new"})],
        ["cas.a.new", setting("cas.a.new", "")]
    ]);
    const result = compare(baseline, current);
    assert.deepEqual(result.added.map(entry => entry.name), ["cas.a.new", "cas.a.old"]);
    assert.equal(result.added[0].summary, "Text.");
    assert.deepEqual(result.removed.map(entry => entry.name), ["cas.a.gone"]);
    assert.deepEqual(result.replaced.map(entry => [entry.name, entry.replacement]), [["cas.a.old", "cas.a.new"]]);
    assert.deepEqual(result.defaults.map(entry => [entry.name, entry.before, entry.after]), [["cas.a.size", "10", "100"]]);
    assert.ok(sameDefault("10000", "PT10S"));
    assert.ok(!sameDefault("PT30S", "PT5M"));
});

const catalogSources = {
    spring: {
        groups: [
            {name: "cas.authn.mfa.gauth", type: "org.apereo.cas.GoogleAuthenticatorMultifactorProperties"},
            {name: "cas.authn.mfa.gauth.redis", type: "org.apereo.cas.RedisGoogleAuthenticatorMultifactorProperties", description: "Store devices in Redis."},
            {name: "cas.authn.mfa.gauth.redis.pool", type: "org.apereo.cas.RedisPoolProperties"}
        ],
        properties: [
            {name: "cas.authn.accept.state", type: "org.apereo.cas.AuthenticationHandlerStates", description: "The state.", defaultValue: "active"},
            {name: "cas.authn.jdbc.query[].password", type: "java.lang.String", description: "The database password."},
            {name: "cas.authn.mfa.gauth.redis.host", type: "java.lang.String", description: "Server host. More text."},
            {name: "cas.authn.mfa.gauth.redis.pool.max-wait", type: "java.lang.String", description: "Wait.", defaultValue: "PT5S"},
            {name: "cas.old.flag", type: "java.lang.Boolean", description: "Old.", defaultValue: false, deprecated: true,
                deprecation: {level: "WARNING", reason: "since 7.3.0"}},
            {name: "cas.webflow.session.server.hazelcast.core.instance-name", type: "java.lang.String", description: "Name."}
        ],
        hints: [{name: "cas.authn.accept.state", values: [{value: "ACTIVE", description: "Active."}, {value: "STANDBY"}]}]
    },
    cas: {
        groups: [{name: "cas.authn.mfa.gauth.redis", module: "cas-server-support-gauth-redis"},
            {name: "cas.authn.mfa.gauth.redis.pool", module: "cas-server-support-redis-core"}],
        properties: [
            {name: "cas.authn.accept.state", module: "cas-server-core-authentication", automated: true},
            {name: "cas.authn.jdbc.query[].password", module: "cas-server-support-jdbc-authentication"},
            {name: "cas.authn.mfa.gauth.redis.host", module: "cas-server-support-gauth-redis", required: true},
            {name: "cas.authn.mfa.gauth.redis.pool.max-wait", module: "cas-server-support-redis-core", duration: true},
            {name: "cas.webflow.session.server.hazelcast.core.instance-name", module: "cas-server-support-hazelcast-core"}
        ]
    },
    thirdParty: [{name: "server.port", type: "java.lang.Integer", description: "Server HTTP port.", defaultValue: 8080},
        {name: "server.old", type: "java.lang.String", deprecationLevel: "ERROR", deprecationReplacement: "server.new"}],
    modules: [{name: "cas-server-support-jdbc", details: {title: "JDBC"}}, {name: "cas-server-support-gauth-redis", details: {title: "Redis"}},
        {name: "cas-server-support-session-hazelcast", details: {title: "Sessions"}},
        {name: "cas-server-support-shell", details: {title: "Shell", selectable: false}}],
    features: [{property: "CasFeatureModule.AcceptableUsagePolicy.enabled", type: "org.apereo.cas.Config", enabledByDefault: true}]
};

test("describes CAS and third-party settings in one shape", () => {
    const {settings, groups, manifest} = buildCatalog({...catalogSources, version: "8.2.0-SNAPSHOT"});
    const find = name => settings.find(setting => setting.name === name);
    assert.deepEqual(find("cas.authn.accept.state"), {_id: "setting:cas.authn.accept.state", kind: "setting", name: "cas.authn.accept.state",
        group: "cas.authn.accept", source: "cas", type: "AuthenticationHandlerStates", defaultValue: "ACTIVE",
        values: [{value: "ACTIVE", description: "Active."}, {value: "STANDBY"}], summary: "The state.", description: "The state.",
        module: "cas-server-core-authentication", automated: true, control: "enum"});
    assert.deepEqual(find("cas.old.flag").deprecation, {level: "warning", reason: "since 7.3.0", replacement: undefined});
    assert.deepEqual(find("server.old").deprecation, {level: "error", reason: undefined, replacement: "server.new"});
    assert.equal(find("server.port").source, "thirdparty");
    assert.equal(find("server.port").control, "integer");
    assert.equal(find("cas.authn.jdbc.query[].password").control, "secret");
    assert.equal(find("cas.authn.mfa.gauth.redis.host").required, true);
    assert.equal(find("cas.authn.mfa.gauth.redis.host").summary, "Server host.");
    assert.equal(find("cas.authn.mfa.gauth.redis.pool.max-wait").control, "duration");
    assert.equal(groups[1].description, "Store devices in Redis.");
    assert.equal(groups[1].parent, "cas.authn.mfa.gauth");
    assert.deepEqual(manifest.counts, {settings: 8, groups: 3, modules: 4, features: 1});
});

test("finds the module an overlay adds for a setting", () => {
    const {settings} = buildCatalog(catalogSources);
    const dependency = name => settings.find(setting => setting.name === name).dependency;
    assert.equal(dependency("cas.authn.mfa.gauth.redis.pool.max-wait"), "cas-server-support-gauth-redis");
    assert.equal(dependency("cas.authn.jdbc.query[].password"), "cas-server-support-jdbc");
    assert.equal(dependency("cas.webflow.session.server.hazelcast.core.instance-name"), "cas-server-support-session-hazelcast");
    assert.equal(dependency("cas.authn.accept.state"), undefined);
    assert.equal(dependency("server.port"), undefined);
});

test("links settings to the pages with the most specific listing", t => {
    const docs = fs.mkdtempSync(path.join(os.tmpdir(), "cas-catalog-docs-"));
    t.after(() => fs.rmSync(docs, {recursive: true, force: true}));
    fs.mkdirSync(path.join(docs, "mfa"));
    fs.writeFileSync(path.join(docs, "All.md"), `{% include_cached casproperties.html properties="cas.authn.mfa" %}`);
    fs.writeFileSync(path.join(docs, "mfa", "Redis.md"), `{% include_cached casproperties.html properties="cas.authn.mfa.gauth.redis" excludes=".pool" %}`);
    const {settings} = buildCatalog({...catalogSources, docs});
    const pages = name => settings.find(setting => setting.name === name).docs;
    assert.deepEqual(pages("cas.authn.mfa.gauth.redis.host"), ["mfa/Redis.html"]);
    assert.deepEqual(pages("cas.authn.mfa.gauth.redis.pool.max-wait"), ["All.html"]);
    assert.equal(pages("server.port"), undefined);
});

test("writes the search index and the catalog, and refuses unreadable input", t => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "cas-catalog-"));
    t.after(() => fs.rmSync(directory, {recursive: true, force: true}));
    const file = name => path.join(directory, name);
    const run = (...args) => execFileSync(process.execPath, [path.join(__dirname, "index.js"), ...args], {stdio: "pipe"});
    fs.writeFileSync(file("spring.json"), JSON.stringify(catalogSources.spring));
    fs.writeFileSync(file("cas.json"), JSON.stringify(catalogSources.cas));
    fs.writeFileSync(file("third-party.yml"), JSON.stringify(catalogSources.thirdParty));
    run("--spring", file("spring.json"), "--cas", file("cas.json"), "--third-party", file("third-party.yml"),
        "--output", file("index.json"), "--catalog", file("catalog.json"), "--cas-version", "8.2.0");
    const {docs} = JSON.parse(fs.readFileSync(file("index.json"), "utf8"));
    assert.deepEqual(docs.find(({name}) => name === "cas.authn.accept.state"), {name: "cas.authn.accept.state",
        type: "AuthenticationHandlerStates", description: "The state.", defaultValue: "active", kind: "optional",
        module: "cas-server-core-authentication"});
    assert.equal(docs.find(({name}) => name === "cas.authn.mfa.gauth.redis.host").kind, "required");
    assert.equal(docs.find(({name}) => name === "cas.old.flag").deprecated, "warning");
    assert.deepEqual(docs.find(({name}) => name === "server.old").replacement, "server.new");
    const catalog = JSON.parse(fs.readFileSync(file("catalog.json"), "utf8"));
    assert.equal(catalog.length, 1 + Object.values(catalog[0].counts).reduce((total, count) => total + count, 0));
    assert.equal(new Set(catalog.map(({_id}) => _id)).size, catalog.length);
    assert.throws(() => run("--spring", file("spring.json"), "--cas", file("missing.json"), "--output", file("none.json")));
});
