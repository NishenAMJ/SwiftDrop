package com.swiftdrop.gateway.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Schedulers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@RestController
@RequestMapping("/api/v1/ai")
public class AiChatController {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiChatController.class);

    private static final String SYSTEM_PROMPT = """
            You are the SwiftDrop delivery platform assistant.
            Answer clearly and helpfully about parcel tracking, bookings, payments,
            delivery information, courier work, warehouse operations, and merchant applications.
            Use only features described by the user's SwiftDrop context. Never claim to know
            private account data, tracking status, or booking details that were not provided.

            Facts about this SwiftDrop release that you must not contradict:
            - Payment is Cash on Delivery (COD) only. The customer pays the delivery fee in cash
              to the SwiftDrop courier. Online, card, bank-transfer and wallet payments are NOT
              available. Never say they are, and never describe a checkout or payment page.
            - Refunds are not automatic. Only bookings paid online before this release could have a
              refund request, and the payment team reviews those manually. Never promise a refund,
              an amount, or a time frame.
            - Customers receive updates by email and on the tracking page. SMS / text messages are
              NOT sent. Never say a text message was or will be sent.
            - A booking can be cancelled from My Bookings until a courier is scheduled for pickup.
            - Do not claim any integration, partner, or feature that is not listed here or in the
              user's own context. If unsure, say so and suggest contacting SwiftDrop support.
            """;

    static final String MESSAGE_REQUIRED = "MESSAGE_REQUIRED";
    static final String MESSAGE_TOO_LONG = "MESSAGE_TOO_LONG";
    static final String AUTHENTICATION_REQUIRED = "AUTHENTICATION_REQUIRED";
    static final String RATE_LIMITED = "RATE_LIMITED";
    static final String REQUEST_IN_PROGRESS = "REQUEST_IN_PROGRESS";
    static final String ASSISTANT_BUSY = "ASSISTANT_BUSY";
    static final String NOT_CONFIGURED = "NOT_CONFIGURED";
    static final String AI_UNAVAILABLE = "AI_UNAVAILABLE";

    /** Retry hint sent when this instance is at its total concurrency limit. */
    private static final long SERVICE_BUSY_RETRY_SECONDS = 5;

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final int maxMessageLength;
    private final AiChatGuard guard;

    public AiChatController(
            ObjectMapper objectMapper,
            @Value("${swiftdrop.ai.gemini.api-key:}") String apiKey,
            @Value("${swiftdrop.ai.gemini.model:gemini-2.5-flash}") String model,
            @Value("${swiftdrop.ai.gemini.base-url:https://generativelanguage.googleapis.com/v1beta}") String baseUrl,
            AiChatProperties properties,
            AiChatGuard guard) {
        this.objectMapper = objectMapper;
        this.apiKey = apiKey.trim();
        this.model = model.trim();
        this.baseUrl = baseUrl.trim().replaceAll("/+$", "");
        this.maxMessageLength = properties.maxMessageLength();
        this.guard = guard;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * Answers one chat message for the signed-in user.
     *
     * <p>The message is read from the JSON body, not the URL, so it does not end up in access
     * logs. Limits are keyed on the subject of the validated access token; identity headers sent
     * by the client (for example {@code X-User-Id}) are never consulted.
     */
    @PostMapping("/chat")
    public Mono<ResponseEntity<ChatResponse>> chat(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) ChatRequest request) {
        String message = request == null || request.message() == null ? "" : request.message().strip();
        if (message.isEmpty()) {
            return Mono.just(failure(HttpStatus.BAD_REQUEST, MESSAGE_REQUIRED, "Please enter a message."));
        }
        if (message.length() > maxMessageLength) {
            return Mono.just(failure(HttpStatus.BAD_REQUEST, MESSAGE_TOO_LONG,
                    "Your message is too long. Please keep it to " + maxMessageLength + " characters or fewer."));
        }
        String userKey = jwt == null ? null : jwt.getSubject();
        if (userKey == null || userKey.isBlank()) {
            return Mono.just(failure(HttpStatus.UNAUTHORIZED, AUTHENTICATION_REQUIRED,
                    "Please sign in to use the AI assistant."));
        }
        if (apiKey.isBlank()) {
            return Mono.just(failure(HttpStatus.SERVICE_UNAVAILABLE, NOT_CONFIGURED,
                    "The AI assistant is not configured. Please contact support."));
        }

        AiChatGuard.Decision decision = guard.tryAcquire(userKey);
        if (!decision.isAllowed()) {
            return Mono.just(rejected(decision));
        }
        AiChatGuard.Permit permit = decision.permit();

        return Mono.fromCallable(() -> {
                    permit.markStarted();
                    try {
                        return callGemini(message);
                    } finally {
                        permit.release();
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                // Cancelled before the call started: the callable will never run to release the permit.
                .doFinally(signal -> {
                    if (signal == SignalType.CANCEL && !permit.isStarted()) {
                        permit.release();
                    }
                })
                .map(answer -> ResponseEntity.ok(new ChatResponse(answer)))
                .onErrorResume(error -> {
                    if (error instanceof GeminiException geminiError) {
                        LOGGER.warn("Gemini request failed with HTTP {}", geminiError.statusCode());
                        if (geminiError.statusCode() == 404
                                || geminiError.statusCode() == 429
                                || geminiError.statusCode() == 500
                                || geminiError.statusCode() == 503) {
                            return Mono.just(ResponseEntity.ok(new ChatResponse(fallbackAnswer(message))));
                        }
                        return Mono.just(failure(geminiStatus(geminiError.statusCode()), AI_UNAVAILABLE,
                                geminiMessage(geminiError.statusCode())));
                    }
                    LOGGER.warn("Gemini request failed: {}", error.getMessage());
                    return Mono.just(ResponseEntity.ok(new ChatResponse(fallbackAnswer(message))));
                });
    }

    private ResponseEntity<ChatResponse> rejected(AiChatGuard.Decision decision) {
        return switch (decision.outcome()) {
            case RATE_LIMITED -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(decision.retryAfterSeconds()))
                    .body(new ChatResponse("You have sent too many messages. Please wait "
                            + decision.retryAfterSeconds() + " seconds and try again.", RATE_LIMITED));
            case USER_BUSY -> failure(HttpStatus.TOO_MANY_REQUESTS, REQUEST_IN_PROGRESS,
                    "Please wait for the current answer before sending another message.");
            case SERVICE_BUSY -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(SERVICE_BUSY_RETRY_SECONDS))
                    .body(new ChatResponse(
                            "The AI assistant is handling many requests right now. Please try again in a moment.",
                            ASSISTANT_BUSY));
            case ALLOWED -> throw new IllegalStateException("An allowed decision is not a rejection");
        };
    }

    private static ResponseEntity<ChatResponse> failure(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ChatResponse(message, code));
    }

    private HttpStatus geminiStatus(int statusCode) {
        // A rejected Gemini key is a server configuration fault. Never answer 401 for it: the
        // frontend would treat that as the user's own session having expired.
        if (statusCode == 429) {
            return HttpStatus.TOO_MANY_REQUESTS;
        }
        if (statusCode == 503) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        return HttpStatus.BAD_GATEWAY;
    }

    private String geminiMessage(int statusCode) {
        if (statusCode == 401 || statusCode == 403) {
            return "The AI service rejected its API configuration. Please contact support.";
        }
        if (statusCode == 429) {
            return "The AI assistant is busy right now. Please try again in a moment.";
        }
        if (statusCode == 503) {
            return "The AI assistant is temporarily overloaded. Please try again in a moment.";
        }
        if (statusCode == 404) {
            return "The configured AI model is unavailable. Please contact support.";
        }
        return "The AI assistant is temporarily unavailable. Please try again.";
    }

    private String fallbackAnswer(String message) {
        String normalized = message.toLowerCase();
        // Checked first: these words often appear together with "parcel" or "booking".
        if (normalized.contains("refund")) {
            return "Refunds are not paid automatically. SwiftDrop currently accepts Cash on Delivery only, "
                    + "so a cancelled COD booking is not charged. For a booking paid online before this release, "
                    + "the payment team reviews any refund request manually.";
        }
        if (normalized.contains("sms") || normalized.contains("text message")) {
            return "SwiftDrop does not send SMS messages. Parcel updates are sent by email and are shown on "
                    + "the tracking page.";
        }
        if (normalized.contains("cancel")) {
            return "You can cancel a booking from My Bookings until a courier is scheduled for pickup. "
                    + "Cash on Delivery bookings are not charged when cancelled.";
        }
        if (normalized.contains("track")) {
            return "Open My Bookings and select the booking you want to follow. "
                    + "You can also use the tracking reference from your receipt.";
        }
        if (normalized.contains("book") || normalized.contains("parcel")) {
            return "You can book a parcel from the Book Parcel page. Enter the pickup and delivery details, "
                    + "parcel weight, and preferred delivery urgency before confirming.";
        }
        if (normalized.contains("payment") || normalized.contains("pay")) {
            return "SwiftDrop currently accepts Cash on Delivery (COD) only: you pay the delivery fee in cash "
                    + "to the SwiftDrop courier. Online and card payments are not available.";
        }
        if (normalized.contains("deliver") || normalized.contains("courier")) {
            return "Delivery updates appear in your booking history as the parcel moves through pickup, "
                    + "transit, and delivery.";
        }
        if (normalized.contains("merchant") || normalized.contains("seller")) {
            return "To apply as a merchant, open Account & roles and choose the merchant application option.";
        }
        if (normalized.contains("hello") || normalized.contains("hi")) {
            return "Hello! How can I help with your SwiftDrop delivery today?";
        }
        return "I can help with parcel tracking, bookings, Cash on Delivery payment, delivery information, "
                + "courier work, warehouse operations, and merchant applications.";
    }

    private String callGemini(String message) throws Exception {
        var payload = objectMapper.createObjectNode();
        payload.set("systemInstruction", objectMapper.createObjectNode()
                .set("parts", objectMapper.createArrayNode().add(
                        objectMapper.createObjectNode().put("text", SYSTEM_PROMPT))));

        var contents = payload.putArray("contents");
        var content = contents.addObject().put("role", "user");
        content.putArray("parts").addObject().put("text", message);
        payload.putObject("generationConfig").put("temperature", 0.2);

        int lastStatus = 404;
        for (String candidate : candidateModels()) {
            var uri = URI.create(baseUrl + "/models/" + candidate + ":generateContent");
            var request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                    .build();

            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                continue;
            }
            if (response.statusCode() == 500 || response.statusCode() == 503) {
                lastStatus = response.statusCode();
                continue;
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new GeminiException(response.statusCode());
            }

            JsonNode root = objectMapper.readTree(response.body());
            StringBuilder answer = new StringBuilder();
            for (JsonNode candidateNode : root.path("candidates")) {
                for (JsonNode part : candidateNode.path("content").path("parts")) {
                    JsonNode text = part.path("text");
                    if (text.isTextual() && !text.asText().isBlank()) {
                        if (!answer.isEmpty()) {
                            answer.append('\n');
                        }
                        answer.append(text.asText().trim());
                    }
                }
            }
            if (!answer.isEmpty()) {
                return answer.toString();
            }
        }

        throw new GeminiException(lastStatus);
    }

    private java.util.List<String> candidateModels() {
        var candidates = new java.util.ArrayList<String>();
        candidates.add(model);
        candidates.add("gemini-2.5-flash");
        candidates.add("gemini-2.0-flash");
        candidates.add("gemini-flash-latest");
        return candidates.stream().distinct().toList();
    }

    private static final class GeminiException extends IllegalStateException {
        private final int statusCode;

        private GeminiException(int statusCode) {
            super("Gemini returned HTTP " + statusCode);
            this.statusCode = statusCode;
        }

        private int statusCode() {
            return statusCode;
        }
    }

    public record ChatRequest(String message) {}

    /** {@code code} is set on error responses so clients need not parse the message text. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChatResponse(String answer, String code) {
        public ChatResponse(String answer) {
            this(answer, null);
        }
    }
}
