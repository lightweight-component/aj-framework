package com.ajaxjs.framework.mvc;

import com.ajaxjs.framework.mvc.filter.RequestLogger;
import com.ajaxjs.framework.mvc.filter.TraceXFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UnifiedResponseConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({Api.class, UnifiedResponseAdvice.class, GlobalExceptionHandler.class, ResponseLogAdvice.class})
    static class Config {}

    @RestController
    static class Api {
        @GetMapping("/value")
        int value() { return 42; }

        @GetMapping("/failure")
        int failure() { throw new IllegalArgumentException(); }
    }

    private final WebApplicationContextRunner context = new WebApplicationContextRunner()
            .withUserConfiguration(Config.class)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build());

    @Test
    void bothDisabledByDefault() {
        context.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(UnifiedResponseAdvice.class).doesNotHaveBean(GlobalExceptionHandler.class);
            MockMvcBuilders.webAppContextSetup(ctx).build().perform(get("/value"))
                    .andExpect(content().string("42"));
        });
    }

    @Test
    void explicitlyEnabledWrapsResult() {
        context.withPropertyValues("aj.unified-response.enabled=true", "aj.global-exception-handler.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(GlobalExceptionHandler.class).doesNotHaveBean(ResponseLogAdvice.class);
            MockMvcBuilders.webAppContextSetup(ctx).build().perform(get("/value").requestAttr(RequestLogger.START_TIME_ATTRIBUTE, 1L))
                    .andExpect(jsonPath("$.data").value(42))
                    .andExpect(result -> assertThat(result.getRequest().getAttribute(RequestLogger.RESPONSE_RESULT_ATTRIBUTE)).isNull());
        });
    }

    @Test
    void disabledKeepsRawResultAndExceptionHandling() {
        context.withPropertyValues("aj.unified-response.enabled=false", "aj.global-exception-handler.enabled=true").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(UnifiedResponseAdvice.class);
            var mvc = MockMvcBuilders.webAppContextSetup(ctx).addFilters(new TraceXFilter(false)).build();
            mvc.perform(get("/value")).andExpect(content().string("42"));
            mvc.perform(get("/failure").header("x-trace", "error-trace"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("400"))
                    .andExpect(jsonPath("$.traceId").value("error-trace"));
        });
    }
}
