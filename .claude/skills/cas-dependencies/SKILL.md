---
name: cas-dependencies
description: "Add, remove or move libraries: the bundles in gradle/dependencies.gradle and gradle/libs.versions.toml, which modules get them, what ships in the wars and the starter, WebJar trimming, bootRun JVM settings. Use when touching dependencies, bundles, the wars or war size."
---

# Dependencies and web application packaging

Gradle build logic, CI workflows and native images are in the `cas-build-ci` skill.

## Web application packaging

- `bootRun` must not forward the Gradle daemon's `java.home` to the toolchain JVM. With a Zulu daemon and JBR
  launcher, that override makes JBR look in Zulu's runtime image for `META-INF/jbrapi.registry`; HotswapAgent 2.0.5
  then aborts in `ProxyRepository.Registry.readEntries`. Preserve the launched JVM's own `java.home`.
- `tomcat-embed-core` already holds the classes of `tomcat-coyote`, `-util`, `-util-scan` (except its JSP TLD parser),
  `-api`, `-jni`, `-juli` and `-servlet-api`; `springboottomcat` excludes them from `tomcat-catalina-ha`, which keeps only
  `tomcat-catalina-ha` and `tomcat-tribes` for session clustering. The Tomcat war, the Tomcat starter and the config server war keep `jakarta.servlet-api`,
  `jakarta.el-api` and expressly off `runtimeClasspath`: Tomcat provides both APIs and its EL implementation, while the
  Jetty war still needs them from the `jakarta` bundle.
- Mail ships as `angus-mail` plus `jakarta.mail-api`, as Spring Boot's mail module does; the combined
  `org.eclipse.angus:jakarta.mail` jar duplicates both. AspectJ ships as `aspectjweaver` only, a superset of `aspectjrt`.
- CAS serves `material-components-web` only through its self-contained `dist/material-components-web.min.{js,css}`, so
  the webjar is declared with `transitive = false`; its npm dependencies (`material__*`, `tslib`) are about 7 MB of jars.
  Webjar paths CAS serves are listed in `core/cas-server-core-web/src/main/resources/cas_common_messages.properties`.
- CAS schedules with Spring (`@EnableScheduling`/`@Scheduled`, Boot's `TaskScheduler`, Spring's `CronExpression`), never
  Quartz; Quartz, OSHI and Metro (`jaxws-rt`, `streambuffer`) were removed from the shared bundles because nothing used
  them. JAX-WS in `ws-sts`/`ws-idp` runs on CXF, whose `cxf-rt-bindings-soap` brings `jakarta.xml.ws-api` and
  `jakarta.xml.soap-api`; do not add Metro back next to CXF (both register a `jakarta.xml.ws.spi.Provider`, and Metro
  also registers a `ServletContainerInitializer` in every deployment).
- The shared `commons` bundle no longer carries commons-compress, -jexl3, -cli or -pool2. The object pool comes with
  the `redis` bundle (Lettuce pooling, `RedisObjectFactory`) and the `commonspool` bundle (`api` of `memcached-core`).
  Velocity is declared by the SAML modules (`saml-core-api` exports it) and ZXing by the OTP/GAuth modules, not by
  `core-util(-api)`. `failOnVersionConflict()` is on, so dropping a pinned library cannot silently downgrade it: a
  module that pulled another version would already have failed to resolve.
- Apache HttpClient 4 is no longer a `runtimeOnly` of every project. Bundles that exclude `httpclient` from a library
  get the `httpclient4` bundle appended by the list at the end of `gradle/dependencies.gradle`; add a bundle there when
  it excludes `httpclient` from a library that uses it, and only then: check the library's classes for `org/apache/http/`
  references first (CXF, Fediz, OpenSAML, pac4j-saml, Twilio, TextMagic, Mailgun, Mailjet, MaxMind, WebAuthn, Spring
  Cloud Eureka and Azure Maps were on the list without using it). `core-scripting` carries it because Groovy scripts get
  `org.apache.http` packages as default imports (`ScriptingUtils`). `springcloud` and `springcloudconfigclient` are left
  out on purpose: every module and war gets them, and their libraries do not use HttpClient 4.
- `webapp-dependencies-conventions` registers `WebjarTrimTransform` (buildSrc, Java) on `runtimeClasspath` of the web
  applications (wars, starter, `bootRun`): source maps and `.d.ts` files go from every WebJar, and per-WebJar rules drop
  what CAS never serves (Font Awesome js/svgs/sprites/metadata, other jquery-ui themes, highlight.js languages and
  styles, legacy mdi fonts, datatables examples, ...). Served paths come from `webjars.*` in
  `cas_common_messages.properties`; when a view starts using another file of a trimmed WebJar, relax its rule.
  License and notice files are always kept. Other jars pass through untouched; module POMs are unchanged, and an
  overlay's own copy of a WebJar wins over the war's (the freefair overlay spec uses `DuplicatesStrategy.EXCLUDE`).
  CAS Initializr overlays (8.1+, on by default) trim the WebJars that their modules bring with a copy of these rules in
  `app/src/main/resources/overlay/gradle/webjars.gradle.mustache` of cas-initializr; change both together.
- Jackson 2 (`com.fasterxml.jackson` databind/core) is the `jackson2` bundle, not part of `jackson` (which every module
  gets): WebAuthn gets it from Yubico's POM, `core-scripting` carries it for the `com.fasterxml.jackson.databind`
  default import of Groovy scripts, and `grouper` carries it because it excludes Jackson 2 core from grouperClient.
  Jackson 3 code that only needs `com.fasterxml.jackson.annotation` keeps getting `jackson-annotations` from `jackson`.
  JMS is gone; WebSocket is the `springbootwebsocket` bundle (`qr-authentication`). The `springws` bundle excludes
  `spring-jms` from `spring-ws-support`: InWebo uses HTTP SOAP transport, and retaining Spring JMS without the Jakarta
  JMS API makes its unconditional runtime-hints registrar fail during AOT with a missing `ConnectionFactory`.
- spring-messaging is the `springmessaging` bundle, not part of `spring` (which every module gets). `qr-authentication`
  (STOMP) and `pulsar-ticket-registry` declare it; it is appended (list at the end of `gradle/dependencies.gradle`) to
  the bundles that exclude it but need it: `springkafka`, `springcloudbus*`, `springintegrationamqp`, `springcloudvault`.
  spring-integration-core and Spring Pulsar bring it on their own. A new bundle that excludes spring-messaging must
  check whether its library needs it.
- commons-collections4 is the `commonscollections4` bundle (not in `commons`): `aup-core`, `duo-core`, `x509-core` declare
  it, and it is appended to `mailgun`, which excludes it. The Nimbus OAuth/OIDC SDK (`oauth2-oidc-sdk`) is the
  `nimbusoidc` bundle (not in `nimbus`): `oauth-core-api` declares it as `api` because its validators expose SDK types
  (DPoP exceptions, nonces, confirmations); `oidc-core-api`, `oidc-federation`, `heimdall`, `pac4j-api` (its Jackson
  module is loaded through `META-INF/services`, so it must stay on the runtime class path) and `pac4j-oidc` declare it,
  `oauth`, `oidc` and `oidc-vc` for tests; it is appended to `azuread` (msal4j) and `pac4joidcoauth`, which exclude it.
- `docs/cas-server-documentation-processor` depends on every bundle (`libraries.each`) and declares what it imports
  that no bundle carries (commons-cli). Before dropping a library from a bundle, search the whole repository
  (`docs/` included), not only `api`, `core`, `support` and `webapp`.
- The `jakarta` bundle no longer carries a JAXB runtime: `jaxbruntime` (GlassFish `org.glassfish.jaxb:jaxb-runtime`) is
  appended (list at the end of `gradle/dependencies.gradle`) to the bundles that exclude their libraries' runtime
  (`casclient`, `geode`, `hibernate`) and to `springws` (Spring-WS `Jaxb2Marshaller`); CXF and Hibernate bring the same
  one. Never add `com.sun.xml.bind:jaxb-impl`: its classes are a subset of the GlassFish runtime, and the two together put
  every JAXB runtime class twice on the class path of the JPA modules. `overrides-conventions` aligns every
  `org.glassfish.jaxb` module on the catalog's `jaxbRuntime` version. cqengine is used on-heap only, so
  its kryo dependencies are excluded (memcached declares `kryo` itself). Thymeleaf runs with the Spring dialect (SpEL),
  so OGNL is excluded. The configuration processor is the `springbootconfigprocessor` bundle, an annotation processor of
  `core-api-configuration-model` only; `springbootconfigmetadata` is runtime (jsoup, configuration metadata).
- Spring Integration (and with it Reactor) is no longer in every module. CAS owns its lock and transaction helpers in
  `core-api-util`: `DefaultLockRepository` takes a lock function, `StripedLockRegistry` and `PassThroughLock` back
  `LockRepository.asDefault()`/`noOp()`, and `PseudoPlatformTransactionManager` is the no-op transaction manager. Only
  the distributed lock registries use Spring Integration: `redis-ticket-registry`, `jpa-ticket-registry` and
  `hazelcast-discovery-zookeeper` declare `libraries.springintegration` (core only) and pass `registry::obtain`. The JPA
  registry also needs `spring-boot-integration` (in `springintegrationjdbc`) for `spring.integration.jdbc.initialize-schema`,
  and its tests import `IntegrationAutoConfiguration` explicitly; `SpringBootTestAutoConfigurations` no longer lists it.
  Spring Integration used to supply the `taskScheduler` bean that OAuth, OIDC and UMA inject by name. Spring Boot's own
  backs off as soon as any other `TaskScheduler` exists (the WebSocket broker's `messageBrokerTaskScheduler` with QR
  authentication), so `CasCoreUtilConfiguration` defines `taskScheduler` whenever no bean has that name; tests also get
  `TaskSchedulingAutoConfiguration` through `SpringBootTestAutoConfigurations`.
- The `tests` bundle reaches the test class path of every module: keep libraries one module needs out of it. It no
  longer carries `spring-boot-starter-pulsar-test` (Pulsar client, Spring Pulsar and spring-messaging on every test
  class path; the Pulsar registry's tests use its main bundle), `mockito-inline` (an empty artifact since Mockito 5; the
  `jvmAgents` agent is `mockito-core` alone) or the JUnit 4 based `mockwebserver`, which
  `core-authentication-mfa-api` declares for its one test.
- `hibernate-ant` is the `hibernatetools` bundle, declared by `shell-core` only: in Hibernate 7.4 `SchemaExport`
  (`GenerateDdlCommand`) lives in `hibernate-reveng`, which brings Eclipse JDT, ECJ, JNA, FreeMarker and the Eclipse
  platform (about 18 MiB). Keep it out of `hibernate`, which every JPA module and deployment gets.
- Micrometer is two bundles. `metrics` (core, commons, observation, jakarta9, java21) is what code needs and what
  `core-monitor`, `saml-idp`, `palantir`, `metrics` and the tracing modules declare. `metricregistries` (Prometheus,
  Datadog, StatsD, Graphite, Ganglia, Atlas, Elastic, InfluxDB, JMX, New Relic, CloudWatch, OTLP) belongs to the
  `cas-server-support-metric-registries` module only, which deployers add to export metrics (the Prometheus endpoint
  included); it exposes `cas-server-support-metrics` as `api`. `aws-cloudwatch` declares the CloudWatch registry it
  builds. Scenarios that scrape `/actuator/prometheus` or export OTLP metrics list `metric-registries`. The registries
  bring about 24 MB (StatsD shades Netty, CloudWatch brings the AWS SDK and Netty); keep them out of other bundles.
- No module brings JDBC drivers at runtime: modules declare `cas-server-support-jdbc-drivers` as `testRuntimeOnly`
  (only the shell keeps it at runtime), and deployers add the driver of their database or that module. Features default
  to in-memory HSQLDB, so scenarios whose modules use a database list `jdbc-drivers`. Never name a driver or Hibernate
  dialect class in main code (`Foo.class`); `CasJpaUtilAutoConfiguration` lists them as strings and reports the ones
  present (`ClassUtils.isPresent`). A new module that uses a database declares the drivers for its tests.
- Google Cloud bundles (`googlecloud*`, `firebaseadmin`) exclude `grpc-xds`, `grpc-alts` and `conscrypt-openjdk-uber`
  (list at the end of `gradle/dependencies.gradle`): they serve DirectPath, which gax attempts only when a client sets
  `attemptDirectPath` (the gRPC Storage transport, which CAS does not use). Add a new Google Cloud bundle to that list.
- Azure Key Vault (`azurekeyvault`) and Azure Maps (`azuremaps`) exclude `azure-core-http-netty` and declare
  `azure-core-http-jdk-httpclient` (`azureCoreHttpJdk`), which azure-core finds through `ServiceLoader`. That version
  must require the same azure-core as Spring Cloud Azure and the Maps SDK, or `failOnVersionConflict` fails; bump them
  together, and keep one catalog entry per module so the CAS BOM manages one version.
  `azure-monitor` keeps Netty: the Kusto log4j appender pins azure-core 1.21, older than any JDK client.
- AWS bundles whose clients are synchronous exclude `netty-nio-client` (list at the end of `gradle/dependencies.gradle`):
  CAS builds sync clients on the Apache client (`AmazonClientConfigurationBuilder`). `awscloudwatch`
  (`CloudWatchAsyncClient`), `awssqs` (`SqsAsyncClient` in the SQS appender) and `awsjavadynamodb` (the DAX client runs
  on Netty and gets it only through the SDK's Netty client) keep it. A bundle whose module builds an async client must
  not be on that list.
- AWS clients run on `Apache5HttpClient` (`AmazonClientConfigurationBuilder`); the SDK deprecates its Apache 4
  `ApacheHttpClient`. The `aws` bundle declares `apache5-client` and every AWS bundle excludes `apache-client`, so AWS
  bundles are not in the `httpclient4` append list. Don't add `ApacheHttpClient` or the `apache-client` artifact back.
- Spring AI's `jtokkit` stays in the MCP module: `KnuddelsRuntimeHints` (in `aot.factories` of `spring-ai-model`)
  registers a jtokkit resource, and Spring AOT fails when it is missing, which breaks native builds.
- `springkafka` carries `kafka-streams` without `rocksdbjni`: nothing in CAS uses Kafka Streams, but Spring Boot's
  `KafkaMetricsAutoConfiguration` declares a Kafka Streams bean whenever spring-kafka and Micrometer are present (its
  condition never checks for Kafka Streams), and that bean fails without it; RocksDB, about 70 MB of native libraries,
  stays out. Before dropping a library, check the auto-configurations of the starters that may reach it, not only CAS
  code; `KafkaTicketRegistryTests` imports that one. The `groovy` bundle carries no `groovy-groovysh` (the interactive shell, with JLine, Jansi and JNA).
- Mermaid is declared `transitive = false`: CAS serves `dist/mermaid.min.js`, a self-contained bundle, and its npm
  dependencies are about 100 WebJARs (18.5 MiB). `WebjarTrimTransform` keeps only that file of the Mermaid WebJAR
  (25.6 MiB to 1.5 MiB). Do the same for any WebJAR served through a single bundled file. Ace keeps
  `src-min-noconflict/` (it loads modes, themes and extensions from there at runtime); hotkeys-js, chart.js and
  tom-select keep only the files `webjars.*` names.
- `jclouds` takes the Google Compute Engine provider from `jclouds-allcompute` only (the old labs artifact duplicated
  its classes at another version), and `bcprov-ext-jdk18on` is excluded with the other legacy Bouncy Castle jars in
  `overrides-conventions`. The `okhttp` bundle only pins okio; OkHttp 2 was unused.
- `configuration-cloud-kubernetes` uses Spring Cloud Kubernetes' fabric8 config starter only (ConfigMaps and Secrets);
  the official client's discovery starter is gone. fabric8 runs on its JDK HTTP client: `kubernetes-httpclient-vertx-5`
  is excluded and `kubernetes-httpclient-jdk` (catalog version `fabric8`, keep it equal to the fabric8 version Spring
  Cloud Kubernetes brings; `failOnVersionConflict` reports a mismatch) is added; fabric8 picks the client through
  `ServiceLoader`. The `configuration-properties-kubernetes` scenario starts CAS in k3d but leaves config loading off.
- The Ignite 3 ticket registry embeds a server node (`IgniteServer`): the bundle declares `ignite-api` (compiled
  against; `ignite-runner` brings it at runtime scope only) and `ignite-runner`, which brings core and index. The
  exclusions sit on the runner too, because an exclusion only removes a module when every path to it excludes it. Hazelcast jclouds discovery is deprecated since 8.2.0 (Apache jclouds is retired).
- To find what a trim would remove, resolve the docs processor (it depends on every bundle):
  `./gradlew :docs:cas-server-documentation-processor:dependencies --configuration runtimeClasspath`. Entries ending in
  `(c)` are BOM constraints, not jars. The last review is the `claude/build-dependency-trim-review.md` project doc.
- Before adding a library to a bundle that every module gets through `project-conventions` (`jakarta`, `commons`,
  `springboot`, ...), check the default Tomcat war: anything there ships in every deployment. The size review and the
  remaining candidates are in the `claude/webapp-war-size-review.md` project doc.
