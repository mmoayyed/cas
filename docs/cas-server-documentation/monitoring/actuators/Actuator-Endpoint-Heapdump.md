---
layout: default
title: CAS - Actuator Endpoint - Heap Dump
category: Monitoring & Statistics
---

{% include variables.html %}

# Actuator Endpoint - Heap Dump

Returns a heap dump file. On a HotSpot JVM, an HPROF-format file is returned. On an OpenJ9 JVM, a PHD-format file is returned.

{% include_cached actuators.html endpoints="heapdump" %}

The heap dump analysis endpoint summarizes the classes of a heap, by instance count and by size. For the server
itself, it reads the class histogram of the running JVM by default, without a heap dump, which takes seconds. Retained
sizes, what each class keeps alive, are worked out only when asked for: the server then takes a heap dump into a
temporary file, analyzes it and deletes it, so the dump never leaves the server, which can take minutes on a large
heap. A heap dump file sent to the endpoint is analyzed the same way, with retained sizes only when asked for. One
analysis runs at a time.

{% include_cached actuators.html endpoints="heapDumpAnalysis" %}
