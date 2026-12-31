package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.filter.BufferedRequestWrapper;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.framework.mvc.filter.TraceXFilter;
import com.ajaxjs.framework.mvc.filter.TracedTaskExecutor;
import com.ajaxjs.util.log.Trace;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.Async;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = TomcatTraceAjConfigurationTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "spring.task.execution.thread-name-prefix=trace-test-"})
@DirtiesContext
class TomcatTraceAjConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({Api.class, Worker.class})
    static class App {}

    record Input(String name) {}
    record Result(String name, boolean cached, String trace, String thread) {}

    @RestController
    static class Api {
        @PostMapping("/trace")
        Callable<Result> trace(HttpServletRequest request, @RequestBody Input input) {
            boolean cached = WebUtils.getNativeRequest(request, BufferedRequestWrapper.class) != null;
            return () -> new Result(input.name(), cached, MDC.get(Trace.TRACE_KEY), Thread.currentThread().getName());
        }
    }

    static class Worker {
        @Async
        public CompletableFuture<Result> runAsync() {
            return CompletableFuture.completedFuture(new Result("", false, MDC.get(Trace.TRACE_KEY), Thread.currentThread().getName()));
        }
    }

    @Test
    void defaultMvcAsyncRequestHasTraceWithoutLoggingOrCaching(ServletWebServerApplicationContext context) throws Exception {
        assertTrue(context.getBeansOfType(RequestLogger.class).isEmpty());
        assertTrue(context.getBeansOfType(ResponseLogAdvice.class).isEmpty());
        assertTrue(context.getBeansOfType(UnifiedResponseAdvice.class).isEmpty());
        assertTrue(context.getBeansOfType(GlobalExceptionHandler.class).isEmpty());
        assertEquals(1, context.getBeansOfType(TraceXFilter.class).size());
        assertSame(context.getBean(TracedTaskExecutor.class), context.getBean("applicationTaskExecutor"));
        int port = context.getWebServer().getPort();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/trace"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").header("x-trace", "mvc-trace")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"张三\"}")).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        var data = JsonMapper.builder().build().readTree(response.body());
        assertFalse(data.has("data"));
        assertEquals("张三", data.get("name").asString());
        assertFalse(data.get("cached").asBoolean());
        assertEquals("mvc-trace", data.get("trace").asString());
        assertTrue(data.get("thread").asString().startsWith("trace-test-"));
    }

    @Test
    void asyncAnnotationUsesTracedExecutor(ServletWebServerApplicationContext context) throws Exception {
        String previous = MDC.get(Trace.TRACE_KEY);
        try {
            MDC.put(Trace.TRACE_KEY, "async-trace");
            var result = context.getBean(Worker.class).runAsync().get(5, TimeUnit.SECONDS);
            assertEquals("async-trace", result.trace());
            assertTrue(result.thread().startsWith("trace-test-"));
        } finally {
            if (previous == null)
                MDC.remove(Trace.TRACE_KEY);
            else
                MDC.put(Trace.TRACE_KEY, previous);
        }
    }
}
