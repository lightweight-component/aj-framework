package com.ajaxjs.framework.mvc.filter;

import com.ajaxjs.util.log.Trace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class TracedTaskExecutorTest {
    private final Map<String, String> original = MDC.getCopyOfContextMap();
    private final BlockingQueue<Map<String, String>> restored = new LinkedBlockingQueue<>();
    private final TracedTaskExecutor pool = new TracedTaskExecutor() {
        @Override
        protected void afterExecute(Runnable task, Throwable error) {
            // 在装饰器退出后、下一次任务安装 MDC 之前检查真实工作线程。
            var context = MDC.getCopyOfContextMap();
            restored.add(context == null ? Map.of() : context);
            super.afterExecute(task, error);
        }
    };

    @BeforeEach
    void start() {
        MDC.clear();
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
    }

    @AfterEach
    void stop() {
        pool.shutdown();
        if (original == null)
            MDC.clear();
        else
            MDC.setContextMap(original);
    }

    @Test
    void executeCapturesCallerAtSubmissionAndIsolatesChanges() throws Exception {
        pool.initialize();
        var release = new CountDownLatch(1);
        var result = new CompletableFuture<Map<String, String>>();
        MDC.put(Trace.TRACE_KEY, "first");
        MDC.put("user", "alice");
        pool.execute(() -> {
            try {
                release.await();
                result.complete(MDC.getCopyOfContextMap());
                MDC.put("user", "worker");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result.completeExceptionally(e);
            }
        });
        MDC.put(Trace.TRACE_KEY, "second");
        release.countDown();
        assertEquals(Map.of(Trace.TRACE_KEY, "first", "user", "alice"), result.get(5, SECONDS));
        assertEquals(Map.of(), restored.poll(5, SECONDS));
        assertEquals(Map.of(Trace.TRACE_KEY, "second", "user", "alice"), MDC.getCopyOfContextMap());
    }

    @Test
    void failedRunnableCannotLeakIntoCallableOnSameThread() throws Exception {
        pool.initialize();
        var worker = new CompletableFuture<Thread>();
        MDC.put(Trace.TRACE_KEY, "failed");
        Runnable failing = () -> {
            worker.complete(Thread.currentThread());
            assertEquals("failed", MDC.get(Trace.TRACE_KEY));
            MDC.put("secret", "first-task");
            throw new IllegalStateException("failed task");
        };
        var future = pool.submit(failing);
        var failure = assertThrows(ExecutionException.class, () -> future.get(5, SECONDS));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(Map.of(), restored.poll(5, SECONDS));

        MDC.clear();
        String trace = pool.submit(() -> {
            assertSame(worker.get(5, SECONDS), Thread.currentThread());
            assertNull(MDC.get("secret"));
            return MDC.get(Trace.TRACE_KEY);
        }).get(5, SECONDS);
        assertNotNull(trace);
        assertFalse(trace.isBlank());
        assertNotEquals("failed", trace);
        assertEquals(Map.of(), restored.poll(5, SECONDS));
        assertNull(MDC.get(Trace.TRACE_KEY));
    }

    @Test
    void callableRestoresExistingWorkerContextEvenOnFailure() throws Exception {
        pool.setThreadFactory(task -> new Thread(() -> {
            MDC.put("worker", "original");
            task.run();
        }));
        pool.initialize();
        MDC.put("user", "caller");
        Callable<Void> failing = () -> {
            assertNull(MDC.get("worker"));
            assertEquals("caller", MDC.get("user"));
            assertNotNull(MDC.get(Trace.TRACE_KEY));
            MDC.clear();
            throw new IllegalArgumentException("expected");
        };
        var future = pool.submit(failing);
        var failure = assertThrows(ExecutionException.class, () -> future.get(5, SECONDS));
        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertEquals(Map.of("worker", "original"), restored.poll(5, SECONDS));
        assertEquals(Map.of("user", "caller"), MDC.getCopyOfContextMap());
    }

    @Test
    void customDecoratorDoesNotReplaceTracePropagation() throws Exception {
        pool.setTaskDecorator(task -> () -> {
            MDC.put("decorated", "yes");
            task.run();
        });
        pool.initialize();
        MDC.put(Trace.TRACE_KEY, "caller");
        var result = pool.submit(MDC::getCopyOfContextMap);
        assertEquals(Map.of(Trace.TRACE_KEY, "caller", "decorated", "yes"), result.get(5, SECONDS));
        assertEquals(Map.of(), restored.poll(5, SECONDS));
    }

    @Test
    void tasksWithoutCallerTraceGetDistinctIds() throws Exception {
        pool.initialize();
        Callable<String> trace = () -> MDC.get(Trace.TRACE_KEY);
        String first = pool.submit(trace).get(5, SECONDS);
        String second = pool.submit(trace).get(5, SECONDS);
        assertNotNull(first);
        assertNotNull(second);
        assertNotEquals(first, second);
    }
}
