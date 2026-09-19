import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

public final class InfraiErrorsClient implements FailureTracker {
    private final InfraiConfig config;
    private final HttpClient http;

    public InfraiErrorsClient(InfraiConfig config) {
        this(config, HttpClient.newBuilder().connectTimeout(config.requestTimeout()).build());
    }

    InfraiErrorsClient(InfraiConfig config, HttpClient http) {
        this.config = config;
        this.http = http;
    }

    @Override
    public void capture(AgentFailure failure) {
        // Canonical capability: infrai.errors.capture
        Map<String, Object> exceptionPayload = Map.of(
            "message", failure.summary(),
            "level", "error",
            "fingerprint", List.of("commerce-agent", failure.stage()),
            "exception", failure.exception(),
            "context", Map.of(
                "order_id", failure.orderId(),
                "stage", failure.stage(),
                "attempt", failure.attempt()
            )
        );
        postCapture(exceptionPayload, failure.captureId());
    }

    @SuppressWarnings("unchecked")
    private void postCapture(Map<String, Object> body, String idempotencyKey) {
        for (int attempt = 1; attempt <= config.maxAttempts(); attempt++) {
            HttpRequest request = HttpRequest.newBuilder(config.baseUri().resolve("/v1/errors/capture"))
                .timeout(config.requestTimeout())
                .header("Authorization", "Bearer " + config.apiKey())
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", idempotencyKey)
                .method("POST", HttpRequest.BodyPublishers.ofString(Json.write(body)))
                .build();
            HttpResponse<String> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                throw new InfraiException("TRANSPORT", e.getMessage(), 0, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InfraiException("INTERRUPTED", e.getMessage(), 0, e);
            }

            Object decoded;
            try {
                decoded = Json.parse(response.body());
            } catch (IllegalArgumentException e) {
                throw new InfraiException("INVALID_ENVELOPE", e.getMessage(), response.statusCode(), e);
            }
            if (!(decoded instanceof Map<?, ?> raw)) {
                throw new InfraiException("INVALID_ENVELOPE", "Expected an object", response.statusCode());
            }
            Map<String, Object> envelope = (Map<String, Object>) raw;

            if (response.statusCode() == 429 && attempt < config.maxAttempts()) {
                sleep(retryDelay(response, attempt));
                continue;
            }
            if (!Boolean.TRUE.equals(envelope.get("ok"))) {
                Map<String, Object> error = envelope.get("error") instanceof Map<?, ?> value
                    ? (Map<String, Object>) value : Map.of();
                throw new InfraiException(
                    String.valueOf(error.getOrDefault("code", "REQUEST_REJECTED")),
                    String.valueOf(error),
                    response.statusCode()
                );
            }
            if (response.statusCode() >= 500) {
                throw new InfraiException("SERVER_RESPONSE", "Unexpected server response", response.statusCode());
            }
            return;
        }
        throw new InfraiException("RATE_LIMITED", "Retry budget exhausted", 429);
    }

    private static Duration retryDelay(HttpResponse<?> response, int attempt) {
        String value = response.headers().firstValue("Retry-After").orElse("").trim();
        if (!value.isEmpty()) {
            try {
                return Duration.ofSeconds(Math.max(0, Long.parseLong(value)));
            } catch (NumberFormatException ignored) {
                try {
                    Duration delay = Duration.between(ZonedDateTime.now(),
                        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME));
                    return delay.isNegative() ? Duration.ZERO : delay;
                } catch (DateTimeParseException alsoIgnored) {
                    // Fall through to bounded exponential delay.
                }
            }
        }
        return Duration.ofMillis(Math.min(4_000L, 250L << (attempt - 1)));
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InfraiException("INTERRUPTED", e.getMessage(), 0, e);
        }
    }
}

interface FailureTracker {
    void capture(AgentFailure failure);
}

final class InfraiException extends RuntimeException {
    private final String code;
    private final int statusCode;

    InfraiException(String code, String message, int statusCode) {
        super(message);
        this.code = code;
        this.statusCode = statusCode;
    }

    InfraiException(String code, String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.statusCode = statusCode;
    }

    String code() { return code; }
    int statusCode() { return statusCode; }
}
