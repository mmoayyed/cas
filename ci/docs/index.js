#!/usr/bin/env node
/*
 * Writes the search index of the documentation and, when asked, the configuration catalog that is published to MongoDB.
 * Usage: node ci/docs/index.js --spring <file> --cas <file> --output <index.json> [--third-party <config.yml>]
 *   [--catalog <file> --modules <modules.json> --features <config.yml> --docs <directory> --cas-version <version>]
 */
"use strict";

const fs = require("node:fs");
const {parseArgs} = require("node:util");
const yaml = require("js-yaml");
const {buildCatalog} = require("./catalog.js");

function read(file, parse) {
    if (!file) {
        return undefined;
    }
    try {
        return parse(fs.readFileSync(file, "utf8"));
    } catch (e) {
        console.error(`Unable to read ${file}: ${e.message}`);
        process.exit(1);
    }
}

function defaultText(value) {
    if (value === undefined || value === null) {
        return "";
    }
    return Array.isArray(value) ? value.join(",") : String(value);
}

/* What the settings search of the documentation needs of a setting, with the default as Spring Boot writes it. */
function searchEntry(setting, defaultValue) {
    const {name, source, type, description = "", module, required, duration, deprecation} = setting;
    return {
        name,
        type: type || "",
        description,
        defaultValue: defaultText(defaultValue),
        kind: source === "thirdparty" ? "thirdparty" : (required ? "required" : "optional"),
        ...(module && {module}),
        ...(duration && {duration}),
        ...(deprecation && {deprecated: deprecation.level}),
        ...(deprecation?.replacement && {replacement: deprecation.replacement})
    };
}

function main() {
    const text = {type: "string"};
    const {values: options} = parseArgs({options: {spring: text, cas: text, output: text, "third-party": text, catalog: text,
        modules: text, features: text, docs: text, "cas-version": text}});
    if (!options.spring || !options.cas || !options.output) {
        console.error("--spring, --cas and --output are required");
        process.exit(2);
    }
    const spring = read(options.spring, JSON.parse);
    const thirdParty = read(options["third-party"], yaml.load) || [];
    const generated = new Date().toISOString();
    const catalog = buildCatalog({
        spring,
        cas: read(options.cas, JSON.parse),
        thirdParty,
        modules: read(options.modules, JSON.parse),
        features: read(options.features, yaml.load),
        docs: options.docs,
        version: options["cas-version"],
        generated
    });
    console.log(`Configuration catalog: ${JSON.stringify(catalog.manifest.counts)}`);
    if (catalog.settings.length === 0) {
        console.error("The configuration catalog has no settings");
        process.exit(1);
    }

    const defaults = new Map([...thirdParty, ...spring.properties].map(({name, defaultValue}) => [name, defaultValue]));
    const docs = catalog.settings.map(setting => searchEntry(setting, defaults.get(setting.name)));
    fs.writeFileSync(options.output, JSON.stringify({generated, docs}));
    console.log(`Search index is written to ${options.output}`);

    if (options.catalog) {
        const {manifest, settings, groups, modules, features} = catalog;
        fs.writeFileSync(options.catalog, JSON.stringify([manifest, ...modules, ...features, ...groups, ...settings]));
        console.log(`Configuration catalog is written to ${options.catalog}`);
    }
}

main();
