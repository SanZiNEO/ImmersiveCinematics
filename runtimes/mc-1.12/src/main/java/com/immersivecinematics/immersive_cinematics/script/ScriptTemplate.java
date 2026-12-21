package com.immersivecinematics.immersive_cinematics.script;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaRegistry;
import com.immersivecinematics.immersive_cinematics.script.track.TrackRegistry;
import com.immersivecinematics.immersive_cinematics.spi.FieldDef;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.Map;

/**
 * 新建脚本的默认骨架（空脚本模板）。
 *
 * meta 默认值取自 {@link SchemaRegistry#getMetaFields()}（无默认值的字段不写入）；
 * 轨道列表跟随内置轨道（{@code TrackRegistry.builtinIds()}），
 * 每条轨道带唯一 id 与空 clips 数组。生成的 JSON 与手写脚本同构，
 * 经 {@link ScriptParser} / {@link ScriptValidator} 校验后可正常播放。
 */
public final class ScriptTemplate {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private ScriptTemplate() {}

    /** 默认脚本 JSON 文本（WebUI {@code script.new} 使用） */
    public static String newScriptJson() {
        return GSON.toJson(build());
    }

    /** 默认脚本 JSON 对象 */
    public static JsonObject build() {
        JsonObject root = new JsonObject();

        JsonObject meta = new JsonObject();
        for (Map.Entry<String, FieldDef> e : SchemaRegistry.getMetaFields().entrySet()) {
            Object def = e.getValue().defaultValue();
            if (def instanceof Boolean) meta.addProperty(e.getKey(), ((Boolean) def).booleanValue());
            else if (def instanceof Number) meta.addProperty(e.getKey(), ((Number) def).floatValue());
            else if (def instanceof String) meta.addProperty(e.getKey(), (String) def);
        }
        root.add("meta", meta);

        JsonObject timeline = new JsonObject();
        JsonArray tracks = new JsonArray();
        for (TrackTypeId t : TrackRegistry.builtinIds()) {
            JsonObject track = new JsonObject();
            track.addProperty("type", t.id());
            track.addProperty("id", generateTrackId(tracks, t.id()));
            track.add("clips", new JsonArray());
            tracks.add(track);
        }
        timeline.add("tracks", tracks);
        root.add("timeline", timeline);

        return root;
    }

    /** 生成唯一轨道 id：{type小写}_{n}（n 从 1 递增直到无冲突；同类型多条轨道通过 id 区分） */
    private static String generateTrackId(JsonArray tracks, String type) {
        String base = type.toLowerCase(java.util.Locale.ROOT);
        int n = 1;
        while (true) {
            String id = base + "_" + n;
            boolean taken = false;
            for (JsonElement te : tracks) {
                if (id.equals(te.getAsJsonObject().get("id").getAsString())) {
                    taken = true;
                    break;
                }
            }
            if (!taken) return id;
            n++;
        }
    }
}
