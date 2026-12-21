package com.immersivecinematics.immersive_cinematics.script.execution;

import com.immersivecinematics.immersive_cinematics.script.Clip;

import java.util.Objects;

/**
 * 一条显式执行依赖：{@code dependent} 按 {@code kind} 的语义等待 {@code prerequisite}。
 *
 * <p>只描述调用方声明的依赖边；不表示时间轴上的相邻关系，也不推断同轨后续片段。</p>
 */
public final class ExecutionDependency {

    private final Clip dependent;
    private final Clip prerequisite;
    private final DependencyKind kind;

    public ExecutionDependency(Clip dependent, Clip prerequisite, DependencyKind kind) {
        this.dependent = dependent;
        this.prerequisite = prerequisite;
        this.kind = kind;
    }

    public Clip dependent() {
        return dependent;
    }

    public Clip prerequisite() {
        return prerequisite;
    }

    public DependencyKind kind() {
        return kind;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ExecutionDependency)) {
            return false;
        }
        ExecutionDependency that = (ExecutionDependency) other;
        return Objects.equals(dependent, that.dependent)
                && Objects.equals(prerequisite, that.prerequisite)
                && kind == that.kind;
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(dependent);
        result = 31 * result + Objects.hashCode(prerequisite);
        result = 31 * result + Objects.hashCode(kind);
        return result;
    }

    @Override
    public String toString() {
        return "ExecutionDependency[dependent=" + dependent
                + ", prerequisite=" + prerequisite + ", kind=" + kind + "]";
    }
}
