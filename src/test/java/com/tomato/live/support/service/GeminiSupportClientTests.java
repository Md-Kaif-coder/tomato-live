
package com.tomato.live.support.service;

import com.tomato.live.user.entity.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(MockitoExtension.class)
class GeminiSupportClientTests {

    @Mock
    private SupportToolExecutor toolExecutor;

    private static final String BASE_URL = "https://gemini.test";
    private static final String API_KEY = "test-api-key";
    private static final String MODEL = "test-model";

    private UUID orderId;
    private UUID customerId;

    @BeforeEach
    void setUp() {
        orderId = UUID.randomUUID();
        customerId = UUID.randomUUID();
    }

    private GeminiSupportClient createClient(
            RestClient.Builder builder,
            String apiKey
    ) {
        return new GeminiSupportClient(
                builder.build(),
                toolExecutor,
                apiKey,
                MODEL
        );
    }

    private RestClient.Builder createBuilder() {
        return RestClient.builder().baseUrl(BASE_URL);
    }

    private String endpoint() {
        return BASE_URL + "/models/" + MODEL + ":generateContent";
    }

    private String toolCallResponse() {
        return """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          {
                            "functionCall": {
                              "name": "get_order",
                              "args": {},
                              "id": "call-1"
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
                """;
    }

    private String textResponse(String answer) {
        return """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          {
                            "text": "%s"
                          }
                        ]
                      }
                    }
                  ]
                }
                """.formatted(answer);
    }

    @Test
    void shouldReturnEmptyWhenApiKeyIsMissing() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        GeminiSupportClient client = createClient(builder, "");

        Optional<String> result = client.generateAnswer(
                "Where is my order?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isEmpty());
        server.verify();
        verifyNoInteractions(toolExecutor);
    }

    @Test
    void shouldExecuteToolAndReturnGeminiAnswer() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo(endpoint()))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("x-goog-api-key", API_KEY))
                .andRespond(withSuccess(
                        toolCallResponse(),
                        MediaType.APPLICATION_JSON
                ));

        server.expect(requestTo(endpoint()))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("x-goog-api-key", API_KEY))
                .andRespond(withSuccess(
                        textResponse("Your order is PLACED."),
                        MediaType.APPLICATION_JSON
                ));

        when(toolExecutor.execute(
                eq("get_order"),
                eq(orderId),
                eq(customerId),
                any(UserRole.class)
        )).thenReturn(Map.of("status", "PLACED"));

        GeminiSupportClient client = createClient(builder, API_KEY);

        Optional<String> result = client.generateAnswer(
                "What is my order status?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isPresent());
        assertEquals("Your order is PLACED.", result.get());

        verify(toolExecutor, times(1)).execute(
                eq("get_order"),
                eq(orderId),
                eq(customerId),
                any(UserRole.class)
        );

        server.verify();
    }

    @Test
    void shouldNotTrustTextWithoutSuccessfulToolCall() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo(endpoint()))
                .andRespond(withSuccess(
                        textResponse("Your order will arrive in 10 minutes."),
                        MediaType.APPLICATION_JSON
                ));

        GeminiSupportClient client = createClient(builder, API_KEY);

        Optional<String> result = client.generateAnswer(
                "Where is my order?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isEmpty());
        verifyNoInteractions(toolExecutor);
        server.verify();
    }

    @Test
    void shouldNotReturnAnswerWhenToolExecutionFails() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo(endpoint()))
                .andRespond(withSuccess(
                        toolCallResponse(),
                        MediaType.APPLICATION_JSON
                ));

        server.expect(requestTo(endpoint()))
                .andRespond(withSuccess(
                        textResponse("Your order is on the way."),
                        MediaType.APPLICATION_JSON
                ));

        when(toolExecutor.execute(
                eq("get_order"),
                eq(orderId),
                eq(customerId),
                any(UserRole.class)
        )).thenThrow(new RuntimeException("Tool execution failed"));

        GeminiSupportClient client = createClient(builder, API_KEY);

        Optional<String> result = client.generateAnswer(
                "Where is my order?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isEmpty());
        server.verify();
    }

    @Test
    void shouldReturnEmptyWhenGeminiApiFails() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo(endpoint()))
                .andRespond(withServerError());

        GeminiSupportClient client = createClient(builder, API_KEY);

        Optional<String> result = client.generateAnswer(
                "Where is my order?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isEmpty());
        server.verify();
        verifyNoInteractions(toolExecutor);
    }

    @Test
    void shouldNotAcceptAnswerGroundedOnlyByIrrelevantTool() {
        RestClient.Builder builder = createBuilder();
        MockRestServiceServer server =
                MockRestServiceServer.bindTo(builder).build();

        String irrelevantToolResponse = """
                {
                  "candidates": [{
                    "content": {
                      "parts": [{
                        "functionCall": {
                          "name": "get_status_history",
                          "args": {},
                          "id": "call-1"
                        }
                      }]
                    }
                  }]
                }
                """;

        server.expect(requestTo(endpoint()))
                .andRespond(withSuccess(
                        irrelevantToolResponse,
                        MediaType.APPLICATION_JSON
                ));

        server.expect(requestTo(endpoint()))
                .andRespond(withSuccess(
                        textResponse("Your rider is 5 minutes away."),
                        MediaType.APPLICATION_JSON
                ));

        when(toolExecutor.execute(
                eq("get_status_history"),
                eq(orderId),
                eq(customerId),
                any(UserRole.class)
        )).thenReturn(Map.of("history", "PLACED"));

        GeminiSupportClient client = createClient(builder, API_KEY);

        Optional<String> result = client.generateAnswer(
                "Where is my rider?",
                orderId,
                customerId,
                UserRole.CUSTOMER
        );

        assertTrue(result.isEmpty());

        server.verify();
    }
}
