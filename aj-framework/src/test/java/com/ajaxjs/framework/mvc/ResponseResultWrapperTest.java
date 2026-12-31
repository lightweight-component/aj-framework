package com.ajaxjs.framework.mvc;

import com.ajaxjs.util.log.Trace;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ResponseResultWrapperTest {
    @Test
    void automaticTraceIsReboundWithoutChangingCachedResponse() {
        String previous = MDC.get(Trace.TRACE_KEY);
        try {
            MDC.put(Trace.TRACE_KEY, "creation-request");
            Object data = new Object();
            var shared = ResponseResultWrapper.success(data, "共享数据");
            var first = shared.withRequestTraceId("first");
            var second = shared.withRequestTraceId("second");
            assertEquals("creation-request", shared.getTraceId());
            assertEquals("first", first.getTraceId());
            assertEquals("second", second.getTraceId());
            assertSame(data, second.getData());
            assertEquals("共享数据", second.getMessage());
            assertEquals(1, second.getStatus());
            assertNull(shared.withRequestTraceId(null).getTraceId());
            assertEquals("third", first.withRequestTraceId("third").getTraceId());
        } finally {
            if (previous == null)
                MDC.remove(Trace.TRACE_KEY);
            else
                MDC.put(Trace.TRACE_KEY, previous);
        }
    }

    @Test
    void explicitTraceWinsAndTrackingFlagIsNotSerialized() {
        var shared = ResponseResultWrapper.fail("GONE", "已删除").setTraceId("external");
        var result = shared.withRequestTraceId("current");
        assertEquals("external", result.getTraceId());
        assertFalse(JsonMapper.builder().build().valueToTree(result).has("explicitTraceId"));

        var fallback = shared.setTraceId(" ").withRequestTraceId("current");
        assertEquals("current", fallback.getTraceId());
        assertEquals(0, fallback.getStatus());
        assertEquals("GONE", fallback.getErrorCode());
        assertEquals("已删除", fallback.getMessage());
    }

    @Test
    void successKeepsDataAndDefaultMessage() {
        ResponseResultWrapper<Integer> result = ResponseResultWrapper.success(0);
        assertEquals(1, result.getStatus());
        assertEquals(0, result.getData());
        assertEquals("操作成功", result.getMessage());
        assertNull(result.getErrorCode());
    }

    @Test
    void successAcceptsCustomMessageAndChainedTraceId() {
        ResponseResultWrapper<String> result = ResponseResultWrapper.success("张三", "查询用户").setTraceId("abc");
        assertEquals("张三", result.getData());
        assertEquals("查询用户", result.getMessage());
        assertEquals("abc", result.getTraceId());
    }

    @Test
    void successWithoutData() {
        ResponseResultWrapper<Void> result = ResponseResultWrapper.success();
        assertEquals(1, result.getStatus());
        assertNull(result.getData());
    }

    @Test
    void failureKeepsErrorCodeAndMessage() {
        ResponseResultWrapper<Integer> result = ResponseResultWrapper.fail("USER_MISSING", "用户不存在");
        assertEquals(0, result.getStatus());
        assertEquals("USER_MISSING", result.getErrorCode());
        assertEquals("用户不存在", result.getMessage());
        assertNull(result.getData());
    }
}
