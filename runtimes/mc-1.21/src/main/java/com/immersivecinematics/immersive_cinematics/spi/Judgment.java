package com.immersivecinematics.immersive_cinematics.spi;

import java.util.Map;

/** A predicate called on the server polling thread or the client's rule evaluation thread. */
@FunctionalInterface
public interface Judgment {
    /**
     * Evaluate one condition. Arguments are immutable, with defaults applied and numeric values
     * decoded as {@link Integer} or {@link Float}. Omitted optional arguments have no entry.
     * Implementations must not retain the context or mutate game/playback state.
     */
    boolean test(JudgmentContext context, Map<String, Object> arguments);
}
