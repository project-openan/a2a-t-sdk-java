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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.openan.a2at.sdk.corpus.engine.util.ThrowableSerializer;
import net.openan.a2at.sdk.llm.LLMClient;
import net.openan.a2at.sdk.llm.LLMResponse;
import net.openan.a2at.sdk.llm.providers.OpenAIClient;

/**
 * Decorator wrapping the real LLM client as the single test seam of the corpus: it records every invocation with the
 * actual HTTP request body (or a provider-shaped fallback for non-HTTP delegates), the complete response (content,
 * model, usage), the latency and the token counters, then delegates transparently. The production pipeline is otherwise
 * assembled unchanged.
 */
public final class RecordingMeteredLlmClient implements LLMClient {

    /** One captured LLM invocation. */
    public record RecordedLlmCall(
            Map<String, Object> request,
            Map<String, Object> response,
            String result,
            long durationMs,
            int inputToken,
            int outputToken) {}

    private final LLMClient delegate;

    private final String modelName;

    private final Double defaultTemperature;

    private final ThreadLocal<AtomicReference<Map<String, Object>>> currentWireRequest = new ThreadLocal<>();

    private final List<RecordedLlmCall> calls = new ArrayList<>();

    public RecordingMeteredLlmClient(LLMClient delegate, String modelName) {
        this(delegate, modelName, null);
    }

    public RecordingMeteredLlmClient(LLMClient delegate, String modelName, Double defaultTemperature) {
        this.delegate = delegate;
        this.modelName = modelName;
        this.defaultTemperature = defaultTemperature;
        if (delegate instanceof OpenAIClient openAIClient) {
            openAIClient.setWireRequestObserver(request -> {
                AtomicReference<Map<String, Object>> current = currentWireRequest.get();
                if (current != null) {
                    current.set(request);
                }
            });
        }
    }

    @Override
    public LLMResponse structured(
            List<Map<String, String>> messages, Map<String, Object> jsonSchema, Double temperature, Integer maxTokens) {
        long startedAt = System.nanoTime();
        Double effectiveTemperature = temperature == null ? defaultTemperature : temperature;
        Map<String, Object> fallbackRequest = logicalRequest(messages, jsonSchema, effectiveTemperature, maxTokens);
        AtomicReference<Map<String, Object>> wireRequest = new AtomicReference<>();
        currentWireRequest.set(wireRequest);
        try {
            LLMResponse response = delegate.structured(messages, jsonSchema, temperature, maxTokens);
            Map<String, Object> request = wireRequest.get() == null ? fallbackRequest : wireRequest.get();
            Map<String, Object> responseMap = new LinkedHashMap<>();
            responseMap.put("content", response.content());
            responseMap.put("model", response.model());
            responseMap.put("usage", response.usage() == null ? Map.of() : response.usage());
            record(new RecordedLlmCall(
                    request,
                    responseMap,
                    "success",
                    elapsedMillis(startedAt),
                    tokens(response.usage(), "prompt_tokens"),
                    tokens(response.usage(), "completion_tokens")));
            return response;
        } catch (Throwable error) {
            Map<String, Object> request = wireRequest.get() == null ? fallbackRequest : wireRequest.get();
            record(new RecordedLlmCall(
                    request, ThrowableSerializer.toMap(error), "error", elapsedMillis(startedAt), 0, 0));
            throw error;
        } finally {
            currentWireRequest.remove();
        }
    }

    private Map<String, Object> logicalRequest(
            List<Map<String, String>> messages,
            Map<String, Object> jsonSchema,
            Double effectiveTemperature,
            Integer maxTokens) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", modelName);
        request.put("messages", new ArrayList<>(messages));
        request.put(
                "response_format",
                Map.of(
                        "type",
                        "json_schema",
                        "json_schema",
                        Map.of(
                                "name",
                                OpenAIClient.STRUCTURED_OUTPUT_SCHEMA_NAME,
                                "schema",
                                jsonSchema == null ? Map.of() : jsonSchema)));
        if (effectiveTemperature != null) {
            request.put("temperature", effectiveTemperature);
        }
        if (maxTokens != null) {
            request.put("max_tokens", maxTokens);
        }
        return request;
    }

    /** Returns the calls recorded since the previous drain and forgets them. */
    public synchronized List<RecordedLlmCall> drain() {
        List<RecordedLlmCall> snapshot = new ArrayList<>(calls);
        calls.clear();
        return snapshot;
    }

    private static long elapsedMillis(long startedAtNanos) {
        return Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
    }

    private static int tokens(Map<String, Integer> usage, String key) {
        if (usage == null) {
            return 0;
        }
        Integer value = usage.get(key);
        return value == null ? 0 : value;
    }

    private synchronized void record(RecordedLlmCall call) {
        calls.add(call);
    }
}
