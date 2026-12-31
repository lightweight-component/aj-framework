package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.annotation.BizAction;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = TomcatThreadReuseTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
                "spring.threads.virtual.enabled=false"})
@DirtiesContext
class TomcatThreadReuseTest {
    record Completion(Thread thread, int clientPort, Object error, String action) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({Api.class, TraceXFilter.class, GlobalExceptionHandler.class, UnifiedResponseAdvice.class})
    static class App implements WebMvcConfigurer {
        final LinkedBlockingQueue<Completion> completed = new LinkedBlockingQueue<>();

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new RequestLogger());
            // afterCompletion 逆序执行，在 RequestLogger 清理请求属性之前取样。
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object handler, Exception ex) {
                    completed.add(new Completion(Thread.currentThread(), req.getRemotePort(),
                            req.getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE), MDC.get(Trace.BIZ_ACTION)));
                }
            });
        }

        Completion next() throws InterruptedException {
            Completion result = completed.poll(5, TimeUnit.SECONDS);
            assertNotNull(result, "未收到 MVC 完成回调");
            return result;
        }
    }

    @RestController
    static class Api {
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
