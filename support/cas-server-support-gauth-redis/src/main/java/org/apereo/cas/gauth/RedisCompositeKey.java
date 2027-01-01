package org.apereo.cas.gauth;

import module java.base;
import org.apereo.cas.authentication.OneTimeTokenAccount;
import lombok.Builder;
import lombok.With;
import lombok.val;

/**
 * This is {@link RedisCompositeKey}.
 *
 * @author Misagh Moayyed
 * @param query the pattern to look for; everything when left out
 * @param prefix the key prefix
 * @since 7.0.0
 */
@Builder
@With
public record RedisCompositeKey(String query, String prefix) {
    private static final String CAS_PREFIX_TOKEN_ACCOUNT = "CAS_TOKEN_ACCOUNT";

    private static final String CAS_PREFIX_TOKEN_PRINCIPAL = "CAS_TOKEN_PRINCIPAL";

    public RedisCompositeKey {
        query = Objects.requireNonNullElse(query, "*");
    }

    /**
     * To key pattern string.
     *
     * @return the string
     */
    public String toKeyPattern() {
        return "%s:%s".formatted(prefix, query);
    }

    /**
     * For credentials redis composite key.
     *
     * @return the redis composite key
     */
    public static RedisCompositeKey forAccounts() {
        return RedisCompositeKey.builder().prefix(CAS_PREFIX_TOKEN_ACCOUNT).build();
    }

    /**
     * For principals redis composite key.
     *
     * @return the redis composite key
     */
    public static RedisCompositeKey forPrincipals() {
        return RedisCompositeKey.builder().prefix(CAS_PREFIX_TOKEN_PRINCIPAL).build();
    }

    /**
     * With principal redis composite key.
     *
     * @param account the account
     * @return the redis composite key
     */
    public RedisCompositeKey withPrincipal(final OneTimeTokenAccount account) {
        return withPrincipal(account.getUsername());
    }

    /**
     * With principal redis composite key.
     *
     * @param account the account
     * @return the redis composite key
     */
    public RedisCompositeKey withPrincipal(final String account) {
        val username = account.trim().toLowerCase(Locale.ENGLISH);
        return RedisCompositeKey.forPrincipals().withQuery(username);
    }

    /**
     * With account redis composite key.
     *
     * @param account the account
     * @return the redis composite key
     */
    public RedisCompositeKey withAccount(final OneTimeTokenAccount account) {
        return withAccount(account.getId());
    }

    /**
     * With account redis composite key.
     *
     * @param account the account
     * @return the redis composite key
     */
    public RedisCompositeKey withAccount(final long account) {
        return RedisCompositeKey.forAccounts().withQuery(String.valueOf(account));
    }


}
