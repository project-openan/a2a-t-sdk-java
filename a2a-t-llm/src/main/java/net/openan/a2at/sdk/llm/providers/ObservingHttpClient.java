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

package net.openan.a2at.sdk.llm.providers;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.core.RequestOptions;
import com.openai.core.http.HttpClient;
import com.openai.core.http.HttpRequest;
import com.openai.core.http.HttpRequestBody;
import com.openai.core.http.HttpResponse;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Delegating HTTP transport that observes repeatable JSON request bodies without changing the request. */
final class ObservingHttpClient implements HttpClient {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final HttpClient delegate;

    private final Consumer<Map<String, Object>> observer;

    ObservingHttpClient(HttpClient delegate, Consumer<Map<String, Object>> observer) {
        this.delegate = delegate;
        this.observer = observer;
    }

    @Override
    public HttpResponse execute(HttpRequest request, RequestOptions requestOptions) {
        observe(request);
        return delegate.execute(request, requestOptions);
    }

    @Override
    public CompletableFuture<HttpResponse> executeAsync(HttpRequest request, RequestOptions requestOptions) {
        observe(request);
        return delegate.executeAsync(request, requestOptions);
    }

    @Override
    public void close() {
        delegate.close();
    }

    private void observe(HttpRequest request) {
        @Nullable HttpRequestBody body = request.body();
        if (body == null || !body.repeatable() || !isJson(body.contentType())) {
            return;
        }
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            body.writeTo(output);
            Map<String, Object> decoded = OBJECT_MAPPER.readValue(output.toByteArray(), new TypeReference<>() {});
            if (decoded != null) {
                observer.accept(decoded);
            }
        } catch (Exception ignored) {
            // Observation must never consume, close, or prevent delivery of the real provider request.
        }
    }

    private static boolean isJson(@Nullable String contentType) {
        if (contentType == null) {
            return false;
        }
        String normalized = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "application/json".equals(normalized) || normalized.endsWith("+json");
    }
}
