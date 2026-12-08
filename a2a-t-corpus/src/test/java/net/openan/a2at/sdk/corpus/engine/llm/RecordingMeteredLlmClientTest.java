/*
 * Copyright (c) 2026 Huawei Technologies Co., Ltd.
 * All Rights Reserved.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License"); you may
 *    not use this file except in compliance with the License. You may obtain
 *    a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *    License for the specific language governing permissions and limitations
 *    under the License.
 */

package net.openan.a2at.sdk.corpus.engine.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.llm.LLMClientConfig;
import net.openan.a2at.sdk.llm.LLMResponse;
import net.openan.a2at.sdk.llm.LLMRuntimeError;
import net.openan.a2at.sdk.llm.providers.OpenAIClient;
import org.junit.jupiter.api.Test;

class RecordingMeteredLlmClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void nonHttpDelegateUsesProviderShapedFallbackAndConfiguredTemperature() {
        RecordingMeteredLlmClient recorder =
                new RecordingMeteredLlmClient((messages, schema, temperature, maxTokens) -> response(), "qwen", 0.0d);

        recorder.structured(
                List.of(Map.of("role", "user", "content", "extract")), Map.of("type", "object"), null, null);

        Map<String, Object> request = recorder.drain().get(0).request();
        assertEquals(
                Map.of(
                        "model",
                        "qwen",
                        "messages",
                        List.of(Map.of("role", "user", "content", "extract")),
                        "response_format",
                        Map.of(
                                "type",
                                "json_schema",
                                "json_schema",
                                Map.of("name", "structured_output", "schema", Map.of("type", "object"))),
                        "temperature",
                        0.0d),
                request);
        assertFalse(request.containsKey("jsonSchema"));
        assertFalse(request.containsKey("maxTokens"));
    }

    @Test
    void explicitTemperatureOverridesDefaultAndUnsetTemperatureIsOmitted() {
        RecordingMeteredLlmClient withDefault =
                new RecordingMeteredLlmClient((messages, schema, temperature, maxTokens) -> response(), "qwen", 0.0d);
        withDefault.structured(List.of(), Map.of(), 0.7d, 12);
        RecordingMeteredLlmClient.RecordedLlmCall explicitCall =
                withDefault.drain().get(0);
        assertEquals(0.7d, explicitCall.request().get("temperature"));
        assertEquals(12, explicitCall.request().get("max_tokens"));

        RecordingMeteredLlmClient withoutDefault =
                new RecordingMeteredLlmClient((messages, schema, temperature, maxTokens) -> response(), "qwen");
        withoutDefault.structured(List.of(), Map.of(), null, null);
        assertFalse(withoutDefault.drain().get(0).request().containsKey("temperature"));
    }

    @Test
    void recordsTheActualHttpRequestBody() throws IOException {
        AtomicReference<Map<String, Object>> serverRequest = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            serverRequest.set(MAPPER.readValue(exchange.getRequestBody(), new TypeReference<>() {}));
            byte[] response =
                    """
                    {"id":"chatcmpl-local","object":"chat.completion","created":1,"model":"qwen","choices":[{"index":0,"message":{"role":"assistant","content":"{}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
                    """
                            .strip()
                            .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://" + server.getAddress().getHostString() + ":"
                    + server.getAddress().getPort() + "/v1";
            LLMClientConfig config = new LLMClientConfig(
                    "openai", "qwen", "sk-test", baseUrl, 10, 99, 0.9d, 10.0d, 300, 100, false, true, false, null);
            RecordingMeteredLlmClient recorder =
                    new RecordingMeteredLlmClient(new OpenAIClient(config), "logical-model");

            recorder.structured(
                    List.of(Map.of("role", "user", "content", "actual wire message")),
                    Map.of("type", "object"),
                    null,
                    null);

            Map<String, Object> recorded = recorder.drain().get(0).request();
            assertEquals(serverRequest.get(), recorded);
            assertEquals("qwen", recorded.get("model"));
            assertEquals(0.9d, recorded.get("temperature"));
            assertEquals(99, recorded.get("max_tokens"));
            assertFalse(recorded.containsKey("jsonSchema"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recordsTheTransmittedHttpRequestWhenTheProviderFails() throws IOException {
        AtomicReference<Map<String, Object>> serverRequest = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            serverRequest.set(MAPPER.readValue(exchange.getRequestBody(), new TypeReference<>() {}));
            byte[] response =
                    "{\"error\":{\"message\":\"provider rejected the request\",\"type\":\"invalid_request_error\"}}"
                            .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://" + server.getAddress().getHostString() + ":"
                    + server.getAddress().getPort() + "/v1";
            LLMClientConfig config = new LLMClientConfig(
                    "openai", "wire-model", "sk-test", baseUrl, 10, 17, null, 10.0d, 300, 100, false, true, false,
                    null);
            RecordingMeteredLlmClient recorder =
                    new RecordingMeteredLlmClient(new OpenAIClient(config), "logical-model");

            assertThrows(
                    LLMRuntimeError.class,
                    () -> recorder.structured(
                            List.of(Map.of("role", "user", "content", "wire failure")),
                            Map.of("type", "object"),
                            null,
                            null));

            List<RecordingMeteredLlmClient.RecordedLlmCall> calls = recorder.drain();
            assertEquals(1, calls.size());
            assertEquals("error", calls.get(0).result());
            assertEquals(serverRequest.get(), calls.get(0).request());
            assertEquals("wire-model", calls.get(0).request().get("model"));
            assertEquals(17, calls.get(0).request().get("max_tokens"));
        } finally {
            server.stop(0);
        }
    }

    private static LLMResponse response() {
        return new LLMResponse("{}", "qwen", Map.of("prompt_tokens", 1, "completion_tokens", 1), Map.of());
    }
}
