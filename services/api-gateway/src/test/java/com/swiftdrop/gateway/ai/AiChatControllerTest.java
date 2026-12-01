package com.swiftdrop.gateway.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class AiChatControllerTest {

    private static HttpServer geminiStub;
    private static String baseUrl;
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();
    private static final List<RecordedRequest> REQUESTS = new ArrayList<>();
    private static final AtomicReference<Function<String, StubResponse>> HANDLER = new AtomicReference<>();

    @BeforeAll
    static void startStub() throws IOException {
        geminiStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        geminiStub.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String apiKey = exchange.getRequestHeaders().getFirst("x-goog-api-key");
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            REQUESTS.add(new RecordedRequest(exchange.getRequestMethod(), path, apiKey, contentType, body));

            StubResponse response = HANDLER.get().apply(path);
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        geminiStub.start();
        baseUrl = "http://127.0.0.1:" + geminiStub.getAddress().getPort();
    }

    @AfterAll
    static void stopStub() {
        if (geminiStub != null) {
            geminiStub.stop(0);
        }
    }

    @BeforeEach
    void resetStub() {
        REQUESTS.clear();
        HANDLER.set(path -> new StubResponse(404, "{}"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void rejectsNullOrBlankMessage(String message) {
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, message);

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).isEqualTo("Please enter a message.");
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void returnsServiceUnavailableWhenApiKeyIsBlank() {
        AiChatController controller = controller("   ", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hello");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer())
                .isEqualTo("The AI assistant is not configured. Please contact support.");
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void sendsExpectedPayloadAndJoinsMultipleNonBlankTextParts() {
        HANDLER.set(path -> new StubResponse(200, """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          {"text": "   "},
                          {"text": 123},
                          {"text": "  First line.  "}
                        ]
                      }
                    },
                    {
                      "content": {
                        "parts": [
                          {"text": "Second line."}
                        ]
                      }
                    }
                  ]
                }
                """));

        AiChatController controller = controller("  test-key  ", "  gemini-custom  ", baseUrl + "///");

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Help me");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).isEqualTo("First line.\nSecond line.");

        assertThat(REQUESTS).hasSize(1);
        RecordedRequest request = REQUESTS.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/models/gemini-custom:generateContent");
        assertThat(request.apiKey()).isEqualTo("test-key");
        assertThat(request.contentType()).isEqualTo("application/json");

        JsonNode payload = OBJECT_MAPPER.readTree(request.body());
        assertThat(payload.path("systemInstruction").path("parts").get(0).path("text").asText())
                .contains("SwiftDrop delivery platform assistant");
        assertThat(payload.path("contents").get(0).path("role").asText()).isEqualTo("user");
        assertThat(payload.path("contents").get(0).path("parts").get(0).path("text").asText()).isEqualTo("Help me");
        assertThat(payload.path("generationConfig").path("temperature").asDouble()).isEqualTo(0.2);
    }

    @Test
    void triesFallbackCandidateModelsOn404And500And503() {
        AtomicInteger attempt = new AtomicInteger();
        HANDLER.set(path -> switch (attempt.getAndIncrement()) {
            case 0 -> new StubResponse(404, "{}");
            case 1 -> new StubResponse(500, "{}");
            case 2 -> new StubResponse(503, "{}");
            default -> new StubResponse(200, """
                    {"candidates":[{"content":{"parts":[{"text":"Recovered from fallback model."}]}}]}
                    """);
        });

        AiChatController controller = controller("test-key", "gemini-custom", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hello");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).isEqualTo("Recovered from fallback model.");
        assertThat(REQUESTS).extracting(RecordedRequest::path).containsExactly(
                "/models/gemini-custom:generateContent",
                "/models/gemini-2.5-flash:generateContent",
                "/models/gemini-2.0-flash:generateContent",
                "/models/gemini-flash-latest:generateContent");
    }

    @Test
    void triesNextCandidateWhenResponseContainsNoUsableText() {
        AtomicInteger attempt = new AtomicInteger();
        HANDLER.set(path -> {
            if (attempt.getAndIncrement() == 0) {
                return new StubResponse(200, """
                        {"candidates":[{"content":{"parts":[{"text":"   "}]}}]}
                        """);
            }
            return new StubResponse(200, """
                    {"candidates":[{"content":{"parts":[{"text":"Second model answer"}]}}]}
                    """);
        });

        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hello");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).isEqualTo("Second model answer");
        assertThat(REQUESTS).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 500, 503})
    void returnsFallbackAnswerWhenAllCandidateModelsFailWithRetryableStatus(int status) {
        HANDLER.set(path -> new StubResponse(status, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Track my parcel");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).contains("Open My Bookings");
        assertThat(REQUESTS).hasSize(3);
    }

    @Test
    void returnsFallbackAnswerImmediatelyOn429() {
        HANDLER.set(path -> new StubResponse(429, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Track my parcel");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).contains("Open My Bookings");
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void returnsBadGatewayNotUnauthorizedWhenGeminiRejectsCredentials(int status) {
        HANDLER.set(path -> new StubResponse(status, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hello");

        assertThat(response).isNotNull();
        // 401 would make the frontend think the user's own session expired.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody().code()).isEqualTo(AiChatController.AI_UNAVAILABLE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer())
                .isEqualTo("The AI service rejected its API configuration. Please contact support.");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 502})
    void returnsBadGatewayForNonRetryableGeminiFailures(int status) {
        HANDLER.set(path -> new StubResponse(status, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hello");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer())
                .isEqualTo("The AI assistant is temporarily unavailable. Please try again.");
    }

    @Test
    void returnsFallbackAnswerWhenGeminiIsUnreachable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        AiChatController controller = controller("test-key", "gemini-2.5-flash", "http://127.0.0.1:" + closedPort);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Payment options?");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).contains("Cash on Delivery");
    }

    @Test
    void returnsFallbackAnswerWhenGeminiReturnsMalformedJson() {
        HANDLER.set(path -> new StubResponse(200, "not-valid-json"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "Hi");

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).startsWith("Hello!");
    }

    @ParameterizedTest
    @CsvSource({
            "How do I track my package?, Open My Bookings",
            "I want to book a shipment, Book Parcel",
            "Tell me about parcel weight limits, Book Parcel",
            "Which payment options exist?, Cash on Delivery (COD) only",
            "How can I pay?, Online and card payments are not available",
            "Can I get a refund for my parcel?, Refunds are not paid automatically",
            "Will I get an SMS when it ships?, does not send SMS",
            "How do I cancel my booking?, until a courier is scheduled",
            "When will you deliver?, Delivery updates",
            "Can I work as a courier?, Delivery updates",
            "How do I become a merchant?, Account & roles",
            "Seller onboarding details, Account & roles",
            "Hello assistant, Hello! How can I help",
            "hi there, Hello! How can I help",
            "What are warehouse hours?, I can help with parcel tracking"
    })
    void fallbackAnswerMatchesSupportedKeywords(String message, String expectedFragment) {
        HANDLER.set(path -> new StubResponse(429, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, message);

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().answer()).contains(expectedFragment);
    }

    // --- COD-only guidance ----------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
            "Payment Methods", "How can I pay?", "Can I pay by card?", "Can I get a refund?",
            "Do you send SMS updates?", "Cancel my parcel", "Track My Parcel", "Something else"})
    void fallbackAnswersNeverClaimOnlinePaymentsAutomaticRefundsOrSms(String message) {
        HANDLER.set(path -> new StubResponse(429, "{}"));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        String answer = ask(controller, message).getBody().answer().toLowerCase();

        assertThat(answer).doesNotContain("secure online payment", "pay online", "checkout",
                "visa", "mastercard", "refund has been", "will be refunded", "we will text", "sms has been sent");
    }

    @Test
    void systemPromptTellsTheModelTheReleaseIsCodOnly() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ask(controller, "How do I pay?");

        String prompt = OBJECT_MAPPER.readTree(REQUESTS.getFirst().body())
                .path("systemInstruction").path("parts").get(0).path("text").asText();
        assertThat(prompt)
                .contains("Cash on Delivery (COD) only")
                .contains("Online, card, bank-transfer and wallet payments are NOT")
                .contains("Refunds are not automatic")
                .contains("SMS / text messages are")
                .contains("NOT sent");
    }

    // --- Message validation -------------------------------------------------------------

    @Test
    void rejectsMissingRequestBody() {
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);

        ResponseEntity<AiChatController.ChatResponse> response = controller.chat(user("customer-1"), null).block();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().code()).isEqualTo(AiChatController.MESSAGE_REQUIRED);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void rejectsMessageLongerThanTheConfiguredLimitWithoutCallingGemini() {
        AiChatProperties properties = limits(20, 10, 1, 8);
        AiChatController controller = controller(properties, new AiChatGuard(properties));

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "x".repeat(21));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().code()).isEqualTo(AiChatController.MESSAGE_TOO_LONG);
        assertThat(response.getBody().answer()).contains("20 characters");
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void acceptsMessageAtTheLimitAfterTrimmingAndSendsTheTrimmedText() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatProperties properties = limits(20, 10, 1, 8);
        AiChatController controller = controller(properties, new AiChatGuard(properties));
        String message = "y".repeat(20);

        ResponseEntity<AiChatController.ChatResponse> response = ask(controller, "   " + message + "   ");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode payload = OBJECT_MAPPER.readTree(REQUESTS.getFirst().body());
        assertThat(payload.path("contents").get(0).path("parts").get(0).path("text").asText()).isEqualTo(message);
    }

    @Test
    void invalidMessagesDoNotUseUpTheRateLimit() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatProperties properties = limits(20, 1, 1, 8);
        AiChatController controller = controller(properties, new AiChatGuard(properties));

        assertThat(ask(controller, "  ").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ask(controller, "z".repeat(21)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ask(controller, "Hello").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // --- Identity ----------------------------------------------------------------------

    @Test
    void rejectsRequestWithoutATokenSubject() {
        AiChatController controller = controller("test-key", "gemini-2.5-flash", baseUrl);
        Jwt noSubject = Jwt.withTokenValue("t").header("alg", "none").claim("scope", "x").build();

        ResponseEntity<AiChatController.ChatResponse> missingJwt =
                controller.chat(null, new AiChatController.ChatRequest("Hello")).block();
        ResponseEntity<AiChatController.ChatResponse> missingSubject =
                controller.chat(noSubject, new AiChatController.ChatRequest("Hello")).block();

        assertThat(missingJwt.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(missingJwt.getBody().code()).isEqualTo(AiChatController.AUTHENTICATION_REQUIRED);
        assertThat(missingSubject.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(REQUESTS).isEmpty();
    }

    // --- Rate and concurrency limits ---------------------------------------------------

    @Test
    void returnsTooManyRequestsWithRetryAfterOnceTheUserRateLimitIsReached() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatProperties properties = limits(1000, 2, 1, 8);
        AiChatController controller = controller(properties, new AiChatGuard(properties));

        assertThat(ask(controller, "One").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ask(controller, "Two").getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<AiChatController.ChatResponse> limited = ask(controller, "Three");

        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotNull();
        assertThat(Long.parseLong(limited.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1L, 60L);
        assertThat(limited.getBody().code()).isEqualTo(AiChatController.RATE_LIMITED);
        assertThat(limited.getBody().answer()).contains("too many messages");
        assertThat(REQUESTS).hasSize(2);
    }

    @Test
    void rateLimitIsPerUser() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatProperties properties = limits(1000, 1, 1, 8);
        AiChatController controller = controller(properties, new AiChatGuard(properties));

        assertThat(ask(controller, "customer-1", "Hello").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ask(controller, "customer-1", "Again").getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(ask(controller, "customer-2", "Hello").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void rejectsASecondRequestWhileTheSameUsersFirstIsInProgress() {
        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        AiChatProperties properties = limits(1000, 10, 1, 8);
        AiChatGuard guard = new AiChatGuard(properties);
        AiChatController controller = controller(properties, guard);
        AiChatGuard.Permit inFlight = guard.tryAcquire("customer-1").permit();

        ResponseEntity<AiChatController.ChatResponse> busy = ask(controller, "Hello");

        assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(busy.getBody().code()).isEqualTo(AiChatController.REQUEST_IN_PROGRESS);
        assertThat(REQUESTS).isEmpty();

        inFlight.release();
        assertThat(ask(controller, "Hello").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void returnsServiceUnavailableWhenTheInstanceIsAtItsTotalConcurrencyLimit() {
        AiChatProperties properties = limits(1000, 10, 1, 1);
        AiChatGuard guard = new AiChatGuard(properties);
        AiChatController controller = controller(properties, guard);
        guard.tryAcquire("someone-else");

        ResponseEntity<AiChatController.ChatResponse> busy = ask(controller, "Hello");

        assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(busy.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(busy.getBody().code()).isEqualTo(AiChatController.ASSISTANT_BUSY);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void releasesTheConcurrencySlotWhenGeminiFails() {
        AiChatProperties properties = limits(1000, 10, 1, 1);
        AiChatController controller = controller(properties, new AiChatGuard(properties));

        HANDLER.set(path -> new StubResponse(400, "{}"));
        assertThat(ask(controller, "Hello").getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);

        HANDLER.set(path -> new StubResponse(200, OK_BODY));
        assertThat(ask(controller, "Hello").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static final String OK_BODY = """
            {"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}
            """;

    private static final AiChatProperties DEFAULT_LIMITS = limits(1000, 10, 1, 8);

    private static AiChatProperties limits(int maxLength, int perWindow, int perUser, int total) {
        return new AiChatProperties(maxLength, perWindow, Duration.ofMinutes(1), perUser, total);
    }

    private static AiChatController controller(String apiKey, String model, String url) {
        return new AiChatController(OBJECT_MAPPER, apiKey, model, url, DEFAULT_LIMITS, new AiChatGuard(DEFAULT_LIMITS));
    }

    private static AiChatController controller(AiChatProperties properties, AiChatGuard guard) {
        return new AiChatController(OBJECT_MAPPER, "test-key", "gemini-2.5-flash", baseUrl, properties, guard);
    }

    private static Jwt user(String subject) {
        return Jwt.withTokenValue("token-" + subject).header("alg", "none").subject(subject).build();
    }

    private static ResponseEntity<AiChatController.ChatResponse> ask(AiChatController controller, String message) {
        return ask(controller, "customer-1", message);
    }

    private static ResponseEntity<AiChatController.ChatResponse> ask(
            AiChatController controller, String subject, String message) {
        return controller.chat(user(subject), new AiChatController.ChatRequest(message)).block();
    }

    private record RecordedRequest(String method, String path, String apiKey, String contentType, String body) {}

    private record StubResponse(int status, String body) {}
}
