package org.apereo.cas.mongo;

import module java.base;
import org.apereo.cas.ha.ClusterMember;
import org.apereo.cas.ha.ClusterTopologyManager;
import com.mongodb.ReadPreference;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.jspecify.annotations.Nullable;

/**
 * The replica set members of the MongoDB deployments that CAS's MongoDB features connect to, from every client
 * {@link MongoDbConnectionFactory} builds (see {@link MongoDbClientRegistry}). Clients configured with the same servers
 * or SRV host are asked once, deployments are asked all at once, and a member reached through more than one deployment
 * is listed once. Each member lists the features that use it. Commands go to the primary when there is one and to a
 * secondary otherwise; when the replica set status cannot be read, such as without the {@code clusterMonitor} role, the
 * members are listed as the client sees them. A deployment that cannot be asked in time is listed by its configured
 * servers, as down, with the reason; a standalone server or a sharded deployment that answers is not listed.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Slf4j
public class MongoDbClusterTopologyManager implements ClusterTopologyManager {
    private static final int MAX_REASON_LENGTH = 200;

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);

    private static final String USED_BY = "usedBy";

    private static List<String> serversOf(final MongoClient client) {
        val settings = client.getClusterDescription().getClusterSettings();
        return StringUtils.isNotBlank(settings.getSrvHost())
            ? List.of(settings.getSrvHost())
            : settings.getHosts().stream().map(ServerAddress::toString).sorted().toList();
    }

    private static Set<String> usedBy(final ClusterMember member) {
        return member.getAttributes().get(USED_BY) instanceof final Collection<?> features
            ? features.stream().map(String::valueOf).collect(Collectors.toCollection(TreeSet::new))
            : new TreeSet<>();
    }

    /**
     * One member reached through two deployments: the answer of a deployment that could be asked is kept, with the
     * features of both.
     *
     * @param first  the member found first
     * @param second the same member found again
     * @return the member kept
     */
    private static ClusterMember merge(final ClusterMember first, final ClusterMember second) {
        val kept = !first.isStatus() && second.isStatus() ? second : first;
        val features = usedBy(first);
        features.addAll(usedBy(second));
        kept.getAttributes().put(USED_BY, List.copyOf(features));
        return kept;
    }

    @Override
    public String getName() {
        return "MongoDB";
    }

    @Override
    public List<? extends ClusterMember> discoverMembers() throws Exception {
        val deployments = new LinkedHashMap<String, Deployment>();
        MongoDbClientRegistry.registered().forEach(registered -> {
            val servers = serversOf(registered.client());
            deployments.computeIfAbsent(String.join(",", servers), _ -> new Deployment(registered.client(), servers, new TreeSet<>()))
                .usedBy()
                .add(registered.label());
        });
        val members = new TreeMap<String, ClusterMember>();
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val probes = deployments.values()
                .stream()
                .map(deployment -> Map.entry(deployment, executor.submit(() -> discover(deployment))))
                .toList();
            val deadline = System.nanoTime() + PROBE_TIMEOUT.toNanos();
            for (val probe : probes) {
                awaitProbe(probe.getKey(), probe.getValue(), deadline)
                    .forEach(member -> members.merge(member.getAddress().toLowerCase(Locale.ENGLISH), member,
                        MongoDbClusterTopologyManager::merge));
            }
        }
        return List.copyOf(members.values());
    }

    /**
     * The members a probe found, or the deployment listed as down once the deadline passes; the probe is then cancelled.
     *
     * @param deployment the deployment
     * @param probe      the probe of the deployment
     * @param deadline   the deadline, as {@link System#nanoTime()}
     * @return the members
     * @throws Exception when the probe failed or waiting was interrupted
     */
    private List<ClusterMember> awaitProbe(final Deployment deployment, final Future<List<ClusterMember>> probe, final long deadline) throws Exception {
        try {
            return probe.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (final TimeoutException e) {
            probe.cancel(true);
            LOGGER.trace(e.getMessage(), e);
            return unavailable(deployment, "The deployment did not answer within %s seconds".formatted(PROBE_TIMEOUT.toSeconds()));
        }
    }

    private List<ClusterMember> discover(final Deployment deployment) {
        val usedBy = List.copyOf(deployment.usedBy());
        try {
            val adminDatabase = deployment.client().getDatabase("admin");
            val helloResult = adminDatabase.runCommand(new Document("hello", 1), ReadPreference.primaryPreferred());
            val replicaSetName = helloResult.getString("setName");
            if (StringUtils.isBlank(replicaSetName)) {
                return List.of();
            }
            val status = readReplicaSetStatus(adminDatabase, replicaSetName);
            if (status == null) {
                return seenByClient(deployment, replicaSetName, usedBy);
            }
            return status.getList("members", Document.class, List.of())
                .stream()
                .<ClusterMember>map(member -> ClusterMember.builder()
                    .owner(getName())
                    .id(String.valueOf(member.getInteger("_id")))
                    .address(member.getString("name"))
                    .status(member.getDouble("health") == 1)
                    .responseTime(member.get("pingMs") instanceof final Number pingMs ? pingMs.longValue() : -1)
                    .description(member.getString("lastHeartbeatMessage"))
                    .attributes(new LinkedHashMap<>(Map.of(
                        "replicaSet", replicaSetName,
                        "state", member.getString("stateStr"),
                        "self", member.getBoolean("self", false),
                        USED_BY, usedBy)))
                    .build())
                .toList();
        } catch (final Exception e) {
            LOGGER.debug("Unable to discover the members of the MongoDB deployment used by [{}]: [{}]", usedBy, e.getMessage());
            return unavailable(deployment, StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    /**
     * The replica set status, which needs the {@code clusterMonitor} role.
     *
     * @param adminDatabase  the admin database
     * @param replicaSetName the replica set
     * @return the status, or null when it cannot be read
     */
    private static @Nullable Document readReplicaSetStatus(final MongoDatabase adminDatabase, final String replicaSetName) {
        try {
            return adminDatabase.runCommand(new Document("replSetGetStatus", 1), ReadPreference.primaryPreferred());
        } catch (final Exception e) {
            LOGGER.debug("Unable to read the replica set status of [{}]: [{}]", replicaSetName, e.getMessage());
            return null;
        }
    }

    /**
     * The members of a replica set as the client's own monitoring sees them, for when the replica set status cannot be
     * read: each server's address, whether the client reaches it, its type and round trip time.
     *
     * @param deployment     the deployment
     * @param replicaSetName the replica set
     * @param usedBy         the features that use it
     * @return the members
     */
    private List<ClusterMember> seenByClient(final Deployment deployment, final String replicaSetName, final List<String> usedBy) {
        return deployment.client().getClusterDescription().getServerDescriptions()
            .stream()
            .<ClusterMember>map(server -> ClusterMember.builder()
                .owner(getName())
                .id(server.getAddress().toString())
                .address(server.getAddress().toString())
                .status(server.isOk())
                .responseTime(server.isOk() ? TimeUnit.NANOSECONDS.toMillis(server.getRoundTripTimeNanos()) : -1)
                .description(Optional.ofNullable(server.getException()).map(Throwable::getMessage).orElse(null))
                .attributes(new LinkedHashMap<>(Map.of(
                    "replicaSet", replicaSetName,
                    "state", server.getType().name(),
                    USED_BY, usedBy)))
                .build())
            .toList();
    }

    /**
     * A deployment that could not be asked, listed by its configured servers as down.
     *
     * @param deployment the deployment
     * @param reason     why it could not be asked
     * @return the members
     */
    private List<ClusterMember> unavailable(final Deployment deployment, final String reason) {
        val usedBy = List.copyOf(deployment.usedBy());
        val description = StringUtils.abbreviate(reason, MAX_REASON_LENGTH);
        return deployment.servers()
            .stream()
            .<ClusterMember>map(server -> ClusterMember.builder()
                .owner(getName())
                .id(server)
                .address(server)
                .status(false)
                .responseTime(-1)
                .description(description)
                .attributes(new LinkedHashMap<>(Map.of(USED_BY, usedBy)))
                .build())
            .toList();
    }

    private record Deployment(MongoClient client, List<String> servers, Set<String> usedBy) {
    }
}
