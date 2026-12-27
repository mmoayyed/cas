/*
 * Replaces the configuration catalog collection with the one publish.sh has just imported next to it.
 * Usage: CAS_CATALOG_COLLECTION=<name> mongosh <uri> --file ci/docs/publish-catalog.mongodb.js
 */
"use strict";

const name = process.env.CAS_CATALOG_COLLECTION;
const staging = db.getCollection(`${name}_staging`);
const manifest = staging.findOne({_id: "manifest"});
if (!manifest) {
    throw new Error(`${staging.getName()} has no manifest`);
}
const expected = 1 + Object.values(manifest.counts).reduce((total, count) => total + Number(count), 0);
const actual = staging.countDocuments();
if (actual !== expected) {
    throw new Error(`${staging.getName()} has ${actual} records instead of ${expected}`);
}
staging.createIndex({kind: 1, dependency: 1});
staging.createIndex({kind: 1, group: 1});
staging.createIndex({name: 1});
staging.renameCollection(name, true);
print(`${name} has ${actual} records of CAS ${manifest.casVersion}`);
