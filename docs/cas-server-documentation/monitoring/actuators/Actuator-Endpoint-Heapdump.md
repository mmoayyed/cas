---
layout: default
title: CAS - Actuator Endpoint - Heap Dump
category: Monitoring & Statistics
---

{% include variables.html %}

# Actuator Endpoint - Heap Dump

Returns a heap dump file. On a HotSpot JVM, an HPROF-format file is returned. On an OpenJ9 JVM, a PHD-format file is returned.

{% include_cached actuators.html endpoints="heapdump" %}

The heap dump analysis endpoint summarizes the classes of a heap dump, by instance count and by size. It analyzes a
heap dump file sent to it, or takes a heap dump of the server itself into a temporary file, analyzes it and deletes it,
so the dump never leaves the server; one such analysis runs at a time.

{% include_cached actuators.html endpoints="heapDumpAnalysis" %}
