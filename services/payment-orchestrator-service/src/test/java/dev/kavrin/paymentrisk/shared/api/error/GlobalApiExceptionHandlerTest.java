package dev.kavrin.paymentrisk.shared.api.error;

import dev.kavrin.paymentrisk.shared.observability.metrics.ApiLatencyMetricsWebFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.web.reactive.ReactiveWebSecurityAutoConfiguration;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

@WebFluxTest(
        controllers = TestErrorController.class,
        excludeAutoConfiguration = ReactiveWebSecurityAutoConfiguration.class,
        excludeFilters = {
                @ComponentScan.Filter(
                        type = FilterType.REGEX,
                        pattern = "dev\\.kavrin\\.paymentrisk\\.security\\..*"
                ),
                @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                        classes = ApiLatencyMetricsWebFilter.class)
        }
)
@Import(GlobalApiExceptionHandler.class)
class GlobalApiExceptionHandlerTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void validationFailureReturnsStructuredErrorResponse() {
        webTestClient.post()
                .uri("/test/validate")
                .header("X-Correlation-Id", "corr-validation")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.code").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.message").isEqualTo("Request validation failed.")
                .jsonPath("$.path").isEqualTo("/test/validate")
                .jsonPath("$.correlationId").isEqualTo("corr-validation")
                .jsonPath("$.fieldErrors[0].field").isEqualTo("name")
                .jsonPath("$.fieldErrors[0].message").exists();
    }

    @Test
    void malformedRequestReturnsStructuredErrorResponse() {
        webTestClient.post()
                .uri("/test/validate")
                .header("X-Correlation-Id", "corr-malformed")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.code").isEqualTo("MALFORMED_REQUEST")
                .jsonPath("$.path").isEqualTo("/test/validate")
                .jsonPath("$.correlationId").isEqualTo("corr-malformed");
    }

    @Test
    void notFoundExceptionReturnsStructuredErrorResponse() {
        webTestClient.get()
                .uri("/test/not-found")
                .header("X-Correlation-Id", "corr-not-found")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.code").isEqualTo("RESOURCE_NOT_FOUND")
                .jsonPath("$.message").isEqualTo("Resource was not found.")
                .jsonPath("$.path").isEqualTo("/test/not-found")
                .jsonPath("$.correlationId").isEqualTo("corr-not-found")
                .jsonPath("$.fieldErrors").isArray();
    }

    @Test
    void conflictExceptionReturnsStructuredErrorResponse() {
        webTestClient.get()
                .uri("/test/conflict")
                .header("X-Correlation-Id", "corr-conflict")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.code").isEqualTo("PAYMENT_STATE_CONFLICT")
                .jsonPath("$.message").isEqualTo("Payment state does not allow this operation.")
                .jsonPath("$.path").isEqualTo("/test/conflict")
                .jsonPath("$.correlationId").isEqualTo("corr-conflict");
    }

    @Test
    void paymentStateTransitionExceptionReturnsStructuredConflictResponse() {
        webTestClient.get()
                .uri("/test/payment-state-transition")
                .header("X-Correlation-Id", "corr-payment-state")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.code").isEqualTo("PAYMENT_STATE_CONFLICT")
                .jsonPath("$.message").isEqualTo("Payment with status DECLINED cannot be reversed")
                .jsonPath("$.path").isEqualTo("/test/payment-state-transition")
                .jsonPath("$.correlationId").isEqualTo("corr-payment-state");
    }

    @Test
    void downstreamTimeoutExceptionReturnsStructuredErrorResponse() {
        webTestClient.get()
                .uri("/test/timeout")
                .header("X-Correlation-Id", "corr-timeout")
                .exchange()
                .expectStatus().isEqualTo(504)
                .expectBody()
                .jsonPath("$.status").isEqualTo(504)
                .jsonPath("$.code").isEqualTo("RISK_SERVICE_TIMEOUT")
                .jsonPath("$.message").isEqualTo("Risk service timed out.")
                .jsonPath("$.path").isEqualTo("/test/timeout")
                .jsonPath("$.correlationId").isEqualTo("corr-timeout");
    }

    @Test
    void invalidArgumentExceptionReturnsStructuredBadRequestResponse() {
        webTestClient.get()
                .uri("/test/invalid-request")
                .header("X-Correlation-Id", "corr-invalid")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.code").isEqualTo("INVALID_REQUEST")
                .jsonPath("$.message").isEqualTo("idempotencyKey contains unsupported characters.")
                .jsonPath("$.path").isEqualTo("/test/invalid-request")
                .jsonPath("$.correlationId").isEqualTo("corr-invalid");
    }

    @Test
    void rateLimitExceededExceptionReturnsStructuredTooManyRequestsResponse() {
        webTestClient.get()
                .uri("/test/rate-limit")
                .header("X-Correlation-Id", "corr-rate-limit")
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().valueEquals("Retry-After", "30")
                .expectBody()
                .jsonPath("$.status").isEqualTo(429)
                .jsonPath("$.code").isEqualTo("RATE_LIMIT_EXCEEDED")
                .jsonPath("$.message").isEqualTo("Request rate limit exceeded")
                .jsonPath("$.path").isEqualTo("/test/rate-limit")
                .jsonPath("$.correlationId").isEqualTo("corr-rate-limit");
    }

    @Test
    void sensitiveValuesAreMaskedInErrorMessages() {
        webTestClient.get()
                .uri("/test/sensitive-message")
                .header("X-Correlation-Id", "corr-sensitive")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.message").isEqualTo(
                        "paymentMethodToken=**** deviceFingerprint=**** Authorization: ****"
                )
                .jsonPath("$.message").value(message -> assertThat(message.toString())
                        .doesNotContain("tok_1234567890")
                        .doesNotContain("dfp_secret_abcdef")
                        .doesNotContain("ey.fake.jwt"));
    }

    @Test
    void unexpectedExceptionReturnsStructuredErrorResponse() {
        webTestClient.get()
                .uri("/test/unexpected")
                .header("X-Correlation-Id", "corr-internal")
                .exchange()
                .expectStatus().is5xxServerError()
                .expectBody()
                .jsonPath("$.status").isEqualTo(500)
                .jsonPath("$.code").isEqualTo("INTERNAL_ERROR")
                .jsonPath("$.message").isEqualTo("An unexpected error occurred.")
                .jsonPath("$.path").isEqualTo("/test/unexpected")
                .jsonPath("$.correlationId").isEqualTo("corr-internal");
    }

    @Test
    void unknownRouteReturnsStructuredErrorResponse() {
        webTestClient.get()
                .uri("/test/missing")
                .header("X-Correlation-Id", "corr-missing")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.code").isEqualTo("RESOURCE_NOT_FOUND")
                .jsonPath("$.path").isEqualTo("/test/missing")
                .jsonPath("$.correlationId").isEqualTo("corr-missing");
    }
}
