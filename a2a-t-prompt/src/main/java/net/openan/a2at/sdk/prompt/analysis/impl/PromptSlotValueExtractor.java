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

package net.openan.a2at.sdk.prompt.analysis.impl;

import java.util.Map;
import net.openan.a2at.sdk.prompt.analysis.model.StructuredSlotExtractionResult;

/**
 * Shared slot extractor contract used by both client and server prompt-analysis flows.
 *
 * @since 2026-06
 */
@FunctionalInterface
public interface PromptSlotValueExtractor {

    /** Provider label used when an LLM invocation fails. Defaults to the implementation class name. */
    default String provider() {
        return getClass().getSimpleName();
    }

    /**
     * Extracts structured slot values from one normalized input string.
     *
     * @param userInput normalized input text
     * @param scenarioCode resolved scenario code
     * @param language prompt language
     * @return structured extraction result
     */
    StructuredSlotExtractionResult extractSlots(Object userInput, String scenarioCode, String language);

    /**
     * Extracts structured slot values with an optional data schema for schema-guided extraction.
     *
     * @param userInput normalized input text
     * @param scenarioCode resolved scenario code
     * @param language prompt language
     * @param dataSchema optional data schema map (field name to description)
     * @return structured extraction result
     */
    default StructuredSlotExtractionResult extractSlots(
            Object userInput, String scenarioCode, String language, Map<String, Object> dataSchema) {
        return extractSlots(userInput, scenarioCode, language);
    }
}
