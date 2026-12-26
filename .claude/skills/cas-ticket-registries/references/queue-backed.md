# Ticket registries: queue-backed registries

Part of the `cas-ticket-registries` skill; read its SKILL.md first.

## Queue-backed ticket registries (Kafka, AMQP, Pulsar, GCP Pub/Sub)

- Each node keeps its own copy of the registry and broadcasts every change, so the consuming side must be
  one consumer group, queue or subscription *per node*, named from the node's `PublisherIdentifier`
  (`cas.ticket.registry.core.queue-identifier`, random when unset). A name shared by the nodes turns the
  broadcast into load balancing: each change reaches one node. The AMQP registry (a queue per identifier) and
  the Kafka service registry stream (`groupId` = identifier) do it right, and the Kafka ticket registry now
  consumes in `<group-id>-<queue-identifier>`. Pulsar subscribes as `<subscription-name>-<queue-identifier>`
  (`CasPulsarTicketRegistryAutoConfiguration.subscriptionNameFor`, covered by the two-instance `pulsar-ticket-registry`
  scenario). Pulsar subscriptions are durable, so nodes need a stable queue identifier or every restart leaves an abandoned
  subscription accumulating backlog. GCP Pub/Sub subscribes as `<topic>Subscription-<queue-identifier>`
  (`CasGoogleCloudPubSubTicketRegistryAutoConfiguration.subscriptionNameFor`, matched by exact name, never by
  prefix, since every node's name shares the prefix). Its topic is found by exact name too (`findTopicByName`), because
  the dead-letter topic's name contains the topic name. The two-instance `gcp-pubsub-ticket-registry` scenario runs the
  emulator from `ci/tests/gcp/run-gcp-server.sh` and needs `enable-message-ordering=true`.
- The symptom of a shared name is a two-instance puppeteer scenario that fails about half its CI runs, with every
  in-process attempt of a failing run failing alike: partitions are assigned once when the instances start and the
  attempts reuse the running servers. `ci/tests/kafka/docker-compose.yml` sets `KAFKA_NUM_PARTITIONS=1`, so in a
  shared group a single consumer owns each topic, and a ticket never reaches the other node, which then rejects the
  TGC and clears it.
- Pulsar commands travel as `String` (`SchemaType.STRING`) written and read with `PulsarTicketRegistryPublisher.MAPPER`
  (default typing on, as the Kafka registry's mapper), received by `PulsarTicketRegistryMessageListener`. Pulsar's
  `SchemaType.JSON` derives a schema from the declared class, which cannot describe `BaseMessageQueueCommand` subclasses
  carrying a `Ticket` known only at runtime. Any new broker-backed registry should ship its own JSON the same way.
- The Pulsar listener is constructed inside `ticketRegistryPulsarListenerConfigurer`, not registered as a Spring bean.
  Its `receive(String)` method therefore needs explicit invocation metadata in `PulsarTicketRegistryRuntimeHints`:
  native startup otherwise returns null from `ReflectionUtils.findMethod` and fails before registering the endpoint.
- Spring Pulsar 2.0.8 also reads the inherited `ConsumerBase.conf` field through `ConsumerImpl` to determine the
  subscription type when starting its listener container. Register field access on the declaring class; preserving
  the CAS listener method alone gets past endpoint registration but still fails native consumer startup.
