package com.ajaxjs.framework.spring;

import com.ajaxjs.framework.i18n.Inter18n;
import com.ajaxjs.framework.mvc.GlobalExceptionHandler;
import com.ajaxjs.framework.mvc.ResponseLogAdvice;
import com.ajaxjs.framework.mvc.UnifiedResponseAdvice;
import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.framework.mvc.filter.TraceXFilter;
import com.ajaxjs.framework.mvc.filter.TracedTaskExecutor;
import com.ajaxjs.framework.spring.statistics.StartupTimeMetric;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.task.ThreadPoolTaskExecutorBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.TimeZone;

/**
 * 显式导入框架组件，避免扫描使用方的控制器和配置类。
 */
@EnableAsync
@AutoConfiguration(before = TaskExecutionAutoConfiguration.class)
@Import({DiContextUtil.class, PrintBanner.class, StartupTimeMetric.class, Inter18n.class,
        GlobalExceptionHandler.class, UnifiedResponseAdvice.class})
@EnableConfigurationProperties(AjConfiguration.RequestLogProperties.class)
public class AjConfiguration {
    /**
     * 请求日志和 JSON 正文记录均默认关闭。
     *
     * @param enabled 是否注册请求日志拦截器
     * @param logBody 是否在启用日志时缓存并记录 JSON 请求正文
     */
    @ConfigurationProperties("aj.request-log")
    public record RequestLogProperties(boolean enabled, boolean logBody) {
    }

    /**
     * 链路追踪始终生效。只有请求日志需要正文时，过滤器才提前缓存 JSON。
     */
    @Bean
    public TraceXFilter traceXFilter(RequestLogProperties properties) {
        return new TraceXFilter(properties.enabled() && properties.logBody());
    }

    /**
     * MVC 异步结果由容器重新派发，写出响应前需要在该线程恢复请求的 TraceId。
     */
    @Bean
    public FilterRegistrationBean<TraceXFilter> traceXFilterRegistration(TraceXFilter filter) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);

        return registration;
    }

    /**
     * 使用 Spring Boot 的线程池配置，供 MVC 异步请求和默认的 @Async 任务共用。
     */
    @Bean(name = {"applicationTaskExecutor", "tracedTaskExecutor"})
    public TracedTaskExecutor tracedTaskExecutor(ThreadPoolTaskExecutorBuilder builder) {
        return builder.build(TracedTaskExecutor.class);
    }

    @Configuration(proxyBeanMethods = false)
    @Import(ResponseLogAdvice.class)
    @ConditionalOnProperty(prefix = "aj.request-log", name = "enabled", havingValue = "true")
    static class RequestLogConfiguration {
        @Bean
        RequestLogger requestLogger(RequestLogProperties properties) {
            return new RequestLogger(properties.logBody());
        }

        @Bean
        WebMvcConfigurer requestLogConfigurer(RequestLogger logger) {
            return new WebMvcConfigurer() {
                @Override
                public void addInterceptors(InterceptorRegistry registry) {
                    // 先开始计时，待业务拦截器逆序完成后再记录结果并清理请求属性。
                    registry.addInterceptor(logger).order(Ordered.HIGHEST_PRECEDENCE);
                }
            };
        }
    }

    /**
     * Jackson 映射时更改日期时区
     * 配置同理
     * <pre>{@code
     *  spring:
     *   jackson:
     *     time-zone: GMT+8
     * }</pre>
     */
    @Bean
    public JsonMapper jsonMapper() {
        return JsonMapper.builder()
                .defaultTimeZone(TimeZone.getTimeZone("Asia/Shanghai")) // 设置时区
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)   // 严格检测重复键
                .build();
    }
}
