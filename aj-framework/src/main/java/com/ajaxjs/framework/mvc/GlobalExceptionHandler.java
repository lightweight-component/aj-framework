package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.model.BusinessException;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.util.CommonConstant;
import com.ajaxjs.util.JsonUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;

/**
 * 统一异常处理
 */
@Slf4j
//@Component
public class GlobalExceptionHandler implements HandlerExceptionResolver {
    /**
     * Let other knows there is an exception.
     */
    public static final ThreadLocal<Throwable> EXCEPTION_HOLDER = new ThreadLocal<>();

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse resp, Object handler, Exception ex) {
        log.warn("ERROR>>", ex);

        Throwable _ex = ex.getCause() != null ? ex.getCause() : ex;
        String msg = _ex.getMessage();

        if (msg == null)
            msg = _ex.toString();

        EXCEPTION_HOLDER.set(_ex);

        String errorCode;

        if (_ex instanceof BusinessException) {
            BusinessException b = (BusinessException) _ex;
            errorCode = StringUtils.hasText(b.getErrCode()) ? b.getErrCode() : "500";
            resp.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
//        }
//        else if (_ex instanceof ICustomException) {
//            int errCode = ((ICustomException) _ex).getErrCode();
//            errorCode = String.valueOf(errCode);
//            resp.setStatus(errCode);
        } else if (_ex instanceof IllegalArgumentException) {// 客户端请求参数错误
            errorCode = "400";
            resp.setStatus(HttpStatus.BAD_REQUEST.value());
        } else if (_ex instanceof SecurityException || _ex instanceof IllegalAccessError || _ex instanceof IllegalAccessException) {// 设置状态码
            errorCode = "403";
            resp.setStatus(HttpStatus.FORBIDDEN.value());
        } else {
            errorCode = "500";
            resp.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
        }

        ResponseResultWrapper<Void> resultWrapper = ResponseResultWrapper.fail(errorCode, javaValue2jsonValue(msg));
        resp.setCharacterEncoding(CommonConstant.UTF8); // 避免乱码
        resp.setHeader("Cache-Control", "no-cache, must-revalidate");
        resp.setContentType(MediaType.APPLICATION_JSON_VALUE); // 设置 ContentType

        try {
            resp.getWriter().write(JsonUtil.toJson(resultWrapper));
        } catch (IOException e) {
            log.warn("ERROR>>", e);
        }

        ModelAndView mav = new ModelAndView();
        mav.setViewName("error"); // 确保视图名有效
        mav.addObject("errorMessage", ex.getMessage());

        RequestLogger.saveResult(request, resultWrapper);

        return mav;
    }

    /**
     * 转义注释和缩进
     *
     * @param str JSON 字符串
     * @return 转换后的字符串
     */
    private static String javaValue2jsonValue(String str) {
        return str.replaceAll("\"", "\\\\\"").replaceAll("\t", "\\\\\t");
    }
}
