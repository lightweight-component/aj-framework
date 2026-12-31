package com.ajaxjs.framework.mvc.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 为控制器方法指定业务操作名，供请求日志使用。
 * 统一包装普通成功响应时，非空白的操作名也会用作响应消息。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
public @interface BizAction {
    /**
     * 描述本次调用的业务意图。
     *
     * @return 业务操作名，例如“查询用户”
     */
    String value();
}
