package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link RedisThrottledSubmissionsStore}, which keeps throttled submissions in Redis, so that every CAS node
 * sees the same failures and locks. Each submission is a hash of text fields under its own key, every field written at
 * once so that a newer submission replaces an older one as a whole, and the key expires once the submission can no
 * longer throttle anyone.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class RedisThrottledSubmissionsStore extends AbstractThrottledSubmissionsStore<ThrottledSubmission> {
    /**
     * Redis key prefix for throttled submissions.
     */
    public static final String KEY_PREFIX = "CasThrottleRecord:";

    private static final String FIELD_KEY = "key";

    private static final String FIELD_SUBMISSION_ID = "submissionId";

    private static final String FIELD_USERNAME = "username";

    private static final String FIELD_CLIENT_IP_ADDRESS = "clientIpAddress";

    private static final String FIELD_VALUE = "value";

    private static final String FIELD_EXPIRATION = "expiration";

    private final CasRedisTemplate<String, String> redisTemplate;

    public RedisThrottledSubmissionsStore(final CasConfigurationProperties casProperties,
                                          final CasRedisTemplate<String, String> redisTemplate) {
        super(casProperties);
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void removeIf(final Predicate<ThrottledSubmission> condition) {
        entries().filter(condition).map(ThrottledSubmission::getKey).forEach(this::remove);
    }

    @Override
    public void remove(final String key) {
        redisTemplate.delete(KEY_PREFIX + key);
    }

    @Override
    public void put(final ThrottledSubmission submission) {
        val fields = new LinkedHashMap<String, String>();
        fields.put(FIELD_KEY, submission.getKey());
        fields.put(FIELD_VALUE, String.valueOf(submission.getValue().toInstant().toEpochMilli()));
        fields.put(FIELD_SUBMISSION_ID, StringUtils.defaultString(submission.getId()));
        fields.put(FIELD_USERNAME, StringUtils.defaultString(submission.getUsername()));
        fields.put(FIELD_CLIENT_IP_ADDRESS, StringUtils.defaultString(submission.getClientIpAddress()));
        fields.put(FIELD_EXPIRATION, Optional.ofNullable(submission.getExpiration())
            .map(value -> String.valueOf(value.toInstant().toEpochMilli()))
            .orElse(StringUtils.EMPTY));
        val redisKey = KEY_PREFIX + submission.getKey();
        redisTemplate.opsForHash().putAll(redisKey, fields);
        redisTemplate.expireAt(redisKey, getExpirationInstant(submission));
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
    }

    /**
     * Records expire in Redis on their own once they can no longer throttle anyone, so nothing is released here,
     * and a record another node rewrites is never removed on the strength of its old values.
     *
     * @param thresholdRate the threshold rate
     */
    @Override
    public void release(final double thresholdRate) {
        LOGGER.trace("Throttled submissions in Redis expire on their own");
    }

    @Override
    public boolean contains(final String key) {
        return get(key) != null;
    }

    @Override
    public @Nullable ThrottledSubmission get(final String key) {
        return toThrottledSubmission(redisTemplate.<String, String>opsForHash().entries(KEY_PREFIX + key));
    }

    @Override
    public Stream<ThrottledSubmission> entries() {
        try (val keys = redisTemplate.scan(KEY_PREFIX + '*')) {
            return keys.toList()
                .stream()
                .map(redisKey -> toThrottledSubmission(redisTemplate.<String, String>opsForHash().entries(redisKey)))
                .filter(Objects::nonNull);
        }
    }

    @Override
    public void clear() {
        try (val keys = redisTemplate.scan(KEY_PREFIX + '*')) {
            keys.forEach(redisTemplate::delete);
        }
    }


    private static @Nullable ThrottledSubmission toThrottledSubmission(final Map<String, String> fields) {
        if (fields.isEmpty() || StringUtils.isBlank(fields.get(FIELD_VALUE))) {
            return null;
        }
        return ThrottledSubmission.builder()
            .id(StringUtils.defaultIfEmpty(fields.get(FIELD_SUBMISSION_ID), null))
            .key(fields.get(FIELD_KEY))
            .username(StringUtils.defaultIfEmpty(fields.get(FIELD_USERNAME), null))
            .clientIpAddress(StringUtils.defaultIfEmpty(fields.get(FIELD_CLIENT_IP_ADDRESS), null))
            .value(toDateTime(fields.get(FIELD_VALUE)))
            .expiration(StringUtils.isNotBlank(fields.get(FIELD_EXPIRATION)) ? toDateTime(fields.get(FIELD_EXPIRATION)) : null)
            .build();
    }

    private static ZonedDateTime toDateTime(final String epochMillis) {
        return Instant.ofEpochMilli(Long.parseLong(epochMillis)).atZone(ZoneOffset.UTC);
    }
}
