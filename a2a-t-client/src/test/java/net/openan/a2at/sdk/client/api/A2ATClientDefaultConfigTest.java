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

package net.openan.a2at.sdk.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class A2ATClientDefaultConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void noArgConstructorUsesProcessEnvironmentWhenDefaultFileIsMissing() throws Exception {
        assertFalse(Files.exists(tempDir.resolve(".env")));
        Path output = tempDir.resolve("client-child.log");
        Process process = childProcess(output).start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        String log = Files.exists(output) ? Files.readString(output) : "";

        assertTrue(finished, "Child JVM did not finish:\n" + log);
        assertEquals(0, process.exitValue(), log);
    }

    @Test
    void explicitEmptyApiKeyInDefaultFileDoesNotFallBackToProcessEnvironment() throws Exception {
        Files.writeString(
                tempDir.resolve(".env"),
                "A2AT_LLM_PROVIDER=openai\n"
                        + "A2AT_LLM_MODEL=file-model\n"
                        + "A2AT_LLM_API_KEY=\n");
        Path output = tempDir.resolve("client-empty-key-child.log");
        Process process = childProcess(output).start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        String log = Files.exists(output) ? Files.readString(output) : "";

        assertTrue(finished, "Child JVM did not finish:\n" + log);
        assertTrue(process.exitValue() != 0, log);
        assertTrue(log.contains("apiKey"), log);
        assertFalse(log.contains("offline-test-key"), log);
    }

    private ProcessBuilder childProcess(Path output) {
        String executable =
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        ProcessBuilder builder = new ProcessBuilder(
                java.toString(),
                "-cp",
                System.getProperty("java.class.path"),
                EnvironmentOnlyClientMain.class.getName());
        builder.directory(tempDir.toFile());
        builder.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT)
                .startsWith("A2AT_"));
        builder.environment().put("A2AT_LLM_PROVIDER", "openai");
        builder.environment().put("A2AT_LLM_MODEL", "offline-construction-test");
        builder.environment().put("A2AT_LLM_API_KEY", "offline-test-key");
        builder.environment().put("A2AT_LLM_BASE_URL", "http://127.0.0.1:9/v1");
        builder.redirectErrorStream(true);
        builder.redirectOutput(output.toFile());
        return builder;
    }

    public static final class EnvironmentOnlyClientMain {
        private EnvironmentOnlyClientMain() {}

        public static void main(String[] args) {
            new A2ATClient();
        }
    }
}
