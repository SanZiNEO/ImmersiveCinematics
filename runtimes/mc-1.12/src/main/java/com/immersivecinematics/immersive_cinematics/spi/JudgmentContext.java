package com.immersivecinematics.immersive_cinematics.spi;

import net.minecraft.entity.player.EntityPlayerMP;

import java.util.Objects;

/** The system and read-only evaluation inputs available to a registered judgment on this call. */
public interface JudgmentContext {

    /** The evaluated player and the trigger's tick, motion samples and event window. */
    final class Trigger implements JudgmentContext {

        private final EntityPlayerMP player;
        private final TriggerEvalContext evaluation;

        public Trigger(EntityPlayerMP player, TriggerEvalContext evaluation) {
            this.player = player;
            this.evaluation = evaluation;
        }

        public EntityPlayerMP player() {
            return player;
        }

        public TriggerEvalContext evaluation() {
            return evaluation;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Trigger)) {
                return false;
            }
            Trigger that = (Trigger) other;
            return Objects.equals(player, that.player)
                    && Objects.equals(evaluation, that.evaluation);
        }

        @Override
        public int hashCode() {
            int result = Objects.hashCode(player);
            result = 31 * result + Objects.hashCode(evaluation);
            return result;
        }

        @Override
        public String toString() {
            return "Trigger[player=" + player + ", evaluation=" + evaluation + "]";
        }
    }

    /** The current rule binding and the live facts of its playback instance. Clip id may be null. */
    final class Rule implements JudgmentContext {

        private final double clipLocalTime;
        private final String clipId;
        private final String bindingId;
        private final RuleFacts facts;

        public Rule(double clipLocalTime, String clipId, String bindingId, RuleFacts facts) {
            this.clipLocalTime = clipLocalTime;
            this.clipId = clipId;
            this.bindingId = bindingId;
            this.facts = facts;
        }

        public double clipLocalTime() {
            return clipLocalTime;
        }

        public String clipId() {
            return clipId;
        }

        public String bindingId() {
            return bindingId;
        }

        public RuleFacts facts() {
            return facts;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Rule)) {
                return false;
            }
            Rule that = (Rule) other;
            return Double.compare(clipLocalTime, that.clipLocalTime) == 0
                    && Objects.equals(clipId, that.clipId)
                    && Objects.equals(bindingId, that.bindingId)
                    && Objects.equals(facts, that.facts);
        }

        @Override
        public int hashCode() {
            int result = Double.hashCode(clipLocalTime);
            result = 31 * result + Objects.hashCode(clipId);
            result = 31 * result + Objects.hashCode(bindingId);
            result = 31 * result + Objects.hashCode(facts);
            return result;
        }

        @Override
        public String toString() {
            return "Rule[clipLocalTime=" + clipLocalTime + ", clipId=" + clipId
                    + ", bindingId=" + bindingId + ", facts=" + facts + "]";
        }
    }

    interface RuleFacts {
        /** True selects started; false selects completed, for the latest execution of the clip. */
        boolean clipFact(String clipId, boolean started);

        /** True selects action_completed; false selects succeeded, for the latest activation of the binding. */
        boolean ruleFact(String bindingId, boolean actionCompleted);
    }
}
