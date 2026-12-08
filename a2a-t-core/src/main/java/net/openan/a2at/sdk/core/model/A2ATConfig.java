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

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import net.openan.a2at.sdk.core.exception.ConfigFileNotFoundException;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * Unified SDK configuration entry point. Configuration comes from a `.env` file and same-named OS environment
 * variables, with file values taking precedence. The no-argument loader uses an optional `.env` in the process working
 * directory; an explicitly supplied file must exist.
 *
 * @since 2026-06
 */
public record A2ATConfig(PromptRuntimeConfig prompt, LlmConfig llm, InputLimitConfig inputLimits) {

    /**
     * Returns the default `.env` path in the process working directory.
     *
     * @return absolute normalized default configuration path
     */
    public static @NonNull Path defaultEnvPath() {
        return Path.of(".env").toAbsolutePath().normalize();
    }

    /**
     * Loads unified SDK configuration from OS environment variables and the optional default `.env` file.
     *
     * @return unified SDK config
     */
    public static @NonNull A2ATConfig load() {
        return load(null, defaultEnvPath(), System.getenv());
    }

    /**
     * Loads unified SDK configuration from OS environment variables and one explicit `.env` file. File values,
     * including explicit empty values, override same-named environment variables.
     *
     * @param envPath caller-supplied `.env` file path; the file must exist
     * @return unified SDK config
     */
    public static @NonNull A2ATConfig load(@NonNull Path envPath) {
        Objects.requireNonNull(envPath, "envPath");
        return load(envPath, null, System.getenv());
    }

    static @NonNull A2ATConfig load(
            @Nullable Path envPath, @Nullable Path defaultPath, @NonNull Map<String, String> environment) {
        Objects.requireNonNull(environment, "environment");
        Path resolvedPath = envPath != null ? envPath : defaultPath != null ? defaultPath : defaultEnvPath();
        Map<String, String> values = new LinkedHashMap<>(environment);
        try {
            values.putAll(DotEnvConfigSource.load(resolvedPath, environment));
        } catch (ConfigFileNotFoundException exception) {
            if (envPath != null) {
                throw exception;
            }
        }
        return new A2ATConfig(
                PromptRuntimeConfig.fromMap(values), LlmConfig.fromMap(values), InputLimitConfig.fromMap(values));
    }

    /**
     * Resolves the relative prompt resource local root directory against the `.env` file location.
     *
     * <p>The returned config carries the local root as an absolute normalized path: a relative configured root is
     * resolved against the `.env` file parent, an absolute configured root is only normalized. An unset (null or blank)
     * local root is preserved as-is, since only {@code local_file} mode consumes the value (and enforces its presence
     * at assembly time).
     *
     * @param config unified SDK config as loaded from the `.env` file
     * @param envPath resolved `.env` file path the config was loaded from; a relative path is absolved against the
     *     current working directory before its parent is derived
     * @return config with the local root resolved to an absolute normalized path, or unchanged when the local root is
     *     unset (null or blank)
     */
    public static @NonNull A2ATConfig resolvePromptResourceLocalRootDir(
            @NonNull A2ATConfig config, @NonNull Path envPath) {
        String localRootDir = config.prompt().localRootDir();
        if (localRootDir == null || localRootDir.isBlank()) {
            return config;
        }
        Path localRootPath = Path.of(localRootDir);
        Path resolvedLocalRootPath = localRootPath.isAbsolute()
                ? localRootPath.normalize()
                : envBaseDir(envPath).resolve(localRootPath).toAbsolutePath().normalize();
        return new A2ATConfig(
                new PromptRuntimeConfig(
                        config.prompt().language(), config.prompt().sourceType(), resolvedLocalRootPath.toString()),
                config.llm(),
                config.inputLimits());
    }

    private static Path envBaseDir(Path envPath) {
        Path parent = envPath.toAbsolutePath().normalize().getParent();
        return parent != null ? parent : Path.of("").toAbsolutePath();
    }
}
