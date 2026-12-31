package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.mvc.filter.BufferedRequestWrapper;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.framework.mvc.filter.TraceXFilter;
import com.ajaxjs.util.log.Trace;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.WebUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = TomcatThreadReuseTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
                "spring.threads.virtual.enabled=false", "aj.request-log.enabled=true",
                "aj.unified-response.enabled=true", "aj.global-exception-handler.enabled=true"})
@DirtiesContext
class TomcatThreadReuseTest {
    record Completion(Thread thread, int clientPort, Object error, String action) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(Api.class)
    static class App implements WebMvcConfigurer {
        final LinkedBlockingQueue<Completion> completed = new LinkedBlockingQueue<>();

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            // afterCompletion 逆序执行，在 RequestLogger 清理请求属性之前取样。
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object handler, Exception ex) {
                    completed.add(new Completion(Thread.currentThread(), req.getRemotePort(),
                            req.getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE), MDC.get(Trace.BIZ_ACTION)));
                }
            }).order(1);
        }

        Completion next() throws InterruptedException {
            Completion result = completed.poll(5, TimeUnit.SECONDS);
            assertNotNull(result, "未收到 MVC 完成回调");
            return result;
        }
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class Missing extends RuntimeException {
    }

    @RestController
    static class Api {
        @PostMapping("/log-mode")
        Map<String, Boolean> logMode(HttpServletRequest request, @RequestBody Map<String, Integer> input) {
            return Map.of("logging", request.getAttribute(RequestLogger.START_TIME_ATTRIBUTE) != null,
                    "cached", WebUtils.getNativeRequest(request, BufferedRequestWrapper.class) != null,
                    "received", input.get("value") == 42);
        }

        @GetMapping("/missing")
        String missing() {
            throw new Missing();
        }

        private final ResponseResultWrapper<String> shared = ResponseResultWrapper.success("shared");

        @GetMapping("/shared")
        ResponseResultWrapper<String> shared() {
            return shared;
        }

        @BizAction("失败请求")
        @GetMapping("/fail")
        String fail() {
            throw new IllegalArgumentException("bad input");
        }

        @GetMapping("/ok")
        int ok() {
            return 42;
        }
    }

    @Test
    void enablingLoggerAloneDoesNotCacheJson(ServletWebServerApplicationContext context) throws Exception {
        int port = context.getWebServer().getPort();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/log-mode"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"value\":42}")).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        context.getBean(App.class).next();
        var data = JsonMapper.builder().build().readTree(response.body()).get("data");
        assertTrue(data.get("logging").asBoolean());
        assertFalse(data.get("cached").asBoolean());
        assertTrue(data.get("received").asBoolean());
    }

    @Test
    void annotatedExceptionPreservesStatusAndTrace(ServletWebServerApplicationContext context) throws Exception {
        var server = assertInstanceOf(TomcatWebServer.class, context.getWebServer());
        long registrations = context.getServletContext().getFilterRegistrations().values().stream()
                .filter(registration -> TraceXFilter.class.getName().equals(registration.getClassName())).count();
        assertEquals(1, registrations);
        JsonNode result = get(server.getPort(), "/missing", 404, "missing-trace");
        assertEquals("404", result.get("errorCode").asString());
        assertEquals("missing-trace", result.get("traceId").asString());
        assertInstanceOf(Missing.class, context.getBean(App.class).next().error());
    }

    @Test
    void sharedResponseUsesEachRequestsOwnTrace(ServletWebServerApplicationContext context) throws Exception {
        var server = assertInstanceOf(TomcatWebServer.class, context.getWebServer());
        App app = context.getBean(App.class);
        JsonNode first = get(server.getPort(), "/shared", 200, "first-request");
        Completion firstCompletion = app.next();
        JsonNode second = get(server.getPort(), "/shared", 200, "second-request");
        assertSame(firstCompletion.thread(), app.next().thread());
        assertEquals("first-request", first.get("traceId").asString());
        assertEquals("second-request", second.get("traceId").asString());
        assertNull(context.getBean(Api.class).shared.getTraceId());
    }

    @Test
    void failureDoesNotLeakAcrossConnections(ServletWebServerApplicationContext context) throws Exception {
        var server = assertInstanceOf(TomcatWebServer.class, context.getWebServer());
        var protocol = (AbstractProtocol<?>) server.getTomcat().getConnector().getProtocolHandler();
        assertEquals(1, protocol.getMaxThreads());
        App app = context.getBean(App.class);

        JsonNode failure = get(server.getPort(), "/fail", 400, "failed-trace");
        assertEquals(0, failure.get("status").asInt());
        assertEquals("failed-trace", failure.get("traceId").asString());
        Completion first = app.next();
        assertInstanceOf(IllegalArgumentException.class, first.error());
        assertEquals("失败请求", first.action());

        JsonNode success = get(server.getPort(), "/ok", 200, null);
        Completion second = app.next();
        assertNotEquals(first.clientPort(), second.clientPort(), "两个请求应使用独立 TCP 连接");
        assertSame(first.thread(), second.thread(), "必须实际复用同一个 Tomcat 工作线程");
        assertNull(second.error());
        assertNull(second.action());
        assertEquals(1, success.get("status").asInt());
        assertEquals(42, success.get("data").asInt());
        String trace = success.get("traceId").asString();
        assertFalse(trace.isBlank());
        assertNotEquals("failed-trace", trace);
    }

    private static JsonNode get(int port, String path, int status, String trace) throws Exception {
        var url = URI.create("http://127.0.0.1:" + port + path).toURL();
        var connection = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        connection.setRequestProperty("Connection", "close");
        if (trace != null)
            connection.setRequestProperty("x-trace", trace);

        try {
            assertEquals(status, connection.getResponseCode());
            try (var body = status >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
                return JsonMapper.builder().build().readTree(body);
            }
        } finally {
            connection.disconnect();
        }
    }
}
