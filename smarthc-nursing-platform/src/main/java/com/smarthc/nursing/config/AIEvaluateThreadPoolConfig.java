package com.smarthc.nursing.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AI 评估异步线程池配置
 *
 * <p>设计说明：与 IoT 设备数据上报模块的线程池物理隔离，互不影响。核心参数全部配置化。</p>
 *
 * @author alexis
 */
@Configuration
@ConfigurationProperties(prefix = "ai.evaluate.thread-pool")
@Data
public class AIEvaluateThreadPoolConfig {

    /** 核心线程数 */
    private int corePoolSize = 2;

    /** 最大线程数 */
    private int maxPoolSize = 4;

    /** 队列容量 */
    private int queueCapacity = 100;

    /** 空闲线程存活时间（秒） */
    private int keepAliveSeconds = 60;

    @Bean(name = "aiEvaluateExecutor", destroyMethod = "shutdown")
    public ExecutorService aiEvaluateExecutor() {
        ThreadFactory threadFactory = new ThreadFactory() {
            private final AtomicInteger threadNumber = new AtomicInteger(1);

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ai-evaluate-" + threadNumber.getAndIncrement());
                t.setDaemon(false);
                return t;
            }
        };

        // 使用 CallerRunsPolicy：队列满时由提交线程（Tomcat 工作线程）同步执行，
        // 保证评估任务不丢失（宁可阻塞提交线程，也不丢弃任务）。
        return new ThreadPoolExecutor(
                corePoolSize,
                maxPoolSize,
                keepAliveSeconds,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                threadFactory,
                new ThreadPoolExecutor.CallerRunsPolicy());
    }
}
