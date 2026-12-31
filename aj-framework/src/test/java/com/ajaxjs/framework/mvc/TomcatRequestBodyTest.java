package com.ajaxjs.framework.mvc;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = TomcatRequestBodyTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
                "aj.request-log.enabled=true", "aj.request-log.log-body=true",
                "aj.unified-response.enabled=true", "aj.global-exception-handler.enabled=true"})
@DirtiesContext
class TomcatRequestBodyTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(Api.class)
    static class App implements WebMvcConfigurer {
        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            // 在 MVC 解析 @RequestBody 前标记顺序，防止日志被挪到参数绑定或请求完成阶段。
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    events.add("before-binding");
                    return true;
                }
            }).order(1);
        }

        @Bean
        Filter downstreamWrapper() {
            return (req, resp, chain) -> {
                var http = (HttpServletRequest) req;
                chain.doFilter(http.getHeader("X-Wrap") == null ? http : new HttpServletRequestWrapper(http), resp);
            };
        }
    }

    record Input(String name, String password) {
    }

    private static final ConcurrentLinkedQueue<Object> events = new ConcurrentLinkedQueue<>();
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @RestController
    static class Api {
        @PostMapping("/echo")
        Object echo(@RequestBody Input input) {
            return Map.of("account", input, "sessions", List.of(Map.of("access_token", "response-secret")));
        }

        @PostMapping("/submit")
        int submit(@RequestBody Input input) {
            events.add(input);
            return input.name().length() + input.password().length();
        }
    }

    @LocalServerPort
    int port;

    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogger.class);
    private final LinkedBlockingQueue<String> completions = new LinkedBlockingQueue<>();
    private final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            String message = event.getFormattedMessage();
            if (message.contains("Request Information"))
                events.add(message);
            if (message.contains("Request Completion") && message.contains("/echo"))
                completions.add(message);
        }
    };

    @BeforeEach
    void start() {
        events.clear();
        capture.start();
        logger.addAppender(capture);
    }

    @AfterEach
    void stop() {
        logger.detachAppender(capture);
        capture.stop();
    }

    private HttpResponse<String> send(boolean wrapped, String type, HttpRequest.BodyPublisher body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/submit?tenant=42&token=query-secret"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", type)
                .POST(body);
        if (wrapped)
            request.header("X-Wrap", "true");
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String submit(boolean wrapped, String type, String name, boolean chunked) throws Exception {
        String json = "{\"name\":\"" + name + "\",\"password\":\"hidden\"}";
        var body = chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)))
                : HttpRequest.BodyPublishers.ofString(json);
        var response = send(wrapped, type, body);
        assertEquals(200, response.statusCode(), response.body());
        String log = assertInstanceOf(String.class, events.remove());
        assertEquals("before-binding", events.remove());
        assertEquals(new Input(name, "hidden"), events.remove());
        assertTrue(events.isEmpty());
        assertTrue(log.contains("tenant=[42]"), log);
        assertFalse(log.contains("query-secret") || log.contains("hidden"), log);
        return log;
    }

    @Test
    void masksLogsButPreservesHttpPayload() throws Exception {
        String name = "visible";
        String log = echo(name, "token=query-secret");
        assertTrue(log.contains("visible") && log.contains("token=******"));
        assertTrue(log.contains("\"access_token\":\"******\""));
        assertFalse(log.contains("query-secret") || log.contains("body-secret") || log.contains("response-secret"));
    }

    @Test
    void limitsParamsBodyAndResultWithoutChangingTheResponse() throws Exception {
        String log = echo("中".repeat(3500) + "Y".repeat(300), "q=" + "x".repeat(5000) + "Z".repeat(300));
        assertFalse(log.contains("ZZZZ") || log.contains("YYYY"));
        assertTrue(log.contains("xxxx") && log.contains("中中"));
        assertFalse(log.contains("\uFFFD"));
    }

    private String echo(String name, String query) throws Exception {
        var mapper = JsonMapper.builder().build();
        var input = new Input(name, "body-secret");
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/echo?" + query))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(input))).build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var data = mapper.readTree(response.body()).get("data");
        assertEquals(input, mapper.treeToValue(data.get("account"), Input.class));
        assertEquals("response-secret", data.get("sessions").get(0).get("access_token").asString());
        String completion = completions.poll(5, TimeUnit.SECONDS);
        assertNotNull(completion);
        assertTrue(completion.contains("Response Result"));
        assertTrue(completion.contains("\"data\":{"), completion);
        return events.remove() + completion;
    }

    @Test
    void logsJsonBeforeController() throws Exception {
        String log = submit(false, "application/json;charset=UTF-8", "张三", false);
        assertTrue(log.contains("张三"), log);
        assertTrue(log.contains("\"password\":\"******\""), log);
    }

    @Test
    void logsJsonThroughDownstreamWrapper() throws Exception {
        String log = submit(true, "application/json", "李四", false);
        assertTrue(log.contains("李四"), log);
    }

    @Test
    void vendorJsonAndNextRequestHaveIndependentBodies() throws Exception {
        String first = submit(true, "application/vnd.ajaxjs+json", "first-user", false);
        assertTrue(first.contains("first-user"), first);
        String second = submit(false, "application/json", "second-user", false);
        assertTrue(second.contains("second-user") && !second.contains("first-user"), second);
    }

    @Test
    void truncatesOnlyTheLog() throws Exception {
        String log = submit(false, "application/json", "start" + "中".repeat(4000) + "end-of-name", false);
        assertTrue(log.contains("start") && log.contains("..."), log);
        assertFalse(log.contains("end-of-name") || log.contains("\uFFFD"), log);
    }

    @Test
    void oversizedAndChunkedBodiesReachControllerUnchanged() throws Exception {
        String large = submit(false, "application/json", "oversized-" + "x".repeat(1024 * 1024), false);
        assertFalse(large.contains("oversized-"));
        String chunked = submit(false, "application/json", "chunked-name", true);
        assertFalse(chunked.contains("chunked-name"));
    }

    @Test
    void malformedJsonIsNotLoggedAndStillReturnsBadRequest() throws Exception {
        var response = send(true, "application/json", HttpRequest.BodyPublishers.ofString("{\"password\":\"hidden\","));
        assertEquals(400, response.statusCode());
        String log = assertInstanceOf(String.class, events.remove());
        assertTrue(log.contains("已省略") && !log.contains("hidden"), log);
        assertEquals("before-binding", events.remove());
        assertTrue(events.isEmpty());
    }
}
