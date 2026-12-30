package io.github.sweetzonzi.machine_max.common.mech.part.event.subpart;

import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import lombok.Getter;
import lombok.Setter;
import net.neoforged.bus.api.ICancellableEvent;

@Getter
public abstract class SubPartDamageEvent extends SubPartEvent {
    protected BFDamageContext ctx;
    protected float damageAmount;

    public SubPartDamageEvent(SubPart subPart, BFDamageContext ctx, float damageAmount) {
        super(subPart);
        this.ctx = ctx;
        this.damageAmount = damageAmount;
    }

    public static class Pre extends SubPartDamageEvent implements ICancellableEvent {
        /**
         * 入口履带吸收标记：本次耐久伤害已由履带装甲层吸收，结算时不再走零件耐久与子系统伤害。
         * <p>只用于命中记录的跨线程传递，不表示事件取消；结构冲击与物理冲量仍按各自通道处理。</p>
         */
        private boolean trackAbsorbed;
        /** 主线程或物理线程在入队前冻结的接触，随本笔伤害传递，缺少真实几何时为空。 */
        @Getter @Setter
        private HitDecal.Contact decalContact;
        @Getter
        private boolean subsystemDamaged;
        @Getter
        private boolean subsystemDisabled;

        /**
         * 主线程保存本笔子系统结算结果，供宿主在向外发送表现时读取。
         * @param damaged 实际扣除了子系统耐久
         * @param disabled 本笔命中首次越过失效阈值
         */
        public void recordSubsystemResult(boolean damaged, boolean disabled) {
            subsystemDamaged = damaged;
            subsystemDisabled = disabled;
        }

        /**
         * 创建零件伤害入口事件。当前伤害层的穿甲结果由伤害上下文提供。
         *
         * @param subPart 命中的子零件
         * @param ctx 命中当前伤害层的上下文
         * @param amount 伤害计算得到的数值，尚未应用入口监听器的修正
         */
        public Pre(SubPart subPart, BFDamageContext ctx, float amount) {
            super(subPart, ctx, amount);
        }

        /**
         * 在入口监听期间替换上下文。后续结算以此上下文为准，包括其中的穿甲结果。
         *
         * @param ctx 替换后的伤害上下文，不可为 null
         */
        public void setDamageCtx(BFDamageContext ctx) {
            this.ctx = ctx;
        }

        public void setDamageAmount(float amount) {
            this.damageAmount = amount;
        }

        public void setTrackAbsorbed(boolean trackAbsorbed) {
            this.trackAbsorbed = trackAbsorbed;
        }

        public boolean isTrackAbsorbed() {
            return trackAbsorbed;
        }

    }

    public static class Post extends SubPartDamageEvent {
        public Post(SubPart subPart, BFDamageContext ctx, float amount) {
            super(subPart, ctx, amount);
        }
    }
}
