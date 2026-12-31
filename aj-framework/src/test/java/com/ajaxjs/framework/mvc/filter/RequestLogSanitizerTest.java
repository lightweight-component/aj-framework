package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.framework.mvc.ResponseResultWrapper;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RequestLogSanitizerTest {
    @Test
    void paramsMaskNestedKeysAndEscapeLineBreaks() {
        var params = Map.of("user.password", new String[]{"private"}, "a[0][access_token]", new String[]{"private"},
                "name", new String[]{"a", "b\r\nc"});
        String text = RequestLogSanitizer.params(params);
        assertFalse(text.contains("private"));
        assertTrue(text.contains("name=[a, b\\r\\nc]"));
        assertEquals("private", params.get("user.password")[0]);
    }

    @Test
    void appliesSameRulesToRequestAndResponseWithoutMutatingData() {
        var mapper = JsonMapper.builder().build();
        String json = "{\"items\":[{\"access_token\":\"secret\",\"Password\":\"secret\",\"id\":1}]}";
        var original = mapper.readTree(json);
        String expected = "{\"items\":[{\"access_token\":\"******\",\"Password\":\"******\",\"id\":1}]}";
        assertEquals(expected, RequestLogSanitizer.body(json));
        assertEquals(expected, RequestLogSanitizer.result(original));
        assertEquals(json, mapper.writeValueAsString(original));
        assertTrue(RequestLogSanitizer.body(json + " {}").contains("已省略"));
    }

    @Test
    void masksSerializedJsonWithAndWithoutWrapping() {
        String json = "{\"token\":\"hidden\",\"id\":42}";
        String masked = "{\"token\":\"******\",\"id\":42}";
        assertEquals(masked, RequestLogSanitizer.result(json));
        String wrapped = JsonMapper.builder().build().writeValueAsString(ResponseResultWrapper.success(json));
        String log = RequestLogSanitizer.result(wrapped);
        assertFalse(log.contains("hidden"));
        assertTrue(log.contains("\"data\":" + masked), log);
        assertTrue(RequestLogSanitizer.result("{\"token\":\"hidden\",").contains("已省略"));
    }

    @Test
    void logLimitsCountUtf8BytesIncludingEllipsis() {
        String text = "汉字😀".repeat(1200);
        assertLimited(RequestLogSanitizer.params(Map.of("name", new String[]{text})), 4096);
        assertLimited(RequestLogSanitizer.body("{\"text\":\"" + text + "\"}"), 8192);
        assertLimited(RequestLogSanitizer.result(ResponseResultWrapper.success(text)), 8192);
    }

    private static void assertLimited(String text, int max) {
        int length = text.getBytes(UTF_8).length;
        assertTrue(length <= max && length >= max - 3);
        assertTrue(text.endsWith("..."));
        assertFalse(text.contains("\uFFFD"));
    }

    @Test
    void stopsSerializingVeryLargeCollections() {
        AtomicInteger visited = new AtomicInteger();
        Iterable<String> values = () -> IntStream.range(0, 10000).mapToObj(i -> {
            visited.incrementAndGet();
            return "x".repeat(100);
        }).iterator();
        assertEquals("[响应过大，已省略]", RequestLogSanitizer.result(ResponseResultWrapper.success(values)));
        assertTrue(visited.get() < 10000);
    }

    @Test
    void serializationFailureDoesNotLogExceptionsOrRawData() {
        Object broken = new Object() {
            public String getValue() {
                throw new IllegalStateException("private");
            }
        };
        assertEquals("[响应无法序列化，已省略]", RequestLogSanitizer.result(broken));
    }
}
