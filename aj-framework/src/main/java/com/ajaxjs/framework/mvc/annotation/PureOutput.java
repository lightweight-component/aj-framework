package com.ajaxjs.framework.mvc.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 直接输出原始返回值，跳过统一响应包装。
 * 适用于第三方回调、协议接口、特殊格式输出等场景
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface PureOutput {
}