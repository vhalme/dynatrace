package mdm.collector;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Settings from environment variables (see .env.example). */
public record Config(String jdbcUrl, Properties connectionProperties, Duration pollInterval, List<String> ignoredRoles) {

    static final String DEFAULT_IGNORED_ROLES = "authenticator,anon,authenticated";

    public static Config fromEnvironment(Map<String, String> env) {
        String databaseUrl = env.get("DATABASE_URL");
        if (databaseUrl == null || databaseUrl.isBlank()) {
            throw new IllegalArgumentException("DATABASE_URL is not set (see .env.example)");
        }
        Duration pollInterval = Duration.ofSeconds(Long.parseLong(env.getOrDefault("POLL_INTERVAL_SECONDS", "15")));
        List<String> ignoredRoles = Arrays.stream(env.getOrDefault("IGNORED_ROLES", DEFAULT_IGNORED_ROLES).split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .toList();
        return fromDatabaseUrl(databaseUrl, pollInterval, ignoredRoles);
    }

    /**
     * Converts the {@code postgresql://user:password@host:port/db} form that load.js and Supabase use
     * into a JDBC URL. User and password go into properties: pgjdbc does not read them from the URL.
     */
    static Config fromDatabaseUrl(String databaseUrl, Duration pollInterval, List<String> ignoredRoles) {
        URI uri = URI.create(databaseUrl);
        String[] userInfo = uri.getRawUserInfo() == null ? new String[0] : uri.getRawUserInfo().split(":", 2);

        Properties properties = new Properties();
        if (userInfo.length > 0) {
            properties.setProperty("user", decode(userInfo[0]));
        }
        if (userInfo.length > 1) {
            properties.setProperty("password", decode(userInfo[1]));
        }
        properties.setProperty("ApplicationName", "mdm-collector");
        boolean local = uri.getHost().equals("localhost") || uri.getHost().equals("127.0.0.1");
        properties.setProperty("sslmode", local ? "disable" : "require");
        // pgjdbc waits forever by default. The role's statement_timeout is enforced by the server,
        // so it cannot help when the network or the pooler is gone; this makes the read fail instead.
        properties.setProperty("socketTimeout", "30");

        int port = uri.getPort() == -1 ? 5432 : uri.getPort();
        String jdbcUrl = "jdbc:postgresql://" + uri.getHost() + ":" + port + uri.getRawPath();
        return new Config(jdbcUrl, properties, pollInterval, ignoredRoles);
    }

    private static String decode(String value) {
        // URLDecoder is for form data, where '+' means a space; in a URL it is a literal '+'.
        return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    /** No password in logs. */
    @Override
    public String toString() {
        return "Config[" + jdbcUrl + " as " + connectionProperties.getProperty("user")
                + ", poll every " + pollInterval.toSeconds() + " s, ignored roles " + ignoredRoles + "]";
    }
}
