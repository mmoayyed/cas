package org.apereo.cas.configuration.model.support.gcp;

import module java.base;
import org.apereo.cas.configuration.support.RequiredProperty;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link GoogleCloudStorageServiceRegistryProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiresModule(name = "cas-server-support-gcp-storage-service-registry")
@Getter
@Setter
@Accessors(chain = true)
public class GoogleCloudStorageServiceRegistryProperties implements Serializable {

    @Serial
    private static final long serialVersionUID = -4471553802630166187L;

    /**
     * Prefix of the buckets that hold registered service definitions.
     * Each type of registered service is stored in its own bucket, named after this prefix
     * followed by the type of the service, such as {@code cas-cas-client} or {@code cas-saml2-service-provider}
     * with the default prefix.
     * Bucket names are unique across all of Google Cloud Storage, so the prefix should be unique
     * to the deployment; buckets in the project whose name starts with this prefix are read as service registry buckets.
     * The prefix must use only characters that are allowed in bucket names: lowercase letters, numbers, dashes,
     * underscores and dots.
     */
    @RequiredProperty
    private String bucketPrefix = "cas-";
}
