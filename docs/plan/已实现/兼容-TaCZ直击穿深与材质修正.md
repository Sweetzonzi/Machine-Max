# TaCZ 直击穿深与材质修正

**状态** 已实现

## 范围

沿用 [TaCZ 部件命中](兼容-TACZ子弹命中部件计划.md) 的几何和战果归属。TaCZ 子弹每次直接命中 MM 载具时，按单颗弹丸结算一次部件伤害。其他实体的两段伤害、TaCZ 穿透目标数和飞行、爆炸结算各走自己的流程。

## 输入与穿深

在 `EntityKineticBullet.tacAttackEntity` 拆分普通和穿甲伤害前取本次单颗伤害 $D$。TaCZ 负责距离、配件、霰弹分摊和枪击事件。`ExternalPenetration.estimate` 用运行时 `armorIgnore` 作为比例 $r$，按[外部伤害穿深折算](兼容-外部伤害穿深折算.md)对普通和穿甲穿深线性插值。向 BF 传递完整的 $D$ 和折算出的穿深（mm RHA）。

非正或非有限伤害不投递，非有限穿甲比例按 0 处理。以普通伤害源保留枪击归属，沿用载具命中箱、接触点、法线和相对速度。每个目标独立处理，无需缓存分段伤害。已有 BF 上下文优先使用其穿深。装甲、破片、冲量和部件耐久共用这次命中。

## 材质

`armor.penetration_modifiers` 缺省为空，显式数组按顺序修正本层穿深。原版伤害、箭矢、MM 弹丸、爆炸和外部 BF 攻击各自在入口提供穿深。通用材料不按伤害标签自动减半。命中箱与配件的覆写中省略此字段会继承材质规则，显式空表会清空规则。爆反装甲、Kontakt-5 和 ARAT II 使用各自配置的定额扣减。

## 验收

- `gradlew --offline check` 验证内容包和双语 Schema 同步。`ExternalPenetrationTest` 检查边界、单调性和大数值。用固定的近距输入核对 M4A1（7，20%）约 5.17、AK-47（9，25%）约 6.76、M95（75，75%）约 48.85 mm。枪包数值与配件可改变实际结果。
- `gradlew --offline -PmmTaczGameTest=true runGameTestServer` 挂载 TaCZ，运行独立的 `machine_max_tacz` 批次。枪击事件将单颗伤害从 12 调到 9 后，25% 穿甲比例的弹丸使靶板收到一次 9 点伤害和约 6.76 mm 穿深。下一次射线落空无命中，普通实体收到 6.75 和 2.25 两段伤害。
- `gradlew --offline runGameTestServer` 在无 TaCZ 环境覆盖材质缺省、空表、显式规则顺序和穿透箭。TaCZ 登录监听器要求真实服务端玩家，因此使用模拟玩家的常规批次与枪击专项分开运行。
- [装甲与穿甲](../../wiki/5-物理与战斗机制/5.3-装甲与穿甲.md#tacz-penetration)、[伤害系统](../../wiki/5-物理与战斗机制/5.4-伤害系统.md)和[材料定义](../../wiki/6-内容包制作教程/6.6-材料定义.md#penetration-modifiers)提供中英文规则与配置示例。
