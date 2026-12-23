package org.slf4j.impl;

import com.immersivecinematics.immersive_cinematics.logging.Log4j2LoggerFactory;
import org.slf4j.ILoggerFactory;
import org.slf4j.spi.LoggerFactoryBinder;

/**
 * 1.12.2 专用 SLF4J 1.7 绑定入口。
 *
 * <p>1.12.2 Forge 不带 SLF4J，只带 log4j2 2.8.1；且 LaunchClassLoader 把 {@code org.apache.logging.}
 * 整体委托给父加载器、{@code org.slf4j.} 留在自身，官方 log4j-slf4j-impl 会因两个类加载器各加载一份
 * {@code org.slf4j.ILoggerFactory} 抛 IncompatibleClassChangeError。这里把绑定实现放在模组自身包
 * （与 {@code org.slf4j} 同一个 LaunchClassLoader），只让 log4j2 API 留在父加载器。</p>
 */
public final class StaticLoggerBinder implements LoggerFactoryBinder {

    /** 与打进模组 jar 的 slf4j-api 版本保持一致，避免 LoggerFactory 版本不匹配告警。 */
    public static final String REQUESTED_API_VERSION = "1.7.25";

    private static final StaticLoggerBinder SINGLETON = new StaticLoggerBinder();
    private final ILoggerFactory loggerFactory = new Log4j2LoggerFactory();

    private StaticLoggerBinder() {
    }

    public static StaticLoggerBinder getSingleton() {
        return SINGLETON;
    }

    @Override
    public ILoggerFactory getLoggerFactory() {
        return loggerFactory;
    }

    @Override
    public String getLoggerFactoryClassStr() {
        return Log4j2LoggerFactory.class.getName();
    }
}
