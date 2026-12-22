package nyc.tracknyc.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/**
 * Stops a {@code prod} start before any bean is created if a connection setting or secret is
 * missing.
 *
 * <p>{@code application-prod.yml} declares these settings with no defaults, but that alone is not
 * enough: Spring Boot's binder leaves an unresolved {@code ${DATABASE_PASSWORD}} in place as a
 * literal string, so the app would try to log in with the password "${DATABASE_PASSWORD}" and
 * fail later with a misleading auth error. This check fails immediately and names every missing
 * setting at once.
 */
public class RequiredProdSettings implements EnvironmentPostProcessor {

    /** Settings that must resolve to a non-blank value under the prod profile. */
    static final List<String> REQUIRED = List.of(
            "spring.datasource.url",
            "spring.datasource.username",
            "spring.datasource.password",
            "spring.data.redis.url",
            "tracknyc.mode",
            "tracknyc.rate-limit.forwarded-for-hops");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        List<String> missing = missing(environment);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("prod profile: required settings are missing or blank: " + missing
                    + ". Supply them from the secret store / deployment environment; prod has no defaults.");
        }
    }

    static List<String> missing(ConfigurableEnvironment environment) {
        List<String> missing = new ArrayList<>();
        for (String key : REQUIRED) {
            String value;
            try {
                value = environment.getProperty(key);
            } catch (IllegalArgumentException unresolvable) { // ${VAR} with VAR unset
                value = null;
            }
            if (value == null || value.isBlank() || value.contains("${")) {
                missing.add(key);
            }
        }
        return missing;
    }
}
