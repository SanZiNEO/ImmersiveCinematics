package com.immersivecinematics.immersive_cinematics.logging;

import org.apache.logging.log4j.LogManager;
import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;

/** SLF4J {@link ILoggerFactory} 实现：每个 SLF4J logger 委托给同名 log4j2 logger。 */
public final class Log4j2LoggerFactory implements ILoggerFactory {

    @Override
    public Logger getLogger(String name) {
        return new Log4j2Slf4jLogger(LogManager.getLogger(name));
    }
}
