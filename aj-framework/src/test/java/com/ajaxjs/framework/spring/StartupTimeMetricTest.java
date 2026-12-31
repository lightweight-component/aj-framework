package com.ajaxjs.framework.spring;

import com.ajaxjs.framework.spring.statistics.StartupTimeMetric;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class StartupTimeMetricTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(StartupTimeMetric.class);

    @Test
    void disabledByDefault() {
        context.run(ctx -> assertThat(ctx).doesNotHaveBean(StartupTimeMetric.class));
    }

    @Test
    void disabledExplicitly() {
        context.withPropertyValues("aj.startup-time-metric.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(StartupTimeMetric.class));
    }

    @Test
    void enabledExplicitly() {
        context.withPropertyValues("aj.startup-time-metric.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(StartupTimeMetric.class));
    }
}
