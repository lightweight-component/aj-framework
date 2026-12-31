package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.model.BusinessException;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private static void assertFailure(ResponseResultWrapper<Void> result, String code, String message) {
        assertEquals(0, result.getStatus());
        assertEquals(code, result.getErrorCode());
        assertEquals(message, result.getMessage());
        assertNull(result.getData());
    }

    private static MethodArgumentNotValidException invalid(BeanPropertyBindingResult errors) throws Exception {
        var parameter = new MethodParameter(Api.class.getDeclaredMethod("submit", Input.class), 0);
        return new MethodArgumentNotValidException(parameter, errors);
    }

    @Test
    void mergesDistinctValidationMessagesWithoutRejectedValues() throws Exception {
        var errors = new BeanPropertyBindingResult(new Input(1), "input");
        errors.addError(new FieldError("input", "age", "secret", false, null, null, "年龄无效"));
        errors.addError(new ObjectError("input", "年龄无效"));
        errors.addError(new ObjectError("input", " "));
        errors.addError(new ObjectError("input", null));
        errors.addError(new ObjectError("input", "信息不完整"));

        assertFailure(handler.handleValidation(request, response, invalid(errors)), "400", "年龄无效；信息不完整");
    }

    @Test
    void fallsBackWhenValidationMessagesAreBlank() throws Exception {
        var errors = new BeanPropertyBindingResult(new Input(1), "input");
        errors.addError(new ObjectError("input", " "));
        assertFailure(handler.handleValidation(request, response, invalid(errors)), "400", "请求字段校验失败。");
    }

    @Test
    void recordsOriginalBusinessExceptionOnlyOnLoggedRequest() {
        var error = new BusinessException("用户名已存在");
        error.setErrCode("USER_EXISTS");
        error.initCause(new IllegalStateException("SQL details"));
        request.setAttribute(RequestLogger.START_TIME_ATTRIBUTE, System.nanoTime());

        assertFailure(handler.handleBusiness(request, response, error), "USER_EXISTS", "用户名已存在");
        assertSame(error, request.getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE));
        var silent = new MockHttpServletRequest();
        handler.handleBusiness(silent, response, error);
        assertNull(silent.getAttribute(RequestLogger.EXCEPTION_ATTRIBUTE));
    }

    @Test
    void suppliesMissingBusinessCodeAndMessage() {
        var error = new BusinessException(" ");
        error.setErrCode(null);
        assertFailure(handler.handleBusiness(request, response, error), "400", "业务处理失败。");
    }

    @Test
    void hidesArgumentDetails() {
        assertFailure(handler.handleBadRequest(request, response, new IllegalArgumentException("secret")), "400", "请求参数错误。");
    }

    @Test
    void hidesSecurityDetails() {
        assertFailure(handler.handleForbidden(request, response, new SecurityException("secret")), "403", "无权访问。");
    }

    @Test
    void preservesMvcStatusAndAllowHeader() {
        var error = new HttpRequestMethodNotSupportedException("POST", List.of("GET", "HEAD"));
        assertFailure(handler.handleException(request, response, error), "405", "请求处理失败。");
        assertEquals(405, response.getStatus());
        assertEquals("GET, HEAD", response.getHeader("Allow"));
    }

    @Test
    void hidesUnexpectedFailureEvenWhenCauseIsAnArgumentError() {
        var error = new IllegalStateException("SQL details", new IllegalArgumentException("secret"));
        assertFailure(handler.handleException(request, response, error), "500", "服务器内部错误，请稍后重试。");
        assertEquals(500, response.getStatus());
    }

    @ResponseStatus(code = HttpStatus.CONFLICT, reason = "版本冲突")
    static class Conflict extends IllegalArgumentException {
    }

    @ResponseStatus(value = HttpStatus.SERVICE_UNAVAILABLE, reason = "internal")
    static class Unavailable extends RuntimeException {
    }

    @Test
    void annotatedServerErrorHidesInternalReason() {
        assertFailure(handler.handleException(request, response, new Unavailable()), "503", "服务器内部错误，请稍后重试。");
        assertEquals(503, response.getStatus());
    }

    @Test
    void annotationOverridesSpecificHandlerDefault() throws Exception {
        MockMvcBuilders.standaloneSetup(new Api()).setControllerAdvice(handler).build()
                .perform(get("/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("409"))
                .andExpect(jsonPath("$.message").value("版本冲突"));
    }

    record Input(int age) {
    }

    @RestController
    static class Api {
        @GetMapping("/conflict")
        void conflict() {
            throw new Conflict();
        }

        @PostMapping("/submit")
        void submit(@RequestBody Input input) {
        }

        @GetMapping("/age")
        void age(@RequestParam("age") int age) {
        }
    }

    @Test
    void mvcRoutesMalformedJsonAndTypeMismatchToBadRequestHandler() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new Api()).setControllerAdvice(handler)
                .alwaysExpect(status().isBadRequest())
                .alwaysExpect(jsonPath("$.errorCode").value("400"))
                .alwaysExpect(jsonPath("$.message").value("请求参数错误。"))
                .build();

        mvc.perform(post("/submit").contentType(MediaType.APPLICATION_JSON).content("{"));
        mvc.perform(get("/age").param("age", "invalid"));
    }
}
