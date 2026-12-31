package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.model.BusinessException;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.AnnotatedElementUtils;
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
 * 将 MVC 异常转换为 {@link ResponseResultWrapper}，并把已处理的异常交给请求日志。
 * 默认关闭，设置 {@code aj.global-exception-handler.enabled=true} 可开启统一异常处理。
 * <p>优先采用 {@link ErrorResponse} 的状态码和响应头，其次读取异常类型的 {@link ResponseStatus}。
 * 服务端错误仅在日志中保留异常详情。
 */
@Slf4j
@RestControllerAdvice
@ConditionalOnProperty(prefix = "aj.global-exception-handler", name = "enabled", havingValue = "true")
public class GlobalExceptionHandler {
    /**
     * 合并字段和对象的校验消息，去除空白和重复项。
     *
     * @param request  当前请求，用于关联完成日志
     * @param response 接收 HTTP 状态码和响应头的响应
     * @param error    MVC 捕获的异常
     * @return 不含业务数据的失败响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseResultWrapper<Void> handleValidation(HttpServletRequest request, HttpServletResponse response,
                                                        MethodArgumentNotValidException error) {
        String message = error.getBindingResult().getAllErrors().stream()
                .map(ObjectError::getDefaultMessage)
                .filter(StringUtils::hasText)
                .distinct()
                .collect(Collectors.joining("；"));

        return failure(request, response, error, HttpStatus.BAD_REQUEST, null,
                StringUtils.hasText(message) ? message : "请求字段校验失败。");
    }

    /**
     * 保留业务错误码，并将业务消息作为可公开的提示返回。
     *
     * @param request  当前请求，用于关联完成日志
     * @param response 接收 HTTP 状态码和响应头的响应
     * @param error    MVC 捕获的异常
     * @return 不含业务数据的失败响应
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseResultWrapper<Void> handleBusiness(HttpServletRequest request, HttpServletResponse response, BusinessException error) {
        return failure(request, response, error, HttpStatus.BAD_REQUEST, error.getErrCode(),
                StringUtils.hasText(error.getMessage()) ? error.getMessage() : "业务处理失败。");
    }

    /**
     * 处理参数类型不匹配、非法参数和无法读取的请求体，默认返回 400。
     *
     * @param request  当前请求，用于关联完成日志
     * @param response 接收 HTTP 状态码和响应头的响应
     * @param error    MVC 捕获的异常
     * @return 不含业务数据的失败响应
     */
    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    public ResponseResultWrapper<Void> handleBadRequest(HttpServletRequest request, HttpServletResponse response, Exception error) {
        return failure(request, response, error, HttpStatus.BAD_REQUEST, null, "请求参数错误。");
    }

    /**
     * 处理访问被拒绝的异常，默认返回 403。
     *
     * @param request  当前请求，用于关联完成日志
     * @param response 接收 HTTP 状态码和响应头的响应
     * @param error    MVC 捕获的异常
     * @return 不含业务数据的失败响应
     */
    @ExceptionHandler(SecurityException.class)
    public ResponseResultWrapper<Void> handleForbidden(HttpServletRequest request, HttpServletResponse response, SecurityException error) {
        return failure(request, response, error, HttpStatus.FORBIDDEN, null, "无权访问。");
    }

    /**
     * 处理其余异常。没有声明状态码的异常默认返回 500。
     *
     * @param request  当前请求，用于关联完成日志
     * @param response 接收 HTTP 状态码和响应头的响应
     * @param error    MVC 捕获的异常
     * @return 不含业务数据的失败响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseResultWrapper<Void> handleException(HttpServletRequest request, HttpServletResponse response, Exception error) {
        return failure(request, response, error, HttpStatus.INTERNAL_SERVER_ERROR, null, "请求处理失败。");
    }

    /**
     * 确定 HTTP 状态和业务错误码。状态码为 5xx 时记录异常并替换返回消息。
     *
     * @param request  当前请求
     * @param response 当前响应
     * @param error    原始异常
     * @param fallback 异常未指定状态码时的默认值
     * @param code     业务错误码，可为空
     * @param message  默认提示消息
     * @return 统一失败响应
     */
    private static ResponseResultWrapper<Void> failure(HttpServletRequest request, HttpServletResponse response,
                                                       Exception error, HttpStatus fallback, String code, String message) {
        RequestLogger.saveException(request, error);
        int status = fallback.value();

        if (error instanceof ErrorResponse mvcError) { // 保留 MVC 的状态码以及 Allow、Accept 等协议响应头
            status = mvcError.getStatusCode().value();
            mvcError.getHeaders().forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
        } else {
            ResponseStatus annotation = AnnotatedElementUtils.findMergedAnnotation(error.getClass(), ResponseStatus.class);

            if (annotation != null) {
                status = annotation.code().value();

                if (StringUtils.hasText(annotation.reason()))
                    message = annotation.reason();
            }
        }

        response.setStatus(status);

        if (status >= 500) {
            log.error("系统异常，请求地址：{}", request.getRequestURI(), error);
            message = "服务器内部错误，请稍后重试。";
        }

        return ResponseResultWrapper.fail(StringUtils.hasText(code) ? code : String.valueOf(status), message);
    }
}
