package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.annotation.BizAction;
import com.ajaxjs.framework.mvc.annotation.PureOutput;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UnifiedResponseAdviceTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Api(), new RawApi())
            .setControllerAdvice(new UnifiedResponseAdvice(JsonMapper.builder().build()))
            .build();

    record Person(String name) {
    }

    @RestController
    static class Api {
        @GetMapping("/age")
        int age() {
            return 18;
        }

        @BizAction("查询用户")
        @GetMapping("/person")
        Person person() {
            return new Person("张三");
        }

        @GetMapping("/list")
        List<Person> list() {
            return List.of(person());
        }

        @BizAction(" ")
        @GetMapping("/name")
        String name() {
            return "张\"三";
        }

        @GetMapping("/null")
        Person missing() {
            return null;
        }

        @GetMapping("/null-string")
        String missingName() {
            return null;
        }

        @DeleteMapping("/delete")
        void deletePerson() {
        }

        @GetMapping("/wrapped")
        Object wrapped() {
            return ResponseResultWrapper.fail("400", "错误");
        }

        @PureOutput
        @GetMapping("/pure")
        String pure() {
            return "OK";
        }

        @GetMapping(value = "/text", produces = MediaType.TEXT_PLAIN_VALUE)
        String text() {
            return "plain";
        }

        @GetMapping("/attachment")
        String attachment(HttpServletResponse response) {
            response.setHeader("Content-Disposition", "attachment; filename=report.txt");
            return "report";
        }

        @ResponseStatus(HttpStatus.NOT_MODIFIED)
        @GetMapping("/cached")
        String cached() {
            return "cached";
        }

        @GetMapping("/entity")
        ResponseEntity<Person> entity() {
            return ResponseEntity.status(201).header("X-Test", "yes").body(person());
        }

        @GetMapping("/bytes")
        byte[] bytes() {
            return new byte[]{0, 1, -1};
        }

        @GetMapping("/file")
        Resource file() {
            return new ByteArrayResource(bytes());
        }

        @ResponseStatus(HttpStatus.NO_CONTENT)
        @GetMapping("/empty")
        void empty() {
        }

        @GetMapping("/manual")
        void manual(HttpServletResponse response) throws IOException {
            response.getWriter().write("manual");
        }

        @GetMapping("/wrapped-empty")
        ResponseResultWrapper<String> wrappedEmpty(HttpServletResponse response, @RequestParam("code") int code) {
            response.setStatus(code);
            return ResponseResultWrapper.success("must not be written");
        }
    }

    @PureOutput
    @RestController
    static class RawApi {
        @GetMapping("/raw")
        Person raw() {
            return new Person("张三");
        }
    }

    @Test
    void wrapsBusinessData() throws Exception {
        mvc.perform(get("/age")).andExpect(jsonPath("$.status").value(1))
                .andExpect(jsonPath("$.data").value(18));
        mvc.perform(get("/person")).andExpect(jsonPath("$.message").value("查询用户"))
                .andExpect(jsonPath("$.data.name").value("张三"));
        mvc.perform(get("/list")).andExpect(jsonPath("$.data[0].name").value("张三"));
    }

    @Test
    void stringIsWrittenAsJsonOnce() throws Exception {
        mvc.perform(get("/name")).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value("操作成功"))
                .andExpect(jsonPath("$.data").value("张\"三"));
    }

    @Test
    void respectsPlainTextNegotiation() throws Exception {
        mvc.perform(get("/name").accept("text/plain;charset=UTF-8")).andExpect(content().string("张\"三"));
        mvc.perform(get("/name").accept(MediaType.APPLICATION_JSON)).andExpect(jsonPath("$.data").value("张\"三"));
    }

    @Test
    void wrapsNullAndVoid() throws Exception {
        for (var request : List.of(get("/null"), get("/null-string"), delete("/delete")))
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(1))
                    .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void preservesExistingFailure() throws Exception {
        mvc.perform(get("/wrapped")).andExpect(jsonPath("$.status").value(0))
                .andExpect(jsonPath("$.errorCode").value("400"));
    }

    @Test
    void skipsAnnotatedMethodsAndClasses() throws Exception {
        mvc.perform(get("/pure")).andExpect(content().string("OK"));
        mvc.perform(get("/text")).andExpect(content().string("plain"));
        mvc.perform(get("/raw")).andExpect(jsonPath("$.name").value("张三"))
                .andExpect(jsonPath("$.status").doesNotExist());
    }

    @Test
    void preservesResponseEntity() throws Exception {
        mvc.perform(get("/entity")).andExpect(status().isCreated()).andExpect(header().string("X-Test", "yes"))
                .andExpect(jsonPath("$.name").value("张三")).andExpect(jsonPath("$.status").doesNotExist());
    }

    @Test
    void preservesDownloads() throws Exception {
        mvc.perform(get("/attachment")).andExpect(content().string("report"));
        for (String path : List.of("/bytes", "/file"))
            mvc.perform(get(path)).andExpect(content().bytes(new byte[]{0, 1, -1}));
    }

    @Test
    void checksStatusBeforeSavingOrWritingExistingWrapper() throws Exception {
        for (int code : List.of(103, 204, 205, 304)) {
            mvc.perform(get("/wrapped-empty").param("code", String.valueOf(code))
                            .requestAttr(RequestLogger.START_TIME_ATTRIBUTE, 1L))
                    .andExpect(status().is(code))
                    .andExpect(content().string(""))
                    .andExpect(result -> assertNull(result.getRequest().getAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE)));
        }
    }

    @Test
    void leavesEmptyAndManualResponsesAlone() throws Exception {
        mvc.perform(get("/empty")).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(get("/cached")).andExpect(status().isNotModified()).andExpect(content().string(""));
        mvc.perform(get("/manual")).andExpect(content().string("manual"));
        mvc.perform(head("/age")).andExpect(content().string(""));
    }
}
