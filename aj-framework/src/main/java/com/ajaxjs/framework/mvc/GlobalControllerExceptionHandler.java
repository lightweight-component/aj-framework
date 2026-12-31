package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.model.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.stream.Collectors;

import static com.ajaxjs.framework.mvc.GlobalExceptionHandler.EXCEPTION_HOLDER;

@Slf4j
@ControllerAdvice
public class GlobalControllerExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseBody
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseResultWrapper<Void> handleValidation(MethodArgumentNotValidException error) {
        EXCEPTION_HOLDER.set(error);
        String message = error.getBindingResult().getAllErrors().stream()
                .map(ObjectError::getDefaultMessage)
                .filter(StringUtils::hasText)
                .distinct()
                .collect(Collectors.joining("；"));

        if (!StringUtils.hasText(message))
            message = "请求字段校验失败。";

        return ResponseResultWrapper.fail("400", message);
    }

    @ExceptionHandler(value = {Exception.class})
    @ResponseBody
    public Object exceptionHandler(HttpServletRequest request, Exception e) {
        log.warn("ERROR>>", e);
        log.info("未知异常，请求地址：{}, 错误信息：{}", request.getRequestURI(), e.getMessage());

        String errorCode;

        Throwable _ex = e.getCause() != null ? e.getCause() : e;
        String msg = _ex.getMessage();

        if (msg == null)
            msg = _ex.toString();

        EXCEPTION_HOLDER.set(_ex);

        if (_ex instanceof BusinessException) {
            BusinessException b = (BusinessException) _ex;
            errorCode = StringUtils.hasText(b.getErrCode()) ? b.getErrCode() : "500";
//        }
//        else if (_ex instanceof ICustomException) {
//            int errCode = ((ICustomException) _ex).getErrCode();
//            errorCode = String.valueOf(errCode);
//            resp.setStatus(errCode);
        } else if (_ex instanceof IllegalArgumentException) {// 客户端请求参数错误
            errorCode = "400";
//            resp.setStatus(HttpStatus.BAD_REQUEST.value());
        } else if (_ex instanceof SecurityException || _ex instanceof IllegalAccessError || _ex instanceof IllegalAccessException) {// 设置状态码
            errorCode = "403";
//            resp.setStatus(HttpStatus.FORBIDDEN.value());
        } else {
            errorCode = "500";
//            resp.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
        }

        return ResponseResultWrapper.fail(errorCode, msg);
    }
}
