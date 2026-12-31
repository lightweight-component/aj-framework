package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.util.RandomTools;
import com.ajaxjs.util.log.Trace;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Map;

/**
 * 将提交线程的 MDC 快照传播到线程池任务。缺少链路标识时为该任务生成标识，
 * 任务正常结束或抛出异常后均恢复工作线程原有的 MDC。
 */
public class TracedTaskExecutor extends ThreadPoolTaskExecutor {
    /**
     * 为执行和提交的任务安装 MDC 装饰器。
     */
    public TracedTaskExecutor() {
        super.setTaskDecorator(TracedTaskExecutor::trace);
    }

    // 业务自定义装饰器也在追踪上下文中运行，避免替换掉 MDC 传播逻辑。

    /**
     * 组合业务装饰器与 MDC 装饰器。业务装饰后的任务在提交方的追踪上下文中执行。
     *
     * @param decorator 应用于任务的业务装饰器
     */
    @Override
    public void setTaskDecorator(TaskDecorator decorator) {
        super.setTaskDecorator(task -> trace(decorator.decorate(task)));
    }

    /**
     * 在提交时复制 MDC，在执行时保存并恢复工作线程的上下文。
     *
     * @param task 原始任务或业务装饰后的任务
     * @return 带有独立 MDC 上下文的任务
     */
    private static Runnable trace(Runnable task) {
        Map<String, String> caller = MDC.getCopyOfContextMap();

        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();

            try {
                restore(caller);

                if (MDC.get(Trace.TRACE_KEY) == null)
                    MDC.put(Trace.TRACE_KEY, RandomTools.uuidV7());

                task.run();
            } finally {
                restore(previous);
            }
        };
    }

    /**
     * 替换当前线程的完整 MDC。
     *
     * @param context 待安装的快照，为 {@code null} 时清空当前上下文
     */
    private static void restore(Map<String, String> context) {
        if (context == null)
            MDC.clear();
        else
            MDC.setContextMap(context);
    }
}
