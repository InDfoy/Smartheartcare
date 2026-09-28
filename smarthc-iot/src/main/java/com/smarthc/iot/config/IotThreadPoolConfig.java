package com.smarthc.iot.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.annotation.Resource;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 物联网设备数据异步处理线程池配置
 * <p>
 * 使用 JDK 原生 {@link ThreadPoolExecutor}，与项目原有的 Spring {@code ThreadPoolTaskExecutor}
 * 物理隔离，互不影响。所有核心参数均从 application.yml 读取。
 * 关键设计：
 * <ul>
 *     <li>拒绝策略采用 {@link ThreadPoolExecutor.CallerRunsPolicy}：队列满时由调用线程（消费线程）
 *         同步执行任务，保证消息不丢失；</li>
 *     <li>异步任务内部完整捕获异常，避免线程意外销毁。</li>
 * </ul>
 *
 * @author smarthc
 */
@Configuration
public class IotThreadPoolConfig {

    @Resource
    private IotProperties iotProperties;

    /**
     * 设备数据处理线程池
     *
     * @return ThreadPoolExecutor 实例
     */
    @Bean(name = "iotDeviceExecutor", destroyMethod = "shutdown")
    public ThreadPoolExecutor iotDeviceExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                iotProperties.getThreadPoolCoreSize(),
                iotProperties.getThreadPoolMaxSize(),
                iotProperties.getThreadPoolKeepAliveSeconds(),
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(iotProperties.getThreadPoolQueueCapacity()),
                new IotThreadFactory("iot-device-pool"),
                new ThreadPoolExecutor.CallerRunsPolicy());
        // 允许核心线程在空闲时超时回收，避免常驻资源浪费
        executor.allowCoreThreadTimeOut(false);
        return executor;
    }

    /**
     * 自定义线程工厂，统一线程命名，便于线上问题排查与监控
     */
    private static class IotThreadFactory implements ThreadFactory {

        private final AtomicInteger threadIndex = new AtomicInteger(0);

        private final String namePrefix;

        IotThreadFactory(String namePrefix) {
            this.namePrefix = namePrefix;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread thread = new Thread(r, namePrefix + "-" + threadIndex.incrementAndGet());
            // 非守护线程，保证异步任务执行完成
            thread.setDaemon(false);
            return thread;
        }
    }
}
