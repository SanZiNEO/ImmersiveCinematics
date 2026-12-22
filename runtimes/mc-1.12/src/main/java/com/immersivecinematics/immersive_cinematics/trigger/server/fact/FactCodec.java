package com.immersivecinematics.immersive_cinematics.trigger.server.fact;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.Constants;

/**
 * 单条事实的 SNBT 编解码（v2 文件里的 {@code facts} 列表元素）。
 *
 * <p>只写非空字段：字符串维度为空不写、{@link FactResult#NONE} 不写、{@code scene} 为 null 不写；
 * {@code type} 与 {@code tick} 总是写。{@link #decode(NBTTagCompound)} 对未知类型返回 {@code null}，
 * 由调用方跳过（坏条目不应拖垮整份文件）。
 */
public final class FactCodec {

    private FactCodec() {}

    public static NBTTagCompound encode(Fact fact) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("type", fact.type().id());
        if (!fact.script().isEmpty()) {
            tag.setString("script", fact.script());
        }
        if (!fact.object().isEmpty()) {
            tag.setString("object", fact.object());
        }
        if (!fact.detail().isEmpty()) {
            tag.setString("detail", fact.detail());
        }
        if (!fact.instance().isEmpty()) {
            tag.setString("instance", fact.instance());
        }
        tag.setInteger("tick", fact.tick());
        if (fact.result() != FactResult.NONE) {
            tag.setString("result", fact.result().id());
        }
        FactScene scene = fact.scene();
        if (scene != null) {
            NBTTagCompound sceneTag = new NBTTagCompound();
            if (!scene.dimension().isEmpty()) {
                sceneTag.setString("dimension", scene.dimension());
            }
            if (!scene.biome().isEmpty()) {
                sceneTag.setString("biome", scene.biome());
            }
            sceneTag.setDouble("x", scene.x());
            sceneTag.setDouble("y", scene.y());
            sceneTag.setDouble("z", scene.z());
            tag.setTag("scene", sceneTag);
        }
        return tag;
    }

    /** 解码一条事实；未知 {@code type} 返回 {@code null}。缺失字段按空串 / 0 / NONE 处理。 */
    public static Fact decode(NBTTagCompound tag) {
        FactType type = FactType.byId(tag.getString("type"));
        if (type == null) {
            return null;
        }
        FactScene scene = null;
        if (tag.hasKey("scene", Constants.NBT.TAG_COMPOUND)) {
            NBTTagCompound sceneTag = tag.getCompoundTag("scene");
            scene = new FactScene(
                    sceneTag.getString("dimension"),
                    sceneTag.getString("biome"),
                    sceneTag.getDouble("x"),
                    sceneTag.getDouble("y"),
                    sceneTag.getDouble("z"));
        }
        return new Fact(
                type,
                tag.getString("script"),
                tag.getString("object"),
                tag.getString("detail"),
                tag.getString("instance"),
                tag.getInteger("tick"),
                FactResult.byId(tag.getString("result")),
                scene);
    }
}
