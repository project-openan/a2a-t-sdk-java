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

package net.openan.a2at.sdk.core.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * Structured LLM runtime configuration resolved from unified SDK config.
 *
 * @since 2026-06
 */
@Slf4j
public record LlmConfig(
        String provider,
        String model,
        String apiKey,
        String baseUrl,
        int historyWindow,
        @Nullable Integer maxTokens,
        @Nullable Double temperature,
        @Nullable Double timeoutSeconds,
        int sessionMaxTotal,
        int sessionMaxPerProvider,
        boolean disableSystemProxy,
        boolean sslVerify,
        boolean detailLogEnabled,
        @Nullable String reasoningEffort,
        @Nullable Map<String, Object> extraBody,
        String responseFormat,
        int timeoutRetries,
        int maxAttempts,
        List<String> parseErrors) {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static final int DEFAULT_MAX_TOKENS = 16384;

    public static final String DEFAULT_RESPONSE_FORMAT = "json_schema";

    private static final int MAX_TIMEOUT_RETRIES = 5;

    private static final List<String> VALID_RESPONSE_FORMATS = List.of("json_object", "json_schema");

    private static final String DEFAULT_PROVIDER = "openai";

    private static final int DEFAULT_HISTORY_WINDOW = 10;

    private static final int DEFAULT_SESSION_MAX_TOTAL = 300;

    private static final int DEFAULT_SESSION_MAX_PER_PROVIDER = 100;

    public static final int DEFAULT_MAX_ATTEMPTS = 3;

    private static final int MAX_ATTEMPTS_LOWER_BOUND = 1;

    private static final int MAX_ATTEMPTS_UPPER_BOUND = 10;

    private static final String NON_NUMERIC_MESSAGE_FORMAT = "%s: non-numeric value '%s'";

    private static final String INVALID_BOOLEAN_MESSAGE_FORMAT = "%s: invalid boolean value '%s'";

    public LlmConfig {
        parseErrors = List.copyOf(parseErrors);
        if (extraBody != null) {
            extraBody = Collections.unmodifiableMap(new LinkedHashMap<>(extraBody));
        }
    }

    /** Constructor predating provider-specific structured-request options. */
    public LlmConfig(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            int historyWindow,
            @Nullable Integer maxTokens,
            @Nullable Double temperature,
            @Nullable Double timeoutSeconds,
            int sessionMaxTotal,
            int sessionMaxPerProvider,
            boolean disableSystemProxy,
            boolean sslVerify,
            boolean detailLogEnabled,
            @Nullable String reasoningEffort,
            int maxAttempts,
            List<String> parseErrors) {
        this(
                provider,
                model,
                apiKey,
                baseUrl,
                historyWindow,
                maxTokens,
                temperature,
                timeoutSeconds,
                sessionMaxTotal,
                sessionMaxPerProvider,
                disableSystemProxy,
                sslVerify,
                detailLogEnabled,
                reasoningEffort,
                null,
                DEFAULT_RESPONSE_FORMAT,
                0,
                maxAttempts,
                parseErrors);
    }

    /** Pre-{@code sslVerify} signature kept for binary compatibility; TLS peer verification stays enabled. */
    public LlmConfig(
            String provider,
            String model,
            String apiKey,
            String baseUrl,
            int historyWindow,
            @Nullable Integer maxTokens,
            @Nullable Double temperature,
            @Nullable Double timeoutSeconds,
            int sessionMaxTotal,
            int sessionMaxPerProvider,
            boolean disableSystemProxy,
            @Nullable String reasoningEffort,
            int maxAttempts,
            List<String> parseErrors) {
        this(
                provider,
                model,
                apiKey,
                baseUrl,
                historyWindow,
                maxTokens,
                temperature,
                timeoutSeconds,
                sessionMaxTotal,
                sessionMaxPerProvider,
                disableSystemProxy,
                true,
                false,
                reasoningEffort,
                maxAttempts,
                parseErrors);
    }

    /**
     * Builds one LLM config from raw {@code .env} values.
     *
     * @param values raw config values
     * @return resolved LLM config
     */
    public static LlmConfig fromMap(Map<String, String> values) {
        List<String> parseErrors = new ArrayList<>();
        return new LlmConfig(
                StringUtils.defaultIfBlank(values.get(A2ATConfigKeys.Llm.PROVIDER), DEFAULT_PROVIDER),
                StringUtils.defaultIfBlank(values.get(A2ATConfigKeys.Llm.MODEL), ""),
                StringUtils.defaultIfBlank(values.get(A2ATConfigKeys.Llm.API_KEY), ""),
                StringUtils.defaultIfBlank(values.get(A2ATConfigKeys.Llm.BASE_URL), ""),
                parseInt(
                        values.get(A2ATConfigKeys.Llm.HISTORY_WINDOW),
                        A2ATConfigKeys.Llm.HISTORY_WINDOW,
                        DEFAULT_HISTORY_WINDOW,
                        parseErrors),
                parseMaxTokens(values.get(A2ATConfigKeys.Llm.MAX_TOKENS), parseErrors),
                parseOptionalNumeric(
                        values.get(A2ATConfigKeys.Llm.TEMPERATURE),
                        A2ATConfigKeys.Llm.TEMPERATURE,
                        parseErrors,
                        Double::parseDouble),
                parseOptionalNumeric(
                        values.get(A2ATConfigKeys.Llm.TIMEOUT_SECONDS),
                        A2ATConfigKeys.Llm.TIMEOUT_SECONDS,
                        parseErrors,
                        Double::parseDouble),
                parseInt(
                        values.get(A2ATConfigKeys.Llm.SESSION_MAX_TOTAL),
                        A2ATConfigKeys.Llm.SESSION_MAX_TOTAL,
                        DEFAULT_SESSION_MAX_TOTAL,
                        parseErrors),
                parseInt(
                        values.get(A2ATConfigKeys.Llm.SESSION_MAX_PER_PROVIDER),
                        A2ATConfigKeys.Llm.SESSION_MAX_PER_PROVIDER,
                        DEFAULT_SESSION_MAX_PER_PROVIDER,
                        parseErrors),
                parseBoolean(
                        values.get(A2ATConfigKeys.Llm.DISABLE_SYSTEM_PROXY),
                        A2ATConfigKeys.Llm.DISABLE_SYSTEM_PROXY,
                        false,
                        parseErrors),
                parseBoolean(
                        values.get(A2ATConfigKeys.Llm.SSL_VERIFY), A2ATConfigKeys.Llm.SSL_VERIFY, true, parseErrors),
                parseBoolean(
                        values.get(A2ATConfigKeys.Llm.DETAIL_LOG_ENABLED),
                        A2ATConfigKeys.Llm.DETAIL_LOG_ENABLED,
                        false,
                        parseErrors),
                parseReasoningEffort(values.get(A2ATConfigKeys.Llm.REASONING_EFFORT)),
                parseExtraBody(values.get(A2ATConfigKeys.Llm.EXTRA_BODY), parseErrors),
                parseResponseFormat(values.get(A2ATConfigKeys.Llm.RESPONSE_FORMAT), parseErrors),
                parseTimeoutRetries(values.get(A2ATConfigKeys.Llm.TIMEOUT_RETRIES), parseErrors),
                parseMaxAttempts(values.get(A2ATConfigKeys.Llm.MAX_ATTEMPTS)),
                parseErrors);
    }

    private static @Nullable Integer parseMaxTokens(String rawValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return DEFAULT_MAX_TOKENS;
        }
        String normalized = rawValue.trim();
        if ("none".equalsIgnoreCase(normalized) || "null".equalsIgnoreCase(normalized)) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(normalized);
            if (parsed <= 0) {
                parseErrors.add(A2ATConfigKeys.Llm.MAX_TOKENS + ": must be greater than zero, or 'none'/'null'");
                return null;
            }
            return parsed;
        } catch (NumberFormatException error) {
            parseErrors.add(String.format(NON_NUMERIC_MESSAGE_FORMAT, A2ATConfigKeys.Llm.MAX_TOKENS, normalized));
            return null;
        }
    }

    private static @Nullable Map<String, Object> parseExtraBody(String rawValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return null;
        }
        try {
            Map<String, Object> parsed = OBJECT_MAPPER.readValue(rawValue.trim(), new TypeReference<>() {});
            if (parsed != null) {
                return parsed;
            }
        } catch (JsonProcessingException | IllegalArgumentException error) {
            // The common parse error below deliberately avoids echoing provider-specific values.
        }
        parseErrors.add(A2ATConfigKeys.Llm.EXTRA_BODY + ": must be a JSON object");
        return null;
    }

    private static String parseResponseFormat(String rawValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return DEFAULT_RESPONSE_FORMAT;
        }
        String normalized = rawValue.trim().toLowerCase(java.util.Locale.ROOT);
        if (!VALID_RESPONSE_FORMATS.contains(normalized)) {
            parseErrors.add(A2ATConfigKeys.Llm.RESPONSE_FORMAT + ": must be one of " + VALID_RESPONSE_FORMATS);
            return DEFAULT_RESPONSE_FORMAT;
        }
        return normalized;
    }

    private static int parseTimeoutRetries(String rawValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return 0;
        }
        String normalized = rawValue.trim();
        try {
            int parsed = Integer.parseInt(normalized);
            if (parsed < 0 || parsed > MAX_TIMEOUT_RETRIES) {
                parseErrors.add(A2ATConfigKeys.Llm.TIMEOUT_RETRIES + ": must be between 0 and " + MAX_TIMEOUT_RETRIES);
                return 0;
            }
            return parsed;
        } catch (NumberFormatException error) {
            parseErrors.add(String.format(NON_NUMERIC_MESSAGE_FORMAT, A2ATConfigKeys.Llm.TIMEOUT_RETRIES, normalized));
            return 0;
        }
    }

    private static int parseMaxAttempts(String rawValue) {
        if (StringUtils.isBlank(rawValue)) {
            return DEFAULT_MAX_ATTEMPTS;
        }
        try {
            int parsed = Integer.parseInt(rawValue.trim());
            if (parsed < MAX_ATTEMPTS_LOWER_BOUND) {
                log.atWarn()
                        .log(
                                "LLM max attempts value is below the allowed minimum, clamped to bound. key={} raw_value={} clamped_value={}",
                                A2ATConfigKeys.Llm.MAX_ATTEMPTS,
                                rawValue.trim(),
                                MAX_ATTEMPTS_LOWER_BOUND);
                return MAX_ATTEMPTS_LOWER_BOUND;
            }
            if (parsed > MAX_ATTEMPTS_UPPER_BOUND) {
                log.atWarn()
                        .log(
                                "LLM max attempts value is above the allowed maximum, clamped to bound. key={} raw_value={} clamped_value={}",
                                A2ATConfigKeys.Llm.MAX_ATTEMPTS,
                                rawValue.trim(),
                                MAX_ATTEMPTS_UPPER_BOUND);
                return MAX_ATTEMPTS_UPPER_BOUND;
            }
            return parsed;
        } catch (NumberFormatException error) {
            log.atWarn()
                    .log(
                            "LLM max attempts value is not a valid integer, falling back to default. key={} raw_value={} default_value={}",
                            A2ATConfigKeys.Llm.MAX_ATTEMPTS,
                            rawValue.trim(),
                            DEFAULT_MAX_ATTEMPTS);
            return DEFAULT_MAX_ATTEMPTS;
        }
    }

    private static <T> T parseOptionalNumeric(
            String rawValue, String key, List<String> parseErrors, Function<String, T> parser) {
        if (StringUtils.isBlank(rawValue)) {
            return null;
        }
        try {
            return parser.apply(rawValue.trim());
        } catch (NumberFormatException error) {
            parseErrors.add(String.format(NON_NUMERIC_MESSAGE_FORMAT, key, rawValue.trim()));
            return null;
        }
    }

    private static int parseInt(String rawValue, String key, int defaultValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(rawValue.trim());
        } catch (NumberFormatException error) {
            parseErrors.add(String.format(NON_NUMERIC_MESSAGE_FORMAT, key, rawValue.trim()));
            return defaultValue;
        }
    }

    private static boolean parseBoolean(String rawValue, String key, boolean defaultValue, List<String> parseErrors) {
        if (StringUtils.isBlank(rawValue)) {
            return defaultValue;
        }
        String trimmed = rawValue.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        parseErrors.add(String.format(INVALID_BOOLEAN_MESSAGE_FORMAT, key, trimmed));
        return defaultValue;
    }

    private static String parseReasoningEffort(String rawValue) {
        if (StringUtils.isBlank(rawValue)) {
            return null;
        }
        return rawValue.trim();
    }
}
