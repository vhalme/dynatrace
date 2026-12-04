package mdm.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigTest {

    @Test
    void supabasePoolerUrl_becomesJdbcUrlWithUserAndPasswordAsProperties() {
        var config = Config.fromEnvironment(Map.of("DATABASE_URL",
                "postgresql://mdm_collector.abcdef:s3cr%40t+x@aws-0-eu-west-1.pooler.supabase.com:5432/postgres"));

        assertEquals("jdbc:postgresql://aws-0-eu-west-1.pooler.supabase.com:5432/postgres", config.jdbcUrl());
        assertEquals("mdm_collector.abcdef", config.connectionProperties().getProperty("user"));
        assertEquals("s3cr@t+x", config.connectionProperties().getProperty("password"));
        assertEquals("require", config.connectionProperties().getProperty("sslmode"));
        assertEquals("30", config.connectionProperties().getProperty("socketTimeout"));
    }

    @Test
    void defaults_pollEvery15Seconds_andIgnoreTheDataApiRoles() {
        var config = Config.fromEnvironment(Map.of("DATABASE_URL", "postgresql://u:p@localhost/postgres"));

        assertEquals(Duration.ofSeconds(15), config.pollInterval());
        assertEquals(List.of("authenticator", "anon", "authenticated"), config.ignoredRoles());
        assertEquals("disable", config.connectionProperties().getProperty("sslmode"));
    }

    @Test
    void settingsFromEnvironment() {
        var config = Config.fromEnvironment(Map.of(
                "DATABASE_URL", "postgresql://u:p@localhost:6000/shop",
                "POLL_INTERVAL_SECONDS", "5",
                "IGNORED_ROLES", " anon , pgbouncer "));

        assertEquals("jdbc:postgresql://localhost:6000/shop", config.jdbcUrl());
        assertEquals(Duration.ofSeconds(5), config.pollInterval());
        assertEquals(List.of("anon", "pgbouncer"), config.ignoredRoles());
    }

    @Test
    void passwordNeverAppearsInToString() {
        var config = Config.fromEnvironment(Map.of("DATABASE_URL", "postgresql://u:topsecret@localhost/postgres"));

        assertFalse(config.toString().contains("topsecret"));
    }

    @Test
    void missingDatabaseUrl_failsAtStart() {
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnvironment(Map.of()));
    }
}
