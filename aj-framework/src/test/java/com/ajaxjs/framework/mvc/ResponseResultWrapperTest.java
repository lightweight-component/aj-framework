package com.ajaxjs.framework.mvc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResponseResultWrapperTest {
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
