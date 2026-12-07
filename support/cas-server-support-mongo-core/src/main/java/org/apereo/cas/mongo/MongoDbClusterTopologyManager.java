package org.apereo.cas.mongo;

import module java.base;
import org.apereo.cas.ha.ClusterMember;
import org.apereo.cas.ha.ClusterTopologyManager;
import com.mongodb.ReadPreference;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.mongodb.connection.ServerDescription;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.bson.Document;
import org.jspecify.annotations.Nullable;

/**
 * The members of the MongoDB deployments that CAS's MongoDB features connect to, from the clients it is given, which
 * are every client {@link MongoDbConnectionFactory} builds (see {@link MongoDbClientRegistry}). Clients configured
 * with the same servers or SRV host make up one deployment, every client is asked at once, and a member reached
 * through more than one deployment is listed once. Each member lists the features that use it. Commands go to the
 * primary when there is one and to a secondary otherwise; when no client of a deployment may read the replica set
 * status, such as without the {@code clusterMonitor} role, the members are listed as a client sees them. A
 * deployment that none of its clients could ask in time is listed by its configured servers, as down, with the
 * reason. A standalone server is listed as the only member of its deployment, and a sharded deployment by the
 * routers the clients connect to.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Slf4j
@RequiredArgsConstructor
public class MongoDbClusterTopologyManager implements ClusterTopologyManager {
    private static final int MAX_REASON_LENGTH = 200;

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);

    private static final String USED_BY = "usedBy";

    private static final String SELF = "self";

    private final Supplier<List<MongoDbClientRegistry.RegisteredClient>> clients;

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
     * One member reached through two deployments: a member that is up wins over one that is down, then the replica set
     * status (which reports {@code self}) over a client's own view; the kept member lists the features of both.
     *
     * @param first  the member found first
     * @param second the same member found again
     * @return the member kept
     */
    private static ClusterMember merge(final ClusterMember first, final ClusterMember second) {
        val kept = rank(second) > rank(first) ? second : first;
        val features = usedBy(first);
        features.addAll(usedBy(second));
        kept.getAttributes().put(USED_BY, List.copyOf(features));
        return kept;
    }

    private static int rank(final ClusterMember member) {
        return (member.isStatus() ? 2 : 0) + (member.getAttributes().containsKey(SELF) ? 1 : 0);
    }

    @Override
    public String getName() {
        return "MongoDB";
    }

    @Override
    public List<? extends ClusterMember> discoverMembers() throws Exception {
        val deployments = new LinkedHashMap<String, Deployment>();
        clients.get().forEach(registered -> {
            val servers = serversOf(registered.client());
            val deployment = deployments.computeIfAbsent(String.join(",", servers),
                _ -> new Deployment(new ArrayList<>(), servers, new TreeSet<>()));
            deployment.clients().add(registered.client());
            deployment.usedBy().add(registered.label());
        });
        val members = new TreeMap<String, ClusterMember>();
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val probes = deployments.values()
                .stream()
                .map(deployment -> {
                    val usedBy = List.copyOf(deployment.usedBy());
                    return Map.entry(deployment, deployment.clients()
                        .stream()
                        .map(client -> executor.submit(() -> ask(client, usedBy)))
                        .toList());
                })
                .toList();
            val deadline = System.nanoTime() + PROBE_TIMEOUT.toNanos();
            for (val probe : probes) {
                answerOf(probe.getKey(), probe.getValue(), deadline)
                    .forEach(member -> members.merge(member.getAddress().toLowerCase(Locale.ENGLISH), member,
                        MongoDbClusterTopologyManager::merge));
            }
        }
        return List.copyOf(members.values());
    }

    /**
     * The members of a deployment from the answers of its clients, all asked at once since the features may connect
     * with different accounts: the first client that reads the replica set status wins; otherwise the members are listed
     * as the first client that reached the deployment sees them; the deployment is listed as down only when no client
     * reached it before the deadline. Clients still asking are cancelled.
     *
     * @param deployment the deployment
     * @param probes     the answers of its clients, in the order the clients were created
     * @param deadline   the deadline, as {@link System#nanoTime()}
     * @return the members
     * @throws Exception when waiting was interrupted
     */
    private List<ClusterMember> answerOf(final Deployment deployment, final List<Future<Answer>> probes, final long deadline) throws Exception {
        Answer fallback = null;
        var reason = "The deployment did not answer within %s seconds".formatted(PROBE_TIMEOUT.toSeconds());
        try {
            for (val probe : probes) {
                try {
                    val answer = probe.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    if (answer.complete()) {
                        return answer.members();
                    }
                    if (fallback == null) {
                        fallback = answer;
                    }
                } catch (final TimeoutException e) {
                    LOGGER.trace(e.getMessage(), e);
                } catch (final ExecutionException e) {
                    val cause = Objects.requireNonNullElse(e.getCause(), e);
                    LOGGER.debug("Unable to discover the members of the MongoDB deployment used by [{}]: [{}]",
                        deployment.usedBy(), cause.getMessage());
                    reason = StringUtils.defaultIfBlank(cause.getMessage(), cause.getClass().getSimpleName());
                }
            }
        } finally {
            probes.forEach(probe -> probe.cancel(true));
        }
        return fallback != null ? fallback.members() : unavailable(deployment, reason);
    }

    /**
     * Ask a deployment through one client: a replica set answers with the members its status reports or, when the
     * client's account may not read the status, with the members as the client sees them; a standalone server or a
     * sharded deployment, which has no replica set status, answers with the servers the client connects to (the server,
     * or the routers of the sharded deployment) as the client sees them.
     *
     * @param client the client
     * @param usedBy the features that use the deployment
     * @return the answer
     */
    private Answer ask(final MongoClient client, final List<String> usedBy) {
        val adminDatabase = client.getDatabase("admin");
        val helloResult = adminDatabase.runCommand(new Document("hello", 1), ReadPreference.primaryPreferred());
        val replicaSetName = helloResult.getString("setName");
        if (StringUtils.isBlank(replicaSetName)) {
            return new Answer(seenByClient(client, null, usedBy), true);
        }
        val status = readReplicaSetStatus(adminDatabase, replicaSetName);
        return status != null
            ? new Answer(membersOf(status, replicaSetName, usedBy), true)
            : new Answer(seenByClient(client, replicaSetName, usedBy), false);
    }

    private List<ClusterMember> membersOf(final Document status, final String replicaSetName, final List<String> usedBy) {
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
                    SELF, member.getBoolean(SELF, false),
                    USED_BY, usedBy)))
                .build())
            .toList();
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
     * The servers of a deployment as the client's own monitoring sees them, for a standalone server, a sharded deployment,
     * or a replica set whose status cannot be read: each server's address, whether the client reaches it, its state
     * (PRIMARY, SECONDARY, ARBITER, OTHER, GHOST, as the replica set status names them, or STANDALONE, SHARD_ROUTER,
     * LOAD_BALANCER, UNKNOWN) and round trip time.
     *
     * @param client         the client
     * @param replicaSetName the replica set, or null for a standalone server or a sharded deployment
     * @param usedBy         the features that use it
     * @return the members
     */
    private List<ClusterMember> seenByClient(final MongoClient client, final @Nullable String replicaSetName, final List<String> usedBy) {
        return client.getClusterDescription().getServerDescriptions()
            .stream()
            .<ClusterMember>map(server -> ClusterMember.builder()
                .owner(getName())
                .id(server.getAddress().toString())
                .address(server.getAddress().toString())
                .status(server.isOk())
                .responseTime(server.isOk() ? TimeUnit.NANOSECONDS.toMillis(server.getRoundTripTimeNanos()) : -1)
                .description(Optional.ofNullable(server.getException()).map(Throwable::getMessage).orElse(null))
                .attributes(attributesOf(server, replicaSetName, usedBy))
                .build())
            .toList();
    }

    private static Map<String, Object> attributesOf(final ServerDescription server, final @Nullable String replicaSetName, final List<String> usedBy) {
        val attributes = new LinkedHashMap<String, Object>();
        Optional.ofNullable(replicaSetName).ifPresent(name -> attributes.put("replicaSet", name));
        attributes.put("state", Strings.CS.removeStart(server.getType().name(), "REPLICA_SET_"));
        attributes.put(USED_BY, usedBy);
        return attributes;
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

    private record Deployment(List<MongoClient> clients, List<String> servers, Set<String> usedBy) {
    }

    private record Answer(List<ClusterMember> members, boolean complete) {
    }
}
