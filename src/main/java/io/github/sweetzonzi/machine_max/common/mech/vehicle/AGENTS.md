# common/mech/vehicle/ — 载具聚合根

**范围**：载具宿主 `VehicleCore` 的生命周期、拓扑合并/分裂、放置、履带与关注范围（ROI）。公共部件位于 `../part/`，装配体契约与拓扑位于 `../assembly/`，公共部件 API 见 [docs/部件公共基础接入.md](../../../../../../../../../../docs/部件公共基础接入.md)。

## 关键类关系与快速定位

```
VehicleCore (IPartAssembly)
  ├── RegularPart（AbstractPart 持有模型、动画、MoLang 与涂装）
  │     └── SubPart（Bullet 刚体、AbstractConnector、子系统、HitBox/InteractBox）
  └── AssemblyTopology<RegularPart>（partNet 管成员与动态边；JointGraph 展开子零件关节）
```

| 任务 | 文件 | 说明 |
| --- | --- | --- |
| 载具生命周期/合并分裂 | `VehicleCore.java`、`VehicleAssemblyHelper.java`、`VehicleAssemblyServerHelper.java` | 聚合根、连接点匹配与物理世界注册 |
| 拓扑与连接图 | `../assembly/AssemblyTopology.java` | 成员、平行边、同件动态自环与连通分量 |
| 部件物理/装甲/命中表现 | `../part/SubPart.java`、`../part/damage/{SubPartArmor,SubPartDamageHandler,ImpactFlash}.java` | 刚体、气动/浮力、弹道协议与客户端命中表现 |
| 放置/履带/ROI/碰撞 | `VehiclePlacementService.java`、`track/`、`roi/`、`CollisionManager.java` | 占位检测、履带装配动力、同步分级与实体冲量 |

## 核心约定

- **拓扑线程安全**：主线程修改实时 `AssemblyTopology`；物理线程通过并发索引 `partMap` 按 UUID 访问，需要稳定连接关系时读取 `getTopology().joints()` 快照。
- **伤害传递链**：`SubPart` 在主线程 `settleAccumulatedDamage()` 结算命中 → `AbstractPart.assemblyDamage` 折算 → `IPartAssembly.onPartDamage` 交由 `VehicleCore` 累计；连接点在 `handleAccumulated*()` 结算。
- **同步与涂装**：通过 `SynchedEntityData` + 增量同步（byte `255` 终结符）同步状态；`AbstractPart.applyTexture()` 只改本地状态，网络广播由调用方负责（`SprayCanItem` / `PartPaintPayload`）。
- **公共动画体驱动**：`AbstractPart` 独占共享 `ModelPose`，由 `VehicleCore` 按双端同门控（`inLoadedChunk`）驱动主线程 `onTick()` 发布与物理线程 `onPrePhysicsTick()` 混合。
- **乘员碰撞箱与车内伤害路由**：`common/entity/SeatedPassengerBounds.java` 按 `SeatSubsystem#getSeatPointWorldTransform()` 无状态派生坐姿 AABB 与敞篷遮挡终点；`PartInteractHandler#hurt` 放行 `BFDamageApi.hasContextFor` 标记的本管线伤害，其余外部伤害委托 `MMVehicleEntity#shieldPassenger`。
- **交互区与信号**：`InteractBox` 只发不收，事件线先投、终端 `onInteract` 后问，详细布线与选址判据见 [docs/dev/signal-reference.md](../../../../../../../../../../docs/dev/signal-reference.md)。

## 反模式与已知问题

- **严禁对参与关节的刚体使用运动学模式**：多线程 Bullet 归岛崩溃（见仓库根 `AGENTS.md` 与 `docs/plan/已实现/物理-运动学刚体接约束入世后步进崩溃.md`）；冻结刚体用 `freezePhysicsForTerrainWait()` 或线/角因子归零，移出刚体前先摘约束。
- **严禁在 `partNet` 外使用 `synchronized`**；遍历 `SubPart` 列表时勿原地修改（使用快照迭代器或并发集合）。
- **不要将 `SubPart` 恢复为独立世界实体**：原版实体身份由每车唯一的 `MMVehicleEntity` 承担。
- **严禁混用 JME/JOML、主线程直写物理体或忽略 `DestroyableRigidObject.updateLock`**；`MotorSubsystem.coupleTorque` 保持 `0`。
