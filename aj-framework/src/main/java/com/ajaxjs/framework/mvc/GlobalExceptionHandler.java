package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.model.BusinessException;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.validation.ObjectError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;

/**
 * 统一异常处理
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseResultWrapper<Void> handleValidation(HttpServletRequest request, MethodArgumentNotValidException error) {
        String message = error.getBindingResult().getAllErrors().stream()
                .map(ObjectError::getDefaultMessage)
                .filter(StringUtils::hasText)
                .distinct()
                .collect(Collectors.joining("；"));

        return failure(request, error, "400", StringUtils.hasText(message) ? message : "请求字段校验失败。");
    }

    @ExceptionHandler(BusinessException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseResultWrapper<Void> handleBusiness(HttpServletRequest request, BusinessException error) {
        String code = StringUtils.hasText(error.getErrCode()) ? error.getErrCode() : "400";
        return failure(request, error, code, StringUtils.hasText(error.getMessage()) ? error.getMessage() : "业务处理失败。");
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseResultWrapper<Void> handleBadRequest(HttpServletRequest request, Exception error) {
        return failure(request, error, "400", "请求参数错误。");
    }

    @ExceptionHandler(SecurityException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ResponseResultWrapper<Void> handleForbidden(HttpServletRequest request, SecurityException error) {
        return failure(request, error, "403", "无权访问。");
    }

    @ExceptionHandler(Exception.class)
    public ResponseResultWrapper<Void> handleException(HttpServletRequest request, HttpServletResponse response, Exception error) {
        int status = HttpStatus.INTERNAL_SERVER_ERROR.value();

        // 保留 MVC 的状态码以及 Allow、Accept 等协议响应头。
        if (error instanceof ErrorResponse mvcError) {
            status = mvcError.getStatusCode().value();
            mvcError.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
        }

        response.setStatus(status);

        if (status >= 500) {
            log.error("系统异常，请求地址：{}", request.getRequestURI(), error);
            return failure(request, error, String.valueOf(status), "服务器内部错误，请稍后重试。");
        }

        return failure(request, error, String.valueOf(status), "请求处理失败。");
    }

    private static ResponseResultWrapper<Void> failure(HttpServletRequest request, Exception error, String code, String message) {
        RequestLogger.saveException(request, error);

        return ResponseResultWrapper.fail(code, message);
    }
}
