package com.ajaxjs.framework.mvc;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.ajaxjs.framework.mvc.annotation.PureOutput;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = TomcatResponseLogTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
                "aj.request-log.enabled=true", "aj.unified-response.enabled=false", "aj.global-exception-handler.enabled=true"})
@DirtiesContext
class TomcatResponseLogTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(Api.class)
    static class App {}

    @RestController
    static class Api {
        @GetMapping("/raw")
        Map<String, String> raw() {
            return Map.of("name", "first-user", "password", "raw-secret");
        }

        @PureOutput
        @GetMapping(value = "/json", produces = MediaType.APPLICATION_JSON_VALUE)
        String json() {
            return "{\"token\":\"json-secret\",\"id\":42}";
        }

        @GetMapping("/async")
        Callable<ResponseEntity<String>> async() {
            return () -> ResponseEntity.accepted().body("async-result");
        }

        @GetMapping("/failure")
        int failure() {
            throw new IllegalArgumentException("internal");
        }

        @GetMapping("/download")
        ResponseEntity<String> download() {
            return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=file.txt").body("file-data");
        }
    }

    @LocalServerPort
    int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogger.class);
    private final LinkedBlockingQueue<String> completions = new LinkedBlockingQueue<>();
    private final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            String message = event.getFormattedMessage();
            if (message.contains("Request Completion"))
                completions.add(message);
        }
    };

    @BeforeEach
    void start() {
        capture.start();
        logger.addAppender(capture);
    }

    @AfterEach
    void stop() {
        logger.detachAppender(capture);
        capture.stop();
    }

    private String get(String path, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        return response.body();
    }

    private String completion(String path) throws InterruptedException {
        String log = completions.poll(5, TimeUnit.SECONDS);
        assertNotNull(log);
        assertTrue(log.contains("GET " + path), log);
        return log;
    }

    @Test
    void logsUnwrappedObjectAndJsonStringWithoutLeakingSecretsOrChangingHttpBody() throws Exception {
        var raw = JsonMapper.builder().build().readTree(get("/raw", 200));
        assertEquals("raw-secret", raw.get("password").asString());
        assertFalse(raw.has("data"));
        String first = completion("/raw");
        assertTrue(first.contains("first-user") && first.contains("\"password\":\"******\""), first);
        assertFalse(first.contains("raw-secret") || first.contains("\"status\""), first);

        assertEquals("{\"token\":\"json-secret\",\"id\":42}", get("/json", 200));
        String second = completion("/json");
        assertTrue(second.contains("{\"token\":\"******\",\"id\":42}"), second);
        assertFalse(second.contains("first-user") || second.contains("json-secret"), second);
    }

    @Test
    void logsAsyncAndErrorOnceAndOmitsDownload() throws Exception {
        assertEquals("async-result", get("/async", 202));
        assertTrue(completion("/async").contains("async-result"));
        var error = JsonMapper.builder().build().readTree(get("/failure", 400));
        assertEquals("400", error.get("errorCode").asString());
        String log = completion("/failure");
        assertTrue(log.contains("\"errorCode\":\"400\"") && log.contains("IllegalArgumentException"), log);
        assertEquals("file-data", get("/download", 200));
        assertFalse(completion("/download").contains("Response Result"));
        assertTrue(completions.isEmpty());
    }
}
