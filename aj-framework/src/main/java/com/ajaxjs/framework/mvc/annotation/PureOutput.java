package com.ajaxjs.framework.mvc.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 让标记的方法或类跳过 {@link com.ajaxjs.framework.mvc.UnifiedResponseAdvice} 的统一包装。
 * 适用于要求固定响应格式的第三方回调等接口。此注解不关闭请求日志或全局异常处理。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface PureOutput {
}
