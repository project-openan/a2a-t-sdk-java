package net.openan.a2at.sdk.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LLMClientConfigTest {

    @Test
    void storesResolvedDefaultLlmClientConfiguration() {
        LLMClientConfig config = new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                "sk-test",
                "https://api.example.test/v1",
                10,
                1024,
                0.2d,
                15.5d,
                300,
                100,
                true,
                false,
                false,
                "none");

        assertEquals("openai", config.provider());
        assertEquals("gpt-4o-mini", config.model());
        assertEquals("sk-test", config.apiKey());
        assertEquals("https://api.example.test/v1", config.baseUrl());
        assertEquals(10, config.historyWindow());
        assertEquals(1024, config.maxTokens());
        assertEquals(0.2d, config.temperature());
        assertEquals(15.5d, config.timeoutSeconds());
        assertEquals(true, config.disableSystemProxy());
        assertEquals(false, config.sslVerify());
        assertEquals(false, config.detailLogEnabled());
        assertEquals(300, config.sessionMaxTotal());
        assertEquals(100, config.sessionMaxPerProvider());
        assertEquals("none", config.reasoningEffort());
    }

    @Test
    void preservesNullValuedExtraBodyProperties() {
        Map<String, Object> extraBody = new LinkedHashMap<>();
        extraBody.put("nullable", null);
        extraBody.put("enabled", true);
        LLMClientConfig config = new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                "sk-test",
                "https://api.example.test/v1",
                10,
                1024,
                null,
                15.5d,
                300,
                100,
                false,
                true,
                false,
                null,
                extraBody,
                "json_schema",
                0);

        assertEquals(extraBody, config.extraBody());
        assertThrows(
                UnsupportedOperationException.class, () -> config.extraBody().put("other", true));
        extraBody.put("changed", true);
        assertEquals(false, config.extraBody().containsKey("changed"));
    }

    @Test
    void legacyConstructorDefaultsSslVerifyToTrue() {
        LLMClientConfig config = new LLMClientConfig(
                "openai",
                "gpt-4o-mini",
                "sk-test",
                "https://api.example.test/v1",
                10,
                1024,
                0.2d,
                15.5d,
                300,
                100,
                true,
                "none");

        assertEquals(true, config.sslVerify());
        assertEquals(false, config.detailLogEnabled());
    }
}
