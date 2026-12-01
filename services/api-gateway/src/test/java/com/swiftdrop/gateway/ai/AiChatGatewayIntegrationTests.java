package com.swiftdrop.gateway.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * The AI chat endpoint through the full gateway security chain. Tokens named {@code user-*}
 * decode to a JWT whose subject is the token itself, so each test uses its own users and the
 * shared in-memory limiter does not leak state between tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class AiChatGatewayIntegrationTests {

    private static final String CHAT = "/api/v1/ai/chat";
    private static final AtomicInteger RESPONSE_STATUS = new AtomicInteger(200);
    private static final AtomicReference<String> RESPONSE_BODY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_API_KEY = new AtomicReference<>();
    private static final AtomicInteger GEMINI_CALLS = new AtomicInteger();
    private static final HttpServer GEMINI_STUB = startStub();

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private ReactiveJwtDecoder jwtDecoder;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("swiftdrop.ai.gemini.api-key", () -> "gateway-ai-test-key");
        registry.add("swiftdrop.ai.gemini.base-url", () -> "http://127.0.0.1:" + GEMINI_STUB.getAddress().getPort());
        registry.add("swiftdrop.ai.chat.max-message-length", () -> "50");
        registry.add("swiftdrop.ai.chat.requests-per-window", () -> "2");
        registry.add("swiftdrop.ai.chat.window", () -> "10m");
        registry.add("IDENTITY_JWKS_URI", () -> "http://127.0.0.1/unused-jwks");
    }

    @BeforeEach
    void reset() {
        RESPONSE_STATUS.set(200);
        RESPONSE_BODY.set("""
                {"candidates":[{"content":{"parts":[{"text":"Use My Bookings to follow your parcel."}]}}]}
                """);
        LAST_API_KEY.set(null);
        GEMINI_CALLS.set(0);
        when(jwtDecoder.decode(anyString())).thenAnswer(invocation -> {
            String token = invocation.getArgument(0);
            if (!token.startsWith("user-")) {
                return Mono.error(new BadJwtException("Malformed token"));
            }
            Instant now = Instant.now();
            return Mono.just(Jwt.withTokenValue(token).header("alg", "RS256").subject(token)
                    .issuedAt(now).expiresAt(now.plusSeconds(600))
                    .claim("roles", List.of("CUSTOMER")).build());
        });
    }

    @AfterAll
    static void stopStub() {
        GEMINI_STUB.stop(0);
    }

    @Test
    void chatWithoutATokenIsRejectedBeforeReachingGemini() {
        webTestClient.post().uri(CHAT)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("message", "How do I track a parcel?"))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueMatches(HttpHeaders.WWW_AUTHENTICATE, "Bearer.*");

        assertThat(GEMINI_CALLS.get()).isZero();
    }

    @Test
    void chatWithAnInvalidTokenIsRejected() {
        chat("garbage", "Hello").expectStatus().isUnauthorized();

        assertThat(GEMINI_CALLS.get()).isZero();
    }

    @Test
    void signedInUserGetsGeminiAnswer() {
        chat("user-answer", "How do I track a parcel?")
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.answer").isEqualTo("Use My Bookings to follow your parcel.")
                .jsonPath("$.code").doesNotExist();

        assertThat(LAST_API_KEY.get()).isEqualTo("gateway-ai-test-key");
    }

    @Test
    void getChatRequiresAuthentication() {
        webTestClient.get().uri(CHAT).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void missingMessageReturnsBadRequest() {
        webTestClient.post().uri(CHAT)
                .header(HttpHeaders.AUTHORIZATION, "Bearer user-missing")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.answer").isEqualTo("Please enter a message.")
                .jsonPath("$.code").isEqualTo("MESSAGE_REQUIRED");
    }

    @Test
    void messageInTheQueryStringIsNotAccepted() {
        webTestClient.post().uri(CHAT + "?message=Hello")
                .header(HttpHeaders.AUTHORIZATION, "Bearer user-query")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.code").isEqualTo("MESSAGE_REQUIRED");

        assertThat(GEMINI_CALLS.get()).isZero();
    }

    @Test
    void overlongMessageReturnsBadRequestWithoutCallingGemini() {
        chat("user-long", "x".repeat(51))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("MESSAGE_TOO_LONG")
                .jsonPath("$.answer").value(answer -> assertThat(answer.toString()).contains("50 characters"));

        assertThat(GEMINI_CALLS.get()).isZero();
    }

    @Test
    void rateLimitReturns429AndCannotBeBypassedWithIdentityHeaders() {
        chat("user-limited", "One").expectStatus().isOk();
        chat("user-limited", "Two").expectStatus().isOk();

        chat("user-limited", "Three")
                .expectStatus().isEqualTo(429)
                .expectHeader().exists(HttpHeaders.RETRY_AFTER)
                .expectBody()
                .jsonPath("$.code").isEqualTo("RATE_LIMITED")
                .jsonPath("$.answer").value(answer -> assertThat(answer.toString()).contains("too many messages"));

        // Values a client can forge must not change which allowance the request is counted against.
        webTestClient.post().uri(CHAT)
                .header(HttpHeaders.AUTHORIZATION, "Bearer user-limited")
                .header("X-User-Id", "someone-else")
                .header("X-Forwarded-For", "203.0.113.9")
                .header("X-Real-IP", "203.0.113.10")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("message", "Four", "userId", "someone-else"))
                .exchange()
                .expectStatus().isEqualTo(429);
        assertThat(GEMINI_CALLS.get()).isEqualTo(2);

        // A different signed-in user keeps their own allowance.
        chat("user-unaffected", "Hello").expectStatus().isOk();
    }

    @Test
    void usesFallbackAnswerWhenGeminiIsOverloaded() {
        RESPONSE_STATUS.set(503);
        RESPONSE_BODY.set("{}");

        chat("user-fallback", "Book a parcel")
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.answer").value(answer -> assertThat(answer.toString()).contains("Book Parcel"));
    }

    private WebTestClient.ResponseSpec chat(String token, String message) {
        return webTestClient.post().uri(CHAT)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("message", message))
                .exchange();
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                GEMINI_CALLS.incrementAndGet();
                LAST_API_KEY.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
                exchange.getRequestBody().readAllBytes();
                byte[] body = RESPONSE_BODY.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(RESPONSE_STATUS.get(), body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot start Gemini stub server", e);
        }
    }
}
