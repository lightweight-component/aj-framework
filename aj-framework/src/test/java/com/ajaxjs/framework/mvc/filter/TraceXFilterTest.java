package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.util.log.Trace;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TraceXFilterTest {
    private final TraceXFilter filter = new TraceXFilter();
    private Map<String, String> original;

    @BeforeEach
    void isolateMdc() {
        original = MDC.getCopyOfContextMap();
        MDC.clear();
    }

    @AfterEach
    void restoreMdc() {
        if (original == null)
            MDC.clear();
        else
            MDC.setContextMap(original);
    }

    private void dispatch(MockHttpServletRequest request, FilterChain chain) throws Exception {
        filter.doFilter(request, new MockHttpServletResponse(), chain);
    }

    private static void assertEmptyMdc() {
        var context = MDC.getCopyOfContextMap();
        assertTrue(context == null || context.isEmpty(), () -> "MDC 残留：" + context);
    }

    @Test
    void clearsAllRequestEntriesAfterSuccess() throws Exception {
        var request = new MockHttpServletRequest("GET", "/ok");
        request.addHeader("x-trace", "client-trace");
        dispatch(request, (req, resp) -> {
            assertEquals("client-trace", MDC.get(Trace.TRACE_KEY));
            MDC.put(Trace.BIZ_ACTION, "查询");
            MDC.put(Trace.ENABLE_OPERATION_LOG, "");
            MDC.put("custom", "request-only");
        });
        assertEmptyMdc();
    }

    @Test
    void restoresOverwrittenAndRemovedOuterEntriesAfterFailure() {
        var outer = Map.of(Trace.TRACE_KEY, "outer", "caller", "original");
        MDC.setContextMap(outer);
        var request = new MockHttpServletRequest("GET", "/failure");
        request.addHeader("x-trace", "inner");
        var failure = new IOException("chain failed");

        assertSame(failure, assertThrows(IOException.class, () -> dispatch(request, (req, resp) -> {
            assertEquals("inner", MDC.get(Trace.TRACE_KEY));
            MDC.remove("caller");
            MDC.put(Trace.BIZ_ACTION, "失败请求");
            throw failure;
        })));
        assertEquals(outer, MDC.getCopyOfContextMap());
    }

    @Test
    void optionsSkipsTraceCreationButStillCleansUp() throws Exception {
        var request = new MockHttpServletRequest("OPTIONS", "/preflight");
        request.addHeader("x-trace", "ignored");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, resp) -> {
            assertEmptyMdc();
            MDC.put("temporary", "preflight");
            resp.flushBuffer();
        });
        assertTrue(response.isCommitted());
        assertEmptyMdc();
    }

    @Test
    void asyncRedispatchReusesGeneratedTraceAndRestoresCaller() throws Exception {
        var request = new MockHttpServletRequest("GET", "/async");
        request.addHeader("x-trace", "  ");
        var first = new MockHttpServletResponse();
        filter.doFilter(request, first, (req, resp) ->
                first.setHeader("trace", MDC.get(Trace.TRACE_KEY)));
        String trace = first.getHeader("trace");
        assertNotNull(trace);
        assertFalse(trace.isBlank());
        assertEmptyMdc();

        request.setDispatcherType(DispatcherType.ASYNC);
        MDC.put("caller", "async-worker");
        dispatch(request, (req, resp) -> {
            assertEquals(trace, MDC.get(Trace.TRACE_KEY));
            MDC.put(Trace.BIZ_ACTION, "异步查询");
        });
        assertEquals(Map.of("caller", "async-worker"), MDC.getCopyOfContextMap());
    }

    @Test
    void failedRequestCannotPolluteNextTaskOnSameWorker() throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        try {
            // 两个独立任务之间不主动清理 MDC，异常由第一个任务捕获，避免线程池替换工作线程。
            Thread first = pool.submit(() -> {
                assertEmptyMdc();
                var request = new MockHttpServletRequest("GET", "/failure");
                request.addHeader("x-trace", "failed-trace");
                var failure = new IllegalStateException("failed");
                assertSame(failure, assertThrows(IllegalStateException.class, () -> dispatch(request, (req, resp) -> {
                    assertEquals("failed-trace", MDC.get(Trace.TRACE_KEY));
                    MDC.put(Trace.BIZ_ACTION, "失败请求");
                    MDC.put(Trace.ENABLE_OPERATION_LOG, "");
                    MDC.put("user", "first-user");
                    throw failure;
                })));
                return Thread.currentThread();
            }).get(5, TimeUnit.SECONDS);

            pool.submit(() -> {
                assertSame(first, Thread.currentThread());
                assertEmptyMdc();
                dispatch(new MockHttpServletRequest("GET", "/ok"), (req, resp) -> {
                    String trace = MDC.get(Trace.TRACE_KEY);
                    assertNotNull(trace);
                    assertFalse(trace.isBlank());
                    assertNotEquals("failed-trace", trace);
                    assertEquals(Map.of(Trace.TRACE_KEY, trace), MDC.getCopyOfContextMap());
                    MDC.put("user", "second-user");
                });
                assertEmptyMdc();
                return null;
            }).get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }
}
