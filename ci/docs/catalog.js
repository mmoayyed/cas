#!/usr/bin/env node
/*
 * Builds the configuration catalog: one list of records that describes every setting, the groups they belong to,
 * the modules that provide them and the feature toggles, in the same shape for CAS and third-party settings.
 * index.js writes the search index of the documentation and the MongoDB export from it.
 */
"use strict";

const fs = require("node:fs");
const path = require("node:path");
const {summary} = require("./settings-changes.js");

const SCHEMA_VERSION = 1;

// Modules that applications get through another module, and that module.
const MODULE_ALIASES = {
    "cas-server-support-hazelcast-core": "cas-server-support-session-hazelcast",
    "cas-server-support-jdbc-authentication": "cas-server-support-jdbc",
    "cas-server-support-oauth": "cas-server-support-oauth-webflow",
    "cas-server-support-pac4j-api": "cas-server-support-pac4j-webflow",
    "cas-server-support-pm": "cas-server-support-pm-webflow"
};
const SENSITIVE_NAME = /^cas\.authn\.accept\.users$|(?:^|[.-])(?:password|passphrase|secret|token|(?:api|private|secret|license|subscription)-key|(?:encryption|signing)\.key)$/;

function shortType(type) {
    return (type || "").replace(/\b[a-z][a-z0-9_]*\./g, "").replace(/\$/g, ".");
}

function withoutCollection(name) {
    return name.replace(/\.\[key]$/, "").replace(/\[]$/, "");
}

function groupOf(name) {
    const key = withoutCollection(name);
    return key.includes(".") ? key.slice(0, key.lastIndexOf(".")) : "";
}

function deprecationOf(setting) {
    const {level, reason, replacement} = setting.deprecation || {level: setting.deprecationLevel,
        reason: setting.deprecationReason, replacement: setting.deprecationReplacement};
    if (!setting.deprecation && !level && !setting.deprecated) {
        return undefined;
    }
    return {level: String(level || "warning").toLowerCase(), reason, replacement};
}

function controlOf(type, setting) {
    if (setting.values) {
        return "enum";
    }
    if (setting.sensitive) {
        return "secret";
    }
    if (setting.duration || type === "Duration") {
        return "duration";
    }
    if (/^(?:List|Set|Collection)<|\[]$/.test(type)) {
        return "list";
    }
    if (/^Map</.test(type)) {
        return "map";
    }
    return {boolean: "boolean", int: "integer", integer: "integer", long: "integer", short: "integer", double: "number",
        float: "number", resource: "resource", file: "resource"}[type.toLowerCase()] || "text";
}

/* Spring Boot writes the default of an enum as "active" while the constant is "ACTIVE"; both bind. */
function defaultOf(value, values) {
    const flat = text => String(text).toLowerCase().replace(/[^a-z0-9]/g, "");
    const constant = values?.find(({value: name}) => flat(name) === flat(value));
    return constant ? constant.value : value;
}

function compact(record) {
    return Object.fromEntries(Object.entries(record).filter(([, value]) =>
        value !== undefined && value !== null && value !== "" && !(Array.isArray(value) && value.length === 0)));
}

/*
 * The pages that list a setting, from their casproperties includes. When several match, only those with
 * the most specific prefix are kept, so a setting does not link to pages that list a whole family of settings.
 */
function settingPages(directory) {
    if (!directory || !fs.existsSync(directory)) {
        return () => [];
    }
    const includes = [];
    fs.readdirSync(directory, {recursive: true})
        .map(String)
        .filter(file => file.endsWith(".md") && !/^_|[\\/]_|^release_notes/.test(file))
        .sort()
        .forEach(file => {
            const text = fs.readFileSync(path.join(directory, file), "utf8");
            for (const [, parameters] of text.matchAll(/casproperties\.html([^%]*)%/g)) {
                const list = name => (parameters.match(new RegExp(`\\s${name}="([^"]*)"`))?.[1] || "")
                    .split(",").map(value => value.trim()).filter(Boolean);
                includes.push({page: file.replace(/\\/g, "/").replace(/\.md$/, ".html"), wanted: list("properties"),
                    included: list("includes"), excluded: list("excludes")});
            }
        });
    return name => {
        const matches = includes.flatMap(({page, wanted, included, excluded}) => {
            const matched = wanted.filter(value => name.includes(value));
            return matched.length === 0 || excluded.some(value => name.includes(value))
                || (included.length > 0 && !included.some(value => name.includes(value)))
                ? [] : [{page, length: Math.max(...matched.map(value => value.length))}];
        });
        const longest = Math.max(...matches.map(({length}) => length));
        return [...new Set(matches.filter(({length}) => length === longest).map(({page}) => page))];
    };
}

/*
 * spring: the Spring Boot metadata of CAS; cas: what CAS declares about the same settings; thirdParty: settings of
 * other libraries; modules: the modules published for the CAS Initializr; features: the feature toggles.
 */
function buildCatalog({spring, cas, thirdParty = [], modules = [], features = [], docs, version, generated}) {
    const facts = new Map((cas?.properties || []).map(setting => [setting.name, setting]));
    const casGroups = new Map((cas?.groups || []).map(group => [group.name, group]));
    const values = new Map((spring.hints || []).map(hint => [hint.name, hint.values || []]));
    const selectable = new Set(modules.filter(({details}) => details?.selectable !== false).map(({name}) => name));
    const pagesOf = settingPages(docs);

    const dependencyOf = (name, module) => {
        const candidates = [module];
        for (let group = groupOf(name); group; group = groupOf(group)) {
            candidates.push(casGroups.get(group)?.module);
        }
        return candidates.map(candidate => MODULE_ALIASES[candidate] || candidate).find(candidate => selectable.has(candidate));
    };

    const seen = new Set();
    const settings = [];
    const add = (setting, source) => {
        if (!setting?.name || seen.has(setting.name)) {
            return;
        }
        seen.add(setting.name);
        const declared = facts.get(setting.name) || {};
        const type = shortType(setting.type);
        const dependency = source === "cas" ? dependencyOf(setting.name, declared.module) : undefined;
        const accepted = values.get(setting.name)?.map(({value, description}) => compact({value, description}));
        const record = {
            _id: `setting:${setting.name}`,
            kind: "setting",
            name: setting.name,
            group: groupOf(setting.name),
            source,
            type,
            defaultValue: defaultOf(setting.defaultValue, accepted),
            values: accepted?.length ? accepted : undefined,
            summary: summary(setting.description || setting.shortDescription),
            description: setting.description || setting.shortDescription,
            module: declared.module,
            automated: declared.module ? declared.automated === true || (!dependency && declared.module.startsWith("cas-server-core")) : undefined,
            dependency,
            owner: declared.owner || setting.owner,
            required: declared.required || undefined,
            duration: declared.duration || undefined,
            expressionLanguage: declared.expressionLanguage || undefined,
            regularExpression: declared.regularExpression || undefined,
            sensitive: (/^(?:String|char\[])$/.test(type) && SENSITIVE_NAME.test(setting.name)) || undefined,
            deprecation: deprecationOf(setting),
            docs: pagesOf(setting.name)
        };
        settings.push(compact({...record, control: controlOf(type, record)}));
    };
    (spring.properties || []).forEach(setting => add(setting, "cas"));
    thirdParty.forEach(setting => add(setting, "thirdparty"));

    const groups = (spring.groups || []).map(group => compact({
        _id: `group:${group.name}`,
        kind: "group",
        name: group.name,
        parent: groupOf(group.name),
        description: group.description,
        module: casGroups.get(group.name)?.module,
        owner: group.type
    }));
    const moduleRecords = modules.map(module => ({_id: `module:${module.name}`, kind: "module", ...module}));
    const featureRecords = features.map(({property, type, enabledByDefault}) => ({_id: `feature:${property}`, kind: "feature",
        name: property, enabledByDefault: enabledByDefault === true, owner: type}));
    const manifest = {
        _id: "manifest",
        kind: "manifest",
        schemaVersion: SCHEMA_VERSION,
        casVersion: version,
        generated,
        counts: {settings: settings.length, groups: groups.length, modules: moduleRecords.length, features: featureRecords.length}
    };
    return {manifest, settings, groups, modules: moduleRecords, features: featureRecords};
}

module.exports = {buildCatalog, shortType, settingPages};
