package nyc.tracknyc.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

class RequiredProdSettingsTest {

    private static final Map<String, Object> ALL_SET = Map.of(
            "DATABASE_URL", "jdbc:postgresql://db:5432/tracknyc",
            "DATABASE_USER", "tracknyc",
            "DATABASE_PASSWORD", "from-secrets-manager",
            "REDIS_URL", "rediss://cache:6379",
            "TRACKNYC_MODE", "live",
            "TRACKNYC_FORWARDED_FOR_HOPS", "2");

    /** The real application-prod.yml, plus the given variables standing in for the OS environment. */
    private static StandardEnvironment prodEnvironment(Map<String, Object> vars) throws Exception {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addLast(new MapPropertySource("vars", new HashMap<>(vars)));
        List<PropertySource<?>> prodYml = new YamlPropertySourceLoader()
                .load("application-prod.yml", new ClassPathResource("application-prod.yml"));
        prodYml.forEach(env.getPropertySources()::addFirst);
        env.setActiveProfiles("prod");
        return env;
    }

    private static void run(StandardEnvironment env) {
        new RequiredProdSettings().postProcessEnvironment(env, new SpringApplication());
    }

    @Test
    void passesWhenEverythingIsSupplied() throws Exception {
        assertThatCode(() -> run(prodEnvironment(ALL_SET))).doesNotThrowAnyException();
    }

    @Test
    void failsNamingTheMissingPassword() throws Exception {
        Map<String, Object> vars = new HashMap<>(ALL_SET);
        vars.remove("DATABASE_PASSWORD");
        assertThatThrownBy(() -> run(prodEnvironment(vars)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.datasource.password");
    }

    @Test
    void blankValueCountsAsMissing() throws Exception {
        Map<String, Object> vars = new HashMap<>(ALL_SET);
        vars.put("REDIS_URL", "  ");
        assertThat(RequiredProdSettings.missing(prodEnvironment(vars))).containsExactly("spring.data.redis.url");
    }

    @Test
    void reportsEverySettingWhenNothingIsSupplied() throws Exception {
        assertThat(RequiredProdSettings.missing(prodEnvironment(Map.of())))
                .containsExactlyElementsOf(RequiredProdSettings.REQUIRED);
    }

    @Test
    void ignoredOutsideProd() {
        StandardEnvironment env = new StandardEnvironment();
        env.setActiveProfiles("nodb");
        assertThatCode(() -> run(env)).doesNotThrowAnyException();
    }
}
