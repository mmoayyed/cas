# Ticket registries: JPA ticket registry

Part of the `cas-ticket-registries` skill; read its SKILL.md first.

## JPA ticket registry

- The generic `JpaTicketEntity` (any database other than Oracle, MySQL, PostgreSQL and SQL Server: MariaDB, H2 and the
  HSQLDB default) maps `attributes` with `@JdbcTypeCode(SqlTypes.JSON)` and no `columnDefinition`, so the dialect picks
  the column type (`json` on MariaDB and H2, a long character column on HSQLDB). A hard-coded `json` once kept HSQLDB from
  creating the table at all ("object not found: CAS_TICKETS" on every ticket operation), and CAS hid the DDL warning by
  logging `org.hibernate` at `error` (`--logging.level.org.hibernate=warn` shows it). The dialect-specific entities keep
  their own column definitions. `HsqlDbJpaTicketRegistryTests` runs the whole registry suite on the defaults, without
  Docker; attribute searches (`getSessionsWithAttributes`) find nothing on HSQLDB and H2, which have no branch in
  `toAttributeCriterion`. Scenarios need no database container for the JPA ticket registry: the HSQLDB default or H2 in
  memory works (`jpa-ticket-registry-no-cleaner`); scenarios that read rows with SQL use the PostgreSQL container
  (`ci/tests/postgres/run-postgres-server.sh`, database `tickets`, `cas.dockerExec("postgres-server", ["psql", ...])`,
  `x509-login`).
- JPA ticket registry locking needs Spring Integration's `INT_LOCK` tables, which Spring only creates for embedded
  databases. Scenarios on MySQL/PostgreSQL with `cas.ticket.registry.core.enable-locking=true` must set
  `spring.integration.jdbc.initialize-schema=always`, or every lock fails ("Failed to lock for: TGT-...") and no service
  ticket is issued; a scenario that never asks for a service ticket will not notice.
- Never call `afterPropertiesSet()` on an object a `@Bean` method returns; the container calls it again. Spring
  Integration's JDBC `DefaultLockRepository` appends `ON CONFLICT DO NOTHING` to its insert query there on PostgreSQL,
  so a second call breaks every lock ("Failed to lock for: TGT-..."). Refresh-scoped beans do not get
  `afterSingletonsInstantiated()`, so that one is still called by hand.
- `JpaTicketRegistry` never leaves a managed entity behind: `updateTicket` is a bulk JPQL `UPDATE` (falling back to
  `persist` when no row matched), which bypasses the persistence context, so every read detaches what it loaded when a
  transaction is bound (`toDetachedTicket`) and adding flushes and detaches (`persistDetached`). A new read path must do
  the same, or a later read in the same transaction gets the copy from before the update. Reads also carry
  `HibernateHints.HINT_READ_ONLY`. `BaseJpaTicketRegistryTests` asserts zero managed entities after such sequences.
- MySQL caps index keys at 3072 bytes (768 `utf8mb4` characters) and `ddl-auto=update` only logs a refused index, so a
  ticket column that is indexed on MySQL must stay within that (`MySQLJpaTicketEntity` overrides the lengths;
  `MySQLJpaTicketRegistryTests` checks the indexes exist). MariaDB (10.11, generic entity) shortens a single-column index to
  a 768-character prefix on its own but refuses the `type,principalId` index.
- JPA `expirationTime` is the earliest expiry (`AbstractTicketRegistry.getEarliestExpirationTime`, which DynamoDB's
  `expiration` attribute uses too): now when `isExpired()` at write
  time (marked expired, out of uses), else the earlier of `toMaximumExpirationTime` and `IdleExpirationPolicy` idle time,
  looking through `BaseDelegatingExpirationPolicy.getExpirationPolicyFor` (public for this). Do not make the delegating
  policy implement `IdleExpirationPolicy`: Redis calls `getIdleExpirationTime(...).toInstant()` assuming non-null.
  `TicketRegistryStreamCriteria.expiringBefore` asks for candidates; only JPA honors it. `DefaultTicketRegistryCleaner`
  full-scans on run 0 and every 60th run (`FULL_SCAN_INTERVAL`), so tests that need a candidate run call `clean()` once
  on a fresh cleaner first; mocks must stub `stream(any(TicketRegistryStreamCriteria.class))`, not `stream()`.
- MySQL ticket registry: `JpaTicketEntityFactory.withDialectDefaults` copies the settings, sets fetch size 0 for the
  persistence unit and adds `useCursorFetch`/`cachePrepStmts`/`prepStmtCacheSize`/`prepStmtCacheSqlLimit` unless set in
  `properties` or the URL; streaming queries set the fetch size as a hint (`streaming(...)`). New streaming queries in
  `JpaTicketRegistry` must use `streaming(...)`, lookups must not.
- Postgres ticket attributes are `jsonb` (`PostgresJpaTicketEntity`); the attribute lookup is
  `t.attributes @> jsonb_build_object(CAST(:k AS text), jsonb_build_array(CAST(:v AS text)))`, served by the GIN index
  `idx_ticket_attributes` (`jsonb_path_ops`). JPA `@Index` cannot declare GIN and CAS deliberately does not run DDL of
  its own (Misagh removed a startup initializer): the docs make the admin create the index once after the table exists;
  `PostgresJpaTicketRegistryTests` runs the documented statement inside `jpaTicketRegistryTransactionTemplate`: the ticket
  data source has autocommit off and Postgres DDL is transactional, so a bare `JdbcTemplate.execute` is rolled back
  when the pooled connection is returned and the index never appears. Schema migrations like this may move to Liquibase
  later. On an old `json` column `@>` fails; the docs recommend a clean ticket table for every new deployment or upgrade.
- `getSessionsWithAttributes` binds the ticket type and values; attribute names stay in the JSON paths as quoted literals
  (bound on Postgres via `->`, which is matched with `jsonb_exists` rather than the `?` operator Hibernate would read as a
  parameter). `build/jpa-ticket-registry-run.sh` runs the module against MySQL, MariaDB and Postgres in turn.
- JPA `query(criteria)` with encryption on: every row's type column is the encoded-ticket class, so the SQL type filter
  matches every ticket; the decoded tickets are kept by `getPrefix()` and the count is applied after that filter, never
  as `setMaxResults` (callers such as the SSO sessions endpoint, the MCP token tools and the OIDC-VC services rely on
  `query` returning one type only).
- JPA registry streams (`stream`, `getSessionsFor`, `getTicketsFor`, and `getTickets(predicate)` on top of `stream`) read
  lazily only inside a ticket transaction (the ticket `EntityManagerFactory` is bound,
  `JpaTicketRegistry.streamTickets`). Outside one, MySQL fails on the first row with "Operation not allowed after
  ResultSet closed" and PostgreSQL with "This ResultSet is closed", because the connection goes back to the pool, so
  the registry runs the query in its own transaction and returns the collected tickets. Whole-registry scans that must
  not be held in memory open a ticket transaction (`DefaultTicketRegistryCleaner`, `PrepareAccountProfileViewAction`,
  `TicketRegistrySessionRepository`, `SingleSignOnSessionsEndpoint.readInTicketTransaction`,
  `TicketRegistryManagedResource` and `OAuth20TokenManagementEndpoint`, which are given a read-only
  `TransactionTemplate` over `TicketRegistry.TICKET_TRANSACTION_MANAGER` by their configuration). `query` and
  `getSessionsWithAttributes` always collect inside the registry's transaction. `BaseJpaTicketRegistryTests`
  `verifyStreamsOutsideTransaction` and `verifyRegistryQuery` run without `@Transactional` so they catch a read that
  does not.
