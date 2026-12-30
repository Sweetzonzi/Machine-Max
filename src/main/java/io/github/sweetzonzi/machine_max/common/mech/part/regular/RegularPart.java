package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import cn.solarmoon.spark_core.animation.anim.AnimGroups;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.BlendMode;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import io.github.sweetzonzi.machine_max.common.mech.part.*;
import io.github.sweetzonzi.machine_max.common.recipe.PartFabricatingRecipe;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;

import java.util.*;

/**
 * MM 普通部件实例，在公共机械基础上实现材料组装、维修与载具伤害规则。
 *
 * <p>材料供给进度与组装进度分别保存：材料决定能组装和修复到哪里，组装进度影响工作许可和
 * 可写入耐久上限。二者在恢复构造器中先初始化，再创建子零件，避免虚方法读取到默认零值。</p>
 * <p>材料消耗、返还、伤害结算及网络同步由主线程路径驱动；运行中的重力更新提交到 PRE 物理阶段。
 * 普通部件是否允许撬棍拆卸由构造上下文决定，不由本类名称自动推断。</p>
 */
@Getter
public final class RegularPart extends AbstractPart<RegularPartType> {
    /**
     * 组装完成比例，合法读取通过 getAssemblingProgress() 钳制到 [0, 1]；材料与耐久变化会调整它。
     */
    public volatile float assemblingProgress = 1f;
    /**
     * 按手动组装材料清单计数的已供给项数；新建完整部件以大值表示材料齐备。
     */
    public int materialProgress = Integer.MAX_VALUE;
    /**
     * 是否处于组装形态（骨架）；与组装进度共同决定零进度部件的折减重力处理。
     * <p>构造期默认 {@code true}：新建部件以进度 1 出生，由 {@link #onTick()} 在越过工作阈值后关闭，
     * 而「构造后立刻置进度 0」的路径（零件物品放置、骨架恢复、维修尝试）需要在同一 tick 内保留组装态，
     * 以便取得折减重力。存档键 {@code assembling} 的缺省值则是 {@code false}，两者服务不同时点。</p>
     */
    public boolean assembling = true;
    @Getter(AccessLevel.NONE)
    private boolean assemblyDirty;

    /** 主线程按 Spark 的资源绑定管理常驻实例，控制器持有的片段由状态机独立管理。 */
    @Getter(AccessLevel.NONE)
    private OAnimationSet loopSet;
    @Getter(AccessLevel.NONE)
    private Set<String> controllerClips;
    @Getter(AccessLevel.NONE)
    private final List<AnimInstance> loops = new ArrayList<>();

    // 主线程按命中顺序发布不可变快照，未中弹的部件共享空表。
    private List<HitDecal> hitDecals = List.of();
    @Getter(AccessLevel.NONE)
    private List<UUID> clearedDecals = List.of();

    /**
     * 主线程登记一条弹痕。重复通知不改变顺序，满额时淘汰最早的接触。
     * @param hit 本部件的刚体局部记录。
     * @return 被淘汰的标识，没有淘汰时为 null。
     */
    public UUID addHitDecal(HitDecal hit) {
        if (!hit.valid() || !subParts.containsKey(hit.subPart())) return null;
        for (var item : hitDecals) if (item.id().equals(hit.id())) return null;
        var next = new ArrayList<>(hitDecals);
        UUID evicted = next.size() == HitDecal.LIMIT ? next.removeFirst().id() : null;
        next.add(hit);
        hitDecals = List.copyOf(next);
        return evicted;
    }

    /**
     * 客户端主线程应用挂入快照，空表表示清空。相同快照沿用当前列表和投影。
     * @param hits 按服务器顺序传输的全部弹痕。
     */
    public void syncHitDecals(List<HitDecal> hits) {
        if (!hitDecals.equals(hits)) hitDecals = HitDecal.validated(hits, subParts.keySet());
    }

    /**
     * 客户端主线程按标识应用维修或淘汰，重复通知无副作用。
     * @param ids 要清理的弹痕标识。
     */
    public void removeHitDecals(Collection<UUID> ids) {
        if (hitDecals.isEmpty() || ids.isEmpty()) return;
        var next = hitDecals.stream().filter(h -> !ids.contains(h.id())).toList();
        if (next.size() != hitDecals.size()) hitDecals = next;
    }

    /**
     * 服务端主线程消费一个同步周期的维修清单。挂入快照直接读取当前记录。
     * @return 清理顺序排列的标识，无维修时共享空表。
     */
    public List<UUID> drainClearedDecals() {
        var batch = clearedDecals;
        clearedDecals = List.of();
        return batch;
    }

    /**
     * 判断指定耐久池是否存在可焊去的痕迹。
     * @param target 焊接瞄准的本部件子件。
     * @return 共享耐久时匹配全件，否则仅匹配参考子件。
     */
    public boolean hasHitDecals(SubPart target) {
        for (var hit : hitDecals) if (type.shareDurability || target.name.equals(hit.subPart())) return true;
        return false;
    }

    /**
     * 服务端主线程在结构耐久实际写入后调用。达到设计满值时清空本耐久池的痕迹。
     * @param target 获得维修的子件。
     * @param before 本次维修前的结构耐久。
     */
    public void onStructureRepaired(SubPart target, float before) {
        if (target.getDurability() > before) clearDamageMarks(target, target.getDurability() >= target.getMaxDurability());
    }

    /**
     * 服务端主线程在普通焊接脉冲开始时清除一条满耐久表面的弹痕，不计入维修战果。
     * @param target 本次瞄准的子件。
     */
    public void polish(SubPart target) {
        if (permitsRepair() && target.getMaxDurability() > 0 && target.getDurability() >= target.getMaxDurability()) {
            clearDamageMarks(target, false);
        }
    }

    /**
     * 以命中顺序清理，按标识向观察者同步，不影响模型实例上的装饰贴花。
     * @param target 本次耐久池的参考子件。
     * @param all 为真时清空范围，否则仅清最早一项。
     */
    private void clearDamageMarks(SubPart target, boolean all) {
        if (level.isClientSide() || hitDecals.isEmpty()) return;
        var removed = HitDecal.repairIds(hitDecals, target.name, type.shareDurability, all);
        if (removed.isEmpty()) return;
        removeHitDecals(removed);
        if (clearedDecals.isEmpty()) clearedDecals = new ArrayList<>();
        clearedDecals.addAll(removed);
    }

    /**
     * 新建完整普通部件，生成随机 UUID 并按变体创建结构。
     * <p>构造阶段尚未入世；外部入口应优先经 {@link PartFactory#createRegular} 完成预检。</p>
     */
    public RegularPart(RegularPartType type, String variant, Level level, PartCreationContext context) {
        super(type, variant, level, UUID.randomUUID(), type.getRegistryKey().toLanguageKey(), context);
        initializeStructure();
    }

    /**
     * 从存档恢复普通部件，先确定制造状态，再构造结构和加载公共动态状态。
     *
     * <p>完整模式采用保存的材料、组装进度和组装形态；骨架模式将两项进度置零并进入组装形态。
     * 结构构造后由 {@link #restoreState} 应用模式允许的状态。失败时清理构造资源，不触发正常拆离掉落。</p>
     *
     * @param data 工厂已预检的普通部件存档；不会修改输入
     * @param type 与存档型号一致的已发布定义
     * @param level 恢复目标世界
     * @param mode 完整恢复或骨架恢复
     * @param context 本次路径授予的拆卸权限
     */
    public RegularPart(RegularPartData data, RegularPartType type, Level level,
                       PartRestoreMode mode, PartCreationContext context) {
        super(type, data.variant, level, UUID.fromString(data.uuid), data.name, context);
        assembling = mode == PartRestoreMode.STRUCTURE_ONLY || data.assembling;
        setMaterialProgress(mode == PartRestoreMode.FULL_STATE ? data.materialAssemblingProgress : 0);
        assemblingProgress = mode == PartRestoreMode.FULL_STATE ? Math.clamp(data.assemblingProgress, 0f, 1f) : 0f;
        initializeStructure();
        try {
            restoreState(data, mode);
            // 摧毁状态只在完整恢复中生效；骨架恢复不读取，保持未摧毁
            if (mode == PartRestoreMode.FULL_STATE) {
                applyRestoredDestroyState(data.destroyed, data.destroyTime);
                hitDecals = HitDecal.validated(data.hitDecals, subParts.keySet());
            } else {
                applyRestoredDestroyState(false, 0);
            }
            applyGravity();
        } catch (RuntimeException | Error failure) {
            abortConstruction();
            throw failure;
        }
    }

    /**
     * 采集普通部件的公共状态、材料供给、组装进度和组装形态。
     */
    @Override
    public RegularPartData save() {
        return new RegularPartData(this);
    }

    /**
     * 组装进度达到定义的工作阈值时允许子系统工作。
     */
    @Override
    public boolean permitsSubsystemWork() {
        return getAssemblingProgress() >= type.functionalThreshold;
    }

    /**
     * 耐久写入上限随组装进度变化；最低保留设计上限的 5%，使骨架可承受初始损伤。
     */
    @Override
    public float durabilityLimitRatio() {
        return Math.max(getAssemblingProgress(), 0.05f);
    }

    /**
     * 允许 MM 子零件维修流程继续处理；实际可修复到的比例另由材料限制。
     */
    @Override
    public boolean permitsRepair() {
        return true;
    }

    /**
     * 只有「仍在组装形态且进度为零、且未摧毁」的骨架使用折减重力。
     * <p>部分进度、完整与已摧毁的部件都按世界重力下落，避免残骸悬空。</p>
     */
    @Override
    public boolean usesReducedGravity() {
        return assembling && getAssemblingProgress() == 0f && !isDestroyed();
    }

    /**
     * 有手动材料清单时，以已供给项数占比限制维修目标；无配方或清单为空时返回 1。
     */
    @Override
    public float repairLimitRatio() {
        PartFabricatingRecipe recipe = getRecipe();
        int count = recipe == null ? 0 : recipe.getManualAssembleIngredientList().size();
        return count > 0 ? Math.clamp((float) materialProgress / count, 0f, 1f) : 1f;
    }

    /**
     * 按普通部件的两档系数折算装配体伤害。
     * <p>子零件已摧毁时全部使用摧毁系数；否则可被剩余耐久吸收的部分使用正常系数，溢出部分使用摧毁系数。</p>
     */
    @Override
    public float assemblyDamage(float amount, float remaining, boolean destroyed) {
        if (destroyed) return amount * type.vehicleDamageRateDestroyed;
        float absorbed = Math.min(amount, Math.max(remaining, 0f));
        return absorbed * type.vehicleDamageRate + (amount - absorbed) * type.vehicleDamageRateDestroyed;
    }

    /**
     * 在服务端伤害或维修结算后，根据子零件耐久重算组装进度与材料上限。
     */
    @Override
    public void onDurabilityChanged() {
        recomputeAssemblyFromDurability();
    }

    /**
     * 维修尝试进入时，未达成工作阈值的部件回到组装形态（线框），并按需要向客户端同步。
     *
     * <p>已达阈值的部件保持完成形态：线框条件是“组装形态且进度低于工作阈值”，
     * 对完成的部件置位不改变画面，却会触发制造状态同步和重力更新。
     * 判定“轮组是否已组好”应读 {@link #permitsSubsystemWork()}，不要读这个标记——
     * 它是表现标志，拆解回到阈值以下时也不会被自动翻回来。</p>
     */
    @Override
    public void onRepairAttempt() {
        if (getAssemblingProgress() < type.functionalThreshold) setAssembling(true);
    }

    /**
     * 双端主线程更新组装形态、发布姿态，并在动画集或控制器绑定变化时选播常驻片段。
     */
    @Override
    public void onTick() {
        if (assembling && getAssemblingProgress() > type.functionalThreshold) setAssembling(false);
        super.onTick();
        if (getAnimationSetKey() != null) autoPlayLoopAnimations();
    }

    /** 主线程按名称前缀分层，同组按动画集声明顺序混合。前置层提供基础姿态，后置层叠加局部增量。 */
    private void autoPlayLoopAnimations() {
        var animations = animController.getOriginAnimations();
        var controlled = animController.getControllerAnimations();
        if (loopSet == animations && controllerClips == controlled) return;
        loops.forEach(AnimInstance::exit);
        loops.clear();
        loopSet = animations;
        controllerClips = controlled;
        int before = -animations.getAnimations().size();
        int after = AnimGroups.OVERRIDE + 1;
        for (var entry : animations.getAnimations().entrySet()) {
            String name = entry.getKey();
            if (entry.getValue().getLoop() != Loop.TRUE || controlled.contains(name)) continue;
            if (name.startsWith("pre_parallel")) {
                startLoop(entry.getValue(), before++, BlendMode.OVERRIDE);
            } else if (name.startsWith("parallel")) {
                startLoop(entry.getValue(), after++, BlendMode.ADDITIVE);
            }
        }
    }

    /**
     * 双端主线程仅启动未被控制器引用的循环片段，动画实例由 Spark 投递到物理线程。
     *
     * @param clip 当前动画集中的常驻片段
     * @param group 该片段在混合序列中的独立层号
     * @param mode 前置覆盖或后置叠加
     */
    private void startLoop(OAnimation clip, int group, BlendMode mode) {
        animController.getLayers().computeIfAbsent(group, ignored -> new AnimLayer()).setBlendMode(mode);
        var instance = new AnimInstance(this, clip);
        instance.setGroup(group);
        instance.setInTransitionTime(0f);
        instance.setOutTransitionTime(0f);
        loops.add(instance);
        instance.enter();
    }

    /**
     * 主线程推进组装，并按手动材料清单顺序消耗物品。
     *
     * <p>有配方时以加工时间换算进度，并按目标进度向上取整计算所需材料档位；材料不足时在已供给上限停止。
     * 客户端与无限材料玩家只推进记录、不扣物品。无配方时每单位输入增加 0.01 进度。</p>
     *
     * <p>进度涨多少，子零件耐久就按同一增量补多少（见 {@link #advanceAssemblyProgress(float)}）：
     * 装到上限的部件同时拿到那一段耐久，不需要再靠维修补上。</p>
     *
     * @param container 用于取得材料的容器
     * @param progress 本次投入的非负加工时间，单位为 tick
     * @return 组装进度是否改变；材料记录可能在返回假时发生调整
     */
    public boolean assemble(Container container, float progress) {
        boolean ignoreMaterial = level.isClientSide();
        if (!level.isClientSide() && container instanceof Inventory inventory) {
            ignoreMaterial = inventory.player.hasInfiniteMaterials();
        }
        PartFabricatingRecipe recipe = getRecipe();
        // 未找到零件配方则每progress对应0.01组装进度
        if (recipe != null) {
            int totalTime = recipe.getProcessingTime();
            float step = progress / totalTime;
            float newProgress = Math.clamp(assemblingProgress + step, 0f, 1f);

            // 计算新的组装进度对应的材料需求
            List<Ingredient> manualAssembleList = recipe.getManualAssembleIngredientList();
            int totalMaterials = manualAssembleList.size(); // 手动组装总材料数量（ceil折算后）
            if (totalMaterials <= 0) {
                if (newProgress != assemblingProgress) {
                    advanceAssemblyProgress(newProgress);
                    return true;
                }
                return false;
            }
            updateMaterialCount(Math.clamp(materialProgress, 0, totalMaterials));
            int targetMaterialProgress = (int) Math.ceil(newProgress * totalMaterials);

            // 尝试提升材料进度
            if (targetMaterialProgress > materialProgress) {
                if (ignoreMaterial) { // 创造模式无视材料需求
                    updateMaterialCount(Math.clamp(targetMaterialProgress, 0, totalMaterials));
                } else { // 检查材料是否足够，如果不够则组装进度最多提升至材料供给进度的值
                    for (int i = materialProgress; i < targetMaterialProgress; i++) {
                        // 获取下一个需要消耗的材料
                        if (i < totalMaterials) {
                            Ingredient requiredIngredient = manualAssembleList.get(i);

                            // 在容器中查找匹配的物品
                            boolean found = false;
                            for (int slot = 0; slot < container.getContainerSize(); slot++) {
                                ItemStack stack = container.getItem(slot);
                                if (!stack.isEmpty() && requiredIngredient.test(stack)) {
                                    // 消耗一个物品
                                    stack.shrink(1);
                                    if (stack.isEmpty()) {
                                        container.setItem(slot, ItemStack.EMPTY);
                                    }
                                    updateMaterialCount(materialProgress + 1);
                                    found = true;
                                    break;
                                }
                            }
                            // 如果某个材料不足，停止组装
                            if (!found) {
                                break;
                            }
                        }
                    }
                }
            }

            // Clamp进度并设置
            newProgress = Math.min(newProgress, (float) materialProgress / totalMaterials);
            if (newProgress != assemblingProgress) {
                advanceAssemblyProgress(newProgress);
                return true;
            }
        } else if (recipe == null && getAssemblingProgress() < 1f) {
            // 无制造配方（无材料需求）的零件直接涨进度
            advanceAssemblyProgress(getAssemblingProgress() + progress * 0.01f);
            return true;
        }
        return false;
    }

    /**
     * 装配推进的唯一写入口：先抬组装进度，再按增量补子零件耐久。
     *
     * <p>顺序不能反。进度决定耐久写入上限（{@link #durabilityLimitRatio()}），先写进度，新上限才容得下
     * 随后补上的那一段耐久。</p>
     *
     * @param newProgress 目标组装完成比例
     */
    private void advanceAssemblyProgress(float newProgress) {
        float oldProgress = getAssemblingProgress();
        setAssemblingProgress(newProgress);
        raiseDurabilityForAssembly(getAssemblingProgress() - oldProgress);
    }

    /**
     * 按本次进度增量抬高每个子零件的耐久，受击留下的缺口原样保留。
     *
     * <p>上限随进度涨多少，耐久就补多少，而不是直接补到新上限：进度 0.7、耐久 0.5 的部件装到 0.8 后
     * 耐久 0.6，与上限之间仍差 0.2。已摧毁的子零件不参与——残骸不能被装配抬活。</p>
     *
     * <p><b>调用线程：</b>主线程；客户端只接收耐久同步，不在此写入。</p>
     *
     * @param deltaRatio 本次进度增量；非正数不做任何写入
     */
    private void raiseDurabilityForAssembly(float deltaRatio) {
        if (deltaRatio <= 0f || level.isClientSide()) return;
        if (type.shareDurability) {
            float before = getSharedDurability();
            setSharedDurability(before + deltaRatio * getSharedMaxDurability());
            onStructureRepaired(rootSubPart, before);
            return;
        }
        for (SubPart subPart : subParts.values()) {
            if (subPart.isDestroyed()) continue;
            float before = subPart.getRawDurability();
            subPart.setRawDurability(before + deltaRatio * subPart.getMaxDurability());
            onStructureRepaired(subPart, before);
        }
    }

    /**
     * 把超过当前写入上限的耐久钳回上限；已在上限之下的子零件不动。
     *
     * <p>上限只由组装进度决定，所以每一处进度下调都在 {@link #setAssemblingProgress(float)} 里统一收口：
     * 拆解、蓝图骨架恢复与外部改写进度都不必各自再写一遍耐久。反方向不在这里做——装配推进的抬升在
     * {@link #advanceAssemblyProgress(float)} 里按增量补，直接补到上限会把已有的损伤一起修掉。</p>
     *
     * <p>上限本身留了 5% 的地板，因此钳制不会把耐久推到零，拆卸不会凭进度判摧毁。
     * 服务端权威：客户端只接收耐久同步，自行写入会与随后的同步值打架。</p>
     */
    private void clampDurabilityToLimit() {
        if (level.isClientSide()) return;
        float limitRatio = durabilityLimitRatio();
        if (type.shareDurability) {
            float cap = getSharedMaxDurability() * limitRatio;
            if (getSharedDurability() > cap) setSharedDurability(cap);
            return;
        }
        for (SubPart subPart : subParts.values()) {
            float cap = subPart.getMaxDurability() * limitRatio;
            if (subPart.getRawDurability() > cap) subPart.setRawDurability(cap);
        }
    }

    /**
     * 主线程降低组装进度，并按手动拆解清单逆序返还材料。
     *
     * <p>有配方时以加工时间换算进度，并向下取整计算保留材料档位。容器无法容纳返还物品时，
     * 服务端在根子零件位置掉落。客户端与无限材料玩家不返还物品；没有配方则不处理拆解。</p>
     *
     * <p>进度下调后超出新上限的耐久由 {@link #setAssemblingProgress(float)} 一并钳回，拆解不单独写耐久，
     * 拆多少就少多少，与装配时按增量补上正好对称。</p>
     *
     * @param container 接收返还材料的容器
     * @param progress 本次拆解时间，单位为 tick；负数按零处理
     * @return 组装进度是否改变；返回假不代表材料记录一定未变
     */
    public boolean disassemble(Container container, float progress) {
        progress = Math.max(progress, 0f);
        boolean ignoreMaterial = level.isClientSide();
        if (!level.isClientSide() && container instanceof Inventory inventory) {
            ignoreMaterial = inventory.player.hasInfiniteMaterials();
        }
        PartFabricatingRecipe recipe = getRecipe();
        // 未找到零件配方则不改变组装进度
        if (recipe != null) {
            int totalTime = recipe.getProcessingTime();
            float step = progress / totalTime;
            float newProgress = Math.clamp(assemblingProgress - step, 0f, 1f);

            // 计算新的组装进度对应的材料需求
            List<Ingredient> manualDisassembleList = recipe.getManualDisassembleIngredientList();
            int totalMaterials = manualDisassembleList.size(); // 手动拆除总返还材料数量（floor折算后）
            if (totalMaterials <= 0) {
                updateMaterialCount(0);
                if (newProgress != assemblingProgress) {
                    setAssemblingProgress(newProgress);
                    return true;
                }
                return false;
            }
            updateMaterialCount(Math.clamp(materialProgress, 0, totalMaterials));
            int targetMaterialProgress = (int) Math.floor(newProgress * totalMaterials);

            // 检查是否需要返还材料
            if (targetMaterialProgress < materialProgress) {
                if (ignoreMaterial) { // 创造模式不返还材料
                    updateMaterialCount(Math.clamp(targetMaterialProgress, 0, totalMaterials));
                } else {
                    updateMaterialCount(Math.clamp(materialProgress, 0, totalMaterials));
                    int materialsToReturn = materialProgress - targetMaterialProgress;
                    // 从后往前返还材料（后消耗的先返还）
                    for (int i = 0; i < materialsToReturn; i++) {
                        if (materialProgress > 0) {
                            updateMaterialCount(materialProgress - 1);
                            Ingredient ingredientToReturn = manualDisassembleList.get(materialProgress);

                            // 创建要返还的物品（取第一个匹配项）
                            ItemStack[] matchingStacks = ingredientToReturn.getItems();
                            if (matchingStacks.length > 0) {
                                ItemStack returnStack = matchingStacks[0].copy();
                                returnStack.setCount(1);

                                // 尝试放入容器
                                boolean added = false;
                                for (int slot = 0; slot < container.getContainerSize(); slot++) {
                                    ItemStack stack = container.getItem(slot);
                                    if (stack.isEmpty()) {
                                        container.setItem(slot, returnStack);
                                        added = true;
                                        break;
                                    } else if (ItemStack.isSameItemSameComponents(stack, returnStack) &&
                                            stack.getCount() < stack.getMaxStackSize()) {
                                        stack.grow(1);
                                        added = true;
                                        break;
                                    }
                                }

                                // 容器已满，掉落物品
                                if (!added && !level.isClientSide()) {
                                    // 在部件位置掉落物品
                                    net.minecraft.world.entity.item.ItemEntity itemEntity =
                                            new net.minecraft.world.entity.item.ItemEntity(
                                                    level,
                                                    rootSubPart.getPosition().x,
                                                    rootSubPart.getPosition().y,
                                                    rootSubPart.getPosition().z,
                                                    returnStack
                                            );
                                    level.addFreshEntity(itemEntity);
                                }
                            }
                        }
                    }
                }
            }
            // Clamp进度并设置
            newProgress = Math.max(newProgress, 0f);
            if (newProgress != assemblingProgress) {
                setAssemblingProgress(newProgress);
                return true;
            }
        }
        return false;
    }

    /**
     * 按世界与型号查询制造配方。
     * @return 当前配方；该型号无配方或索引尚未就绪时返回 {@code null}
     */
    public PartFabricatingRecipe getRecipe() {
        RecipeHolder<PartFabricatingRecipe> holder = MMDynamicRes.getPartRecipe(level, type.getRegistryKey());
        return holder == null ? null : holder.value();
    }

    /**
     * 设置已供给的材料项数，不扣物品也不自动修改组装进度。
     *
     * <p>有配方时钳制到手动组装清单的项数范围；没有配方时只限制为非负数。</p>
     *
     * @param progress 材料清单中已经供给的项数
     */
    public void setMaterialProgress(int progress) {
        PartFabricatingRecipe recipe = getRecipe();
        if (recipe != null) {
            updateMaterialCount(Math.clamp(progress, 0, recipe.getManualAssembleIngredientList().size()));
        } else updateMaterialCount(Math.max(0, progress));
    }

    /**
     * <p>获取部件组装进度</p>
     *
     * @return 组装进度，0~1f
     */
    public float getAssemblingProgress() {
        return Math.clamp(assemblingProgress, 0f, 1f);
    }

    /**
     * <p>根据子部件耐久度重新计算部件组装进度和材料进度上限。</p>
     * <p>有手动配方时，材料进度仅会被下调，组装进度只按材料档位下调：耐久跌穿一档才掉一档材料，
     * 一档之内的损伤只留在耐久上。无手动配方时，组装进度直接跟随耐久比例。</p>
     *
     * @return 是否发生变化
     */
    public boolean recomputeAssemblyFromDurability() {
        if (level.isClientSide()) return false;
        float oldProgress = this.assemblingProgress;
        int oldMaterialProgress = this.materialProgress;

        float durabilityRatio = 0f;
        for (SubPart subPart : subParts.values()) {
            float maxDurability = subPart.getMaxDurability();
            if (maxDurability <= 0f) continue;
            float ratio = Math.clamp(subPart.getDurability() / maxDurability, 0f, 1f);
            durabilityRatio = Math.max(durabilityRatio, ratio);
        }

        PartFabricatingRecipe recipe = getRecipe();
        int totalMaterials = recipe != null ? recipe.getManualAssembleIngredientList().size() : 0;

        if (recipe == null || totalMaterials == 0) {
            setAssemblingProgress(durabilityRatio);
        } else {
            updateMaterialCount(Math.clamp(materialProgress, 0, totalMaterials));
            int durabilityTier = getMaterialTierByDurabilityRatio(durabilityRatio, totalMaterials);
            updateMaterialCount(Math.min(materialProgress, durabilityTier));
            float materialCap = (float) materialProgress / totalMaterials;
            // 进度不被耐久比例直接压：档位内的损伤不拆掉已经装好的部分，
            // 否则维修把耐久补回一档以内时，进度又会跟着跳回去
            setAssemblingProgress(Math.min(getAssemblingProgress(), materialCap));
        }

        return oldProgress != this.assemblingProgress || oldMaterialProgress != this.materialProgress;
    }

    /**
     * 将耐久比例换算为可保留的材料档位。
     * <p>零耐久归零；正耐久取向下取整后再加一项并限制到材料总数，避免恰在材料边界时过早扣去下一档。</p>
     * <p>这是耐久到材料档位的唯一换算：运行期由 {@link #recomputeAssemblyFromDurability()} 调用，
     * 结构生成期由 {@link io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData#withWear}
     * 调用。两处共用同一份公式，"生成出来的残骸"与"被玩家打到同一耐久比例的车"才逐字段一致。</p>
     *
     * @param ratio          耐久比例，有效区间 {@code [0, 1]}，超出部分按端点夹取
     * @param totalMaterials 该零件手动组装清单的材料条数；非正数表示没有配方
     * @return 可保留的材料项数，落在 {@code [0, totalMaterials]}；无配方时为 {@code 0}
     */
    public static int getMaterialTierByDurabilityRatio(float ratio, int totalMaterials) {
        if (totalMaterials <= 0) return 0;
        if (ratio <= 0f) return 0;
        return Math.min(totalMaterials, (int) Math.floor(Math.clamp(ratio, 0f, 1f) * totalMaterials) + 1);
    }

    /**
     * 主线程设置 [0, 1] 组装进度，并安排重力、耐久上限与客户端同步更新。
     *
     * <p>进度是耐久写入上限的唯一来源，所以下调进度时顺带把超出的耐久钳回新上限
     * （见 {@link #clampDurabilityToLimit()}）；上调不抬耐久，抬升只发生在装配推进处。</p>
     * <p>重力更新提交到 PRE 物理阶段并按部件 UUID
     * 去重：骨架使用类型重力倍率的 10%，其他情况恢复完整倍率并激活刚体。设计质量不按进度缩放。</p>
     * <p>服务端进度从阈值下方达到工作阈值时关闭组装形态。进度变化时按装配体的接收范围同步。</p>
     *
     * @param progress 目标组装完成比例
     */
    public void setAssemblingProgress(float progress) {
        progress = Math.clamp(progress, 0f, 1f);
        if (progress != this.assemblingProgress) {
            float oldProgress = this.assemblingProgress;
            this.assemblingProgress = progress;
            clampDurabilityToLimit();
            submitGravityUpdate();
            float functionalThreshold = type.getFunctionalThreshold();
            if (!level.isClientSide() && assembling
                    && oldProgress < functionalThreshold
                    && progress >= functionalThreshold) {
                assembling = false;
            }
            assemblyDirty = !level.isClientSide();
        }
    }

    /**
     * 返回当前组装形态，供渲染入口与重力策略查询。
     */
    @Override
    public boolean isAssembling() {
        return assembling;
    }

    /**
     * 设置组装形态。值变化时重算重力，服务端按装配体的接收范围同步制造状态。
     */
    public void setAssembling(boolean assembling) {
        if (this.assembling != assembling) {
            this.assembling = assembling;
            submitGravityUpdate();
            assemblyDirty = !level.isClientSide();
        }
    }

    // 材料可以单独扣减或返还，此时组装比例与组装形态都可能不变。
    private void updateMaterialCount(int count) {
        if (materialProgress != count) {
            materialProgress = count;
            assemblyDirty = !level.isClientSide();
        }
    }

    /** 服务端主线程在根子件采样时消费一次制造状态变化。快照直接读取三项当前值。 */
    public boolean consumeAssemblyDirty() {
        boolean dirty = assemblyDirty;
        assemblyDirty = false;
        return dirty;
    }

    /**
     * 返回共享耐久上限乘以非负贡献系数的结果，供载具汇总 HP 上限使用。
     */
    public float getVehicleDurabilityContribution() {
        return getSharedMaxDurability() * Math.max(0f, this.type.vehicleDurabilityRate);
    }
}
