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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.openan.a2at.sdk.core.exception.A2ATError;
import net.openan.a2at.sdk.core.exception.ConfigFileNotFoundException;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link DotEnvConfigSource}.
 *
 * <p>Tests cover the following scenarios:
 *
 * <ul>
 *   <li>Reading valid key/value pairs from .env files
 *   <li>Skipping comments and empty lines
 *   <li>Whitespace trimming around keys and values
 *   <li>Error handling for missing files
 *   <li>Maximum entries limit enforcement
 * </ul>
 *
 * @since 2026-06
 */
class DotEnvConfigSourceTest {

    /**
     * Verifies that {@link DotEnvConfigSource#load(Path)} correctly reads key/value pairs from a .env file, including
     * explicit empty values.
     *
     * <p>Scenario: A .env file contains valid entries and an empty value entry. Expected result: Every valid entry is
     * returned and the empty value remains present.
     *
     * @throws IOException if temp file creation fails
     */
    @Test
    void should_returnKeyValuePairsIncludingEmptyValues_When_envFileContainsValidEntries() throws IOException {
        Path envFile = Files.createTempFile("a2at-dotenv", ".env");
        Files.writeString(
                envFile,
                """
                A2AT_LANGUAGE=zh-CN
                EMPTY_VALUE=
                A2AT_LLM_MODEL=gpt-4.1
                """);

        Map<String, String> values = DotEnvConfigSource.load(envFile);

        assertEquals(Map.of("A2AT_LANGUAGE", "zh-CN", "EMPTY_VALUE", "", "A2AT_LLM_MODEL", "gpt-4.1"), values);
    }

    @Test
    void should_interpolateEnvironmentReferences_When_envFileContainsVariables() throws IOException {
        Path envFile = Files.createTempFile("a2at-dotenv-interpolation", ".env");
        Files.writeString(
                envFile,
                "A2AT_LLM_API_KEY=${A2AT_TEST_INTERPOLATED_KEY}\n"
                        + "A2AT_LLM_MODEL=${A2AT_TEST_UNDEFINED_VARIABLE}\n"
                        + "A2AT_TEST_FILE_LANGUAGE=zh-CN\n"
                        + "A2AT_LANGUAGE=${A2AT_TEST_FILE_LANGUAGE}\n");

        Map<String, String> values = DotEnvConfigSource.load(
                envFile,
                Map.of(
                        "A2AT_TEST_INTERPOLATED_KEY", "sk-interpolated",
                        "UNRELATED_ENVIRONMENT_VALUE", "must-not-be-returned"));

        assertEquals("sk-interpolated", values.get("A2AT_LLM_API_KEY"));
        assertEquals("", values.get("A2AT_LLM_MODEL"));
        assertEquals("zh-CN", values.get("A2AT_LANGUAGE"));
        assertEquals(4, values.size());
    }

    /**
     * Verifies that {@link DotEnvConfigSource#load(Path)} skips comment lines (starting with #) and blank lines.
     *
     * <p>Scenario: A .env file contains comments, blank lines, and valid entries. Expected result: Only valid entries
     * are returned; comments and blank lines are ignored.
     *
     * @throws IOException if temp file creation fails
     */
    @Test
    void should_skipCommentsAndEmptyLines_When_envFileContainsCommentsAndBlanks() throws IOException {
        Path envFile = Files.createTempFile("a2at-dotenv-comments", ".env");
        Files.writeString(
                envFile,
                """
                # This is a comment
                A2AT_LANGUAGE=en-US

                A2AT_LLM_PROVIDER=openai
                # Another comment
                """);

        Map<String, String> values = DotEnvConfigSource.load(envFile);

        assertEquals(Map.of("A2AT_LANGUAGE", "en-US", "A2AT_LLM_PROVIDER", "openai"), values);
    }

    /**
     * Verifies that {@link DotEnvConfigSource#load(Path)} trims whitespace around keys and values.
     *
     * <p>Scenario: A .env file contains entries with extra whitespace around keys and values. Expected result:
     * Whitespace is trimmed from both keys and values.
     *
     * @throws IOException if temp file creation fails
     */
    @Test
    void should_trimWhitespace_When_keysAndValuesHaveExtraSpaces() throws IOException {
        Path envFile = Files.createTempFile("a2at-dotenv-whitespace", ".env");
        Files.writeString(
                envFile,
                """
                A2AT_LANGUAGE   =   zh-CN
                A2AT_LLM_MODEL = gpt-4.1
                """);

        Map<String, String> values = DotEnvConfigSource.load(envFile);

        assertEquals(Map.of("A2AT_LANGUAGE", "zh-CN", "A2AT_LLM_MODEL", "gpt-4.1"), values);
    }

    /**
     * Verifies that {@link DotEnvConfigSource#load(Path)} throws {@link ConfigFileNotFoundException} when the specified
     * file does not exist.
     *
     * <p>Scenario: Attempt to load a non-existent file path. Expected result: ConfigFileNotFoundException is thrown.
     */
    @Test
    void should_throwConfigFileNotFoundException_When_fileDoesNotExist() {
        assertThrows(
                ConfigFileNotFoundException.class,
                () -> DotEnvConfigSource.load(Path.of("build", "missing", "config.env")));
    }

    /**
     * Verifies that {@link DotEnvConfigSource#load(Path)} throws {@link A2ATError} when the number of entries exceeds
     * the maximum limit (200).
     *
     * <p>Scenario: A .env file contains more than 200 valid entries. Expected result: A2ATError is thrown with message
     * indicating the limit was exceeded.
     *
     * @throws IOException if temp file creation fails
     */
    @Test
    void should_throwA2ATError_When_entriesExceedMaxLimit() throws IOException {
        Path envFile = Files.createTempFile("a2at-dotenv-max", ".env");
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 201; i++) {
            content.append("A2AT_KEY_").append(i).append("=value").append(i).append("\n");
        }
        Files.writeString(envFile, content.toString());

        A2ATError exception = assertThrows(A2ATError.class, () -> DotEnvConfigSource.load(envFile));

        assertEquals("Config file exceeds maximum allowed entries: 200", exception.getMessage());
    }
}
