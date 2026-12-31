package com.ajaxjs.framework.mvc;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ajaxjs.framework.model.BusinessException;
import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.framework.mvc.filter.TraceXFilter;
import com.ajaxjs.util.log.Trace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

class RequestLoggerTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogger.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new UnifiedResponseAdviceTest.Api(), new LogApi())
            .setControllerAdvice(new ResponseLogAdvice(), new UnifiedResponseAdvice(JsonMapper.builder().build()), new GlobalExceptionHandler())
            .addFilters(new TraceXFilter()).addInterceptors(new RequestLogger()).build();

    @RestController
    static class LogApi {
        @GetMapping("/manual-wrapper")
        ResponseResultWrapper<Integer> manualWrapper() {
            return new ResponseResultWrapper<Integer>().setStatus(1).setData(18);
        }

        @GetMapping("/custom-trace")
        ResponseResultWrapper<Integer> customTrace() {
            return ResponseResultWrapper.success(18).setTraceId("custom");
        }

        @BizAction("异步查询")
        @GetMapping("/async")
        Callable<Integer> async() {
            return () -> 18;
        }

        @BizAction("测试异常")
        @GetMapping("/failure")
        String fail() {
            throw new IllegalArgumentException("bad input");
        }

        @GetMapping("/business")
        String business() {
            BusinessException error = new BusinessException("用户名已存在");
            error.setErrCode("USER_EXISTS");
            error.initCause(new IllegalStateException("SQL details"));
            throw error;
        }

        @GetMapping("/system")
        String system() {
            throw new IllegalStateException("SQL details");
        }

        @GetMapping("/default-business")
        String defaultBusiness() {
            throw new BusinessException("业务失败");
        }

        @GetMapping("/async-failure")
        Callable<Integer> asyncFailure() {
            return () -> {
                throw new SecurityException("internal");
            };
        }
    }

    @BeforeEach
    void start() {
        events.start();
        logger.addAppender(events);
        MDC.put("caller", "outer");
    }

    @AfterEach
    void stop() {
        logger.detachAppender(events);
        events.stop();
        MDC.clear();
    }

    private String completion() {
        assertEquals(2, events.list.size(), () -> events.list.toString());
        String message = events.list.get(1).getFormattedMessage();
        assertTrue(message.contains("Request Completion"), message);
        assertTrue(message.contains("Execution Time") && message.contains("ms"), message);
        assertEquals(Map.of("caller", "outer"), MDC.getCopyOfContextMap());
        return message;
    }

    @Test
    void recordsWrappedStringAndClearsAttributes() throws Exception {
        mvc.perform(get("/name").header("x-trace", "test-trace"))
                .andExpect(jsonPath("$.traceId").value("test-trace"))
                .andExpect(jsonPath("$.data").value("张\"三"))
                .andExpect(result -> assertNull(result.getRequest().getAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE)));
        String message = completion();
        assertTrue(message.contains("test-trace") && message.contains("操作成功"), message);
        assertTrue(message.contains("\"data\":\"张\\\"三\""), message);
    }

    @Test
    void logsResultsThatBypassWrapping() throws Exception {
        mvc.perform(get("/pure")).andExpect(content().string("OK"));
        assertTrue(completion().contains("Response Result: \"OK\""));

        events.list.clear();
        mvc.perform(get("/entity")).andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("张三"));
        assertTrue(completion().contains("Response Result: {\"name\":\"张三\"}"));
    }

    @Test
    void recordsHandledExceptionBeforeCleanup() throws Exception {
        mvc.perform(get("/failure").header("x-trace", "error-trace"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("400"))
                .andExpect(jsonPath("$.message").value("请求参数错误。"))
                .andExpect(jsonPath("$.traceId").value("error-trace"))
                .andExpect(result -> assertNull(result.getRequest().getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE)))
                .andExpect(jsonPath("$.status").value(0));
        String message = completion();
        assertTrue(message.contains("测试异常") && message.contains("IllegalArgumentException")
                && message.contains("请求参数错误。"), message);
    }

    @Test
    void logsOnceAcrossAsyncDispatch() throws Exception {
        var pending = mvc.perform(get("/async")).andExpect(request().asyncStarted()).andReturn();
        assertEquals(1, events.list.size());
        assertEquals(Map.of("caller", "outer"), MDC.getCopyOfContextMap());
        var completed = mvc.perform(asyncDispatch(pending)).andExpect(jsonPath("$.data").value(18));
        String message = completion();
        assertTrue(message.contains("异步查询"), message);
        String trace = events.list.get(0).getFormattedMessage().lines().filter(line -> line.contains("TraceId"))
                .findFirst().orElseThrow().split("TraceId:")[1].trim().split("\\s+")[0];
        assertTrue(trace.length() > 10 && message.contains(trace), message);
        completed.andExpect(jsonPath("$.traceId").value(trace));
    }

    @Test
    void silentRequestStillRestoresContext() throws Exception {
        mvc.perform(get("/age").param("silent_log", "true")).andExpect(jsonPath("$.data").value(18))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        assertTrue(events.list.isEmpty());
        assertEquals(Map.of("caller", "outer"), MDC.getCopyOfContextMap());
    }

    @Test
    void fillsOnlyMissingTraceIdsOnExistingWrappers() throws Exception {
        mvc.perform(get("/manual-wrapper").header("x-trace", "request-id"))
                .andExpect(jsonPath("$.traceId").value("request-id"));
        mvc.perform(get("/custom-trace").header("x-trace", "request-id"))
                .andExpect(jsonPath("$.traceId").value("custom"));
    }

    @Test
    void reusedThreadDoesNotCarryFailureIntoNextRequest() throws Exception {
        // 两次同步派发共用当前线程，中间不清理 MDC 或执行测试的 teardown。
        mvc.perform(get("/failure").header("x-trace", "first-trace"))
                .andExpect(status().isBadRequest());
        String first = completion();
        assertTrue(first.contains("IllegalArgumentException") && first.contains("first-trace"), first);
        events.list.clear();

        mvc.perform(get("/age"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(1))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        String second = completion();
        assertFalse(second.contains("Exception:") || second.contains("first-trace")
                || second.contains("测试异常") || second.contains("请求参数错误"), second);
    }

    @Test
    void silentFailureDoesNotLeakEvenWithoutTraceFilter() throws Exception {
        MockMvc withoutFilter = MockMvcBuilders.standaloneSetup(new LogApi())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new RequestLogger()).build();

        withoutFilter.perform(get("/default-business").param("silent_log", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("400"))
                .andExpect(result -> assertNull(result.getRequest().getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE)));
        assertTrue(events.list.isEmpty());

        withoutFilter.perform(get("/manual-wrapper")).andExpect(status().isOk());
        String second = completion();
        assertFalse(second.contains("Exception:"), second);
    }

    @Test
    void preservesBusinessErrorWithCause() throws Exception {
        mvc.perform(get("/business"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("USER_EXISTS"))
                .andExpect(jsonPath("$.message").value("用户名已存在"));
        assertTrue(completion().contains("BusinessException"));
    }

    @Test
    void hidesSystemErrorDetails() throws Exception {
        mvc.perform(get("/system"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("500"))
                .andExpect(jsonPath("$.message").value("服务器内部错误，请稍后重试。"));
        assertTrue(completion().contains("IllegalStateException"));
    }

    @Test
    void keepsMvcStatusAndHeaders() throws Exception {
        mvc.perform(post("/failure"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"))
                .andExpect(jsonPath("$.errorCode").value("405"));
    }

    @Test
    void recordsFailureOnAsyncDispatch() throws Exception {
        var pending = mvc.perform(get("/async-failure")).andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(pending))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("403"))
                .andExpect(result -> assertNull(result.getRequest().getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE)));
        assertTrue(completion().contains("SecurityException"));
    }

    @Test
    void skipsDownloadBody() throws Exception {
        mvc.perform(get("/file")).andExpect(status().isOk());
        assertFalse(completion().contains("Response Result"));
    }

    @Test
    void cleansUpWhenChainThrows() {
        MDC.clear();
        assertThrows(IOException.class, () -> new TraceXFilter().doFilter(new MockHttpServletRequest("GET", "/"),
                new MockHttpServletResponse(), (req, resp) -> {
                    assertNotNull(MDC.get(Trace.TRACE_KEY));
                    throw new IOException();
                }));
        assertNull(MDC.get(Trace.TRACE_KEY));
    }
}
