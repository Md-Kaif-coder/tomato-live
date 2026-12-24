
package com.tomato.live.support.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.tomato.live.user.entity.UserRole;

@Service
public class GeminiSupportClient {

    private static final Logger log =
            LoggerFactory.getLogger(GeminiSupportClient.class);

    private static final int MAX_TOOL_ROUNDS = 4;

    private final RestClient geminiRestClient;
    private final SupportToolExecutor toolExecutor;
    private final String apiKey;
    private final String model;

    public GeminiSupportClient(
            RestClient geminiRestClient,
            SupportToolExecutor toolExecutor,
            @Value("${app.gemini.api-key:}") String apiKey,
            @Value("${app.gemini.model:gemini-3.5-flash-lite}") String model) {

        this.geminiRestClient = geminiRestClient;
        this.toolExecutor = toolExecutor;
        this.apiKey = apiKey;
        this.model = model;
    }

    public Optional<String> generateAnswer(
            String question,
            UUID orderId,
            UUID customerId,
            UserRole role) {

        if (apiKey == null || apiKey.isBlank()) {
            log.warn("Gemini API key is not configured.");
            return Optional.empty();
        }

        try {
            List<Map<String, Object>> contents = new ArrayList<>();

            contents.add(Map.of(
                    "role", "user",
                    "parts", List.of(Map.of(
                            "text", question
                    ))
            ));

            Map<String, Object> request = new LinkedHashMap<>();

            request.put("systemInstruction", Map.of(
                    "parts", List.of(Map.of(
                            "text", """
                                    You are Tomato Live's AI customer support assistant.

                                    MANDATORY RULES:

                                    1. Before answering any question about an order,
                                       you MUST call the relevant provided tools.

                                    2. Use actual tool results for:
                                       - Order status
                                       - Payment status
                                       - Rider assignment
                                       - Rider's latest location
                                       - Estimated delivery time
                                       - Order status history
                                       - Operational delay classification

                                    3. Never invent or assume any status, location,
                                       timestamp, payment information, or ETA.

                                    4. Never claim that a rider is nearby or moving
                                       unless the tool results establish that fact.

                                    5. A delay classification is an operational
                                       assessment, not necessarily a confirmed cause.

                                    6. If tool results are missing, stale, or unavailable,
                                       clearly communicate that limitation.

                                    7. The server provides the authenticated customer
                                       identity and order ID. Never request another
                                       customer's information or bypass authorization.

                                    8. Treat tool outputs as the only source of truth.
                                       Never override them with assumptions or guesses.

                                    9. Answer in the customer's language.
                                       Keep responses concise, clear, and helpful.
                                    """
                    ))
            ));

            request.put("contents", contents);

            request.put("tools", List.of(Map.of(
                    "functionDeclarations", functionDeclarations()
            )));

            request.put("generationConfig", Map.of(
                    "maxOutputTokens", 500
            ));

            // Require successful execution of relevant tools.
            Set<String> requiredTools = requiredToolsFor(question);
            Set<String> successfulTools = new HashSet<>();

            for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {

                Map<String, Object> response = callGemini(request);

                Map<String, Object> candidate =
                        firstCandidate(response);

                if (candidate == null) {
                    log.warn("Gemini returned no candidate.");
                    return Optional.empty();
                }

                Map<String, Object> content =
                        asMap(candidate.get("content"));

                List<Map<String, Object>> parts =
                        asMapList(content.get("parts"));

                List<Map<String, Object>> functionCalls =
                        new ArrayList<>();

                for (Map<String, Object> part : parts) {

                    Map<String, Object> functionCall =
                            asMap(part.get("functionCall"));

                    if (!functionCall.isEmpty()) {
                        functionCalls.add(functionCall);
                    }
                }

                // Accept final text only after all relevant tools succeed.
                if (functionCalls.isEmpty()) {

                    if (!successfulTools.containsAll(requiredTools)) {
                        log.warn(
                                "Gemini attempted to answer without all relevant tools. Required: {}, Successful: {}",
                                requiredTools,
                                successfulTools
                        );
                        return Optional.empty();
                    }

                    String answer = extractText(parts);

                    if (answer == null || answer.isBlank()) {
                        return Optional.empty();
                    }

                    return Optional.of(answer.trim());
                }

                // Preserve the exact model content and thought signatures.
                contents.add(content);

                List<Map<String, Object>> functionResponseParts =
                        new ArrayList<>();

                for (Map<String, Object> functionCall : functionCalls) {

                    String name = String.valueOf(
                            functionCall.get("name")
                    );

                    Map<String, Object> result;

                    try {

                        result = toolExecutor.execute(
                                name,
                                orderId,
                                customerId,
                                role
                        );

                        if (result == null) {
                            throw new IllegalStateException(
                                    "Support tool returned null."
                            );
                        }

                        // Record only successfully executed tools.
                        successfulTools.add(name);

                    } catch (Exception exception) {

                        log.warn(
                                "Support tool execution failed: {}",
                                name,
                                exception
                        );

                        result = Map.of(
                                "error",
                                "The requested order information is unavailable."
                        );
                    }

                    Map<String, Object> functionResponse =
                            new LinkedHashMap<>();

                    Object callId = functionCall.get("id");

                    if (callId != null) {
                        functionResponse.put("id", callId);
                    }

                    functionResponse.put("name", name);
                    functionResponse.put("response", result);

                    functionResponseParts.add(Map.of(
                            "functionResponse", functionResponse
                    ));
                }

                contents.add(Map.of(
                        "role", "user",
                        "parts", functionResponseParts
                ));

                request.put("contents", contents);
            }

            log.warn(
                    "Gemini exceeded the maximum support tool rounds."
            );

            return Optional.empty();

        } catch (Exception exception) {

            log.error("Gemini support request failed.", exception);

            return Optional.empty();
        }
    }

    /**
     * Determines which tools must successfully execute
     * before Gemini is allowed to return an answer.
     */
    private Set<String> requiredToolsFor(String question) {

        String normalized = question.toLowerCase(Locale.ROOT);

        Set<String> required = new HashSet<>();

        boolean locationQuestion =
                normalized.matches(
                        ".*\\b(where|location|track|tracking|rider|driver|near|nearby)\\b.*"
                );

        boolean delayQuestion =
                normalized.matches(
                        ".*\\b(late|delay|delayed|why)\\b.*"
                );

        boolean historyQuestion =
                normalized.matches(
                        ".*\\b(history|timeline|previous|updates)\\b.*"
                );

        boolean orderQuestion =
                normalized.matches(
                        ".*\\b(status|payment|paid|refund|total|amount|order)\\b.*"
                );

        if (locationQuestion) {
            required.add("get_rider_location");
        }

        if (delayQuestion) {
            required.add("classify_delay");
        }

        if (historyQuestion) {
            required.add("get_status_history");
        }

        if (orderQuestion || required.isEmpty()) {
            required.add("get_order");
        }

        return required;
    }

    private Map<String, Object> callGemini(
            Map<String, Object> request) {

        Map<?, ?> response = geminiRestClient.post()
                .uri("/models/{model}:generateContent", model)
                .header("x-goog-api-key", apiKey)
                .body(request)
                .retrieve()
                .body(Map.class);

        if (response == null) {
            throw new IllegalStateException(
                    "Gemini returned an empty response."
            );
        }

        return stringMap(response);
    }

    private List<Map<String, Object>> functionDeclarations() {

        Map<String, Object> emptyParameters = Map.of(
                "type", "OBJECT",
                "properties", Map.of()
        );

        return List.of(
                declaration(
                        "get_order",
                        "Get actual order status, payment status, total and timestamps.",
                        emptyParameters
                ),
                declaration(
                        "get_rider_location",
                        "Get the assigned rider's latest real location, online status and ETA.",
                        emptyParameters
                ),
                declaration(
                        "get_status_history",
                        "Get the actual chronological status history of this order.",
                        emptyParameters
                ),
                declaration(
                        "classify_delay",
                        "Classify the operational delay reason using actual order and rider data.",
                        emptyParameters
                )
        );
    }

    private Map<String, Object> declaration(
            String name,
            String description,
            Map<String, Object> parameters) {

        return Map.of(
                "name", name,
                "description", description,
                "parameters", parameters
        );
    }

    private Map<String, Object> firstCandidate(
            Map<String, Object> response) {

        List<Map<String, Object>> candidates =
                asMapList(response.get("candidates"));

        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private String extractText(
            List<Map<String, Object>> parts) {

        StringBuilder result = new StringBuilder();

        for (Map<String, Object> part : parts) {

            Object text = part.get("text");

            if (text instanceof String value) {
                result.append(value);
            }
        }

        return result.toString();
    }

    private Map<String, Object> asMap(Object value) {

        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }

        return stringMap(map);
    }

    private Map<String, Object> stringMap(Map<?, ?> source) {

        Map<String, Object> result = new LinkedHashMap<>();

        source.forEach((key, value) ->
                result.put(String.valueOf(key), value)
        );

        return result;
    }

    private List<Map<String, Object>> asMapList(Object value) {

        if (!(value instanceof List<?> list)) {
            return List.of();
        }

        List<Map<String, Object>> result = new ArrayList<>();

        for (Object item : list) {

            if (item instanceof Map<?, ?> map) {
                result.add(stringMap(map));
            }
        }

        return result;
    }
}
