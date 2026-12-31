package com.ajaxjs.framework.spring;

import com.ajaxjs.framework.mvc.filter.RequestLogger;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RequestLoggerOrderTest {
    static class Registry extends InterceptorRegistry {
        HandlerInterceptor[] ordered() {
            return getInterceptors().toArray(HandlerInterceptor[]::new);
        }
    }

    @RestController
    static class Api {
        @GetMapping("/order")
        String order() {
            return "ok";
        }
    }

    @Test
    void loggerPrecedesEvenAnEarlierRegisteredHighPriorityInterceptor() {
        var registry = new Registry();
        var other = new HandlerInterceptor() {};
        registry.addInterceptor(other).order(Ordered.HIGHEST_PRECEDENCE + 1);
        var logger = new RequestLogger(false);
        new AjConfiguration.RequestLogConfiguration().requestLogConfigurer(logger).addInterceptors(registry);

        assertArrayEquals(new HandlerInterceptor[]{logger, other}, registry.ordered());
    }

    @Test
    void loggerStartsBeforeBusinessAndCleansUpAfterBusinessCompletion() throws Exception {
        var registry = new Registry();
        var events = new ArrayList<String>();
        // 先注册普通拦截器，避免相同优先级时按注册顺序执行也能通过测试。
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                events.add("pre:" + (request.getAttribute(RequestLogger.START_TIME_ATTRIBUTE) != null));
                return true;
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
                events.add("completion:" + (request.getAttribute(RequestLogger.START_TIME_ATTRIBUTE) != null));
            }
        });
        new AjConfiguration.RequestLogConfiguration().requestLogConfigurer(new RequestLogger(false))
                .addInterceptors(registry);

        var mvc = MockMvcBuilders.standaloneSetup(new Api()).addInterceptors(registry.ordered()).build();
        var result = mvc.perform(get("/order")).andExpect(status().isOk()).andReturn();
        assertEquals(List.of("pre:true", "completion:true"), events);
        assertNull(result.getRequest().getAttribute(RequestLogger.START_TIME_ATTRIBUTE));
    }
}
