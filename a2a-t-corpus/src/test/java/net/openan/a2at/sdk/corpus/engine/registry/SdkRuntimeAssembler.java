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

package net.openan.a2at.sdk.corpus.engine.registry;

import java.util.List;
import net.openan.a2at.sdk.client.prompt.assembly.DefaultA2ATClientBuilder;
import net.openan.a2at.sdk.client.prompt.orchestration.ClientPromptGenerationOrchestrator;
import net.openan.a2at.sdk.core.model.A2ATConfig;
import net.openan.a2at.sdk.core.model.InputLimitConfig;
import net.openan.a2at.sdk.core.model.LlmConfig;
import net.openan.a2at.sdk.core.model.PromptRuntimeConfig;
import net.openan.a2at.sdk.core.validation.ContentValidator;
import net.openan.a2at.sdk.corpus.engine.config.CorpusEnvConfig;
import net.openan.a2at.sdk.corpus.engine.llm.RecordingMeteredLlmClient;
import net.openan.a2at.sdk.llm.LLMClientConfig;
import net.openan.a2at.sdk.llm.providers.OpenAIClient;
import net.openan.a2at.sdk.negotiation.generation.NegotiationGenerationOrchestrator;
import net.openan.a2at.sdk.negotiation.generation.NegotiationGenerationOrchestratorBuilder;
import net.openan.a2at.sdk.server.assembly.DefaultA2ATServerBuilder;

/**
 * Assembles the SDK runtime the corpus exercises against.
 *
 * <p>Every component is produced by the production builders ({@code DefaultA2ATClientBuilder} /
 * {@code DefaultA2ATServerBuilder} / {@code NegotiationGenerationOrchestratorBuilder}); the sole test seam is the
 * {@link RecordingMeteredLlmClient} injected through the builder {@code llmClient(...)} injection point. The unified
 * {@link A2ATConfig} is constructed directly from the corpus test configuration (classpath prompt resources of the
 * configured language), so the module never touches production {@code A2AT_LLM_*} environment values.
 */
public final class SdkRuntimeAssembler {

    /** Fully assembled Task-T runtime with the single shared recording LLM client. */
    public record Runtime(
            RecordingMeteredLlmClient recorder,
            ClientPromptGenerationOrchestrator clientGeneration,
            ContentValidator taskValidator) {}

    /** Fully assembled Negotiation-T runtime with the single shared recording LLM client. */
    public record NegotiationRuntime(
            RecordingMeteredLlmClient recorder, NegotiationGenerationOrchestrator orchestrator) {}

    /** Fully assembled Notification-T runtime with the single shared recording LLM client. */
    public record NotificationRuntime(
            RecordingMeteredLlmClient recorder,
            ClientPromptGenerationOrchestrator clientGeneration,
            ContentValidator notificationValidator) {}

    private SdkRuntimeAssembler() {}

    private static RecordingMeteredLlmClient newRecorder(CorpusEnvConfig env) {
        LLMClientConfig llmClientConfig = new LLMClientConfig(
                env.provider(),
                env.model(),
                env.apiKey(),
                env.baseUrl(),
                10,
                env.maxTokens(),
                env.temperature(),
                env.timeoutSeconds(),
                300,
                100,
                false,
                null);
        return new RecordingMeteredLlmClient(new OpenAIClient(llmClientConfig), env.model(), env.temperature());
    }

    public static Runtime taskRuntime() {
        CorpusEnvConfig env = CorpusEnvConfig.load();
        RecordingMeteredLlmClient recorder = newRecorder(env);

        LlmConfig llmConfig = new LlmConfig(
                env.provider(),
                env.model(),
                env.apiKey(),
                env.baseUrl(),
                10,
                env.maxTokens(),
                env.temperature(),
                env.timeoutSeconds(),
                300,
                100,
                false,
                null,
                env.maxAttempts(),
                List.of());
        A2ATConfig config = new A2ATConfig(
                new PromptRuntimeConfig(env.language(), PromptRuntimeConfig.SOURCE_TYPE_CLASSPATH, null),
                llmConfig,
                new InputLimitConfig(InputLimitConfig.DEFAULT_MAX_TEXT_CHARS));

        ClientPromptGenerationOrchestrator clientGeneration = DefaultA2ATClientBuilder.builder()
                .config(config)
                .envPath(env.envPath())
                .llmClient(recorder)
                .buildPromptGenerationOrchestrator();
        ContentValidator taskValidator = DefaultA2ATServerBuilder.builder()
                .config(config)
                .envPath(env.envPath())
                .llmClient(recorder)
                .buildTaskContentValidator();

        return new Runtime(recorder, clientGeneration, taskValidator);
    }

    public static NegotiationRuntime negotiationRuntime() {
        CorpusEnvConfig env = CorpusEnvConfig.load();
        RecordingMeteredLlmClient recorder = newRecorder(env);

        NegotiationGenerationOrchestrator orchestrator = NegotiationGenerationOrchestratorBuilder.builder()
                .language(env.language())
                .llmClient(recorder)
                .maxAttempts(env.maxAttempts())
                .build();

        return new NegotiationRuntime(recorder, orchestrator);
    }

    public static ApiRegistry buildTaskRegistry(Runtime runtime) {
        ApiRegistry registry = new ApiRegistry();
        ClientApis.registerTaskApis(registry, runtime.clientGeneration());
        ServerApis.registerTaskApis(registry, runtime.taskValidator());
        return registry;
    }

    public static ApiRegistry buildNegotiationRegistry(NegotiationRuntime runtime) {
        ApiRegistry registry = new ApiRegistry();
        NegotiationApis.registerNegotiationApis(registry, runtime.orchestrator());
        return registry;
    }

    public static NotificationRuntime notificationRuntime() {
        CorpusEnvConfig env = CorpusEnvConfig.load();
        RecordingMeteredLlmClient recorder = newRecorder(env);

        LlmConfig llmConfig = new LlmConfig(
                env.provider(),
                env.model(),
                env.apiKey(),
                env.baseUrl(),
                10,
                env.maxTokens(),
                env.temperature(),
                env.timeoutSeconds(),
                300,
                100,
                false,
                null,
                env.maxAttempts(),
                List.of());
        A2ATConfig config = new A2ATConfig(
                new PromptRuntimeConfig(env.language(), PromptRuntimeConfig.SOURCE_TYPE_CLASSPATH, null),
                llmConfig,
                new InputLimitConfig(InputLimitConfig.DEFAULT_MAX_TEXT_CHARS));

        ClientPromptGenerationOrchestrator clientGeneration = DefaultA2ATClientBuilder.builder()
                .config(config)
                .envPath(env.envPath())
                .llmClient(recorder)
                .buildPromptGenerationOrchestrator();
        ContentValidator notificationValidator = DefaultA2ATServerBuilder.builder()
                .config(config)
                .envPath(env.envPath())
                .llmClient(recorder)
                .buildNotificationContentValidator();

        return new NotificationRuntime(recorder, clientGeneration, notificationValidator);
    }

    public static ApiRegistry buildNotificationRegistry(NotificationRuntime runtime) {
        ApiRegistry registry = new ApiRegistry();
        NotificationApis.registerNotificationApis(
                registry, runtime.clientGeneration(), runtime.notificationValidator());
        return registry;
    }
}
