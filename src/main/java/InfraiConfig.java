import java.net.URI;
import java.time.Duration;

public record InfraiConfig(URI baseUri, String apiKey, Duration requestTimeout, int maxAttempts) {
    public InfraiConfig {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("INFRAI_API_KEY is required");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
    }

    public static InfraiConfig fromEnvironment() {
        return new InfraiConfig(
            URI.create("https://api.infrai.cc"),
            System.getenv("INFRAI_API_KEY"),
            Duration.ofSeconds(15),
            4
        );
    }
}
