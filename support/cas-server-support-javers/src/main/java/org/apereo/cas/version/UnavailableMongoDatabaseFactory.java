package org.apereo.cas.version;

import com.mongodb.ClientSessionOptions;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoDatabase;
import lombok.Getter;
import org.bson.codecs.configuration.CodecRegistry;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoExceptionTranslator;

/**
 * A {@link MongoDatabaseFactory} that connects to nothing, for deployments that keep the service change history in a
 * SQL database. The Javers MongoDb auto-configuration and the MongoDb support of Spring Boot both need a factory to
 * start, and they build converters and templates from it without touching a database; this one answers what they ask
 * for while starting, an exception translator and the default codecs, and refuses every use of a database or session.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Getter
public class UnavailableMongoDatabaseFactory implements MongoDatabaseFactory {
    private final PersistenceExceptionTranslator exceptionTranslator = new MongoExceptionTranslator();

    @Override
    public MongoDatabase getMongoDatabase() {
        throw unavailable();
    }

    @Override
    public MongoDatabase getMongoDatabase(final String dbName) {
        throw unavailable();
    }

    @Override
    public CodecRegistry getCodecRegistry() {
        return MongoClientSettings.getDefaultCodecRegistry();
    }

    @Override
    public ClientSession getSession(final ClientSessionOptions options) {
        throw unavailable();
    }

    @Override
    public MongoDatabaseFactory withSession(final ClientSession session) {
        throw unavailable();
    }

    private static DataAccessResourceFailureException unavailable() {
        return new DataAccessResourceFailureException("No MongoDb database is available: the service change history is kept in a SQL database");
    }
}
