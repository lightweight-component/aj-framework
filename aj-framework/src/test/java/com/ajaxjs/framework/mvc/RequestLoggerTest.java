package com.ajaxjs.framework.mvc;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RequestLoggerTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogger.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new UnifiedResponseAdviceTest.Api(), new LogApi())
            .setControllerAdvice(new UnifiedResponseAdvice(JsonMapper.builder().build()), new GlobalControllerExceptionHandler())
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
        Callable<Integer> async() { return () -> 18; }

        @BizAction("测试异常")
        @GetMapping("/failure")
        String fail() { throw new IllegalArgumentException("bad input"); }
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
        GlobalExceptionHandler.EXCEPTION_HOLDER.remove();
    }

    private String completion() {
        assertEquals(2, events.list.size(), () -> events.list.toString());
        String message = events.list.get(1).getFormattedMessage();
        assertTrue(message.contains("Request Completion"), message);
        assertTrue(message.contains("Execution Time") && message.contains("ms"), message);
        assertEquals(Map.of("caller", "outer"), MDC.getCopyOfContextMap());
        assertNull(GlobalExceptionHandler.EXCEPTION_HOLDER.get());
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
    }

    @Test
    void recordsHandledExceptionBeforeCleanup() throws Exception {
        mvc.perform(get("/failure").header("x-trace", "error-trace"))
                .andExpect(jsonPath("$.traceId").value("error-trace"))
                .andExpect(jsonPath("$.status").value(0));
        String message = completion();
        assertTrue(message.contains("测试异常") && message.contains("IllegalArgumentException")
                && message.contains("bad input"), message);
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
    void directExceptionResolverWritesTraceWithoutAdvice() throws Exception {
        var req = new MockHttpServletRequest("GET", "/error");
        req.addHeader("x-trace", "resolver-id");
        var resp = new MockHttpServletResponse();
        new TraceXFilter().doFilter(req, resp, (request, response) ->
                new GlobalExceptionHandler().resolveException(req, resp, null, new IllegalArgumentException("invalid")));
        assertEquals(400, resp.getStatus());
        var json = JsonMapper.builder().build().readTree(resp.getContentAsByteArray());
        assertEquals("resolver-id", json.get("traceId").asString());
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
                    IOException error = new IOException();
                    GlobalExceptionHandler.EXCEPTION_HOLDER.set(error);
                    throw error;
                }));
        assertNull(MDC.get(Trace.TRACE_KEY));
        assertNull(GlobalExceptionHandler.EXCEPTION_HOLDER.get());
    }
}
