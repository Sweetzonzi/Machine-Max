package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.network.payload.AiRelationsEditPayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounterException;
import net.minecraft.network.codec.ByteBufCodecs;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicAiRelationsNetworkTest {
    @Test
    void cancellationInheritanceAndAnEmptyTableRoundTripSeparately() {
        UUID session = UUID.randomUUID();
        var cancel = AiRelationsEditPayload.close(3, session);
        var inherit = new AiRelationsEditPayload(3, session, Optional.of(AiOrient.EMPTY));
        var empty = new AiRelationsEditPayload(3, session, Optional.of(new AiOrient(Optional.of(List.of()))));
        assertNotEquals(cancel.rules(), inherit.rules());
        assertNotEquals(inherit.rules(), empty.rules());
        for (var message : List.of(cancel, inherit, empty)) {
            var buf = Unpooled.buffer();
            try {
                AiRelationsEditPayload.STREAM_CODEC.encode(buf, message);
                assertEquals(message, AiRelationsEditPayload.STREAM_CODEC.decode(buf));
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }
        }
    }

    @Test
    void reusesPackRuleShapeAndPreservesOrder() {
        var orient = AiOrient.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"target_relations":[
                  {"type":"team","name":"red","relation":"friendly"},
                  {"type":"entity_type","id":"minecraft:player","relation":"neutral"},
                  {"type":"entity_type_tag","id":"minecraft:skeletons","relation":"hostile"},
                  {"type":"hostility","value":"passive","relation":"unknown"},
                  {"type":"any","relation":"neutral"}
                ]}
                """)).getOrThrow();
        assertEquals(List.of(TargetRelationRule.Selector.Type.TEAM, TargetRelationRule.Selector.Type.ENTITY_TYPE,
                TargetRelationRule.Selector.Type.ENTITY_TYPE_TAG, TargetRelationRule.Selector.Type.HOSTILITY,
                TargetRelationRule.Selector.Type.ANY), orient.targetRelations().orElseThrow().stream()
                .map(rule -> rule.selector().type()).toList());
        assertEquals(orient, roundTrip(orient));
    }

    @Test
    void rejectsWrongRuleShapeAndBoundsNbtDecoding() {
        var buf = Unpooled.buffer();
        try {
            var tag = new CompoundTag();
            tag.putString("target_relations", "not a table");
            ByteBufCodecs.COMPOUND_TAG.encode(buf, tag);
            assertThrows(DecoderException.class, () -> AiOrient.STREAM_CODEC.decode(buf));

            buf.clear();
            tag.putByteArray("target_relations", new byte[128 * 1024]);
            ByteBufCodecs.COMPOUND_TAG.encode(buf, tag);
            assertThrows(NbtAccounterException.class, () -> AiOrient.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    @Test
    void keepsEditLimitsSeparateFromRuleCodec() {
        var rule = new TargetRelationRule(TargetRelation.NEUTRAL, new TargetRelationRule.TeamSelector("a".repeat(256)));
        var atLimit = new AiOrient(Optional.of(Collections.nCopies(AiOrient.MAX_EDIT_ROWS, rule)));
        assertTrue(atLimit.fitsEditLimits());
        assertEquals(atLimit, roundTrip(atLimit));

        var tooMany = new AiOrient(Optional.of(Collections.nCopies(AiOrient.MAX_EDIT_ROWS + 1, rule)));
        var large = new TargetRelationRule(TargetRelation.NEUTRAL, new TargetRelationRule.TeamSelector("\u4e2d".repeat(86)));
        assertFalse(tooMany.fitsEditLimits());
        assertFalse(new AiOrient(Optional.of(List.of(large))).fitsEditLimits());
        assertTrue(AiOrient.CODEC.encodeStart(JsonOps.INSTANCE, tooMany).result().isPresent());
    }

    private static AiOrient roundTrip(AiOrient orient) {
        var buf = Unpooled.buffer();
        try {
            AiOrient.STREAM_CODEC.encode(buf, orient);
            return AiOrient.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }
}
