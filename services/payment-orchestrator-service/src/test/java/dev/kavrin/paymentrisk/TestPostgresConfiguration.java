package dev.kavrin.paymentrisk;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

// Full application integration tests need both PostgreSQL and the Redis-backed rate limiter.
@TestConfiguration(proxyBeanMethods = false)
@Import(TestRedisConfiguration.class)
public class TestPostgresConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgresContainer() {
        return new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.4-alpine"));
    }
}
