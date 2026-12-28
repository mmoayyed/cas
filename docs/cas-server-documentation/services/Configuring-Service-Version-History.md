---
layout: default
title: CAS - Service Change Management & History
description: "Track changes to registered service definitions and keep a version history with Javers, stored in MongoDB or a relational database."
category: Services
---

{% include variables.html %}

# Service Change Management & History

CAS has the ability to track and manage changes to service definitions, 
and to keep a history of changes made to service definitions. Change management and history
tracking sits outside and on top of the core CAS service management facility and as such is designed
to work with any type of service registry supported by CAS. 

Change tracking works by intercepting all operations to the CAS service registry that need to 
modify service definitions, and attempts to store a snapshot of the service definition once after 
the operation is executed. With enough history in place, one can begin to audit changes or review
historical changes. Each change records who made it: the user signed in to the request that changed the
service, such as an administrator using the dashboard or the services endpoint, or `CAS` for changes made while nobody
is signed in, such as services loaded on a schedule. Deleting a service is recorded too, so its history ends with who
deleted it and when, and the [admin dashboard](../installation/Admin-Dashboard.html) lists the latest changes to all
services, made on any CAS server, from this history.

This feature is largely backed by the [Javers](https://javers.org/) library.

Support is enabled by adding the following module into the overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-javers" %}

## MongoDb Storage

By default, changes to application definitions and services are audited, tracked and stored
inside a MongoDb database. You'll need to define the connection settings and details in the CAS 
configuration to point to the MongoDb instance and the rest is handled by CAS automatically.

{% include_cached casproperties.html properties="cas.javers.mongo" %}

## Database Storage

The history can be kept in a relational database instead: once the URL of a database is defined for it in the CAS
configuration, changes are recorded in and read from that database, and MongoDb is no longer used. History that was
already recorded in MongoDb is not copied over.

H2, PostgreSQL, MySQL, MariaDB, Oracle and Microsoft SQL Server are supported. HSQLDB is not.
To learn how to configure database drivers, please [review this guide](../installation/JDBC-Drivers.html).

{% include_cached casproperties.html properties="cas.javers.jdbc" %}

The tables of the history, whose names start with `jv_`, are created when they are missing and are never dropped.
CAS can also be configured to leave the database schema alone, in which case the tables must exist beforehand.

## Actuator Endpoints

The following endpoints are provided by CAS:

{% include_cached actuators.html endpoints="entityHistory" %}

The history of a service lists its versions newest first; asking for a limit returns only that many of the latest
versions, which is enough to show what changed lately without reading the whole history. A deleted service can be
restored from its history, under its own id and as it was just before it was deleted, as long as no service with that id
exists again and its deletion is among the latest ones recorded. Services removed all at once, rather than one by one,
are not recorded as deleted and cannot be restored this way.