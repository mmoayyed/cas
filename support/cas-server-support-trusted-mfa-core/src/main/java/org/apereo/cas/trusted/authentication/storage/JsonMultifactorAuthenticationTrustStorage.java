package org.apereo.cas.trusted.authentication.storage;

import module java.base;
import org.apereo.cas.configuration.model.support.mfa.trusteddevice.TrustedDevicesMultifactorProperties;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustRecord;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustRecordKeyGenerator;
import org.apereo.cas.util.DateTimeUtils;
import org.apereo.cas.util.ResourceUtils;
import org.apereo.cas.util.concurrent.CasReentrantLock;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.io.FileWatcherService;
import org.apereo.cas.util.io.WatcherService;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.hjson.JsonValue;
import org.jooq.lambda.Unchecked;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.io.Resource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * This is {@link JsonMultifactorAuthenticationTrustStorage}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
public class JsonMultifactorAuthenticationTrustStorage extends BaseMultifactorAuthenticationTrustStorage implements DisposableBean {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(true).build().toObjectMapper();

    /**
     * Guards the records while they are changed and written, and the watcher's reload of the resource: on Linux the
     * watcher is told of a write as soon as the file is truncated, and a reload that read the file empty then would
     * drop every record, so that the next record saved erased the others from the resource.
     */
    private final CasReentrantLock lock = new CasReentrantLock();

    private final Resource location;

    private Map<String, MultifactorAuthenticationTrustRecord> storage;

    private WatcherService watcherService;

    public JsonMultifactorAuthenticationTrustStorage(
        final TrustedDevicesMultifactorProperties properties,
        final CipherExecutor<Serializable, String> cipherExecutor,
        final Resource location,
        final MultifactorAuthenticationTrustRecordKeyGenerator keyGenerationStrategy) {
        super(properties, cipherExecutor, keyGenerationStrategy);
        this.location = location;
        readTrustedRecordsFromResource();
        if (ResourceUtils.isFile(location)) {
            this.watcherService = new FileWatcherService(Unchecked.supplier(location::getFile).get(),
                _ -> lock.execute(this::readTrustedRecordsFromResource));
            this.watcherService.start(getClass().getSimpleName());
        }
    }

    @Override
    public void destroy() {
        FunctionUtils.doIfNotNull(watcherService, WatcherService::close);
    }

    @Override
    public void remove(final String key) {
        lock.execute(() -> {
            storage.keySet().removeIf(k -> Strings.CI.equals(k, key));
            writeTrustedRecordsToResource();
        });
    }

    @Override
    public void remove(final ZonedDateTime expirationDate) {
        lock.execute(() -> {
            val results = storage
                .values()
                .stream()
                .filter(entry -> entry.getExpirationDate() != null)
                .filter(entry -> {
                    val expDate = DateTimeUtils.dateOf(expirationDate);
                    return expDate.compareTo(entry.getExpirationDate()) >= 0;
                })
                .sorted()
                .collect(Collectors.toCollection(LinkedHashSet::new));

            LOGGER.info("Found [{}] expired trusted-device records", results.size());
            if (!results.isEmpty()) {
                results.forEach(entry -> storage.remove(entry.getRecordKey()));
                LOGGER.info("Invalidated and removed [{}] expired records", results.size());
                writeTrustedRecordsToResource();
            }
        });
    }

    @Override
    public Set<? extends MultifactorAuthenticationTrustRecord> getAll() {
        remove();
        return new TreeSet<>(storage.values());
    }

    @Override
    public MultifactorAuthenticationTrustRecord get(final long id) {
        remove();
        return storage
            .values()
            .stream()
            .filter(entry -> StringUtils.isNotBlank(entry.getRecordKey()))
            .filter(entry -> entry.getId() == id)
            .sorted()
            .findFirst()
            .orElse(null);
    }

    @Override
    public Set<? extends MultifactorAuthenticationTrustRecord> get(final ZonedDateTime onOrAfterDate) {
        remove();
        return storage
            .values()
            .stream()
            .filter(entry -> StringUtils.isNotBlank(entry.getRecordKey()))
            .filter(entry -> entry.getRecordDate().isEqual(onOrAfterDate) || entry.getRecordDate().isAfter(onOrAfterDate))
            .sorted()
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Override
    public Set<? extends MultifactorAuthenticationTrustRecord> get(final String principal) {
        remove();
        return storage
            .values()
            .stream()
            .filter(entry -> Strings.CI.equals(entry.getPrincipal(), principal))
            .filter(entry -> StringUtils.isNotBlank(entry.getRecordKey()))
            .sorted()
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }


    @Override
    public MultifactorAuthenticationTrustRecord saveInternal(final MultifactorAuthenticationTrustRecord record) {
        return lock.execute(() -> {
            this.storage.put(record.getRecordKey(), record);
            writeTrustedRecordsToResource();
            return record;
        });
    }

    /**
     * Reads the records from the resource. Records already held are replaced only once the resource is read: a resource
     * that cannot be read is an error and leaves them as they are, or else the next record saved would overwrite
     * every other record in the resource.
     */
    private void readTrustedRecordsFromResource() {
        if (location.exists() && !location.isReadable()) {
            throw new IllegalArgumentException("Trusted device records cannot be read from " + location);
        }
        this.storage = ResourceUtils.doesResourceExist(location)
            ? FunctionUtils.doUnchecked(() -> {
                try (val reader = new InputStreamReader(location.getInputStream(), StandardCharsets.UTF_8)) {
                    val records = new TypeReference<Map<String, MultifactorAuthenticationTrustRecord>>() {
                    };
                    return MAPPER.readValue(JsonValue.readHjson(reader).toString(), records);
                }
            })
            : new LinkedHashMap<>();
    }

    private void writeTrustedRecordsToResource() {
        FunctionUtils.doUnchecked(_ -> {
            val file = this.location.getFile();
            val res = file.createNewFile();
            if (res) {
                LOGGER.debug("Created JSON resource @ [{}]", this.location);
            }
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, this.storage);
            readTrustedRecordsFromResource();
        });
    }
}
