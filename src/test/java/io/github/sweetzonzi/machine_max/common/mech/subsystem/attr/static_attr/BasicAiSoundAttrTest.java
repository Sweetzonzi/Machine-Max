package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.BasicAiSoundAttr;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * basic_ai 音效块（{@code sounds.target_locked} / {@code sounds.target_lost}）的内容包契约。
 *
 * <p>断言只锁两件事：**不写就没有声音**（两条提示音的缺省都是空音效、半径 0，因此不需要开关
 * 字段），以及**写成音效事件就原样解码**。取哪个音效、可闻半径多大是作者按听感定的值，改内容
 * 不该让单测变红。</p>
 *
 * <p>这里解析型号音效块本身而不是整个 basic_ai 静态属性：后者要求 {@code observe} 块，
 * 而提示音与探测、决策、驾驶三块都无关。</p>
 */
class BasicAiSoundAttrTest {

    private static DataResult<BasicAiSoundAttr> parse(String json) {
        return BasicAiSoundAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    /**
     * 不写两条提示音时是空音效：锁定与脱锁都不发声。
     *
     * <p>半径取 0 是有意的：客户端即使收到这一声也听不到，因此没配提示音的型号不需要在播放前
     * 另做判断。</p>
     */
    @Test
    void omittedCuesAreSilent() {
        BasicAiSoundAttr sounds = parse("{}").getOrThrow();
        assertEquals(ResourceLocation.parse("machine_max:empty_sound"),
                sounds.targetLocked().getLocation(), "缺省锁定音");
        assertEquals(0f, sounds.targetLocked().getRange(1.0f), "缺省锁定音必须不可闻");
        assertEquals(ResourceLocation.parse("machine_max:empty_sound"),
                sounds.targetLost().getLocation(), "缺省脱锁音");
        assertEquals(0f, sounds.targetLost().getRange(1.0f), "缺省脱锁音必须不可闻");
        assertEquals(ResourceLocation.parse("machine_max:empty_sound"),
                sounds.basicSounds().onActivated().getLocation(), "基础三音仍走缺省");
    }

    /**
     * 写上的两个事件原样解码，互不串味。
     *
     * <p>事件名同时是内容包 {@code sounds.json} 的键：改这一处必须改那一处，否则客户端解析不到
     * 音频缓冲、提示音静默无声——这正是这条断言要固定的东西。</p>
     */
    @Test
    void decodesConfiguredCues() {
        BasicAiSoundAttr sounds = parse("""
                {
                  "target_locked": { "sound_id": "machine_max:subsystem.ai.target_locked", "range": 24 },
                  "target_lost": { "sound_id": "machine_max:subsystem.ai.target_lost", "range": 16 }
                }""").getOrThrow();
        assertEquals(ResourceLocation.parse("machine_max:subsystem.ai.target_locked"),
                sounds.targetLocked().getLocation());
        assertEquals(24f, sounds.targetLocked().getRange(1.0f));
        assertEquals(ResourceLocation.parse("machine_max:subsystem.ai.target_lost"),
                sounds.targetLost().getLocation());
        assertEquals(16f, sounds.targetLost().getRange(1.0f));
    }
}
