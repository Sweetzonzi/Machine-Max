package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WarheadSubsystemStaticAttr.WarheadSoundAttr;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 弹头倒计时提示音（{@code sounds.countdown_beep}）的内容包契约。
 *
 * <p>断言只锁三件事：**不写就没有声音**（缺省空音效，半径为 0）、**写成音效事件就原样解码**，
 * 以及**节拍与音调固定**（一秒一声收到一 tick 一声，同时从原速升到 1.6 倍）。取哪个音效、
 * 可闻半径多大是作者按听感定的值，改内容不该让单测变红。</p>
 *
 * <p>这里解析型号音效块 {@link WarheadSoundAttr#CODEC} 而不是整个弹头静态属性：后者会经
 * {@code ChargeModuleAttr} 拉起世界效果注册表，需要游戏总线，单测环境起不来。提示音与装药无关，
 * 单独测反而更准。整块缺省那一条由 {@code WarheadSubsystemStaticAttr} 的
 * {@code optionalFieldOf("sounds", WarheadSoundAttr.DEFAULT)} 保证，缺省值即下面断言的那一份。</p>
 */
class CountdownBeepTest {

    private static DataResult<WarheadSoundAttr> parse(String json) {
        return WarheadSoundAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    /**
     * 不写 {@code countdown_beep} 时是空音效：倒计时静默，没有额外开关字段。
     *
     * <p>半径取 0 是有意的：客户端即使收到这一声也听不到，因此静默型号不需要在播放前另做判断。</p>
     */
    @Test
    void omittedBeepIsSilent() {
        WarheadSoundAttr sounds = parse("{}").getOrThrow();
        assertEquals(ResourceLocation.parse("machine_max:empty_sound"), sounds.countdownBeep().getLocation());
        assertEquals(0f, sounds.countdownBeep().getRange(1.0f), "缺省提示音必须不可闻");
    }

    /**
     * 写上一个音效事件就原样解码。
     *
     * <p>事件名同时是内容包 {@code sounds.json} 的键：改这一处必须改那一处，否则客户端解析
     * 不到音频缓冲、倒计时静默无声——这正是这条断言要固定的东西。</p>
     */
    @Test
    void decodesConfiguredBeep() {
        WarheadSoundAttr sounds = parse("""
                { "countdown_beep": {
                    "sound_id": "machine_max:subsystem.warhead.beep",
                    "range": 48
                } }""").getOrThrow();
        assertEquals(ResourceLocation.parse("machine_max:subsystem.warhead.beep"),
                sounds.countdownBeep().getLocation());
        assertEquals(48f, sounds.countdownBeep().getRange(1.0f));
        assertEquals(ResourceLocation.parse("machine_max:empty_sound"),
                sounds.basicSounds().onActivated().getLocation(), "基础三音仍走缺省");
    }

    /**
     * 节拍只朝一个方向变：剩余 tick 越少，间隔越短。
     *
     * <p>两端的取值是这条特性的定义：刚锁存时 20 tick 一声（每秒 1 声），临近起爆时 1 tick
     * 一声（每秒 20 声），中间线性插值，且永不为 0。</p>
     */
    @Test
    void cadenceStartsAtOnePerSecondAndEndsAtOnePerTick() {
        int total = 100;
        int previous = Integer.MAX_VALUE;
        for (int remaining = total; remaining >= 0; remaining--) {
            int interval = WarheadSoundAttr.beepIntervalTicks(remaining, total);
            assertTrue(interval >= 1, "一个 tick 最多一声，剩余 " + remaining);
            assertTrue(interval <= previous, "间隔必须随倒计时单调变短，剩余 " + remaining);
            if (remaining == total) assertEquals(20, interval, "刚锁存时一秒一声");
            if (remaining == 0) assertEquals(1, interval, "临近起爆时一 tick 一声");
            previous = interval;
        }
    }

    /** 已经起爆或总长缺失时按最短间隔收尾，不抛出、不出现 0 或负间隔。 */
    @Test
    void outOfRangeArgumentsFallBackToShortestInterval() {
        assertEquals(1, WarheadSoundAttr.beepIntervalTicks(-5, 100));
        assertEquals(1, WarheadSoundAttr.beepIntervalTicks(0, 0));
        assertEquals(1, WarheadSoundAttr.beepIntervalTicks(50, 0));
    }

    /**
     * 音调与节拍同向：剩余 tick 越少音调越高，两端分别落在原速与 1.6 倍，且不会回落。
     *
     * <p>两端与节拍一样不由内容配置：把"越来越急"与"越来越高"拆成两组旋钮，只会让作者写出
     * 一快一慢、听不出方向的一串声。</p>
     */
    @Test
    void pitchRisesTowardsDetonation() {
        int total = 100;
        float previous = -1f;
        for (int remaining = total; remaining >= 0; remaining--) {
            float pitch = WarheadSoundAttr.beepPitch(remaining, total);
            assertTrue(pitch >= previous, "音调必须随倒计时单调升高，剩余 " + remaining);
            if (remaining == total) assertEquals(1.0f, pitch, 1e-6f, "刚锁存时取原速");
            if (remaining == 0) assertEquals(1.6f, pitch, 1e-6f, "临近起爆时升到 1.6 倍");
            previous = pitch;
        }
        // 已经起爆或总长缺失时按最高音调收尾，与最短间隔对齐
        assertEquals(1.6f, WarheadSoundAttr.beepPitch(-5, 100), 1e-6f);
        assertEquals(1.6f, WarheadSoundAttr.beepPitch(0, 0), 1e-6f);
    }
}
