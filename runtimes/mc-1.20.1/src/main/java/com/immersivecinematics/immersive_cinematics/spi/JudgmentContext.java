package com.immersivecinematics.immersive_cinematics.spi;

import net.minecraft.server.level.ServerPlayer;

/** The system and read-only evaluation inputs available to a registered judgment on this call. */
public sealed interface JudgmentContext {
    /** The evaluated player and the trigger's tick, motion samples and event window. */
    record Trigger(ServerPlayer player, TriggerEvalContext evaluation) implements JudgmentContext {}

    /** The current rule binding and the live facts of its playback instance. Clip id may be null. */
    record Rule(double clipLocalTime, String clipId, String bindingId, RuleFacts facts) implements JudgmentContext {}

    interface RuleFacts {
        /** True selects started; false selects completed, for the latest execution of the clip. */
        boolean clipFact(String clipId, boolean started);

        /** True selects action_completed; false selects succeeded, for the latest activation of the binding. */
        boolean ruleFact(String bindingId, boolean actionCompleted);
    }
}
