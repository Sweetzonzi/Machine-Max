package io.github.sweetzonzi.machine_max.datagen;

import com.google.common.collect.ImmutableMap;
import io.github.sweetzonzi.machine_max.MachineMax;
import lombok.RequiredArgsConstructor;
import net.minecraft.data.PackOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.common.data.LanguageProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry.Locale.*;

@RequiredArgsConstructor
public enum MMLanguageRegistry {
    // 内置标签
    DIRECTION_LEFT("machine_max.direction.left", ImmutableMap.of(
            zh_cn, "左",
            en_us, "Left"
    )),
    DIRECTION_RIGHT("machine_max.direction.right", ImmutableMap.of(
            zh_cn, "右",
            en_us, "Right"
    )),
    DIRECTION_FRONT("machine_max.direction.front", ImmutableMap.of(
            zh_cn, "前",
            en_us, "Front"
    )),
    DIRECTION_BACK("machine_max.direction.back", ImmutableMap.of(
            zh_cn, "后",
            en_us, "Back"
    )),
    DIRECTION_TOP("machine_max.direction.top", ImmutableMap.of(
            zh_cn, "上",
            en_us, "Top"
    )),
    DIRECTION_BOTTOM("machine_max.direction.bottom", ImmutableMap.of(
            zh_cn, "下",
            en_us, "Bottom"
    )),
    CATEGORY_STRUCTURAL("machine_max.category.structural", ImmutableMap.of(
            zh_cn, "结构",
            en_us, "Structural"
    )),
    CATEGORY_DECORATION("machine_max.category.decoration", ImmutableMap.of(
            zh_cn, "装饰",
            en_us, "Decoration"
    )),
    CATEGORY_MOBILITY("machine_max.category.mobility", ImmutableMap.of(
            zh_cn, "机动",
            en_us, "Mobility"
    )),
    CATEGORY_WEAPON("machine_max.category.weapon", ImmutableMap.of(
            zh_cn, "武器",
            en_us, "Weapon"
    )),
    CATEGORY_MISC("machine_max.category.misc", ImmutableMap.of(
            zh_cn, "杂项",
            en_us, "Misc"
    )),
    // 创造栏零部件筛选（两张零部件创造页的侧栏、系列按钮、弹层与零结果提示）
    CREATIVE_CATEGORY_ALL("gui.machine_max.creative.category.all", ImmutableMap.of(
            zh_cn, "全部",
            en_us, "All"
    )),
    CREATIVE_CATEGORY_UNCLASSIFIED("gui.machine_max.creative.category.unclassified", ImmutableMap.of(
            zh_cn, "未分类",
            en_us, "Unclassified"
    )),
    CREATIVE_ALL_SERIES("gui.machine_max.creative.all_series", ImmutableMap.of(
            zh_cn, "全部系列",
            en_us, "All series"
    )),
    CREATIVE_SERIES_SEARCH("gui.machine_max.creative.series_search", ImmutableMap.of(
            zh_cn, "搜索系列",
            en_us, "Search series"
    )),
    CREATIVE_RESET("gui.machine_max.creative.reset", ImmutableMap.of(
            zh_cn, "清除全部筛选",
            en_us, "Clear all filters"
    )),
    CREATIVE_NO_RESULT("gui.machine_max.creative.no_result", ImmutableMap.of(
            zh_cn, "无匹配结果",
            en_us, "No matches"
    )),
    CREATIVE_MATCH_COUNT("gui.machine_max.creative.match_count", ImmutableMap.of(
            zh_cn, "匹配 %1$s / %2$s",
            en_us, "%1$s of %2$s match"
    )),
    TYPE_LAND("machine_max.type.land", ImmutableMap.of(
            zh_cn, "陆地",
            en_us, "Land"
    )),
    TYPE_MARINE("machine_max.type.marine", ImmutableMap.of(
            zh_cn, "水上",
            en_us, "Marine"
    )),
    TYPE_AERIAL("machine_max.type.aerial", ImmutableMap.of(
            zh_cn, "空中",
            en_us, "Aerial"
    )),
    TYPE_MECHA("machine_max.type.mecha", ImmutableMap.of(
            zh_cn, "机甲",
            en_us, "Mecha"
    )),
    ATTRIBUTE_GRAB_STRENGTH("attribute.machine_max.grab_strength", ImmutableMap.of(
            zh_cn, "抓取力量",
            en_us, "Grab Strength"
    )),
    ATTRIBUTE_CREW_RELOAD_SPEED("attribute.machine_max.crew_reload_speed", ImmutableMap.of(
            zh_cn, "乘员装填速度",
            en_us, "Crew Loading Speed"
    )),
    // 按键类别
    KEY_CATEGORY_GENERAL("key.category.machine_max.general", ImmutableMap.of(
            zh_cn, "Machine Max:通用",
            en_us, "Machine Max:General"
    )),
    KEY_CATEGORY_GROUND("key.category.machine_max.ground", ImmutableMap.of(
            zh_cn, "Machine Max:地面载具",
            en_us, "Machine Max:Ground"
    )),
    KEY_CATEGORY_SHIP("key.category.machine_max.ship", ImmutableMap.of(
            zh_cn, "Machine Max:舰艇",
            en_us, "Machine Max:Ship"
    )),
    KEY_CATEGORY_PLANE("key.category.machine_max.plane", ImmutableMap.of(
            zh_cn, "Machine Max:飞行器",
            en_us, "Machine Max:Plane"
    )),
    KEY_CATEGORY_MECH("key.category.machine_max.mech", ImmutableMap.of(
            zh_cn, "Machine Max:机甲",
            en_us, "Machine Max:Mech"
    )),
    KEY_CATEGORY_ASSEMBLY("key.category.machine_max.assembly", ImmutableMap.of(
            zh_cn, "Machine Max:组装",
            en_us, "Machine Max:Assembly"
    )),
    // 按键名称-通用
    KEY_LIGHT_CAPTURE("key.machine_max.general.light_capture", ImmutableMap.of(
            zh_cn, "临时：截取光照预算对照"
    )),
    MESSAGE_LIGHT_CAPTURE_ARMED("message.machine_max.light_capture.armed", ImmutableMap.of(
            zh_cn, "光照对照已准备，请在5秒内产生光源。截取期间画面会停顿。"
    )),
    MESSAGE_LIGHT_CAPTURE_SAVED("message.machine_max.light_capture.saved", ImmutableMap.of(
            zh_cn, "同帧光照对照已保存：%s"
    )),
    MESSAGE_LIGHT_CAPTURE_FAILED("message.machine_max.light_capture.failed", ImmutableMap.of(
            zh_cn, "光照对照截取失败，详细原因见日志。"
    )),
    MESSAGE_LIGHT_CAPTURE_EMPTY("message.machine_max.light_capture.empty", ImmutableMap.of(
            zh_cn, "5秒内没有可截取的光源。请开启光照效果后重试。"
    )),
    KEY_GENERAL_FREE_CAM("key.machine_max.general.free_cam", ImmutableMap.of(
            zh_cn, "自由视角",
            en_us, "Free Camera"
    )),
    KEY_GENERAL_INTERACT("key.machine_max.general.interact", ImmutableMap.of(
            zh_cn, "交互",
            en_us, "Interact with Vehicle"
    )),
    KEY_GENERAL_LEAVE_VEHICLE("key.machine_max.general.leave_vehicle", ImmutableMap.of(
            zh_cn, "离开载具",
            en_us, "Leave Vehicle"
    )),
    KEY_GENERAL_TOGGLE_LIGHT("key.machine_max.general.toggle_light", ImmutableMap.of(
            zh_cn, "灯光开关",
            en_us, "Toggle Light"
    )),
    KEY_GENERAL_TOGGLE_ENGINE("key.machine_max.general.toggle_engine", ImmutableMap.of(
            zh_cn, "发动机启停",
            en_us, "Toggle Engine"
    )),
    KEY_GENERAL_VEHICLE_INFO("key.machine_max.general.vehicle_info", ImmutableMap.of(
            zh_cn, "载具信息面板",
            en_us, "Vehicle Info Panel"
    )),
    KEY_GENERAL_CYCLE_CAMERA("key.machine_max.general.cycle_camera", ImmutableMap.of(
            zh_cn, "切换摄像机",
            en_us, "Cycle Camera"
    )),
    KEY_GENERAL_CAMERA_ZOOM("key.machine_max.general.camera_zoom", ImmutableMap.of(
            zh_cn, "一键变焦",
            en_us, "Toggle Zoom"
    )),
    KEY_GENERAL_CAMERA_ZOOM_IN("key.machine_max.general.camera_zoom_in", ImmutableMap.of(
            zh_cn, "放大",
            en_us, "Zoom In"
    )),
    KEY_GENERAL_CAMERA_ZOOM_OUT("key.machine_max.general.camera_zoom_out", ImmutableMap.of(
            zh_cn, "缩小",
            en_us, "Zoom Out"
    )),
    KEY_GENERAL_TARGET_LOCK("key.machine_max.general.target_lock", ImmutableMap.of(
            zh_cn, "锁定目标",
            en_us, "Lock Target"
    )),
    KEY_GENERAL_WEAPON_TRACKING("key.machine_max.general.weapon_tracking", ImmutableMap.of(
            zh_cn, "武器跟踪",
            en_us, "Weapon Tracking"
    )),
    KEY_GENERAL_TARGET_FOLLOW("key.machine_max.general.target_follow", ImmutableMap.of(
            zh_cn, "跟踪锁定目标",
            en_us, "Track Locked Target"
    )),
    KEY_GROUND_TOGGLE_WEAPON_SIGHT("key.machine_max.ground.toggle_weapon_sight", ImmutableMap.of(
            zh_cn, "切换炮镜",
            en_us, "Toggle Gunner Sight"
    )),
    KEY_GENERAL_MAIN_WEAPON_FIRE("key.machine_max.general.main_weapon_fire", ImmutableMap.of(
            zh_cn, "主武器开火",
            en_us, "Main Weapon Fire"
    )),
    KEY_GENERAL_SECONDARY_WEAPON_FIRE("key.machine_max.general.secondary_weapon_fire", ImmutableMap.of(
            zh_cn, "副武器开火",
            en_us, "Secondary Weapon Fire"
    )),
    KEY_GENERAL_NEXT_AMMO_TYPE("key.machine_max.general.next_ammo_type", ImmutableMap.of(
            zh_cn, "下一个弹种",
            en_us, "Next Ammo Type"
    )),
    KEY_GENERAL_PREV_AMMO_TYPE("key.machine_max.general.prev_ammo_type", ImmutableMap.of(
            zh_cn, "上一个弹种",
            en_us, "Previous Ammo Type"
    )),
    KEY_GENERAL_SELECT_AMMO_TYPE_1("key.machine_max.general.select_ammo_type_1", ImmutableMap.of(
            zh_cn, "选择弹种 1",
            en_us, "Select Ammo Type 1"
    )),
    KEY_GENERAL_SELECT_AMMO_TYPE_2("key.machine_max.general.select_ammo_type_2", ImmutableMap.of(
            zh_cn, "选择弹种 2",
            en_us, "Select Ammo Type 2"
    )),
    KEY_GENERAL_SELECT_AMMO_TYPE_3("key.machine_max.general.select_ammo_type_3", ImmutableMap.of(
            zh_cn, "选择弹种 3",
            en_us, "Select Ammo Type 3"
    )),
    KEY_GENERAL_SELECT_AMMO_TYPE_4("key.machine_max.general.select_ammo_type_4", ImmutableMap.of(
            zh_cn, "选择弹种 4",
            en_us, "Select Ammo Type 4"
    )),
    KEY_GENERAL_CYCLE_CONTROL_GROUP("key.machine_max.general.cycle_control_group", ImmutableMap.of(
            zh_cn, "轮换控制组",
            en_us, "Cycle Control Group"
    )),
    KEY_GENERAL_VIEW_VEHICLE_INTERNAL("key.machine_max.general.view_vehicle_internal", ImmutableMap.of(
            zh_cn, "查看内构",
            en_us, "Inspect Internal"
    )),
    KEY_GENERAL_CYCLE_SEAT("key.machine_max.general.cycle_seat", ImmutableMap.of(
            zh_cn, "循环换座",
            en_us, "Cycle Seat"
    )),
    // 按键名称-地面载具
    KEY_GROUND_FORWARD("key.machine_max.ground.forward", ImmutableMap.of(
            zh_cn, "前进",
            en_us, "Forward"
    )),
    KEY_GROUND_BACKWARD("key.machine_max.ground.backward", ImmutableMap.of(
            zh_cn, "后退",
            en_us, "Backward"
    )),
    KEY_GROUND_LEFTWARD("key.machine_max.ground.leftward", ImmutableMap.of(
            zh_cn, "左转",
            en_us, "Leftward"
    )),
    KEY_GROUND_RIGHTWARD("key.machine_max.ground.rightward", ImmutableMap.of(
            zh_cn, "右转",
            en_us, "Rightward"
    )),
    KEY_GROUND_CLUTCH("key.machine_max.ground.clutch", ImmutableMap.of(
            zh_cn, "离合",
            en_us, "Clutch"
    )),
    KEY_GROUND_UP_SHIFT("key.machine_max.ground.up_shift", ImmutableMap.of(
            zh_cn, "升档",
            en_us, "Shift Up"
    )),
    KEY_GROUND_DOWN_SHIFT("key.machine_max.ground.down_shift", ImmutableMap.of(
            zh_cn, "降档",
            en_us, "Shift Down"
    )),
    KEY_GROUND_HAND_BRAKE("key.machine_max.ground.hand_brake", ImmutableMap.of(
            zh_cn, "手刹 (按住)",
            en_us, "Hand Brake (Press)"
    )),
    KEY_GROUND_TOGGLE_HAND_BRAKE("key.machine_max.ground.toggle_hand_brake", ImmutableMap.of(
            zh_cn, "手刹 (切换)",
            en_us, "Hand Brake (Toggle)"
    )),
    // 按键名称-组装
    KEY_ASSEMBLY_ADD_ATTACH_ANGLE("key.machine_max.assembly.add_attach_angle", ImmutableMap.of(
            zh_cn, "旋转部件(+)",
            en_us, "Rotate Attach Angle (+)"
    )),
    KEY_ASSEMBLY_SUB_ATTACH_ANGLE("key.machine_max.assembly.sub_attach_angle", ImmutableMap.of(
            zh_cn, "旋转部件(-)",
            en_us, "Rotate Attach Angle (-)"
    )),
    KEY_ASSEMBLY_CYCLE_CONNECTOR("key.machine_max.assembly.cycle_connector", ImmutableMap.of(
            zh_cn, "循环部件连接口",
            en_us, "Cycle Part Connector"
    )),
    KEY_ASSEMBLY_CYCLE_VARIANT("key.machine_max.assembly.cycle_variant", ImmutableMap.of(
            zh_cn, "循环部件变体",
            en_us, "Cycle Part Variant"
    )),
    // 内容包异常处理
    ERROR_LOAD("error.machine_max.load", ImmutableMap.of(
            zh_cn, "加载外部包文件: %1$s 时出错，原因: ",
            en_us, "An error occurred when loading external pack file at: %1$s, Reason: "
    )),
    ERROR_RECIPE_WRONG_DIRECTORY("error.machine_max.recipe.wrong_directory", ImmutableMap.of(
            zh_cn, "零件配方必须放在 recipe/part_fabricating/ 目录下",
            en_us, "Part recipes must be placed under recipe/part_fabricating/"
    )),
    ERROR_RECIPE_WRONG_TYPE_DIRECTORY("error.machine_max.recipe.wrong_type_directory", ImmutableMap.of(
            zh_cn, "recipe/part_fabricating/ 目录下的配方类型必须为 machine_max:part_fabricating",
            en_us, "Recipes under recipe/part_fabricating/ must use type machine_max:part_fabricating"
    )),
    ERROR_RECIPE_UNKNOWN_PART("error.machine_max.recipe.unknown_part", ImmutableMap.of(
            zh_cn, "配方文件名未对应任何已注册零件",
            en_us, "The recipe file name does not match any registered part"
    )),
    ERROR_RECIPE_DUPLICATE_PART("error.machine_max.recipe.duplicate_part", ImmutableMap.of(
            zh_cn, "同一零件存在第二条零件配方",
            en_us, "A second part recipe exists for the same part"
    )),
    ERROR_RECIPE_INVALID_RESULT_COUNT("error.machine_max.recipe.invalid_result_count", ImmutableMap.of(
            zh_cn, "产物数量必须大于 0 且不超过该零件的堆叠上限",
            en_us, "Result count must be greater than 0 and not exceed the part's stack limit"
    )),
    ERROR_RESEARCH_SELF_PREREQUISITE("error.machine_max.research.self_prerequisite", ImmutableMap.of(
            zh_cn, "项目把自己列为前置，该条目永远无法研发",
            en_us, "The project lists itself as a prerequisite, so it can never be researched"
    )),
    ERROR_RESEARCH_PREREQUISITE_CYCLE("error.machine_max.research.prerequisite_cycle", ImmutableMap.of(
            zh_cn, "前置依赖成环，环上项目永远无法研发: %1$s",
            en_us, "Prerequisite dependency cycle, the projects on the cycle can never be researched: %1$s"
    )),
    ERROR_RESEARCH_UNREACHABLE_PREREQUISITE("error.machine_max.research.unreachable_prerequisite", ImmutableMap.of(
            zh_cn, "依赖了不可达的研发项目，该条目永远无法研发: %1$s",
            en_us, "Depends on an unreachable research project, so it can never be researched: %1$s"
    )),
    ERROR_RESEARCH_MISSING_PREREQUISITE("error.machine_max.research.missing_prerequisite", ImmutableMap.of(
            zh_cn, "前置引用了未注册的研发 id，该前置永远不会完成: %1$s",
            en_us, "A prerequisite references an unregistered research id, that prerequisite never completes: %1$s"
    )),
    ERROR_INVALID_RESOURCE_LOCATION("error.machine_max.invalid_resource_location", ImmutableMap.of(
            zh_cn, "文件资源路径非法，仅允许小写英文字母、数字、下划线和连字符",
            en_us, "Invalid resource location. Only lowercase letters, numbers, hyphens and underscores are allowed."
    )),
    ERROR_DOCUMENT_INVALID_PATH("error.machine_max.document.invalid_path", ImmutableMap.of(
            zh_cn, "非法的 AUI 文档路径",
            en_us, "Invalid AUI document path"
    )),
    ERROR_HUD_LAYOUT_INVALID_PATH("error.machine_max.hud_layout.invalid_path", ImmutableMap.of(
            zh_cn, "非法的 HUD 布局路径",
            en_us, "Invalid HUD layout path"
    )),
    ERROR_HUD_STYLE_INVALID_PATH("error.machine_max.hud_style.invalid_path", ImmutableMap.of(
            zh_cn, "非法的 HUD 样式路径",
            en_us, "Invalid HUD style path"
    )),
    ERROR_SUBPART_ZERO_MASS("error.machine_max.subpart.zero_mass", ImmutableMap.of(
            zh_cn, "零件质量必须大于零",
            en_us, "Sub-part mass must be greater than zero"
    )),
    ERROR_SUBPART_EMPTY_HIT_BOXES("error.machine_max.subpart.empty_hit_boxes", ImmutableMap.of(
            zh_cn, "零件需要至少被指定一个碰撞体积",
            en_us, "Sub-part must have at least one hit-box"
    )),
    ERROR_SUBPART_EMPTY_COLLISION_SHAPE("error.machine_max.subpart.empty_collision_shape", ImmutableMap.of(
            zh_cn, "零件碰撞形状不能为空",
            en_us, "Sub-part shape cannot be empty"
    )),
    ERROR_SUBPART_LOCATOR_NOT_FOUND("error.machine_max.subpart.locator_not_found", ImmutableMap.of(
            zh_cn, "未能在部件的模型中找到定位器%1$s",
            en_us, "Locator %1$s not found in part model"
    )),
    ERROR_PART_SUBSYSTEM_HITBOX_NOT_FOUND("error.machine_max.part.subsystem_hitbox_not_found", ImmutableMap.of(
            zh_cn, "未能在部件%1$s中为子系统%2$s找到碰撞体积%3$s",
            en_us, "Failed to find hit-box %3$s for subsystem %2$s in part %1$s"
    )),
    ERROR_SEAT_SUBSYSTEM_NO_LOCATOR("error.machine_max.seat_subsystem.no_locator", ImmutableMap.of(
            zh_cn, "座椅子系统必须填写定位器名称(如\"locator\": \"seat_locator\")以指定乘客乘坐位置",
            en_us, "Seat subsystem requires a locator (e.g. \"locator\": \"seat_locator\") to define sitting position"
    )),
    ERROR_SEAT_SUBSYSTEM_NO_VIEW("error.machine_max.seat_subsystem.no_view", ImmutableMap.of(
            zh_cn, "座椅子系统必须允许乘客使用第一人称视角或第三人称视角之一",
            en_us, "Seat subsystem must either allow first person view or third person view"
    )),
    ERROR_SEAT_SUBSYSTEM_EMPTY_DISMOUNT_LOCATOR("error.machine_max.seat_subsystem.empty_dismount_locator", ImmutableMap.of(
            zh_cn, "座椅子系统的下车定位器列表(dismount_locators)中不允许出现空名称，请填写定位器名或删除该项",
            en_us, "The dismount_locators list of a seat subsystem must not contain empty names; fill in a locator name or remove the entry"
    )),
    ERROR_ITEM_STORAGE_SUBSYSTEM_INVALID_ROW_NUM("error.machine_max.item_storage_subsystem.invalid_row_num", ImmutableMap.of(
            zh_cn, "储物子系统储物空间行数必须大于1之间",
            en_us, "The row number of item-storage subsystem must be greater than 1"
    )),
    ERROR_ITEM_STORAGE_SUBSYSTEM_INVALID_COLUMN_NUM("error.machine_max.item_storage_subsystem.invalid_column_num", ImmutableMap.of(
            zh_cn, "储物子系统储物空间列数必须大于1之间",
            en_us, "The column number of item-storage subsystem must be greater than 1"
    )),
    // 组装异常处理
    ERROR_PART_MODEL_NOT_FOUND("error.machine_max.part.model_not_found", ImmutableMap.of(
            zh_cn, "未找到模型文件: %1$s",
            en_us, "Model file not found at: %1$s"
    )),
    ERROR_PART_MISSING_TEXTURES("error.machine_max.part.missing_textures", ImmutableMap.of(
            zh_cn, "零件贴图列表不能为空",
            en_us, "Part textures must not be empty"
    )),
    ERROR_PART_INVALID_SCALE("error.machine_max.part.invalid_scale", ImmutableMap.of(
            zh_cn, "模型 %2$s 的变体缩放倍率 %1$s 非法，必须是有限且严格大于零的数",
            en_us, "Variant scale %1$s of model %2$s is invalid; expected a finite number strictly greater than zero"
    )),
    ERROR_PART_SCALED_GEOMETRY_INVALID("error.machine_max.part.scaled_geometry_invalid", ImmutableMap.of(
            zh_cn, "模型 %1$s 的骨骼区间 %2$s 在缩放倍率 %3$s 下得到的几何不是有限值",
            en_us, "Geometry of bone range %2$s in model %1$s is not finite at variant scale %3$s"
    )),
    ERROR_PART_EMPTY_VARIANTS("error.machine_max.part.empty_variants", ImmutableMap.of(
            zh_cn, "部件至少需要声明一个变体",
            en_us, "A part must declare at least one variant"
    )),
    ERROR_PART_INVALID_STACK_SIZE("error.machine_max.part.invalid_stack_size", ImmutableMap.of(
            zh_cn, "堆叠数必须落在 [1, 99] 内，实际为 %1$s",
            en_us, "Stack size must be within [1, 99], got %1$s"
    )),
    ERROR_PART_CONNECTOR_LOCATOR_NOT_FOUND("error.machine_max.part.connector_locator_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 中未找到连接点 %2$s 的定位器 %3$s",
            en_us, "Failed to find locator %3$s of connector %2$s in model %1$s"
    )),
    ERROR_PART_INVALID_CONNECTOR_TYPE("error.machine_max.part.invalid_connector_type", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，连接点 %3$s 的类型 %4$s 非法，只能是 simple 或 advanced",
            en_us, "Connector %3$s in sub-part %2$s of model %1$s declares type %4$s; expected simple or advanced"
    )),
    ERROR_PART_INVALID_INTERNAL_CONNECTOR_CONNECTION("error.machine_max.part.invalid_internal_connector_connection", ImmutableMap.of(
            zh_cn, "部件 %1$s 中的内部接口 %2$s 与 %3$s 的类型不匹配，至多只能有一个接口的类型为\"advanced\"",
            en_us, "Illegal internal locator connection between %2$s and %3$s in part %1$s. Only at most one \"Special\" locator is allowed"
    )),
    ERROR_PART_DUPLICATE_NAME("error.machine_max.part.duplicate_name", ImmutableMap.of(
            zh_cn, "部件变体 %4$s 内名称 %1$s 重复：%2$s 与 %3$s 冲突",
            en_us, "Duplicate name %1$s in part variant %4$s: %2$s conflicts with %3$s"
    )),
    ERROR_PART_RESERVED_NAME("error.machine_max.part.reserved_name", ImmutableMap.of(
            zh_cn, "部件变体 %4$s 内名称 %1$s（%3$s 的 %2$s）为信号保留地址，不得用作连接点/子系统/交互区名",
            en_us, "Name %1$s (%2$s of %3$s) in part variant %4$s is a reserved signal address and cannot be used for connectors/subsystems/interact boxes"
    )),
    // 装载期跨引用检查
    ERROR_PART_EMPTY_SUB_PARTS("error.machine_max.part.empty_sub_parts", ImmutableMap.of(
            zh_cn, "变体 %1$s 的模型 %2$s 没有声明任何子部件",
            en_us, "Variant %1$s declares no sub-part in model %2$s"
    )),
    ERROR_PART_SUBSYSTEM_LOCATOR_NOT_FOUND("error.machine_max.part.subsystem_locator_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，子系统 %3$s 引用的定位器 %4$s 不存在",
            en_us, "Locator %4$s referenced by subsystem %3$s was not found in sub-part %2$s of model %1$s"
    )),
    ERROR_PART_HITBOX_BONE_NOT_FOUND("error.machine_max.part.hitbox_bone_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 中找不到碰撞箱 %2$s 对应的骨骼，或该骨骼不属于本子部件区间",
            en_us, "No bone for hit-box %2$s in model %1$s, or the bone is outside this sub-part's interval"
    )),
    ERROR_PART_HITBOX_UNSUPPORTED_SHAPE("error.machine_max.part.hitbox_unsupported_shape", ImmutableMap.of(
            zh_cn, "碰撞箱形状 %1$s 不受支持，可选 box/sphere/cylinder/capsule/wheel",
            en_us, "Unsupported hit-box shape %1$s; expected box/sphere/cylinder/capsule/wheel"
    )),
    ERROR_PART_HITBOX_SUBSYSTEM_NOT_FOUND("error.machine_max.part.hitbox_subsystem_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，碰撞箱 %3$s 引用的子系统 %4$s 未安装在该变体的任何子部件上",
            en_us, "Hit-box %3$s in sub-part %2$s of model %1$s references subsystem %4$s, which is not installed on any sub-part of this variant"
    )),
    ERROR_PART_INTERACTBOX_BONE_NOT_FOUND("error.machine_max.part.interactbox_bone_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，交互区 %3$s 的骨骼 %4$s 不在本子部件区间内",
            en_us, "Bone %4$s of interact box %3$s is outside the interval of sub-part %2$s in model %1$s"
    )),
    ERROR_PART_INTERACTBOX_UNSUPPORTED_MODE("error.machine_max.part.interactbox_unsupported_mode", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，交互区 %3$s 的交互模式 %4$s 不受支持，可选 fast/accurate",
            en_us, "Unsupported interact mode %4$s for interact box %3$s in sub-part %2$s of model %1$s; expected fast/accurate"
    )),
    ERROR_PART_SUBSYSTEM_CONNECTOR_NOT_FOUND("error.machine_max.part.subsystem_connector_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，子系统 %3$s 受控的连接点 %4$s 不存在",
            en_us, "Connector %4$s controlled by subsystem %3$s was not found in sub-part %2$s of model %1$s"
    )),
    ERROR_PART_SUBSYSTEM_CONNECTOR_NOT_ADVANCED("error.machine_max.part.subsystem_connector_not_advanced", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，子系统 %3$s 受控的连接点 %4$s 不是高级连接点",
            en_us, "Connector %4$s controlled by subsystem %3$s in sub-part %2$s of model %1$s is not an advanced connector"
    )),
    // 子系统类型登记与型号绑定
    ERROR_SUBSYSTEM_TYPE_INVALID("error.machine_max.subsystem.type_invalid", ImmutableMap.of(
            zh_cn, "子系统属性缺少可用的类型 ID：type 必须是一个已登记类型的命名空间 ID，实际为 %1$s",
            en_us, "Subsystem attribute has no usable type id: \"type\" must be a registered namespaced id, got %1$s"
    )),
    ERROR_SUBSYSTEM_TYPE_UNKNOWN("error.machine_max.subsystem.type_unknown", ImmutableMap.of(
            zh_cn, "子系统属性引用了未登记的类型 %1$s（%2$s 侧 Codec）；类型由 SubsystemKinds 登记，内容包只能选择已登记类型",
            en_us, "Subsystem attribute references unregistered type %1$s (%2$s codec); types are registered in SubsystemKinds and content packs may only pick registered types"
    )),
    ERROR_SUBSYSTEM_DEFINITION_NOT_FOUND("error.machine_max.subsystem.definition_not_found", ImmutableMap.of(
            zh_cn, "子系统类型 %2$s 引用的型号 %1$s 不存在：客户端表 STATIC_SUBSYSTEM_ATTRS 与服务端表 SERVER_STATIC_SUBSYSTEM_ATTRS 都没有该定义",
            en_us, "Definition %1$s referenced by subsystem type %2$s was not found in STATIC_SUBSYSTEM_ATTRS or SERVER_STATIC_SUBSYSTEM_ATTRS"
    )),
    ERROR_SUBSYSTEM_DEFINITION_TYPE_MISMATCH("error.machine_max.subsystem.definition_type_mismatch", ImmutableMap.of(
            zh_cn, "子系统型号 %1$s 的类型是 %3$s，与安装属性要求的类型 %2$s 不一致",
            en_us, "Subsystem definition %1$s is of type %3$s but the install attribute requires type %2$s"
    )),
    ERROR_SUBSYSTEM_CODEC_UNREGISTERED("error.machine_max.subsystem.codec_unregistered", ImmutableMap.of(
            zh_cn, "子系统属性的 %1$s 侧 Codec 未登记到 SubsystemKinds：codec() 必须返回该类型登记时给出的 Codec 单例",
            en_us, "The %1$s codec of a subsystem attribute is not registered in SubsystemKinds: codec() must return the singleton codec given when the type was registered"
    )),
    ERROR_SUBSYSTEM_KIND_SEALED("error.machine_max.subsystem.kind_sealed", ImmutableMap.of(
            zh_cn, "子系统类型 %1$s 在类型表封表之后登记；登记必须在内容包装载之前（模组初始化阶段）完成",
            en_us, "Subsystem type %1$s was registered after the type table was sealed; register during mod initialization, before content packs load"
    )),
    ERROR_PART_CONNECTOR_INVALID_JOINT_AXIS("error.machine_max.part.connector_invalid_joint_axis", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，连接点 %3$s 的 joint_attrs 轴名 %4$s 非法，只能是 X、Y、Z、XR、YR、ZR",
            en_us, "joint_attrs axis %4$s of connector %3$s in sub-part %2$s of model %1$s is invalid; expected X, Y, Z, XR, YR or ZR"
    )),
    ERROR_PART_CONNECTOR_POWER_TARGET_NOT_FOUND("error.machine_max.part.connector_power_target_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，连接点 %3$s 的 power_target %4$s 既不是本子部件的子系统也不是连接点",
            en_us, "power_target %4$s of connector %3$s in sub-part %2$s of model %1$s is neither a subsystem nor a connector of that sub-part"
    )),
    ERROR_PART_CONNECTOR_SIGNAL_TARGET_NOT_FOUND("error.machine_max.part.connector_signal_target_not_found", ImmutableMap.of(
            zh_cn, "模型 %1$s 的子部件 %2$s 中，连接点 %3$s 的 signal_targets 把频道 %4$s 指向了不存在于本子部件的 %5$s",
            en_us, "signal_targets of connector %3$s in sub-part %2$s of model %1$s routes channel %4$s to %5$s, which is not a subsystem, interact box or connector of that sub-part"
    )),
    // 装载期警告：内容包不通过校验，但型号照常注册
    WARN_PART_TRACK_MATERIAL_ANISOTROPY("warn.machine_max.part.track_material_anisotropy", ImmutableMap.of(
            zh_cn, "履带材料 %1$s 的 friction 为 [%2$s, %3$s, %4$s]：履带轮绕自身轴向转动，各向异性缩放按部件局部轴逐分量相乘，y 与 z 不等会让纵向摩擦随轮子相位摆动、方向被转偏；请写成 [横向, 纵向, 纵向]",
            en_us, "Track material %1$s declares friction [%2$s, %3$s, %4$s]: a road wheel turns about its own axle and the anisotropic scaling multiplies per local axis, so unequal y and z make the longitudinal friction swing with the wheel phase and skew its direction; write it as [lateral, longitudinal, longitudinal]"
    )),
    WARN_PART_HITBOX_MATERIAL_MISSING("warn.machine_max.part.hitbox_material_missing", ImmutableMap.of(
            zh_cn, "碰撞箱材质 %1$s 不存在，改用默认材质",
            en_us, "Hitbox material %1$s does not exist; the default material is used instead"
    )),
    // 提示信息
    TOAST_RESEARCH_COMPLETE("toast.machine_max.research_complete", ImmutableMap.of(
            zh_cn, "研发完成！",
            en_us, "Research Complete!"
    )),
    MISC("machine_max.misc", ImmutableMap.of(
            zh_cn, "杂项",
            en_us, "Misc"
    )),
    MESSAGE_CONTROL_GROUP_SWITCHED("message.machine_max.control_group_switched", ImmutableMap.of(
            zh_cn, "已切换控制组：%s",
            en_us, "Control Group: %s"
    )),
    MESSAGE_SEAT_SWITCHED("message.machine_max.seat.switched", ImmutableMap.of(
            zh_cn, "%1$s/%2$s · %3$s",
            en_us, "%1$s/%2$s · %3$s"
    )),
    MESSAGE_SEAT_FULL("message.machine_max.seat.full", ImmutableMap.of(
            zh_cn, "没有其它可用座位",
            en_us, "No other seat available"
    )),
    MESSAGE_SEAT_NOT_SEATED("message.machine_max.seat.not_seated", ImmutableMap.of(
            zh_cn, "当前不在座位上",
            en_us, "You are not seated"
    )),
    MESSAGE_SEAT_SAME_SEAT("message.machine_max.seat.same_seat", ImmutableMap.of(
            zh_cn, "已经在这个座位上",
            en_us, "Already in that seat"
    )),
    MESSAGE_SEAT_OCCUPIED("message.machine_max.seat.occupied", ImmutableMap.of(
            zh_cn, "该座位已被占用",
            en_us, "That seat is occupied"
    )),
    MESSAGE_SEAT_UNAVAILABLE("message.machine_max.seat.unavailable", ImmutableMap.of(
            zh_cn, "该座位不可用",
            en_us, "That seat is unavailable"
    )),
    MESSAGE_SEAT_DIFFERENT_ASSEMBLY("message.machine_max.seat.different_assembly", ImmutableMap.of(
            zh_cn, "该座位不属于当前载具",
            en_us, "That seat belongs to another vehicle"
    )),
    MESSAGE_SEAT_NO_ENTITY("message.machine_max.seat.no_entity", ImmutableMap.of(
            zh_cn, "该座位所属的载具代理尚未就绪",
            en_us, "That vehicle's actor is not ready yet"
    )),
    MESSAGE_SEAT_NO_SUCH_NUMBER("message.machine_max.seat.no_such_number", ImmutableMap.of(
            zh_cn, "没有 %1$s 号座位（本车共 %2$s 个座位）",
            en_us, "No seat %1$s (this vehicle has %2$s seats)"
    )),
    MESSAGE_SEAT_MOUNT_FAILED("message.machine_max.seat.mount_failed", ImmutableMap.of(
            zh_cn, "无法就座",
            en_us, "Could not take that seat"
    )),
    MESSAGE_SEAT_RATE_LIMITED("message.machine_max.seat.rate_limited", ImmutableMap.of(
            zh_cn, "换座过于频繁",
            en_us, "Switching seats too quickly"
    )),
    SEAT_MAP_LEGEND_YOU("seat_map.legend.you", ImmutableMap.of(
            zh_cn, "你",
            en_us, "YOU"
    )),
    SEAT_MAP_LEGEND_NEXT("seat_map.legend.next", ImmutableMap.of(
            zh_cn, "下一个",
            en_us, "NEXT"
    )),
    SEAT_MAP_LEGEND_EMPTY("seat_map.legend.empty", ImmutableMap.of(
            zh_cn, "空",
            en_us, "EMPTY"
    )),
    SEAT_MAP_LEGEND_BUSY("seat_map.legend.busy", ImmutableMap.of(
            zh_cn, "占用",
            en_us, "BUSY"
    )),
    SEAT_MAP_HINT_SWITCH("seat_map.hint.switch", ImmutableMap.of(
            zh_cn, "切换到 >>",
            en_us, "Switch to >>"
    )),
    SEAT_MAP_HINT_CHORD("seat_map.hint.chord", ImmutableMap.of(
            zh_cn, "按座号选择",
            en_us, "select by seat number"
    )),
    MESSAGE_LEAVING_VEHICLE("message.machine_max.leaving_vehicle", ImmutableMap.of(
            zh_cn, "长按[%1$s]键%2$s/0.50秒以离开载具",
            en_us, "Hold [%1$s] %2$s/0.50s to leave the vehicle."
    )),
    MESSAGE_CROWBAR_OCCUPIED_VEHICLE("message.machine_max.crowbar.occupied_vehicle", ImmutableMap.of(
            zh_cn, "载具上仍有乘员，非创造模式下无法用撬棍改动结构",
            en_us, "A vehicle with occupants cannot be modified with a crowbar outside Creative mode"
    )),
    MESSAGE_WATCH_INTERACT_BOX_INFO("message.machine_max.watch_interact_box_info", ImmutableMap.of(
            zh_cn, "[%1$s]",
            en_us, "[%1$s]"
    )),
    ERROR_USE_PART_ITEM("error.machine_max.use_part_item", ImmutableMap.of(
            zh_cn, "尝试放置 %1$s 时出现错误：%2$s",
            en_us, "An error occurred while trying to deploy %1$s：%2$s"
    )),
    GUIDE_HINT("tooltip.machine_max.guide.hint", ImmutableMap.of(
            zh_cn, "按住 [%1$s] 查看说明",
            en_us, "Hold [%1$s] for details"
    )),
    GUIDE_USE("tooltip.machine_max.guide.use", ImmutableMap.of(
            zh_cn, "对零部件使用时",
            en_us, "When used on a part"
    )),
    GUIDE_KEY("tooltip.machine_max.guide.key", ImmutableMap.of(
            zh_cn, "按下 [%1$s] 时",
            en_us, "When pressing [%1$s]"
    )),
    GUIDE_WHEEL("tooltip.machine_max.guide.wheel", ImmutableMap.of(
            zh_cn, "对履带轮使用时",
            en_us, "When used on a track wheel"
    )),
    GUIDE_DRILL("tooltip.machine_max.guide.drill", ImmutableMap.of(
            zh_cn, "为载具改装提供额外的连接点。",
            en_us, "Add mounting points to customize a vehicle."
    )),
    GUIDE_DRILL_USE("tooltip.machine_max.guide.drill_use", ImmutableMap.of(
            zh_cn, "在允许钻孔的表面创建自定义连接点，用于安装其他零部件。",
            en_us, "Drill a compatible surface to add a connector for mounting other parts."
    )),
    GUIDE_DRILL_STEP("tooltip.machine_max.guide.drill_step", ImmutableMap.of(
            zh_cn, "切换网格吸附精度。",
            en_us, "Cycle the grid spacing."
    )),
    GUIDE_DRILL_MODE("tooltip.machine_max.guide.drill_mode", ImmutableMap.of(
            zh_cn, "在无吸附、表面吸附和空间吸附之间切换。",
            en_us, "Cycle between free placement, surface snap and space snap."
    )),
    GUIDE_DRILL_LIMIT("tooltip.machine_max.guide.drill_limit", ImmutableMap.of(
            zh_cn, "自定义连接点不传递信号和机械功率。",
            en_us, "Custom connectors transmit neither signals nor mechanical power."
    )),
    GUIDE_PUTTY("tooltip.machine_max.guide.putty", ImmutableMap.of(
            zh_cn, "填平多余的钻孔，让零部件恢复原貌。",
            en_us, "Fill unwanted holes in a part."
    )),
    GUIDE_PUTTY_USE("tooltip.machine_max.guide.putty_use", ImmutableMap.of(
            zh_cn, "填平选中的自定义连接点。未直接瞄准连接点时，自动选取附近的空闲连接点。",
            en_us, "Fill the selected hole. Aim at the part to select the nearest free connector."
    )),
    GUIDE_PUTTY_LIMIT("tooltip.machine_max.guide.putty_limit", ImmutableMap.of(
            zh_cn, "无法填补预设连接点或已被占用的连接点。",
            en_us, "Preset and occupied connectors cannot be filled."
    )),
    GUIDE_CROWBAR("tooltip.machine_max.guide.crowbar", ImmutableMap.of(
            zh_cn, "用于拆卸零部件与解除连接。",
            en_us, "Remove parts and disconnect joints."
    )),
    GUIDE_RECOVER("tooltip.machine_max.guide.recover", ImmutableMap.of(
            zh_cn, "回收已脱离连接的零部件。",
            en_us, "Recover a detached part."
    )),
    GUIDE_RISK("tooltip.machine_max.guide.risk", ImmutableMap.of(
            zh_cn, "强行拆卸仍有连接的零部件可能造成损坏。",
            en_us, "Forcing off a connected part may damage it."
    )),
    GUIDE_JOINT("tooltip.machine_max.guide.joint", ImmutableMap.of(
            zh_cn, "潜行对连接点使用时",
            en_us, "When sneaking and using on a connector"
    )),
    GUIDE_DETACH("tooltip.machine_max.guide.detach", ImmutableMap.of(
            zh_cn, "单独断开选中的连接。",
            en_us, "Disconnect only the selected joint."
    )),
    GUIDE_TRACK("tooltip.machine_max.guide.track", ImmutableMap.of(
            zh_cn, "优先拆下整条履带。",
            en_us, "Remove the entire track first."
    )),
    GUIDE_TORCH("tooltip.machine_max.guide.torch", ImmutableMap.of(
            zh_cn, "用于组装、维修和拆解载具。",
            en_us, "Assemble, repair and dismantle vehicles."
    )),
    GUIDE_HOLD("tooltip.machine_max.guide.hold", ImmutableMap.of(
            zh_cn, "对零部件长按使用时",
            en_us, "When holding Use on a part"
    )),
    GUIDE_ASSEMBLE("tooltip.machine_max.guide.assemble", ImmutableMap.of(
            zh_cn, "消耗所需材料，完成零部件的组装或修复受损的载具。",
            en_us, "Use the required materials to finish assembling a part or repair a damaged vehicle."
    )),
    GUIDE_HOLD_WHEEL("tooltip.machine_max.guide.hold_wheel", ImmutableMap.of(
            zh_cn, "对履带轮长按使用时",
            en_us, "When holding Use on a track wheel"
    )),
    GUIDE_REPAIR_TRACK("tooltip.machine_max.guide.repair_track", ImmutableMap.of(
            zh_cn, "组装或修复对应的履带。",
            en_us, "Assemble or repair the attached track."
    )),
    GUIDE_HOLD_SNEAK("tooltip.machine_max.guide.hold_sneak", ImmutableMap.of(
            zh_cn, "潜行长按使用时",
            en_us, "When sneaking and holding Use"
    )),
    GUIDE_SALVAGE("tooltip.machine_max.guide.salvage", ImmutableMap.of(
            zh_cn, "逐步将零部件拆解为原材料。组装进度归零后，再次使用可将其移除。",
            en_us, "Recover materials gradually. At zero assembly progress, use again to remove the part."
    )),
    GUIDE_PAINT("tooltip.machine_max.guide.paint", ImmutableMap.of(
            zh_cn, "为你的载具换上新的涂装。",
            en_us, "Give your vehicle a new paint job."
    )),
    GUIDE_EDIT_PAINT("tooltip.machine_max.guide.edit_paint", ImmutableMap.of(
            zh_cn, "右键载具，先试涂整车或单个部件，再应用。",
            en_us, "Use on a vehicle to preview and apply paint to the whole vehicle or one part."
    )),
    GUIDE_PAINT_LIMIT("tooltip.machine_max.guide.paint_limit", ImmutableMap.of(
            zh_cn, "可用涂装取决于零部件的型号与变体。",
            en_us, "Available finishes depend on the part model and variant."
    )),
    GUIDE_BLUEPRINT("tooltip.machine_max.guide.blueprint", ImmutableMap.of(
            zh_cn, "记录载具的设计，以便日后重复使用。",
            en_us, "Record a vehicle design for future use."
    )),
    GUIDE_BLUEPRINT_USE("tooltip.machine_max.guide.blueprint_use", ImmutableMap.of(
            zh_cn, "为当前载具命名并填写描述，消耗一张空白载具蓝图，获得对应的载具蓝图。原载具不受影响。",
            en_us, "Enter a name and description to turn one blank blueprint into a vehicle blueprint. The original vehicle stays in place."
    )),
    GUIDE_SAVED_DESIGN("tooltip.machine_max.guide.saved_design", ImmutableMap.of(
            zh_cn, "保存的设计",
            en_us, "Saved designs"
    )),
    GUIDE_RESEARCH_TABLE("tooltip.machine_max.guide.research_table", ImmutableMap.of(
            zh_cn, "可在研究台中找到，并可%1$s。",
            en_us, "Find your designs at the Research Table and %1$s."
    )),
    GUIDE_REUSE_DESIGN("tooltip.machine_max.guide.reuse_design", ImmutableMap.of(
            zh_cn, "跨世界、跨服务器使用",
            en_us, "reuse them across worlds and servers"
    )),
    GUIDE_RESIN("tooltip.machine_max.guide.resin", ImmutableMap.of(
            zh_cn, "将整辆载具收纳为可随身携带的装配体。",
            en_us, "Pack an entire vehicle into a portable assembly."
    )),
    GUIDE_RESIN_USE("tooltip.machine_max.guide.resin_use", ImmutableMap.of(
            zh_cn, "消耗一份树脂，将载具收进物品栏。物品栏已满时，装配体会掉落在地上。",
            en_us, "Use one resin to put the assembly in your inventory. If your inventory is full, the assembly drops on the ground."
    )),
    GUIDE_RESIN_WARNING("tooltip.machine_max.guide.resin_warning", ImmutableMap.of(
            zh_cn, "收纳后，原载具将从世界中移除。",
            en_us, "Packing up the vehicle removes it from the world."
    )),
    GUIDE_VEHICLE_USE("tooltip.machine_max.guide.vehicle_use", ImmutableMap.of(
            zh_cn, "对载具使用时",
            en_us, "When used on a vehicle"
    )),
    GUIDE_PDA("tooltip.machine_max.guide.pda", ImmutableMap.of(
            zh_cn, "随身携带的蓝图管理与载具设计工具。",
            en_us, "Manage blueprints and design vehicles on the go."
    )),
    GUIDE_OPEN("tooltip.machine_max.guide.open", ImmutableMap.of(
            zh_cn, "使用时",
            en_us, "When used"
    )),
    GUIDE_MANAGE("tooltip.machine_max.guide.manage", ImmutableMap.of(
            zh_cn, "打开终端，管理已收录的蓝图并配置设计模式快捷栏。",
            en_us, "Manage stored blueprints and set up the design mode hotbar."
    )),
    GUIDE_SNEAK("tooltip.machine_max.guide.sneak", ImmutableMap.of(
            zh_cn, "潜行使用时",
            en_us, "When sneaking and using"
    )),
    GUIDE_TOGGLE("tooltip.machine_max.guide.toggle", ImmutableMap.of(
            zh_cn, "进入或退出设计模式。",
            en_us, "Enter or leave design mode."
    )),
    GUIDE_DESIGN("tooltip.machine_max.guide.design", ImmutableMap.of(
            zh_cn, "在设计模式下使用时",
            en_us, "When used in design mode"
    )),
    GUIDE_PLACE("tooltip.machine_max.guide.place", ImmutableMap.of(
            zh_cn, "根据快捷栏中选中的蓝图放置或安装零部件。",
            en_us, "Place or attach a part using the blueprint selected in the hotbar."
    )),
    TOOLTIP_CROWBAR_SAFE_DISASSEMBLY("tooltip.machine_max.crowbar.safe_disassembly", ImmutableMap.of(
            zh_cn, "互动以安全拆除%1$s",
            en_us, "Interact to safely disassemble %1$s"
    )),
    TOOLTIP_CROWBAR_DETACH_CONNECTOR("tooltip.machine_max.crowbar.detach_connector", ImmutableMap.of(
            zh_cn, "互动以断开%1$s和%2$s的连接",
            en_us, "Interact to detach %1$s from %2$s"
    )),
    TOOLTIP_CROWBAR_UNSAFE_DISASSEMBLY("tooltip.machine_max.crowbar.unsafe_disassembly", ImmutableMap.of(
            zh_cn, "互动以强行拆除%1$s (可能损坏部件)",
            en_us, "Interact to force disassemble %1$s (Could damage part)"
    )),
    TOOLTIP_CROWBAR_DETACH_TRACK("tooltip.machine_max.crowbar.detach_track", ImmutableMap.of(
            zh_cn, "互动以拆下整条%1$s（按完好比例返还履带节）",
            en_us, "Interact to remove the whole %1$s (returns links by remaining material)"
    )),
    TOOLTIP_TRACK_LINK_UNIT("tooltip.machine_max.track.link_unit", ImmutableMap.of(
            zh_cn, "1 件 = 1 节链板，堆叠数就是节数",
            en_us, "One item is one link plate; the stack count is the number of links"
    )),
    TOOLTIP_WRENCH_DISASSEMBLY("tooltip.machine_max.wrench.disassembly", ImmutableMap.of(
            zh_cn, "结构完整性：%1$s/%2$s 潜行互动以安全解除%3$s的固定",
            en_us, "Integrity: %1$s/%2$s Interact to safely unbolt %3$s"
    )),
    TOOLTIP_WRENCH_REPAIR("tooltip.machine_max.wrench.repair", ImmutableMap.of(
            zh_cn, "结构完整性：%2$s/%3$s 部件耐久：%4$s/%5$s 互动以维修%1$s",
            en_us, "Integrity: %2$s/%3$s Durability: %4$s/%5$s Interact to repair %1$s"
    )),
    TOOLTIP_WRENCH_CANT_REPAIR("tooltip.machine_max.wrench.cant_repair", ImmutableMap.of(
            zh_cn, "%1$s已被摧毁，无法修复，潜行互动以解除固定便于拆除",
            en_us, "%1$s has been destroyed, cannot repair. Crouch and interact to unbolt the part"
    )),
    TOOLTIP_WRENCH_NO_NEED_TO_REPAIR("tooltip.machine_max.wrench.no_need_to_repair", ImmutableMap.of(
            zh_cn, "%1$s无需修复或固定",
            en_us, "%1$s is no need to repair"
    )),
    // 编辑器通用文案由主模组提供。各款涂装的名称从内容包的完整 paint 键读取。
    PAINT_TITLE("gui.machine_max.paint.title", ImmutableMap.of(zh_cn, "载具外观", en_us, "Vehicle appearance")),
    PAINT_FIXED("gui.machine_max.paint.fixed", ImmutableMap.of(zh_cn, "这辆载具没有可切换的涂装", en_us, "No alternate finishes on this vehicle")),
    PAINT_OPEN("gui.machine_max.paint.open", ImmutableMap.of(zh_cn, "右键编辑整车涂装", en_us, "Use to edit vehicle paint")),
    PAINT_SCOPE("gui.machine_max.paint.scope", ImmutableMap.of(zh_cn, "涂装范围", en_us, "Paint scope")),
    PAINT_WHOLE("gui.machine_max.paint.whole", ImmutableMap.of(zh_cn, "整车", en_us, "Whole vehicle")),
    PAINT_OPTIONS("gui.machine_max.paint.options", ImmutableMap.of(zh_cn, "可选涂装", en_us, "Finishes")),
    PAINT_MIXED("gui.machine_max.paint.mixed", ImmutableMap.of(zh_cn, "混合涂装", en_us, "Mixed")),
    PAINT_COVERS("gui.machine_max.paint.covers", ImmutableMap.of(zh_cn, "适用 %1$s / %2$s 件", en_us, "Fits %1$s / %2$s parts")),
    PAINT_PENDING("gui.machine_max.paint.pending", ImmutableMap.of(zh_cn, "待应用 %s 件", en_us, "Pending changes: %s")),
    PAINT_COMPARE("gui.machine_max.paint.compare", ImmutableMap.of(zh_cn, "按住对比", en_us, "Hold to compare")),
    PAINT_DISCARD("gui.machine_max.paint.discard", ImmutableMap.of(zh_cn, "放弃试涂", en_us, "Discard")),
    PAINT_APPLY("gui.machine_max.paint.apply", ImmutableMap.of(zh_cn, "应用", en_us, "Apply")),
    PAINT_RESET("gui.machine_max.paint.reset", ImmutableMap.of(zh_cn, "恢复默认", en_us, "Reset to default")),
    PAINT_VIEW("gui.machine_max.paint.view", ImmutableMap.of(zh_cn, "拖动旋转 · 滚轮缩放 · 双击复位", en_us, "Drag to rotate · Scroll to zoom · Double-click to reset")),
    PAINT_WAITING("gui.machine_max.paint.waiting", ImmutableMap.of(zh_cn, "正在应用…", en_us, "Applying…")),
    PAINT_LOADING("gui.machine_max.paint.loading", ImmutableMap.of(zh_cn, "正在读取载具…", en_us, "Loading vehicle…")),
    PAINT_CONFLICT("gui.machine_max.paint.conflict", ImmutableMap.of(zh_cn, "涂装已变化，已刷新", en_us, "Paint changed. Preview refreshed.")),
    PAINT_INVALID("gui.machine_max.paint.invalid", ImmutableMap.of(zh_cn, "涂装选择无效，已刷新", en_us, "Invalid finish. Preview refreshed.")),
    PAINT_LIMIT("gui.machine_max.paint.limit", ImmutableMap.of(zh_cn, "每次最多修改 %s 件", en_us, "Change up to %s parts at a time")),
    PAINT_ORIGINAL("gui.machine_max.paint.original", ImmutableMap.of(zh_cn, "已应用", en_us, "Applied")),
    TOOLTIP_SPRAY_CAN_INTERACT("tooltip.machine_max.spray_can.interact", ImmutableMap.of(
            zh_cn, "互动以喷涂：",
            en_us, "Interact to paint:"
    )),
    TOOLTIP_JADE_SUBPART_DURABILITY("tooltip.machine_max.jade.subpart_durability", ImmutableMap.of(
            zh_cn, "零件耐久: %1$s",
            en_us, "SubPart: %1$s"
    )),
    MESSAGE_BLUEPRINT_SAVED("message.machine_max.blueprint_saved", ImmutableMap.of(
            zh_cn, "蓝图已保存至蓝图库",
            en_us, "Blueprint has been saved to the blueprint library"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_SUCCESS("message.machine_max.blueprint_extract.success", ImmutableMap.of(
            zh_cn, "已取出蓝图，消耗研发点 %1$s",
            en_us, "Blueprint extracted, consumed %1$s research points"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_FAILED("message.machine_max.blueprint_extract.failed", ImmutableMap.of(
            zh_cn, "取出蓝图失败：%1$s",
            en_us, "Failed to extract blueprint: %1$s"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_REASON_NONE("message.machine_max.blueprint_extract.reason.none", ImmutableMap.of(
            zh_cn, "未知原因",
            en_us, "unknown reason"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_REASON_INVALID_STRUCTURE("message.machine_max.blueprint_extract.reason.invalid_structure", ImmutableMap.of(
            zh_cn, "蓝图数据非法",
            en_us, "invalid blueprint data"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_REASON_MISSING_PARTS("message.machine_max.blueprint_extract.reason.missing_parts", ImmutableMap.of(
            zh_cn, "缺少内容包零件",
            en_us, "missing content pack parts"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_REASON_INSUFFICIENT_RP("message.machine_max.blueprint_extract.reason.insufficient_rp", ImmutableMap.of(
            zh_cn, "研发点不足",
            en_us, "insufficient research points"
    )),
    MESSAGE_BLUEPRINT_EXTRACT_REASON_UNKNOWN_BLUEPRINT("message.machine_max.blueprint_extract.reason.unknown_blueprint", ImmutableMap.of(
            zh_cn, "未知蓝图",
            en_us, "unknown blueprint"
    )),
    MESSAGE_BLUEPRINT_ERROR("message.machine_max.blueprint_error", ImmutableMap.of(
            zh_cn, "保存蓝图失败: %1$s",
            en_us, "Failed to save blueprint: %1$s"
    )),
    MESSAGE_ASSEMBLY_LOCKED("message.machine_max.assembly.locked", ImmutableMap.of(
            zh_cn, "无法装配 %1$s：需先完成对应研发，或持有该零件的制造蓝图",
            en_us, "Cannot assemble %1$s: research it first or hold its fabricating blueprint"
    )),
    MESSAGE_BLUEPRINT_PASS("message.machine_max.blueprint_pass", ImmutableMap.of(
            zh_cn, "未选中任何载具，取消保存蓝图",
            en_us, "No vehicle selected, skipping blueprint save"
    )),
    MESSAGE_BLUEPRINT_PLACE_FAILED("message.machine_max.blueprint.place_failed", ImmutableMap.of(
            zh_cn, "空间不足，无法部署载具",
            en_us, "No enough space to deploy vehicle"
    )),
    MESSAGE_VEHICLE_PLACE_FAILED("message.machine_max.vehicle.place_failed", ImmutableMap.of(
            zh_cn, "部署载具失败: %1$s",
            en_us, "Failed to deploy vehicle: %1$s"
    )),
    MESSAGE_PART_PLACE_FAILED("message.machine_max.part.place_failed", ImmutableMap.of(
            zh_cn, "放置部件失败: %1$s",
            en_us, "Failed to place part: %1$s"
    )),
    // 命令：载具召唤（/mm vehicle summon）
    COMMAND_VEHICLE_SUMMON_SUCCESS("command.machine_max.vehicle.summon.success", ImmutableMap.of(
            zh_cn, "已召唤 %1$s（%2$s），%3$s 个部件，落点 %4$s",
            en_us, "Summoned %1$s (%2$s), %3$s parts at %4$s"
    )),
    COMMAND_VEHICLE_SUMMON_UNKNOWN_TEMPLATE("command.machine_max.vehicle.summon.unknown_template", ImmutableMap.of(
            zh_cn, "未知载具模板: %1$s；模板 id 需写成 命名空间:路径，完整列表见 /mm vehicle list_templates",
            en_us, "Unknown vehicle template: %1$s; ids are namespace:path, see /mm vehicle list_templates"
    )),
    COMMAND_VEHICLE_SUMMON_REJECTED("command.machine_max.vehicle.summon.rejected", ImmutableMap.of(
            zh_cn, "落点校验未通过，无法在 %2$s 召唤: %1$s",
            en_us, "Placement check failed, cannot summon at %2$s: %1$s"
    )),
    COMMAND_VEHICLE_SUMMON_FORCE_IGNORED("command.machine_max.vehicle.summon.force_ignored", ImmutableMap.of(
            zh_cn, "已忽略落点校验: %1$s",
            en_us, "Placement checks ignored: %1$s"
    )),
    COMMAND_VEHICLE_SUMMON_REASON_OUT_OF_BOUNDS("command.machine_max.vehicle.summon.reason.out_of_bounds", ImmutableMap.of(
            zh_cn, "落点超出世界边界或建造高度",
            en_us, "outside the world border or build height"
    )),
    COMMAND_VEHICLE_SUMMON_REASON_CHUNKS_UNLOADED("command.machine_max.vehicle.summon.reason.chunks_unloaded", ImmutableMap.of(
            zh_cn, "目标区块未加载",
            en_us, "target chunks are not loaded"
    )),
    COMMAND_VEHICLE_SUMMON_REASON_BLOCK_COLLISION("command.machine_max.vehicle.summon.reason.block_collision", ImmutableMap.of(
            zh_cn, "落点与方块重叠",
            en_us, "overlaps solid blocks"
    )),
    COMMAND_VEHICLE_SUMMON_REASON_OCCUPIED("command.machine_max.vehicle.summon.reason.occupied", ImmutableMap.of(
            zh_cn, "落点被玩家或在场的载具占用",
            en_us, "occupied by a player or an existing vehicle"
    )),
    COMMAND_VEHICLE_SUMMON_REASON_UNKNOWN("command.machine_max.vehicle.summon.reason.unknown", ImmutableMap.of(
            zh_cn, "落点不合适",
            en_us, "the spot is not usable"
    )),
    COMMAND_VEHICLE_SUMMON_FAILED("command.machine_max.vehicle.summon.failed", ImmutableMap.of(
            zh_cn, "召唤失败: %1$s",
            en_us, "Summon failed: %1$s"
    )),
    // 履带：铺设、建造、维修与拆除
    MESSAGE_TRACK_NO_WHEEL("message.machine_max.track.no_wheel", ImmutableMap.of(
            zh_cn, "履带：准星没有指向可用的轮子",
            en_us, "Track: no usable wheel under the crosshair"
    )),
    MESSAGE_TRACK_INVALID_TYPE("message.machine_max.track.invalid_type", ImmutableMap.of(
            zh_cn, "履带：物品没有有效的履带型号",
            en_us, "Track: this item carries no valid track fitting"
    )),
    MESSAGE_TRACK_DRAFT_STARTED("message.machine_max.track.draft_started", ImmutableMap.of(
            zh_cn, "履带：主动轮 %1$s，依次右键其余履带轮，最后右键主动轮闭合",
            en_us, "Track: sprocket %1$s — right-click the other track wheels in order, then the sprocket again to close"
    )),
    MESSAGE_TRACK_OTHER_VEHICLE("message.machine_max.track.other_vehicle", ImmutableMap.of(
            zh_cn, "履带：请先闭合或取消另一辆载具上的履带",
            en_us, "Track: close or cancel the track on the other vehicle first"
    )),
    MESSAGE_TRACK_MIN_MEMBERS("message.machine_max.track.min_members", ImmutableMap.of(
            zh_cn, "履带：至少需要 %1$s 个轮子（含主动轮）",
            en_us, "Track: at least %1$s wheels are required (sprocket included)"
    )),
    MESSAGE_TRACK_CLOSE_FAILED("message.machine_max.track.close_failed", ImmutableMap.of(
            zh_cn, "履带：闭合失败，检查轮组与履带厚度",
            en_us, "Track: closing failed — check the wheel set and the track thickness"
    )),
    MESSAGE_TRACK_NEED_LINKS("message.machine_max.track.need_links", ImmutableMap.of(
            zh_cn, "履带：需要 %1$s 节，持有 %2$s 节",
            en_us, "Track: %1$s links required, %2$s held"
    )),
    MESSAGE_TRACK_BUILD_NEED("message.machine_max.track.build_need", ImmutableMap.of(
            zh_cn, "履带：建造需要 %1$s 节，持有 %2$s 节",
            en_us, "Track: building needs %1$s links, %2$s held"
    )),
    MESSAGE_TRACK_BREACH_NEED("message.machine_max.track.breach_need", ImmutableMap.of(
            zh_cn, "履带：该断口需要 %1$s 节，持有 %2$s 节",
            en_us, "Track: this breach needs %1$s links, %2$s held"
    )),
    MESSAGE_TRACK_FULL("message.machine_max.track.full", ImmutableMap.of(
            zh_cn, "履带：本条带已满",
            en_us, "Track: this belt is already full"
    )),
    MESSAGE_TRACK_WAITING_WHEELS("message.machine_max.track.waiting_wheels", ImmutableMap.of(
            zh_cn, "履带：其他轮组尚未装配完成",
            en_us, "Track: the other wheel groups are not assembled yet"
    )),
    MESSAGE_TRACK_CLOSED("message.machine_max.track.closed", ImmutableMap.of(
            zh_cn, "履带闭合：%1$s 个轮子，%2$s 节",
            en_us, "Track closed: %1$s wheels, %2$s links"
    )),
    MESSAGE_TRACK_DUPLICATE_WHEEL("message.machine_max.track.duplicate_wheel", ImmutableMap.of(
            zh_cn, "履带：该轮已在本次铺设中",
            en_us, "Track: that wheel is already part of this layout"
    )),
    MESSAGE_TRACK_WHEEL_ADDED("message.machine_max.track.wheel_added", ImmutableMap.of(
            zh_cn, "履带：加入 %1$s（共 %2$s 个履带轮，需 %3$s 节，持有 %4$s 节）",
            en_us, "Track: added %1$s (%2$s track wheels, %3$s links needed, %4$s held)"
    )),
    MESSAGE_TRACK_WHEEL_UNDONE("message.machine_max.track.wheel_undone", ImmutableMap.of(
            zh_cn, "履带：撤销 %1$s",
            en_us, "Track: removed %1$s"
    )),
    MESSAGE_TRACK_DRAFT_CANCELLED("message.machine_max.track.draft_cancelled", ImmutableMap.of(
            zh_cn, "履带：已取消铺设",
            en_us, "Track: layout cancelled"
    )),
    MESSAGE_TRACK_USE_CROWBAR("message.machine_max.track.use_crowbar", ImmutableMap.of(
            zh_cn, "履带：拆卸履带请用撬棍",
            en_us, "Track: use a crowbar to remove the track"
    )),
    MESSAGE_TRACK_NOT_IN_TRACK("message.machine_max.track.not_in_track", ImmutableMap.of(
            zh_cn, "履带：该轮不在履带中",
            en_us, "Track: that wheel is not part of a track"
    )),
    MESSAGE_TRACK_NO_WHEEL_RADIUS("message.machine_max.track.no_wheel_radius", ImmutableMap.of(
            zh_cn, "履带：该零件没有轮半径，不能作为履带成员",
            en_us, "Track: that part has no wheel radius and cannot be a track member"
    )),
    MESSAGE_TRACK_OTHER_TRACK("message.machine_max.track.other_track", ImmutableMap.of(
            zh_cn, "履带：该轮已属于另一条履带",
            en_us, "Track: that wheel already belongs to another track"
    )),
    // 蓝图终端
    MESSAGE_PDA_DEPOSIT_SUCCESS("message.machine_max.pda.deposit.success", ImmutableMap.of(
            zh_cn, "已存入 %1$s 张蓝图",
            en_us, "Stored %1$s blueprint(s)"
    )),
    MESSAGE_PDA_DEPOSIT_REJECTED("message.machine_max.pda.deposit.rejected", ImmutableMap.of(
            zh_cn, "%1$s 张蓝图已收纳，未重复存入",
            en_us, "%1$s blueprint(s) already stored"
    )),
    MESSAGE_PDA_DESIGN_MODE_ENTER("message.machine_max.pda.design_mode.enter", ImmutableMap.of(
            zh_cn, "已进入设计模式",
            en_us, "Design mode enabled"
    )),
    MESSAGE_PDA_DESIGN_MODE_EXIT("message.machine_max.pda.design_mode.exit", ImmutableMap.of(
            zh_cn, "已退出设计模式",
            en_us, "Design mode disabled"
    )),
    // 创造模式物品栏
    ITEM_GROUP_MAIN("itemGroup.machine_max.main", ImmutableMap.of(
            zh_cn, "MachineMax: 工具与材料",
            en_us, "MachineMax: Materials and Tools"
    )),
    ITEM_GROUP_PART("itemGroup.machine_max.part", ImmutableMap.of(
            zh_cn, "MachineMax: 零部件",
            en_us, "MachineMax: Parts"
    )),
    ITEM_GROUP_FITTING("itemGroup.machine_max.fitting", ImmutableMap.of(
            zh_cn, "MachineMax: 配件",
            en_us, "MachineMax: Fittings"
    )),
    ITEM_GROUP_VEHICLE_BLUEPRINT("itemGroup.machine_max.vehicle_blueprint", ImmutableMap.of(
            zh_cn, "MachineMax: 载具设计图",
            en_us, "MachineMax: Vehicle Designs"
    )),
    ITEM_GROUP_FABRICATING_BLUEPRINT("itemGroup.machine_max.fabricating_blueprint", ImmutableMap.of(
            zh_cn, "MachineMax: 制造蓝图",
            en_us, "MachineMax: Fabricating Blueprints"
    )),
    ITEM_GROUP_ASSEMBLY("itemGroup.machine_max.assembly", ImmutableMap.of(
            zh_cn, "MachineMax: 装配体",
            en_us, "MachineMax: Assembly"
    )),
    // 物品
    BLOCK_FABRICATOR("block.machine_max.fabricator", ImmutableMap.of(
            zh_cn, "制造器(WIP)",
            en_us, "Fabricator(WIP)"
    )),
    BLOCK_RESEARCH_TABLE("block.machine_max.research_table", ImmutableMap.of(
            zh_cn, "研究台",
            en_us, "Research Table"
    )),
    ITEM_DRILL("item.machine_max.drill", ImmutableMap.of(
            zh_cn, "电钻",
            en_us, "Power Drill"
    )),
    ITEM_PUTTY("item.machine_max.putty", ImmutableMap.of(
            zh_cn, "补土",
            en_us, "Putty"
    )),
    HUD_PUTTY_COOLDOWN("hud.hint.machine_max.putty.cooldown", ImmutableMap.of(
            zh_cn, "补土冷却中",
            en_us, "Putty cooling down"
    )),
    HUD_PUTTY_PRESET("hud.hint.machine_max.putty.preset", ImmutableMap.of(
            zh_cn, "无法填补预设连接点",
            en_us, "Built-in connectors cannot be filled"
    )),
    HUD_PUTTY_READY("hud.hint.machine_max.putty.ready", ImmutableMap.of(
            zh_cn, "[%1$s] 填孔",
            en_us, "[%1$s] Fill hole"
    )),
    HUD_DRILL_CURVED("hud.hint.machine_max.drill.curved", ImmutableMap.of(
            zh_cn, "空间吸附（曲面）",
            en_us, "Space snap (curved)"
    )),
    HUD_DRILL_FREE("hud.hint.machine_max.drill.free", ImmutableMap.of(
            zh_cn, "无吸附",
            en_us, "Free"
    )),
    HUD_DRILL_NO_SURFACE("hud.hint.machine_max.drill.no_surface", ImmutableMap.of(
            zh_cn, "吸附位置无有效表面",
            en_us, "No valid surface at snap point"
    )),
    HUD_DRILL_STEP("hud.hint.machine_max.drill.step", ImmutableMap.of(
            zh_cn, "[%1$s] 精度 %2$s m",
            en_us, "[%1$s] Step %2$s m"
    )),
    HUD_DRILL_MODE("hud.hint.machine_max.drill.mode", ImmutableMap.of(
            zh_cn, "[%1$s] %2$s",
            en_us, "[%1$s] %2$s"
    )),
    HUD_DRILL_SPACE("hud.hint.machine_max.drill.space", ImmutableMap.of(
            zh_cn, "空间吸附",
            en_us, "Space snap"
    )),
    HUD_DRILL_SURFACE("hud.hint.machine_max.drill.surface", ImmutableMap.of(
            zh_cn, "表面吸附",
            en_us, "Surface snap"
    )),
    HUD_DRILL_COOLDOWN("hud.hint.machine_max.drill.cooldown", ImmutableMap.of(
            zh_cn, "电钻冷却中",
            en_us, "Drill cooling down"
    )),
    HUD_DRILL_FULL("hud.hint.machine_max.drill.full", ImmutableMap.of(
            zh_cn, "该子零件的孔位已满",
            en_us, "Hole limit reached on this sub-part"
    )),
    HUD_DRILL_INVALID("hud.hint.machine_max.drill.invalid", ImmutableMap.of(
            zh_cn, "无法确定打孔方向",
            en_us, "Cannot determine drilling direction"
    )),
    HUD_DRILL_LOCKED("hud.hint.machine_max.drill.locked", ImmutableMap.of(
            zh_cn, "当前无法编辑载具",
            en_us, "Vehicle cannot be edited right now"
    )),
    HUD_DRILL_MATERIAL("hud.hint.machine_max.drill.material", ImmutableMap.of(
            zh_cn, "此表面不可打孔",
            en_us, "Cannot drill into this surface"
    )),
    HUD_DRILL_COORDINATES("hud.hint.machine_max.drill.coordinates", ImmutableMap.of(
            zh_cn, "X: %1$s  Y: %2$s  Z: %3$s (m)",
            en_us, "X: %1$s  Y: %2$s  Z: %3$s (m)"
    )),
    HUD_DRILL_READY("hud.hint.machine_max.drill.ready", ImmutableMap.of(
            zh_cn, "[%1$s] 打孔",
            en_us, "[%1$s] Drill hole"
    )),
    HUD_DRILL_TOO_CLOSE("hud.hint.machine_max.drill.too_close", ImmutableMap.of(
            zh_cn, "离已有连接点太近",
            en_us, "Too close to another connector"
    )),
    ITEM_CROWBAR("item.machine_max.crowbar", ImmutableMap.of(
            zh_cn, "撬棍",
            en_us, "Crowbar"
    )),
    ITEM_WELDING_TORCH("item.machine_max.welding_torch", ImmutableMap.of(
            zh_cn, "焊枪",
            en_us, "Welding Torch"
    )),
    ITEM_SPRAY_CAN("item.machine_max.spray_can", ImmutableMap.of(
            zh_cn, "喷漆罐",
            en_us, "Spray Can"
    )),
    ITEM_ENDER_GK_RESIN("item.machine_max.ender_gk_resin", ImmutableMap.of(
            zh_cn, "末影GK树脂",
            en_us, "Ender GK Resin"
    )),
    ITEM_EMPTY_BLUEPRINT("item.machine_max.empty_blueprint", ImmutableMap.of(
            zh_cn, "空白载具蓝图",
            en_us, "Empty Vehicle Blueprint"
    )),
    ITEM_FABRICATING_BLUEPRINT("item.machine_max.fabricating_blueprint", ImmutableMap.of(
            zh_cn, "制造蓝图",
            en_us, "Fabricating Blueprint"
    )),
    ITEM_PART_FABRICATING_BLUEPRINT("item.machine_max.part_fabricating_blueprint", ImmutableMap.of(
            zh_cn, "零件制造蓝图",
            en_us, "Part Fabricating Blueprint"
    )),
    ITEM_STRUCTURAL_COMPONENT_1("item.machine_max.structural_component_1", ImmutableMap.of(
            zh_cn, "初级结构部件",
            en_us, "Basic Structural Component"
    )),
    ITEM_MECHANIC_COMPONENT_1("item.machine_max.mechanic_component_1", ImmutableMap.of(
            zh_cn, "初级机械构件",
            en_us, "Basic Mechanical Component"
    )),
    ITEM_WEAPON_COMPONENT_1("item.machine_max.weapon_component_1", ImmutableMap.of(
            zh_cn, "初级武器零件",
            en_us, "Basic Weapon Component"
    )),
    ITEM_ELECTRONIC_COMPONENT_1("item.machine_max.electronic_component_1", ImmutableMap.of(
            zh_cn, "初级电子元件",
            en_us, "Basic Electronic Component"
    )),
    ITEM_POWER_COMPONENT_1("item.machine_max.power_component_1", ImmutableMap.of(
            zh_cn, "初级能源组件",
            en_us, "Basic Power Component"
    )),
    ITEM_ENERGETIC_COMPONENT_1("item.machine_max.energetic_component_1", ImmutableMap.of(
            zh_cn, "初级含能材料",
            en_us, "Basic Energetic Material"
    )),
    ITEM_PDA("item.machine_max.pda", ImmutableMap.of(
            zh_cn, "蓝图终端",
            en_us, "Blueprint Terminal"
    )),
    ITEM_TARGET_DESIGNATOR("item.machine_max.target_designator", ImmutableMap.of(
            zh_cn, "目标指示器",
            en_us, "Target Designator"
    )),
    // 物品音效
    SUBTITLES_ITEM_WELDING_TORCH_START("subtitles.item.welding_torch.start", ImmutableMap.of(
            zh_cn, "焊枪启动",
            en_us, "Welding torch starts"
    )),
    SUBTITLES_ITEM_WELDING_TORCH_LOOP("subtitles.item.welding_torch.loop", ImmutableMap.of(
            zh_cn, "焊接中",
            en_us, "Welding torch running"
    )),
    SUBTITLES_ITEM_WELDING_TORCH_END("subtitles.item.welding_torch.end", ImmutableMap.of(
            zh_cn, "焊枪关闭",
            en_us, "Welding torch stops"
    )),
    // 菜单
    GUI_WELCOME_TITLE("gui.machine_max.welcome.title", ImmutableMap.of(
            zh_cn, "欢迎参与 Machine Max Beta 公开测试!",
            en_us, "Welcome to Machine Max Beta!"
    )),
    GUI_WELCOME_CONTENT("gui.machine_max.welcome.content", ImmutableMap.of(
            zh_cn, "这是一款以物理和载具组装为主题的 Minecraft模组。\n本模组仍处于早期版本，可能存在各类问题，不代表最终品质。\n使用旧有存档时请务必做好备份工作。\n\n祝游玩愉快！",
            en_us, "This is a Minecraft mod themed around physics and vehicle assembly.\nThis mod is still in an early version, may have various issues, and does not represent final quality.\nPlease make sure to back up your old saves.\n\nHave fun!"
    )),
    GUI_WELCOME_PROCEED("gui.machine_max.welcome.proceed", ImmutableMap.of(
            zh_cn, "确认",
            en_us, "Confirm"
    )),
    GUI_WELCOME_DONT_SHOW_AGAIN("gui.machine_max.welcome.dont_show_again", ImmutableMap.of(
            zh_cn, "不再显示此页面",
            en_us, "Don't show this again"
    )),
    GUI_SET_VEHICLE_NAME("gui.machine_max.set_vehicle_name", ImmutableMap.of(
            en_us, "Set Vehicle Name"
    )),
    GUI_CONFIRM("gui.machine_max.confirm", ImmutableMap.of(
            zh_cn, "确认",
            en_us, "Confirm"
    )),
    GUI_CANCEL("gui.machine_max.cancel", ImmutableMap.of(
            zh_cn, "取消",
            en_us, "Cancel"
    )),
    // 载具控制面板：履带状态（徽标四态 + links/N）
    GUI_PANEL_TRACKS("gui.machine_max.panel.tracks", ImmutableMap.of(
            zh_cn, "履带",
            en_us, "TRACKS"
    )),
    GUI_PANEL_TRACK_INTACT("gui.machine_max.panel.track.intact", ImmutableMap.of(
            zh_cn, "完整",
            en_us, "INTACT"
    )),
    GUI_PANEL_TRACK_DAMAGED("gui.machine_max.panel.track.damaged", ImmutableMap.of(
            zh_cn, "受损",
            en_us, "DAMAGED"
    )),
    GUI_PANEL_TRACK_BROKEN("gui.machine_max.panel.track.broken", ImmutableMap.of(
            zh_cn, "断开",
            en_us, "BROKEN"
    )),
    GUI_PANEL_TRACK_UNBUILT("gui.machine_max.panel.track.unbuilt", ImmutableMap.of(
            zh_cn, "未建造",
            en_us, "UNBUILT"
    )),
    GUI_ENTER_VEHICLE_NAME("gui.machine_max.enter_vehicle_name", ImmutableMap.of(
            zh_cn, "设置载具名称",
            en_us, "Enter Vehicle Name"
    )),
    GUI_ENTER_VEHICLE_DESCRIPTION("gui.machine_max.enter_vehicle_description", ImmutableMap.of(
            zh_cn, "设置设计描述（可选）",
            en_us, "Enter design description (optional)"
    )),
    GUI_FABRICATOR_RECIPES("gui.machine_max.fabricator.recipes", ImmutableMap.of(
            zh_cn, "配方列表",
            en_us, "Recipes"
    )),
    GUI_FABRICATOR_TASKS("gui.machine_max.fabricator.tasks", ImmutableMap.of(
            zh_cn, "制造任务",
            en_us, "Tasks"
    )),
    GUI_FABRICATOR_PREVIEW("gui.machine_max.fabricator.preview", ImmutableMap.of(
            zh_cn, "预览",
            en_us, "Preview"
    )),
    GUI_FABRICATOR_MATERIALS("gui.machine_max.fabricator.materials", ImmutableMap.of(
            zh_cn, "所需材料",
            en_us, "Material requirements"
    )),
    GUI_FABRICATOR_FREE_SLOTS("gui.machine_max.fabricator.free_slots", ImmutableMap.of(
            zh_cn, "任务队列空闲剩余: %1$s/%2$s",
            en_us, "Idle task queue: %1$s/%2$s"
    )),
    GUI_FABRICATOR_INSUFFICIENT_MATERIALS("gui.machine_max.fabricator.insufficient_materials", ImmutableMap.of(
            zh_cn, "材料不足",
            en_us, "Insufficient materials"
    )),
    GUI_FABRICATOR_NO_FREE_SLOTS("gui.machine_max.fabricator.no_free_slots", ImmutableMap.of(
            zh_cn, "任务队列已满",
            en_us, "Task queue is full"
    )),
    GUI_FABRICATOR_START_PRODUCTION("gui.machine_max.fabricator.start_production", ImmutableMap.of(
            zh_cn, "开始制造",
            en_us, "FABRICATE"
    )),
    GUI_FABRICATOR_CANCEL_TASK("gui.machine_max.fabricator.cancel_task", ImmutableMap.of(
            zh_cn, "取消任务",
            en_us, "CANCEL"
    )),
    GUI_FABRICATOR_COLLECT_TASK("gui.machine_max.fabricator.collect_task", ImmutableMap.of(
            zh_cn, "领取产出",
            en_us, "CLAIM"
    )),
    GUI_FABRICATOR_COLLECT_ALL_TASK("gui.machine_max.fabricator.collect_all_task", ImmutableMap.of(
            zh_cn, "领取所有产出",
            en_us, "CLAIM ALL"
    )),
    GUI_FABRICATOR_SEARCH_HINT("gui.machine_max.fabricator.search_hint", ImmutableMap.of(
            zh_cn, "搜索配方…",
            en_us, "Search recipe…"
    )),
    GUI_FABRICATOR_STATUS_QUEUED("gui.machine_max.fabricator.status.queued", ImmutableMap.of(
            zh_cn, "排队中",
            en_us, "Queued"
    )),
    GUI_FABRICATOR_STATUS_PRODUCING("gui.machine_max.fabricator.status.producing", ImmutableMap.of(
            zh_cn, "制造中",
            en_us, "Producing"
    )),
    GUI_FABRICATOR_STATUS_COMPLETED("gui.machine_max.fabricator.status.completed", ImmutableMap.of(
            zh_cn, "已完成",
            en_us, "Completed"
    )),
    GUI_FABRICATOR_STATUS_IDLE("gui.machine_max.fabricator.status.idle", ImmutableMap.of(
            zh_cn, "空闲",
            en_us, "Idle"
    )),
    GUI_FABRICATOR_READY_FOR_COLLECTION("gui.machine_max.fabricator.ready_for_collection", ImmutableMap.of(
            zh_cn, "已完成",
            en_us, "Complete!"
    )),
    GUI_FABRICATOR_ESTIMATED_TIME("gui.machine_max.fabricator.estimated_time", ImmutableMap.of(
            zh_cn, "预计: %s",
            en_us, "EST: %s"
    )),
    GUI_FABRICATOR_REMAINING_TIME("gui.machine_max.fabricator.remaining_time", ImmutableMap.of(
            zh_cn, "剩余: %s",
            en_us, "Remaining: %s"
    )),
    GUI_FABRICATOR_NO_ITEM("gui.machine_max.fabricator.no_item", ImmutableMap.of(
            zh_cn, "无物品",
            en_us, "No Item"
    )),
    GUI_FABRICATOR_SELECT_RECIPE_HINT("gui.machine_max.fabricator.select_recipe_hint", ImmutableMap.of(
            zh_cn, "选择配方查看详情",
            en_us, "Select a recipe to view details"
    )),
    GUI_FABRICATOR_RECIPE_DETAILS("gui.machine_max.fabricator.recipe_details", ImmutableMap.of(
            zh_cn, "配方详情",
            en_us, "Recipe Details"
    )),
    GUI_FABRICATOR_ACTUAL_TIME("gui.machine_max.fabricator.actual_time", ImmutableMap.of(
            zh_cn, "制造时间: %s",
            en_us, "Fabrication Time: %s"
    )),
    GUI_FABRICATOR_BASE_TIME("gui.machine_max.fabricator.base_time", ImmutableMap.of(
            zh_cn, "基础时间: %s",
            en_us, "Base Time: %s"
    )),
    GUI_FABRICATOR_EFFICIENCY("gui.machine_max.fabricator.efficiency", ImmutableMap.of(
            zh_cn, "效率: %sx",
            en_us, "Efficiency: %sx"
    )),
    GUI_FABRICATOR_OUTPUT_COUNT("gui.machine_max.fabricator.output_count", ImmutableMap.of(
            zh_cn, "产出数量: %s",
            en_us, "Output Count: %s"
    )),
    GUI_FABRICATOR_RECIPE_DESCRIPTION("gui.machine_max.fabricator.recipe_description", ImmutableMap.of(
            zh_cn, "配方描述:",
            en_us, "Recipe Description:"
    )),
    GUI_FABRICATOR_ITEM_DESCRIPTION("gui.machine_max.fabricator.item_description", ImmutableMap.of(
            zh_cn, "物品描述:",
            en_us, "Item Description:"
    )),
    // 研究台界面
    GUI_RESEARCH_FREE_RP("gui.machine_max.research.free_rp", ImmutableMap.of(
            zh_cn, "\uD83D\uDD2C自由研发点：",
            en_us, "\uD83D\uDD2CFree Research Points:"
    )),
    GUI_RESEARCH_TITLE("gui.machine_max.research.title", ImmutableMap.of(
            zh_cn, "研究台",
            en_us, "Research Table"
    )),
    GUI_RESEARCH_TAB_RESEARCH("gui.machine_max.research.tab.research", ImmutableMap.of(
            zh_cn, "研发",
            en_us, "Research"
    )),
    GUI_RESEARCH_TAB_LIBRARY("gui.machine_max.research.tab.library", ImmutableMap.of(
            zh_cn, "蓝图库",
            en_us, "Library"
    )),
    GUI_RESEARCH_SEARCH_PLACEHOLDER("gui.machine_max.research.search_placeholder", ImmutableMap.of(
            zh_cn, "搜索研发项目或载具",
            en_us, "Search projects or vehicles"
    )),
    GUI_RESEARCH_EXPAND_ALL("gui.machine_max.research.expand_all", ImmutableMap.of(
            zh_cn, "展开全部",
            en_us, "Expand All"
    )),
    GUI_RESEARCH_COLLAPSE_ALL("gui.machine_max.research.collapse_all", ImmutableMap.of(
            zh_cn, "折叠全部",
            en_us, "Collapse All"
    )),
    GUI_RESEARCH_STATUS_DONE("gui.machine_max.research.status.done", ImmutableMap.of(
            zh_cn, "已完成",
            en_us, "Completed"
    )),
    GUI_RESEARCH_STATUS_AVAILABLE("gui.machine_max.research.status.available", ImmutableMap.of(
            zh_cn, "可研发",
            en_us, "Available"
    )),
    GUI_RESEARCH_STATUS_INSUFFICIENT("gui.machine_max.research.status.insufficient", ImmutableMap.of(
            zh_cn, "材料不足",
            en_us, "Missing Materials"
    )),
    GUI_RESEARCH_STATUS_PREREQUISITE_MISSING("gui.machine_max.research.status.prerequisite_missing", ImmutableMap.of(
            zh_cn, "前置未完成",
            en_us, "Prerequisite Missing"
    )),
    GUI_RESEARCH_STATUS_UNREACHABLE("gui.machine_max.research.status.unreachable", ImmutableMap.of(
            zh_cn, "不可研发",
            en_us, "Unreachable"
    )),
    GUI_RESEARCH_NOTE_ADDITIONAL("gui.machine_max.research.note.additional", ImmutableMap.of(
            zh_cn, "另需 %1$s 项",
            en_us, "%1$s more required"
    )),
    GUI_RESEARCH_GROUP_PROGRESS("gui.machine_max.research.group.progress", ImmutableMap.of(
            zh_cn, "已完成 %1$s / %2$s",
            en_us, "Completed %1$s / %2$s"
    )),
    GUI_RESEARCH_DETAIL_EMPTY("gui.machine_max.research.detail.empty", ImmutableMap.of(
            zh_cn, "选择左侧条目查看详情",
            en_us, "Select an entry to view details"
    )),
    GUI_RESEARCH_DETAIL_PREVIEW("gui.machine_max.research.detail.preview", ImmutableMap.of(
            zh_cn, "产物预览",
            en_us, "Product Preview"
    )),
    GUI_RESEARCH_DETAIL_POINTS("gui.machine_max.research.detail.points", ImmutableMap.of(
            zh_cn, "研发点",
            en_us, "Research Points"
    )),
    GUI_RESEARCH_DETAIL_MATERIALS("gui.machine_max.research.detail.materials", ImmutableMap.of(
            zh_cn, "研发材料",
            en_us, "Research Materials"
    )),
    GUI_RESEARCH_DETAIL_PREREQUISITES("gui.machine_max.research.detail.prerequisites", ImmutableMap.of(
            zh_cn, "前置条件",
            en_us, "Prerequisites"
    )),
    GUI_RESEARCH_DETAIL_DESCRIPTION("gui.machine_max.research.detail.description", ImmutableMap.of(
            zh_cn, "说明",
            en_us, "Description"
    )),
    GUI_RESEARCH_DETAIL_DISTRIBUTION("gui.machine_max.research.detail.distribution", ImmutableMap.of(
            zh_cn, "状态分布",
            en_us, "Status Breakdown"
    )),
    GUI_RESEARCH_DETAIL_NO_PREVIEW("gui.machine_max.research.detail.no_preview", ImmutableMap.of(
            zh_cn, "无可预览产物",
            en_us, "No product to preview"
    )),
    GUI_RESEARCH_DETAIL_NO_PREREQUISITE("gui.machine_max.research.detail.no_prerequisite", ImmutableMap.of(
            zh_cn, "无前置条件，位于组根层。",
            en_us, "No prerequisite, at the group root."
    )),
    GUI_RESEARCH_DETAIL_UNFINISHED("gui.machine_max.research.detail.unfinished", ImmutableMap.of(
            zh_cn, "未完成",
            en_us, "Unfinished"
    )),
    GUI_RESEARCH_DETAIL_OTHER_GROUP("gui.machine_max.research.detail.other_group", ImmutableMap.of(
            zh_cn, "其他分组",
            en_us, "Other Group"
    )),
    GUI_RESEARCH_DETAIL_NO_ACTION("gui.machine_max.research.detail.no_action", ImmutableMap.of(
            zh_cn, "当前状态无可执行操作",
            en_us, "No action available in the current state"
    )),
    GUI_RESEARCH_DETAIL_DEFAULT_DESCRIPTION("gui.machine_max.research.detail.default_description", ImmutableMap.of(
            zh_cn, "研发完成后面向该零件产出制造蓝图，之后可据蓝图制造与装配。",
            en_us, "Once researched, the part's fabricating blueprint can be transcribed and then used to fabricate and assemble it."
    )),
    GUI_RESEARCH_DETAIL_GROUP_HINT("gui.machine_max.research.detail.group_hint", ImmutableMap.of(
            zh_cn, "组头显示该组名称与「已完成 / 总数」，兼作进度总览。组内条目按前置关系缩进，缩进连接线表示依赖层级；不可研发的条目置于组根层并标注原因。",
            en_us, "A group header shows its name and \"completed / total\", doubling as a progress overview. Entries are indented by prerequisite depth; unreachable entries stay at the group root with the reason marked."
    )),
    GUI_RESEARCH_REASON_CYCLE("gui.machine_max.research.reason.cycle", ImmutableMap.of(
            zh_cn, "位于依赖环上，该条目永远无法研发",
            en_us, "On a prerequisite cycle, this entry can never be researched"
    )),
    GUI_RESEARCH_ACTION_RESEARCH("gui.machine_max.research.action.research", ImmutableMap.of(
            zh_cn, "开始研究",
            en_us, "Start Research"
    )),
    GUI_RESEARCH_ACTION_TAKE("gui.machine_max.research.action.take", ImmutableMap.of(
            zh_cn, "取出",
            en_us, "Extract"
    )),
    GUI_RESEARCH_ACTION_RENAME("gui.machine_max.research.action.rename", ImmutableMap.of(
            zh_cn, "改名",
            en_us, "Rename"
    )),
    GUI_RESEARCH_ACTION_DELETE("gui.machine_max.research.action.delete", ImmutableMap.of(
            zh_cn, "删除",
            en_us, "Delete"
    )),
    // 蓝图终端界面
    GUI_PDA_TITLE("gui.machine_max.pda.title", ImmutableMap.of(
            zh_cn, "蓝图终端",
            en_us, "Blueprint Terminal"
    )),
    GUI_PDA_GROUP_STORED("gui.machine_max.pda.group.stored", ImmutableMap.of(
            zh_cn, "已收纳",
            en_us, "Stored"
    )),
    GUI_PDA_GROUP_INVENTORY("gui.machine_max.pda.group.inventory", ImmutableMap.of(
            zh_cn, "背包中的蓝图",
            en_us, "Blueprints in Inventory"
    )),
    GUI_PDA_GROUP_SHORTCUT("gui.machine_max.pda.group.shortcut", ImmutableMap.of(
            zh_cn, "设计模式快捷栏",
            en_us, "Design Mode Shortcuts"
    )),
    GUI_PDA_BTN_DEPOSIT("gui.machine_max.pda.btn.deposit", ImmutableMap.of(
            zh_cn, "存入",
            en_us, "Store"
    )),
    GUI_PDA_BTN_DEPOSIT_ALL("gui.machine_max.pda.btn.deposit_all", ImmutableMap.of(
            zh_cn, "一键存入全部",
            en_us, "Store All"
    )),
    GUI_PDA_BTN_STORED("gui.machine_max.pda.btn.stored", ImmutableMap.of(
            zh_cn, "已收纳",
            en_us, "Stored"
    )),
    GUI_PDA_BTN_MERGE("gui.machine_max.pda.btn.merge", ImmutableMap.of(
            zh_cn, "合并 (+%1$s)",
            en_us, "Merge (+%1$s)"
    )),
    GUI_PDA_BTN_UNBIND("gui.machine_max.pda.btn.unbind", ImmutableMap.of(
            zh_cn, "解除绑定",
            en_us, "Unbind"
    )),
    GUI_PDA_STATUS_SELECT_ENTRY("gui.machine_max.pda.status.select_entry", ImmutableMap.of(
            zh_cn, "已选中「%1$s」，请点击快捷栏位以完成绑定",
            en_us, "Selected \"%1$s\" - click a shortcut slot to bind"
    )),
    GUI_PDA_STATUS_SELECT_SLOT("gui.machine_max.pda.status.select_slot", ImmutableMap.of(
            zh_cn, "已选中第 %1$s 栏，请点击左侧条目以完成绑定",
            en_us, "Selected slot %1$s - click a stored entry to bind"
    )),
    GUI_PDA_HINT_GENERAL("gui.machine_max.pda.hint.general", ImmutableMap.of(
            zh_cn, "该蓝图暂无直接使用方式",
            en_us, "This blueprint has no direct use"
    )),
    GUI_PDA_HINT_EMPTY_SLOT("gui.machine_max.pda.hint.empty_slot", ImmutableMap.of(
            zh_cn, "当前栏位未绑定蓝图",
            en_us, "No blueprint bound to this slot"
    )),
    GUI_PDA_TAG_UNKNOWN("gui.machine_max.pda.tag.unknown", ImmutableMap.of(
            zh_cn, "未知蓝图",
            en_us, "Unknown Blueprint"
    )),
    GUI_PDA_TAG_PART("gui.machine_max.pda.tag.part", ImmutableMap.of(
            zh_cn, "零件",
            en_us, "Part"
    )),
    GUI_PDA_TAG_GENERAL("gui.machine_max.pda.tag.general", ImmutableMap.of(
            zh_cn, "通用",
            en_us, "General"
    )),
    GUI_PDA_HINT_UNAVAILABLE("gui.machine_max.pda.hint.unavailable", ImmutableMap.of(
            zh_cn, "该蓝图当前不可用（配方已失效）",
            en_us, "This blueprint is currently unavailable (recipe missing)"
    )),
    GUI_PDA_COUNT_STORED("gui.machine_max.pda.count.stored", ImmutableMap.of(
            zh_cn, "已收纳 %1$s 项",
            en_us, "Stored %1$s"
    )),
    GUI_PDA_COUNT_INFINITE("gui.machine_max.pda.count.infinite", ImmutableMap.of(
            zh_cn, "无限 %1$s",
            en_us, "Infinite %1$s"
    )),
    GUI_PDA_COUNT_LIMITED("gui.machine_max.pda.count.limited", ImmutableMap.of(
            zh_cn, "有限 %1$s",
            en_us, "Limited %1$s"
    )),
    GUI_PDA_HUD_TITLE("gui.machine_max.pda.hud.title", ImmutableMap.of(
            zh_cn, "设计模式",
            en_us, "Design Mode"
    )),
    GUI_PDA_KEY_RIGHT_CLICK("gui.machine_max.pda.key.right_click", ImmutableMap.of(
            zh_cn, "右键",
            en_us, "Right-click"
    )),
    GUI_PDA_KEY_SNEAK("gui.machine_max.pda.key.sneak", ImmutableMap.of(
            zh_cn, "潜行键",
            en_us, "Sneak"
    )),
    GUI_PDA_ACTION_PLACE("gui.machine_max.pda.action.place", ImmutableMap.of(
            zh_cn, "放置零件",
            en_us, "Place Part"
    )),
    GUI_PDA_ACTION_EXIT("gui.machine_max.pda.action.exit", ImmutableMap.of(
            zh_cn, "退出",
            en_us, "Exit"
    )),
    // 武器状态 HUD
    GUI_WEAPON_HUD_READY("gui.machine_max.weapon_hud.ready", ImmutableMap.of(
            zh_cn, "就绪",
            en_us, "READY"
    )),
    GUI_WEAPON_HUD_RELOADING("gui.machine_max.weapon_hud.reloading", ImmutableMap.of(
            zh_cn, "装填中",
            en_us, "RELOADING"
    )),
    GUI_WEAPON_HUD_EMPTY("gui.machine_max.weapon_hud.empty", ImmutableMap.of(
            zh_cn, "空弹",
            en_us, "EMPTY"
    )),
    // 蓝图库标签页
    GUI_RESEARCH_LIBRARY_STATUS_NORMAL("gui.machine_max.research.library.status.normal", ImmutableMap.of(
            zh_cn, "正常",
            en_us, "OK"
    )),
    GUI_RESEARCH_LIBRARY_STATUS_PARSE_ERROR("gui.machine_max.research.library.status.parse_error", ImmutableMap.of(
            zh_cn, "解析失败",
            en_us, "Parse Failed"
    )),
    GUI_RESEARCH_LIBRARY_STATUS_MISSING_PARTS("gui.machine_max.research.library.status.missing_parts", ImmutableMap.of(
            zh_cn, "零件缺失",
            en_us, "Missing Parts"
    )),
    GUI_RESEARCH_LIBRARY_ATTRIBUTES("gui.machine_max.research.library.attributes", ImmutableMap.of(
            zh_cn, "成品属性",
            en_us, "Design Attributes"
    )),
    GUI_RESEARCH_LIBRARY_SOURCE("gui.machine_max.research.library.source", ImmutableMap.of(
            zh_cn, "来源",
            en_us, "Source"
    )),
    GUI_RESEARCH_LIBRARY_RENAME_LABEL("gui.machine_max.research.library.rename_label", ImmutableMap.of(
            zh_cn, "名称",
            en_us, "Name"
    )),
    GUI_RESEARCH_LIBRARY_DEFAULT_DESCRIPTION("gui.machine_max.research.library.default_description", ImmutableMap.of(
            zh_cn, "保存的载具设计，可取出成品、改名或删除。",
            en_us, "A saved vehicle design; extract it, rename it or delete it."
    )),
    GUI_RESEARCH_LIBRARY_GROUP_HINT("gui.machine_max.research.library.group_hint", ImmutableMap.of(
            zh_cn, "蓝图库按来源分层：本地保存的设计可取出、改名或删除；内容包蓝图只读，可取出。",
            en_us, "The library is layered by source: locally saved designs can be extracted, renamed or deleted; content pack blueprints are read-only and can be extracted."
    )),
    GUI_RESEARCH_LIBRARY_STAT_PARTS("gui.machine_max.research.library.stat.parts", ImmutableMap.of(
            zh_cn, "零件",
            en_us, "parts"
    )),
    GUI_RESEARCH_LIBRARY_STAT_MASS("gui.machine_max.research.library.stat.mass", ImmutableMap.of(
            zh_cn, "质量 kg",
            en_us, "mass kg"
    )),
    GUI_RESEARCH_LIBRARY_ROW_SOURCE("gui.machine_max.research.library.row.source", ImmutableMap.of(
            zh_cn, "来源",
            en_us, "Source"
    )),
    GUI_RESEARCH_LIBRARY_ROW_TEMPLATE("gui.machine_max.research.library.row.template", ImmutableMap.of(
            zh_cn, "装配模板",
            en_us, "Assembly Template"
    )),
    GUI_RESEARCH_LIBRARY_ROW_AUTHOR("gui.machine_max.research.library.row.author", ImmutableMap.of(
            zh_cn, "作者",
            en_us, "Author"
    )),
    GUI_RESEARCH_LIBRARY_ROW_CREATED_AT("gui.machine_max.research.library.row.created_at", ImmutableMap.of(
            zh_cn, "创建时间",
            en_us, "Created At"
    )),
    GUI_RESEARCH_LIBRARY_ROW_WRITABLE("gui.machine_max.research.library.row.writable", ImmutableMap.of(
            zh_cn, "写入权限",
            en_us, "Write Access"
    )),
    GUI_RESEARCH_LIBRARY_READ_ONLY("gui.machine_max.research.library.read_only", ImmutableMap.of(
            zh_cn, "只读",
            en_us, "Read Only"
    )),
    GUI_RESEARCH_LIBRARY_READ_WRITE("gui.machine_max.research.library.read_write", ImmutableMap.of(
            zh_cn, "可改名 / 可删除",
            en_us, "Rename / Delete"
    )),
    GUI_BLUEPRINT_LIBRARY_SECTION_LOCAL("gui.machine_max.blueprint_library.section.local", ImmutableMap.of(
            zh_cn, "我的设计",
            en_us, "My Designs"
    )),
    GUI_BLUEPRINT_LIBRARY_SECTION_PACK("gui.machine_max.blueprint_library.section.pack", ImmutableMap.of(
            zh_cn, "内容包蓝图",
            en_us, "Content Pack Blueprints"
    )),
    JEI_BLUEPRINT_RESEARCH_RP_COST("jei.machine_max.blueprint_research.rp_cost", ImmutableMap.of(
            zh_cn, "研发点需求: %1$s",
            en_us, "Research Point Cost: %1$s"
    )),
    // 组装HUD
    HUD_WARN_SUBPART_DESTROYING("hud.warn.machine_max.subpart_destroying", ImmutableMap.of(
            zh_cn, "❌ 零件已损毁，销毁倒计时: %1$s秒",
            en_us, "❌ DESTROYED, DESTRUCT IN: %1$ss"
    )),
    HUD_WARN_SUBPART_DESTROYED("hud.warn.machine_max.subpart_destroyed", ImmutableMap.of(
            zh_cn, "❌ 零件已损毁",
            en_us, "❌ PART DESTROYED"
    )),
    HUD_WARN_SUBSYSTEM_MALFUNCTION("hud.warn.machine_max.subsystem_malfunction", ImmutableMap.of(
            zh_cn, "❌ %1$s瘫痪",
            en_us, "❌ %1$s MALFUNCTION"
    )),
    HUD_HINT_SUBSYSTEM_DURABILITY("hud.hint.machine_max.subsystem_durability", ImmutableMap.of(
            zh_cn, "⚠ %1$s耐久度未满: %2$s/%3$s",
            en_us, "⚠ %1$s DURABILITY: %2$s/%3$s"
    )),
    HUD_WARN_CONNECTOR_INTEGRITY_LOW("hud.warn.machine_max.connector_integrity_low", ImmutableMap.of(
            zh_cn, "❌ %1$s结构完整性极低，存在脱落风险",
            en_us, "❌ %1$s INTEGRITY LOW"
    )),
    HUD_HINT_CONNECTOR_INTEGRITY("hud.hint.machine_max.connector_integrity", ImmutableMap.of(
            zh_cn, "⚠ %1$s结构完整性未满: %2$s/%3$s",
            en_us, "⚠ %1$s INTEGRITY: %2$s/%3$s"
    )),
    HUD_INFO_ASSEMBLING_PROGRESS("hud.info.machine_max.assembling_progress", ImmutableMap.of(
            zh_cn, "装配进度: ",
            en_us, "ASSEMBLY: "
    )),
    HUD_HINT_CANNOT_ASSEMBLE("hud.hint.machine_max.cannot_assemble", ImmutableMap.of(
            zh_cn, "未研发且未持有蓝图，无法组装",
            en_us, "Not researched or have no blueprint, cannot assemble"
    )),
    HUD_KEY_ASSEMBLE("hud.key.machine_max.assemble", ImmutableMap.of(
            zh_cn, "[%1$s] 组装&修复&加固",
            en_us, "[%1$s] Assemble & Repair & Reinforce"
    )),
    HUD_KEY_REPAIR_WITHOUT_ASSEMBLE("hud.key.machine_max.repair_without_assemble", ImmutableMap.of(
            zh_cn, "[%1$s] 修复&加固",
            en_us, "[%1$s] Repair & Reinforce"
    )),
    HUD_KEY_DISASSEMBLE("hud.key.machine_max.disassemble", ImmutableMap.of(
            zh_cn, "[%1$s+%2$s] 拆解",
            en_us, "[%1$s+%2$s] Disassemble"
    )),
    HUD_KEY_TEAR_DOWN("hud.key.machine_max.tear_down", ImmutableMap.of(
            zh_cn, "[%1$s] 拆除部件",
            en_us, "[%1$s] Remove part"
    )),
    HUD_KEY_DETACH("hud.key.machine_max.detach", ImmutableMap.of(
            zh_cn, "[%1$s+%2$s] 断开连接点",
            en_us, "[%1$s+%2$s] Detach connector"
    )),
    HUD_ASSEMBLY_TARGET("hud.hint.machine_max.assembly.target", ImmutableMap.of(
            zh_cn, "%1$s（%2$s）",
            en_us, "%1$s (%2$s)"
    )),
    HUD_ASSEMBLY_FREE("hud.hint.machine_max.assembly.free", ImmutableMap.of(
            zh_cn, "自由放置",
            en_us, "Free placement"
    )),
    HUD_ASSEMBLY_NO_SPACE("hud.hint.machine_max.assembly.no_space", ImmutableMap.of(
            zh_cn, "空间不足",
            en_us, "Not enough space"
    )),
    HUD_ASSEMBLY_CUSTOM_CONNECTOR("hud.hint.machine_max.assembly.custom_connector", ImmutableMap.of(
            zh_cn, "自定义连接点",
            en_us, "Custom connector"
    )),
    HUD_KEY_ASSEMBLY_PLACE("hud.key.machine_max.assembly.place", ImmutableMap.of(
            zh_cn, "[%1$s] 放置",
            en_us, "[%1$s] Place"
    )),
    HUD_KEY_ASSEMBLY_INSTALL("hud.key.machine_max.assembly.install", ImmutableMap.of(
            zh_cn, "[%1$s] 安装",
            en_us, "[%1$s] Install"
    )),
    HUD_KEY_ASSEMBLY_FILL("hud.key.machine_max.assembly.fill", ImmutableMap.of(
            zh_cn, "[%1$s] 填充",
            en_us, "[%1$s] Fill"
    )),
    HUD_KEY_ASSEMBLY_CYCLE_CONNECTOR("hud.key.machine_max.assembly.cycle_connector", ImmutableMap.of(
            zh_cn, "[%1$s] 连接点：%2$s",
            en_us, "[%1$s] Connector: %2$s"
    )),
    HUD_KEY_ASSEMBLY_CYCLE_VARIANT("hud.key.machine_max.assembly.cycle_variant", ImmutableMap.of(
            zh_cn, "[%1$s] 变体：%2$s",
            en_us, "[%1$s] Variant: %2$s"
    )),
    HUD_KEY_ASSEMBLY_ADD_ANGLE("hud.key.machine_max.assembly.add_angle", ImmutableMap.of(
            zh_cn, "[%1$s] 旋转零件 (+)",
            en_us, "[%1$s] Rotate part (+)"
    )),
    HUD_KEY_ASSEMBLY_SUB_ANGLE("hud.key.machine_max.assembly.sub_angle", ImmutableMap.of(
            zh_cn, "[%1$s] 旋转零件 (-)",
            en_us, "[%1$s] Rotate part (-)"
    )),
    HUD_KEY_VEHICLE_PLACE("hud.key.machine_max.vehicle.place", ImmutableMap.of(
            zh_cn, "[%1$s] 放置载具",
            en_us, "[%1$s] Place vehicle"
    )),
    HUD_KEY_VEHICLE_ROTATE_FORWARD("hud.key.machine_max.vehicle.rotate_forward", ImmutableMap.of(
            zh_cn, "[%1$s] 旋转载具朝向 (+90°)",
            en_us, "[%1$s] Rotate vehicle (+90°)"
    )),
    HUD_KEY_VEHICLE_ROTATE_BACKWARD("hud.key.machine_max.vehicle.rotate_backward", ImmutableMap.of(
            zh_cn, "[%1$s] 旋转载具朝向 (-90°)",
            en_us, "[%1$s] Rotate vehicle (-90°)"
    )),
    // 研究点显示HUD
    HUD_HINT_RP_ADD_REASON_EXP("hud.hint.machine_max.rp_add_reason.exp", ImmutableMap.of(
            zh_cn, "获得经验",
            en_us, "Gain EXP"
    )),
    HUD_HINT_RP_ADD_REASON_REPAIR("hud.hint.machine_max.rp_add_reason.repair", ImmutableMap.of(
            zh_cn, "维修",
            en_us, "Repair"
    )),
    HUD_HINT_RP_ADD_REASON_ASSEMBLY("hud.hint.machine_max.rp_add_reason.assembly", ImmutableMap.of(
            zh_cn, "组装",
            en_us, "Assembly"
    )),
    HUD_HINT_RP_ADD_REASON_HIT("hud.hint.machine_max.rp_add_reason.hit", ImmutableMap.of(
            zh_cn, "命中",
            en_us, "Hit"
    )),
    HUD_HINT_RP_ADD_REASON_PART_DAMAGE("hud.hint.machine_max.rp_add_reason.part_damage", ImmutableMap.of(
            zh_cn, "伤害部件",
            en_us, "Damage Part"
    )),
    HUD_HINT_RP_ADD_REASON_PART_DESTROY("hud.hint.machine_max.rp_add_reason.part_destroy", ImmutableMap.of(
            zh_cn, "摧毁部件",
            en_us, "Destroy Part"
    )),
    HUD_HINT_RP_ADD_REASON_SUBSYSTEM_DAMAGE("hud.hint.machine_max.rp_add_reason.subsystem_damage", ImmutableMap.of(
            zh_cn, "伤害子系统",
            en_us, "Damage Subsystem"
    )),
    HUD_HINT_RP_ADD_REASON_SUBSYSTEM_DESTROY("hud.hint.machine_max.rp_add_reason.subsystem_destroy", ImmutableMap.of(
            zh_cn, "瘫痪子系统",
            en_us, "Destroy Subsystem"
    )),
    HUD_HINT_RP_ADD_REASON_UNKNOWN("hud.hint.machine_max.rp_add_reason.unknown", ImmutableMap.of(
            zh_cn, "未知",
            en_us, "Unknown"
    )),
    GUI_REWARD_DESTROY("gui.machine_max.reward.destroy", ImmutableMap.of(zh_cn, "摧毁", en_us, "Destroyed")),
    GUI_REWARD_DISABLE("gui.machine_max.reward.disable", ImmutableMap.of(zh_cn, "瘫痪", en_us, "Disabled")),
    GUI_REWARD_KILL("gui.machine_max.reward.kill", ImmutableMap.of(zh_cn, "击杀", en_us, "Killed")),
    GUI_REWARD_SCOPE_SUBSYSTEM("gui.machine_max.reward.scope.subsystem", ImmutableMap.of(zh_cn, "子系统", en_us, "Subsystem")),
    GUI_REWARD_SCOPE_VEHICLE("gui.machine_max.reward.scope.vehicle", ImmutableMap.of(zh_cn, "载具", en_us, "Vehicle")),
    // 配置项
    CONFIGURATION_TITLE("machine_max.configuration.title", ImmutableMap.of(
            zh_cn, "Machine Max 配置",
            en_us, "Machine Max Configuration"
    )),
    CONFIGURATION_SECTION_MACHINE_MAX_CLIENT_TOML_TITLE("machine_max.configuration.section.machine.max.client.toml.title", ImmutableMap.of(
            zh_cn, "客户端配置",
            en_us, "Client Configuration"
    )),
    CONFIGURATION_SECTION_MACHINE_MAX_CLIENT_TOML("machine_max.configuration.section.machine.max.client.toml", ImmutableMap.of(
            zh_cn, "客户端配置",
            en_us, "Client Configuration"
    )),
    CONFIGURATION_SECTION_MACHINE_MAX_COMMON_TOML("machine_max.configuration.section.machine.max.common.toml", ImmutableMap.of(
            zh_cn, "通用配置",
            en_us, "Common Configuration"
    )),
    CONFIGURATION_SECTION_MACHINE_MAX_SERVER_TOML("machine_max.configuration.section.machine.max.server.toml", ImmutableMap.of(
            zh_cn, "服务器配置",
            en_us, "Server Configuration"
    )),
    CONFIG_JADE_PLUGIN_MM_VEHICLE_ENTITY_STATUS("config.jade.plugin_machine_max.mm_part_entity_status", ImmutableMap.of(
            zh_cn, "Machine Max 部件耐久显示",
            en_us, "Machine Max Part Durability"
    )),
    // HUD 配置
    CONFIGURATION_HUD("machine_max.configuration.hud", ImmutableMap.of(
            zh_cn, "HUD",
            en_us, "HUD"
    )),
    CONFIGURATION_HUD_BUTTON("machine_max.configuration.hud.button", ImmutableMap.of(
            zh_cn, "HUD",
            en_us, "HUD"
    )),
    CONFIGURATION_HUD_TOOLTIP("machine_max.configuration.hud.tooltip", ImmutableMap.of(
            zh_cn, "HUD 主题色与显示设置",
            en_us, "HUD accent color and display settings"
    )),
    CONFIGURATION_ACCENT_COLOR("machine_max.configuration.accent_color", ImmutableMap.of(
            zh_cn, "HUD 主题色",
            en_us, "HUD Accent Color"
    )),
    CONFIGURATION_ACCENT_COLOR_TOOLTIP("machine_max.configuration.accent_color.tooltip", ImmutableMap.of(
            zh_cn, "覆盖 AUI HUD 页面的 --mm-accent CSS 变量。支持 AUI 能解析的 CSS 颜色：#rgb、#rrggbb、rgb(...)、rgba(...)、hsl(...) 或颜色名。留空或无法解析时使用内容包样式或页面样式表给出的颜色。默认值：空",
            en_us, "Overrides the --mm-accent CSS variable used by AUI HUD pages. Accepts any CSS color AUI can parse: #rgb, #rrggbb, rgb(...), rgba(...), hsl(...) or a named color. Blank or unparsable values keep the color from the content pack style or page stylesheet. Default: \"\""
    )),
    // 地面载具配置
    CONFIGURATION_GROUND_VEHICLE("machine_max.configuration.ground_vehicle", ImmutableMap.of(
            zh_cn, "地面载具",
            en_us, "Ground Vehicle"
    )),
    CONFIGURATION_GROUND_VEHICLE_BUTTON("machine_max.configuration.ground_vehicle.button", ImmutableMap.of(
            zh_cn, "地面载具",
            en_us, "Ground Vehicle"
    )),
    CONFIGURATION_GROUND_VEHICLE_TOOLTIP("machine_max.configuration.ground_vehicle.tooltip", ImmutableMap.of(
            zh_cn, "地面载具控制的平滑度与行为设置",
            en_us, "Ground vehicle control smoothness and behavior settings"
    )),
    CONFIGURATION_FULL_POWER_TIME("machine_max.configuration.full_power_time", ImmutableMap.of(
            zh_cn, "油门建立时间",
            en_us, "Throttle Ramp-Up Time"
    )),
    CONFIGURATION_FULL_POWER_TIME_TOOLTIP("machine_max.configuration.full_power_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满油门所需时间（秒）。越小响应越快。默认值：0.05（地面载具）、2.5（飞行器）。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full throttle after pressing the key. Lower = faster response. Default: 0.05 (ground), 2.5 (plane). Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_POWER_OFF_TIME("machine_max.configuration.power_off_time", ImmutableMap.of(
            zh_cn, "收油归零时间",
            en_us, "Throttle Release Time"
    )),
    CONFIGURATION_POWER_OFF_TIME_TOOLTIP("machine_max.configuration.power_off_time.tooltip", ImmutableMap.of(
            zh_cn, "松开按键后油门回零所需时间（秒）。越小收油越快。默认值：2.0。范围：0.05 ~ 99999.0",
            en_us, "Seconds to return throttle to 0 after releasing the key. Lower = faster throttle cut. Default: 2.0. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_FULL_BRAKE_TIME("machine_max.configuration.full_brake_time", ImmutableMap.of(
            zh_cn, "刹车建立时间",
            en_us, "Brake Ramp-Up Time"
    )),
    CONFIGURATION_FULL_BRAKE_TIME_TOOLTIP("machine_max.configuration.full_brake_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满刹车所需时间（秒）。越小刹车响应越快。默认值：0.3。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full brake after pressing the key. Lower = faster braking. Default: 0.3. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_BRAKE_OFF_TIME("machine_max.configuration.brake_off_time", ImmutableMap.of(
            zh_cn, "刹车释放时间",
            en_us, "Brake Release Time"
    )),
    CONFIGURATION_BRAKE_OFF_TIME_TOOLTIP("machine_max.configuration.brake_off_time.tooltip", ImmutableMap.of(
            zh_cn, "松开按键后刹车归零所需时间（秒）。越小车轮恢复滚动越快。默认值：0.1。范围：0.05 ~ 99999.0",
            en_us, "Seconds to release brake to 0 after releasing the key. Lower = wheels resume rolling faster. Default: 0.1. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_FULL_STEERING_TIME("machine_max.configuration.full_steering_time", ImmutableMap.of(
            zh_cn, "转向建立时间",
            en_us, "Steering Ramp-Up Time"
    )),
    CONFIGURATION_FULL_STEERING_TIME_TOOLTIP("machine_max.configuration.full_steering_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满转向角所需时间（秒）。越小转向越快。默认值：0.4（地面载具）、0.25（舰艇）。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full steering angle after pressing the key. Lower = faster steering. Default: 0.4 (ground), 0.25 (ship). Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_STEERING_OFF_TIME("machine_max.configuration.steering_off_time", ImmutableMap.of(
            zh_cn, "转向回正时间",
            en_us, "Steering Return Time"
    )),
    CONFIGURATION_STEERING_OFF_TIME_TOOLTIP("machine_max.configuration.steering_off_time.tooltip", ImmutableMap.of(
            zh_cn, "松开按键后转向回正到中央所需时间（秒）。越小车轮回正越快。默认值：0.2。范围：0.05 ~ 99999.0",
            en_us, "Seconds to return steering to center after releasing the key. Lower = wheels straighten faster. Default: 0.2. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_AUTO_SWITCH_GEAR("machine_max.configuration.auto_switch_gear", ImmutableMap.of(
            zh_cn, "自动换挡",
            en_us, "Auto Gear Shift"
    )),
    CONFIGURATION_AUTO_SWITCH_GEAR_TOOLTIP("machine_max.configuration.auto_switch_gear.tooltip", ImmutableMap.of(
            zh_cn, "FOLLOW_VEHICLE=由载具定义决定。ALWAYS_ENABLED=始终自动。ALWAYS_DISABLED=仅手动。默认值：FOLLOW_VEHICLE",
            en_us, "FOLLOW_VEHICLE = vehicle-defined. ALWAYS_ENABLED = always auto. ALWAYS_DISABLED = manual only. Default: FOLLOW_VEHICLE"
    )),
    CONFIGURATION_AUTO_HANDBRAKE("machine_max.configuration.auto_handbrake", ImmutableMap.of(
            zh_cn, "自动手刹",
            en_us, "Auto Handbrake"
    )),
    CONFIGURATION_AUTO_HANDBRAKE_TOOLTIP("machine_max.configuration.auto_handbrake.tooltip", ImmutableMap.of(
            zh_cn, "FOLLOW_VEHICLE=由载具定义决定。ALWAYS_ENABLED=始终自动。ALWAYS_DISABLED=仅手动。默认值：FOLLOW_VEHICLE",
            en_us, "FOLLOW_VEHICLE = vehicle-defined. ALWAYS_ENABLED = always auto. ALWAYS_DISABLED = manual only. Default: FOLLOW_VEHICLE"
    )),
    CONFIGURATION_DRIFT_ASSIST("machine_max.configuration.drift_assist", ImmutableMap.of(
            zh_cn, "漂移辅助",
            en_us, "Drift Assist"
    )),
    CONFIGURATION_DRIFT_ASSIST_TOOLTIP("machine_max.configuration.drift_assist.tooltip", ImmutableMap.of(
            zh_cn, "漂移时自动反打方向。FOLLOW_VEHICLE=由载具定义决定。ALWAYS_ENABLED=始终开启。ALWAYS_DISABLED=关闭。默认值：FOLLOW_VEHICLE",
            en_us, "Auto counter-steer during drifting. FOLLOW_VEHICLE = vehicle-defined. ALWAYS_ENABLED = always on. ALWAYS_DISABLED = off. Default: FOLLOW_VEHICLE"
    )),
    CONFIGURATION_POSE_PREFERENCE("machine_max.configuration.pose_preference", ImmutableMap.of(
            zh_cn, "视角跟随",
            en_us, "Camera Follow Vehicle"
    )),
    CONFIGURATION_POSE_PREFERENCE_TOOLTIP("machine_max.configuration.pose_preference.tooltip", ImmutableMap.of(
            zh_cn, "自动旋转摄像机跟随载具朝向。FOLLOW_VEHICLE=由载具定义决定。ALWAYS_ENABLED=跟随。ALWAYS_DISABLED=自由视角。默认值：FOLLOW_VEHICLE",
            en_us, "Auto rotate camera to follow vehicle heading. FOLLOW_VEHICLE = vehicle-defined. ALWAYS_ENABLED = follow. ALWAYS_DISABLED = free. Default: FOLLOW_VEHICLE"
    )),
    CONFIGURATION_SPEED_TURNING_LIMIT("machine_max.configuration.speed_turning_limit", ImmutableMap.of(
            zh_cn, "高速转向限制",
            en_us, "High-Speed Steering Limit"
    )),
    CONFIGURATION_SPEED_TURNING_LIMIT_TOOLTIP("machine_max.configuration.speed_turning_limit.tooltip", ImmutableMap.of(
            zh_cn, "高速时限制转向角度防止侧翻。默认值：true",
            en_us, "Limit steering angle at high speed to prevent rollover. Default: true"
    )),
    CONFIGURATION_SEPARATE_THROTTLE_BRAKE("machine_max.configuration.separate_throttle_brake", ImmutableMap.of(
            zh_cn, "分离油门刹车通道",
            en_us, "Separate Throttle & Brake"
    )),
    CONFIGURATION_SEPARATE_THROTTLE_BRAKE_TOOLTIP("machine_max.configuration.separate_throttle_brake.tooltip", ImmutableMap.of(
            zh_cn, "将油门和刹车分离为独立通道。false=意图模式（W前进/S后退，由载具自动判断油门刹车）。true=分离模式（W油门/S刹车）。默认值：false",
            en_us, "Separate throttle and brake into independent channels. false = intent mode (W forward, S backward, vehicle auto-decides). true = raw pedal mode (W gas, S brake). Default: false"
    )),
    CONFIGURATION_RENDER_HIT_WHITENING("machine_max.configuration.render_hit_whitening", ImmutableMap.of(
            zh_cn, "部件受击闪白",
            en_us, "Part Hit Flash"
    )),
    CONFIGURATION_RENDER_HIT_WHITENING_TOOLTIP("machine_max.configuration.render_hit_whitening.tooltip", ImmutableMap.of(
            zh_cn, "部件被击中时显示白色闪烁效果。默认值：true",
            en_us, "Show a white flash on parts when hit. Default: true"
    )),
    CONFIGURATION_RENDER_DESTROY_BLACKENING("machine_max.configuration.render_destroy_blackening", ImmutableMap.of(
            zh_cn, "部件损毁变暗",
            en_us, "Part Destroyed Overlay"
    )),
    CONFIGURATION_RENDER_DESTROY_BLACKENING_TOOLTIP("machine_max.configuration.render_destroy_blackening.tooltip", ImmutableMap.of(
            zh_cn, "部件损毁后显示暗色覆盖。默认值：true",
            en_us, "Dark overlay on destroyed parts. Default: true"
    )),
    CONFIGURATION_RENDER_FORCE_TRANSLUCENT_PARTS("machine_max.configuration.render_force_translucent_parts", ImmutableMap.of(
            zh_cn, "强制半透明部件",
            en_us, "Force Translucent Parts"
    )),
    CONFIGURATION_RENDER_FORCE_TRANSLUCENT_PARTS_TOOLTIP("machine_max.configuration.render_force_translucent_parts.tooltip", ImmutableMap.of(
            zh_cn, "将使用Cutout渲染的部件改为半透明实体渲染。默认关闭是因为半透明渲染容易出现排序错误，导致其后的对象被错误剔除。默认值：false",
            en_us, "Replace cutout part rendering with translucent entity rendering. Off by default because translucent rendering often causes incorrect z-sorting and object culling. Default: false"
    )),
    CONFIGURATION_SHOW_WELCOME_SCREEN("machine_max.configuration.show_welcome_screen", ImmutableMap.of(
            zh_cn, "显示欢迎页面",
            en_us, "Show Welcome Screen"
    )),
    CONFIGURATION_SHOW_WELCOME_SCREEN_TOOLTIP("machine_max.configuration.show_welcome_screen.tooltip", ImmutableMap.of(
            zh_cn, "启动后首次进入标题画面时弹出欢迎页面。默认值：true",
            en_us, "Show the welcome screen when entering the title screen for the first time after launch. Default: true"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_SHADOW_RANGE("machine_max.configuration.screen_space_light_shadow_range", ImmutableMap.of(
            zh_cn, "屏幕空间光照遮挡范围（米）",
            en_us, "Screen Space Light Shadow Range (m)"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_SHADOW_RANGE_TOOLTIP("machine_max.configuration.screen_space_light_shadow_range.tooltip", ImmutableMap.of(
            zh_cn, "仅对距离光源小于此值的表面计算遮挡，范围内检查到光源的完整路径。最后25%的距离平滑减弱阴影，范围外跳过遮挡查询。0关闭此遮挡，光照仍正常计算。默认16米。范围：0～64米。",
            en_us, "Shadow queries are only traced for surfaces closer to the light than this distance (m), and the full path to the light is checked. Shadows fade out over the last 25% of the range; surfaces at or beyond it skip the query. 0 disables surface shadows while lighting, glow and glare stay on. Default: 16. Range: 0 ~ 64."
    )),
    CONFIGURATION_BLAST_DISTORTION_ENABLED("machine_max.configuration.blast_distortion_enabled", ImmutableMap.of(
            zh_cn, "爆炸波前扭曲",
            en_us, "Blast Front Distortion"
    )),
    CONFIGURATION_BLAST_DISTORTION_ENABLED_TOOLTIP("machine_max.configuration.blast_distortion_enabled.tooltip", ImmutableMap.of(
            zh_cn, "是否开启爆炸波前扭曲，即爆炸波前沿的屏幕空间折射环。默认值：true",
            en_us, "Whether to enable the blast front distortion effect, a screen-space refraction ring around an explosion wavefront. Default: true"
    )),
    CONFIGURATION_BLAST_DISTORTION_INTENSITY("machine_max.configuration.blast_distortion_intensity", ImmutableMap.of(
            zh_cn, "爆炸波前扭曲强度",
            en_us, "Blast Front Distortion Intensity"
    )),
    CONFIGURATION_BLAST_DISTORTION_INTENSITY_TOOLTIP("machine_max.configuration.blast_distortion_intensity.tooltip", ImmutableMap.of(
            zh_cn, "爆炸波前扭曲的强度倍率。默认值：1.0。范围：0.0 ~ 2.0",
            en_us, "Intensity multiplier for the blast front distortion. Default: 1.0. Range: 0.0 ~ 2.0"
    )),
    CONFIGURATION_TRACER_LIGHT_ENABLED("machine_max.configuration.tracer_light_enabled", ImmutableMap.of(
            zh_cn, "曳光弹光照",
            en_us, "Tracer Light"
    )),
    CONFIGURATION_TRACER_LIGHT_ENABLED_TOOLTIP("machine_max.configuration.tracer_light_enabled.tooltip", ImmutableMap.of(
            zh_cn, "是否开启弹丸曳光的光照，曳光会把光投到附近表面上。默认值：true",
            en_us, "Whether projectile tracers cast screen-space light onto nearby surfaces. Default: true"
    )),
    CONFIGURATION_TRACER_LIGHT_INTENSITY("machine_max.configuration.tracer_light_intensity", ImmutableMap.of(
            zh_cn, "曳光弹光照强度",
            en_us, "Tracer Light Intensity"
    )),
    CONFIGURATION_TRACER_LIGHT_INTENSITY_TOOLTIP("machine_max.configuration.tracer_light_intensity.tooltip", ImmutableMap.of(
            zh_cn, "弹丸曳光光照的强度倍率。默认值：1.0。范围：0.0 ~ 2.0",
            en_us, "Intensity multiplier for projectile tracer light. Default: 1.0. Range: 0.0 ~ 2.0"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_ENABLED("machine_max.configuration.screen_space_light_enabled", ImmutableMap.of(
            zh_cn, "屏幕空间光照",
            en_us, "Screen Space Light"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_ENABLED_TOOLTIP("machine_max.configuration.screen_space_light_enabled.tooltip", ImmutableMap.of(
            zh_cn, "所有屏幕空间表面光照（曳光、爆炸、枪口焰）的总开关。关闭后跳过全部光照收集与光照通道，瞬时光照的存活时间仍会推进。默认值：true",
            en_us, "Master switch for every screen-space surface light (tracer, explosion, muzzle flash). Turning it off skips all light collection and the lighting pass; transient light lifetimes still advance. Default: true"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_INTENSITY("machine_max.configuration.screen_space_light_intensity", ImmutableMap.of(
            zh_cn, "屏幕空间光照强度",
            en_us, "Screen Space Light Intensity"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_INTENSITY_TOOLTIP("machine_max.configuration.screen_space_light_intensity.tooltip", ImmutableMap.of(
            zh_cn, "屏幕空间光照的全局强度倍率，在每一类光照自己的倍率之上再乘一次。默认值：1.0。范围：0.0 ~ 2.0",
            en_us, "Global screen-space lighting intensity multiplier, applied once per light on top of its category multiplier. Default: 1.0. Range: 0.0 ~ 2.0"
    )),
    CONFIGURATION_EXPLOSION_LIGHT_ENABLED("machine_max.configuration.explosion_light_enabled", ImmutableMap.of(
            zh_cn, "爆炸光照",
            en_us, "Explosion Light"
    )),
    CONFIGURATION_EXPLOSION_LIGHT_ENABLED_TOOLTIP("machine_max.configuration.explosion_light_enabled.tooltip", ImmutableMap.of(
            zh_cn, "是否开启爆炸闪光的光照，爆炸会把光投到附近表面上。默认值：true",
            en_us, "Whether explosion flashes cast screen-space light onto nearby surfaces. Default: true"
    )),
    CONFIGURATION_EXPLOSION_LIGHT_INTENSITY("machine_max.configuration.explosion_light_intensity", ImmutableMap.of(
            zh_cn, "爆炸光照强度",
            en_us, "Explosion Light Intensity"
    )),
    CONFIGURATION_EXPLOSION_LIGHT_INTENSITY_TOOLTIP("machine_max.configuration.explosion_light_intensity.tooltip", ImmutableMap.of(
            zh_cn, "爆炸光照的强度倍率。默认值：1.0。范围：0.0 ~ 2.0",
            en_us, "Intensity multiplier for explosion light. Default: 1.0. Range: 0.0 ~ 2.0"
    )),
    CONFIGURATION_MUZZLE_FLASH_LIGHT_ENABLED("machine_max.configuration.muzzle_flash_light_enabled", ImmutableMap.of(
            zh_cn, "枪口焰光照",
            en_us, "Muzzle Flash Light"
    )),
    CONFIGURATION_MUZZLE_FLASH_LIGHT_ENABLED_TOOLTIP("machine_max.configuration.muzzle_flash_light_enabled.tooltip", ImmutableMap.of(
            zh_cn, "是否开启发射时枪口焰的光照。半径、颜色、强度与时长由内容包弹种的 visual.muzzle_flash 决定。默认值：true",
            en_us, "Whether a launcher's muzzle flash casts screen-space light when it fires. Radius, color, intensity and duration come from the content pack's visual.muzzle_flash block. Default: true"
    )),
    CONFIGURATION_MUZZLE_FLASH_LIGHT_INTENSITY("machine_max.configuration.muzzle_flash_light_intensity", ImmutableMap.of(
            zh_cn, "枪口焰光照强度",
            en_us, "Muzzle Flash Light Intensity"
    )),
    CONFIGURATION_MUZZLE_FLASH_LIGHT_INTENSITY_TOOLTIP("machine_max.configuration.muzzle_flash_light_intensity.tooltip", ImmutableMap.of(
            zh_cn, "枪口焰光照的强度倍率。默认值：1.0。范围：0.0 ~ 2.0",
            en_us, "Intensity multiplier for muzzle flash light. Default: 1.0. Range: 0.0 ~ 2.0"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_NORMAL_WEIGHT("machine_max.configuration.screen_space_light_normal_weight", ImmutableMap.of(
            zh_cn, "表面朝向权重",
            en_us, "Surface Orientation Weight"
    )),
    CONFIGURATION_SCREEN_SPACE_LIGHT_NORMAL_WEIGHT_TOOLTIP("machine_max.configuration.screen_space_light_normal_weight.tooltip", ImmutableMap.of(
            zh_cn, "屏幕空间光照对表面朝向（朗伯余弦）的响应权重，系数为 (1-w)+w·cos 并截到 0。0 表示没有法线项，同一距离的地板与墙壁受光相同；1 表示只用朗伯项，背向光源的表面完全变暗；0.5 是常见的包裹光照。默认值：0.7。范围：0.0 ~ 1.0",
            en_us, "Surface orientation (Lambert cos) weight for every screen-space light; the coefficient is (1 - w) + w*cos clamped to 0. 0 drops the normal term, so a floor and a wall at the same distance receive the same light; 1 keeps full Lambert, so surfaces facing away stay dark; 0.5 is standard wrap lighting. Default: 0.7. Range: 0.0 ~ 1.0"
    )),
    CONFIGURATION_DAMAGE_LAYER("machine_max.configuration.damage_layer", ImmutableMap.of(
            zh_cn, "座位图耐久着色",
            en_us, "Seat Map Damage Layer"
    )),
    CONFIGURATION_DAMAGE_LAYER_TOOLTIP("machine_max.configuration.damage_layer.tooltip", ImmutableMap.of(
            zh_cn, "在座位图里给受损的子零件着色，仅在耐久低于 50% 或已损毁时。默认值：true",
            en_us, "Tint damaged sub-parts in the seat map, only below 50% durability or when destroyed. Default: true"
    )),
    // 后处理视觉特效配置
    CONFIGURATION_VISUAL_EFFECTS("machine_max.configuration.visual_effects", ImmutableMap.of(
            zh_cn, "视觉特效",
            en_us, "Visual Effects"
    )),
    CONFIGURATION_VISUAL_EFFECTS_BUTTON("machine_max.configuration.visual_effects.button", ImmutableMap.of(
            zh_cn, "视觉特效",
            en_us, "Visual Effects"
    )),
    CONFIGURATION_VISUAL_EFFECTS_TOOLTIP("machine_max.configuration.visual_effects.tooltip", ImmutableMap.of(
            zh_cn, "后处理视觉特效设置",
            en_us, "Post-processing visual effects settings"
    )),
    CONFIGURATION_RECOIL_CAMERA_FOLLOW_HORIZONTAL("machine_max.configuration.recoil_camera_follow_horizontal", ImmutableMap.of(
            zh_cn, "水平后坐跟随 (%)",
            en_us, "Horizontal Recoil Follow (%)"
    )),
    CONFIGURATION_RECOIL_CAMERA_FOLLOW_HORIZONTAL_TOOLTIP("machine_max.configuration.recoil_camera_follow_horizontal.tooltip", ImmutableMap.of(
            zh_cn, "多武器后坐叠加。仅影响镜头，默认 25%。",
            en_us, "Weapon recoil adds up. Camera only. Default 25%."
    )),
    CONFIGURATION_RECOIL_CAMERA_FOLLOW_VERTICAL("machine_max.configuration.recoil_camera_follow_vertical", ImmutableMap.of(
            zh_cn, "垂直后坐跟随 (%)",
            en_us, "Vertical Recoil Follow (%)"
    )),
    CONFIGURATION_RECOIL_CAMERA_FOLLOW_VERTICAL_TOOLTIP("machine_max.configuration.recoil_camera_follow_vertical.tooltip", ImmutableMap.of(
            zh_cn, "多武器后坐叠加。仅影响镜头，默认 50%。",
            en_us, "Weapon recoil adds up. Camera only. Default 50%."
    )),
    CONFIGURATION_OVERLOAD_ENABLED("machine_max.configuration.overload_enabled", ImmutableMap.of(
            zh_cn, "过载效果",
            en_us, "Overload Effect"
    )),
    CONFIGURATION_OVERLOAD_ENABLED_TOOLTIP("machine_max.configuration.overload_enabled.tooltip", ImmutableMap.of(
            zh_cn, "启用过载黑视/红视后处理效果。默认值：true",
            en_us, "Enable overload blackout/redout post-processing effect. Default: true"
    )),
    CONFIGURATION_SUPPRESSION_ENABLED("machine_max.configuration.suppression_enabled", ImmutableMap.of(
            zh_cn, "压制效果",
            en_us, "Suppression Effect"
    )),
    CONFIGURATION_SUPPRESSION_ENABLED_TOOLTIP("machine_max.configuration.suppression_enabled.tooltip", ImmutableMap.of(
            zh_cn, "启用压制（灰度化）后处理效果。默认值：true",
            en_us, "Enable suppression (desaturation/grayscale) post-processing effect. Default: true"
    )),
    CONFIGURATION_OVERLOAD_INTENSITY("machine_max.configuration.overload_intensity", ImmutableMap.of(
            zh_cn, "过载强度",
            en_us, "Overload Intensity"
    )),
    CONFIGURATION_OVERLOAD_INTENSITY_TOOLTIP("machine_max.configuration.overload_intensity.tooltip", ImmutableMap.of(
            zh_cn, "过载效果的强度倍率。范围 0.0 ~ 1.0。默认值：1.0",
            en_us, "Intensity multiplier for overload effect. Range: 0.0 ~ 1.0. Default: 1.0"
    )),
    CONFIGURATION_SUPPRESSION_INTENSITY("machine_max.configuration.suppression_intensity", ImmutableMap.of(
            zh_cn, "压制强度",
            en_us, "Suppression Intensity"
    )),
    CONFIGURATION_SUPPRESSION_INTENSITY_TOOLTIP("machine_max.configuration.suppression_intensity.tooltip", ImmutableMap.of(
            zh_cn, "压制效果的强度倍率。范围 0.0 ~ 1.0。默认值：1.0",
            en_us, "Intensity multiplier for suppression effect. Range: 0.0 ~ 1.0. Default: 1.0"
    )),
    // 舰艇配置
    CONFIGURATION_SHIP("machine_max.configuration.ship", ImmutableMap.of(
            zh_cn, "舰艇",
            en_us, "Ship"
    )),
    CONFIGURATION_SHIP_BUTTON("machine_max.configuration.ship.button", ImmutableMap.of(
            zh_cn, "舰艇",
            en_us, "Ship"
    )),
    CONFIGURATION_SHIP_TOOLTIP("machine_max.configuration.ship.tooltip", ImmutableMap.of(
            zh_cn, "舰艇转向平滑度设置",
            en_us, "Ship steering smoothness settings"
    )),
    // 飞行器配置
    CONFIGURATION_PLANE("machine_max.configuration.plane", ImmutableMap.of(
            zh_cn, "飞行器",
            en_us, "Plane"
    )),
    CONFIGURATION_PLANE_BUTTON("machine_max.configuration.plane.button", ImmutableMap.of(
            zh_cn, "飞行器",
            en_us, "Plane"
    )),
    CONFIGURATION_PLANE_TOOLTIP("machine_max.configuration.plane.tooltip", ImmutableMap.of(
            zh_cn, "飞行器操纵平滑度设置",
            en_us, "Plane control smoothness settings"
    )),
    CONFIGURATION_FULL_PITCH_TIME("machine_max.configuration.full_pitch_time", ImmutableMap.of(
            zh_cn, "俯仰建立时间",
            en_us, "Pitch Ramp-Up Time"
    )),
    CONFIGURATION_FULL_PITCH_TIME_TOOLTIP("machine_max.configuration.full_pitch_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满俯仰角所需时间（秒）。越小越快。默认值：0.25。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full pitch after pressing the key. Lower = faster. Default: 0.25. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_FULL_YAW_TIME("machine_max.configuration.full_yaw_time", ImmutableMap.of(
            zh_cn, "偏航建立时间",
            en_us, "Yaw Ramp-Up Time"
    )),
    CONFIGURATION_FULL_YAW_TIME_TOOLTIP("machine_max.configuration.full_yaw_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满偏航角所需时间（秒）。越小越快。默认值：0.25。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full yaw after pressing the key. Lower = faster. Default: 0.25. Range: 0.05 ~ 99999.0"
    )),
    CONFIGURATION_FULL_ROLL_TIME("machine_max.configuration.full_roll_time", ImmutableMap.of(
            zh_cn, "滚转建立时间",
            en_us, "Roll Ramp-Up Time"
    )),
    CONFIGURATION_FULL_ROLL_TIME_TOOLTIP("machine_max.configuration.full_roll_time.tooltip", ImmutableMap.of(
            zh_cn, "按下按键后达到满滚转角所需时间（秒）。越小越快。默认值：0.25。范围：0.05 ~ 99999.0",
            en_us, "Seconds to reach full roll after pressing the key. Lower = faster. Default: 0.25. Range: 0.05 ~ 99999.0"
    )),
    // 服务器配置
    CONFIGURATION_SHOULD_DESTROY_BLOCKS("machine_max.configuration.should_destroy_blocks", ImmutableMap.of(
            zh_cn, "允许碰撞破坏方块",
            en_us, "Allow Collision Destroy Blocks"
    )),
    CONFIGURATION_SHOULD_DESTROY_BLOCKS_TOOLTIP("machine_max.configuration.should_destroy_blocks.tooltip", ImmutableMap.of(
            zh_cn, "是否允许部件在冲击力足够大时破坏方块。默认值：true",
            en_us, "Whether or not the parts should destroy blocks when the impact is big enough. Default: true"
    )),
    CONFIGURATION_PROJECTILE_DESTROY_BLOCKS("machine_max.configuration.projectile_destroy_blocks", ImmutableMap.of(
            zh_cn, "允许投射物破坏方块",
            en_us, "Allow Projectile Destroy Blocks"
    )),
    CONFIGURATION_PROJECTILE_DESTROY_BLOCKS_TOOLTIP("machine_max.configuration.projectile_destroy_blocks.tooltip", ImmutableMap.of(
            zh_cn, "是否允许投射物在击穿方块时破坏方块。默认值：true",
            en_us, "Whether or not projectiles should destroy blocks when penetrating them. Default: true"
    )),
    CONFIGURATION_IGNORE_ASSEMBLY_TAG_REQUIREMENTS("machine_max.configuration.ignore_assembly_tag_requirements", ImmutableMap.of(
            zh_cn, "忽略组装Tag要求",
            en_us, "Ignore Assembly Tag Requirements"
    )),
    CONFIGURATION_IGNORE_ASSEMBLY_TAG_REQUIREMENTS_TOOLTIP("machine_max.configuration.ignore_assembly_tag_requirements.tooltip", ImmutableMap.of(
            zh_cn, "使用零件组装载具时是否忽视连接点的Tag要求。默认值：false",
            en_us, "Whether to ignore connector tag requirements when assembling vehicles. Default: false"
    )),
    CONFIGURATION_AUTO_OVERRIDE_OFFICIAL_PACK("machine_max.configuration.auto_override_official_pack", ImmutableMap.of(
            zh_cn, "自动覆盖官方内容包",
            en_us, "Auto Override Official Pack"
    )),
    CONFIGURATION_AUTO_OVERRIDE_OFFICIAL_PACK_TOOLTIP("machine_max.configuration.auto_override_official_pack.tooltip", ImmutableMap.of(
            zh_cn, "是否在启动和重载时自动打包并覆盖 machine_max:official 官方内容包。默认值：true",
            en_us, "Whether to auto-pack and override machine_max:official content pack on startup/reload. Default: true"
    )),
    CONFIGURATION_PART_FULL_WEATHERING_TICKS("machine_max.configuration.part_full_weathering_ticks", ImmutableMap.of(
            zh_cn, "部件老化周期（Tick）",
            en_us, "Part Full Weathering Time (Ticks)"
    )),
    CONFIGURATION_PART_FULL_WEATHERING_TICKS_TOOLTIP("machine_max.configuration.part_full_weathering_ticks.tooltip", ImmutableMap.of(
            zh_cn, "部件从全新状态达到最大老化程度所需的服务端Tick数。默认值：168000（7游戏日，即加载累计2小时20分）。范围：1 ~ 1000000",
            en_us, "Server ticks required for a part to reach full weathering from new. Default: 168000 (7 in-game days, i.e. 2h 20m of loaded time). Range: 1 ~ 1000000"
    )),
    CONFIGURATION_SUBPART_DESTROY_TICKS_PER_DURABILITY("machine_max.configuration.subpart_destroy_ticks_per_durability", ImmutableMap.of(
            zh_cn, "零件销毁每耐久Tick",
            en_us, "SubPart Destroy Ticks Per Durability"
    )),
    CONFIGURATION_SUBPART_DESTROY_TICKS_PER_DURABILITY_TOOLTIP("machine_max.configuration.subpart_destroy_ticks_per_durability.tooltip", ImmutableMap.of(
            zh_cn, "零件损毁后，每1点最大耐久对应的销毁倒计时Tick数。默认值：10。范围：0 ~ 100000",
            en_us, "Destroy timer ticks per 1 max durability point for destroyed sub-parts. Default: 10. Range: 0 ~ 100000"
    )),
    CONFIGURATION_SUBPART_DESTROY_MIN_TICKS("machine_max.configuration.subpart_destroy_min_ticks", ImmutableMap.of(
            zh_cn, "零件销毁最小Tick",
            en_us, "SubPart Destroy Minimum Ticks"
    )),
    CONFIGURATION_SUBPART_DESTROY_MIN_TICKS_TOOLTIP("machine_max.configuration.subpart_destroy_min_ticks.tooltip", ImmutableMap.of(
            zh_cn, "零件损毁后的最小销毁倒计时Tick数。默认值：200。范围：0 ~ 1000000",
            en_us, "Minimum destroy timer ticks for destroyed sub-parts. Default: 200. Range: 0 ~ 1000000"
    )),
    CONFIGURATION_SUBPART_DESTROY_ADVANCE_TICKS_PER_DAMAGE("machine_max.configuration.subpart_destroy_advance_ticks_per_damage", ImmutableMap.of(
            zh_cn, "零件受伤加速销毁Tick",
            en_us, "SubPart Destroy Advance Ticks Per Damage"
    )),
    CONFIGURATION_SUBPART_DESTROY_ADVANCE_TICKS_PER_DAMAGE_TOOLTIP("machine_max.configuration.subpart_destroy_advance_ticks_per_damage.tooltip", ImmutableMap.of(
            zh_cn, "零件已损毁时，每1点伤害额外推进的销毁倒计时Tick数。默认值：20。范围：0 ~ 100000",
            en_us, "Additional destroy timer advance ticks per 1 damage applied to already destroyed sub-parts. Default: 20. Range: 0 ~ 100000"
    )),
    CONFIGURATION_SUBPART_DESTROY_ADVANCE_FLOOR_TICKS("machine_max.configuration.subpart_destroy_advance_floor_ticks", ImmutableMap.of(
            zh_cn, "零件销毁倒计时下限",
            en_us, "SubPart Destroy Advance Floor Ticks"
    )),
    CONFIGURATION_SUBPART_DESTROY_ADVANCE_FLOOR_TICKS_TOOLTIP("machine_max.configuration.subpart_destroy_advance_floor_ticks.tooltip", ImmutableMap.of(
            zh_cn, "已销毁零件受到追加伤害时，倒计时最多被推进到该Tick数，不会更低。默认值：100（5秒）。范围：0 ~ 100000；0 表示不设下限",
            en_us, "Lowest destroy timer value that additional damage may advance an already destroyed sub-part to. Default: 100 (5 seconds). Range: 0 ~ 100000; 0 disables the floor"
    )),
    CONFIGURATION_EXPLOSION_BLOCK_DAMAGE("machine_max.configuration.explosion_block_damage", ImmutableMap.of(
            zh_cn, "允许爆炸破坏方块",
            en_us, "Allow Explosion Destroy Blocks"
    )),
    CONFIGURATION_EXPLOSION_BLOCK_DAMAGE_TOOLTIP("machine_max.configuration.explosion_block_damage.tooltip", ImmutableMap.of(
            zh_cn, "爆炸地形破坏的总开关。关闭后爆炸仍按掩体折减射线能量，但不会摧毁方块。默认值：true",
            en_us, "Global switch for explosion terrain destruction. When false, explosions still reduce ray energy through cover but never destroy blocks. Default: true"
    )),
    CONFIGURATION_EXPLOSION_TERRAIN_DAMAGE_MULTIPLIER("machine_max.configuration.explosion_terrain_damage_multiplier", ImmutableMap.of(
            zh_cn, "爆炸地形伤害倍率",
            en_us, "Explosion Terrain Damage Multiplier"
    )),
    CONFIGURATION_EXPLOSION_TERRAIN_DAMAGE_MULTIPLIER_TOOLTIP("machine_max.configuration.explosion_terrain_damage_multiplier.tooltip", ImmutableMap.of(
            zh_cn, "判定方块破坏时对爆炸伤害施加的倍率。0.0 表示保留掩体效果但永不破坏地形。默认值：1.0。范围：0.0 ~ 1000.0",
            en_us, "Multiplier applied to explosion damage when judging block destruction. 0.0 keeps cover effects but never destroys terrain. Default: 1.0. Range: 0.0 ~ 1000.0"
    )),
    CONFIGURATION_EXPLOSION_MAX_ACTIVE_INSTANCES("machine_max.configuration.explosion_max_active_instances", ImmutableMap.of(
            zh_cn, "爆炸实例上限",
            en_us, "Explosion Max Active Instances"
    )),
    CONFIGURATION_EXPLOSION_MAX_ACTIVE_INSTANCES_TOOLTIP("machine_max.configuration.explosion_max_active_instances.tooltip", ImmutableMap.of(
            zh_cn, "每维度同时活跃的爆炸实例上限，用于殉爆链的环路保护。默认值：32。范围：1 ~ 4096",
            en_us, "Maximum number of simultaneously active explosion instances per dimension, as loop protection for chain detonations. Default: 32. Range: 1 ~ 4096"
    )),
    CONFIGURATION_EXPLOSION_FRONT_SPEED_DEFAULT("machine_max.configuration.explosion_front_speed_default", ImmutableMap.of(
            zh_cn, "爆炸波前速度",
            en_us, "Explosion Front Speed"
    )),
    CONFIGURATION_EXPLOSION_FRONT_SPEED_DEFAULT_TOOLTIP("machine_max.configuration.explosion_front_speed_default.tooltip", ImmutableMap.of(
            zh_cn, "爆轰波前的默认速度（m/s），内容包 JSON 可按单次爆炸覆盖。默认值：20.0。范围：0.1 ~ 1000.0",
            en_us, "Default blast front speed in m/s; content pack JSON can override it per explosion. Default: 20.0. Range: 0.1 ~ 1000.0"
    )),
    CONFIGURATION_EXPLOSION_INTERACTION_CUTOFF("machine_max.configuration.explosion_interaction_cutoff", ImmutableMap.of(
            zh_cn, "爆炸射线失活阈值",
            en_us, "Explosion Interaction Cutoff"
    )),
    CONFIGURATION_EXPLOSION_INTERACTION_CUTOFF_TOOLTIP("machine_max.configuration.explosion_interaction_cutoff.tooltip", ImmutableMap.of(
            zh_cn, "按剩余能量比例判定射线失活的阈值，纯性能旋钮，不影响平衡。默认值：0.01。范围：0.0 ~ 1.0",
            en_us, "Ray deactivation threshold on residual energy ratio. Pure performance knob, does not affect balance. Default: 0.01. Range: 0.0 ~ 1.0"
    )),
    CONFIGURATION_EXPLOSION_ARMOR_K("machine_max.configuration.explosion_armor_k", ImmutableMap.of(
            zh_cn, "爆炸方块护甲系数",
            en_us, "Explosion Armor Scale"
    )),
    CONFIGURATION_EXPLOSION_ARMOR_K_TOOLTIP("machine_max.configuration.explosion_armor_k.tooltip", ImmutableMap.of(
            zh_cn, "把方块护甲的材料因子换算成爆炸方块护甲的系数。标定目标：中等当量炸开石头、泥土被贯穿。默认值：0.4。范围：0.0 ~ 10.0",
            en_us, "Scale factor converting the material factor of block armor into blast block armor. Calibration target: a medium charge shatters stone while dirt is penetrated. Default: 0.4. Range: 0.0 ~ 10.0"
    )),
    CONFIGURATION_EXPLOSION_BLOCK_DAMAGE_FACTOR("machine_max.configuration.explosion_block_damage_factor", ImmutableMap.of(
            zh_cn, "爆炸方块伤害系数",
            en_us, "Explosion Block Damage Factor"
    )),
    CONFIGURATION_EXPLOSION_BLOCK_DAMAGE_FACTOR_TOOLTIP("machine_max.configuration.explosion_block_damage_factor.tooltip", ImmutableMap.of(
            zh_cn, "判定地形破坏时把爆炸伤害点数换算成方块耐久单位的系数。方块耐久门槛约为 100×(0.01+硬度)（石头约 151、泥土约 102），该系数因此决定弹坑半径。默认值：8.0。范围：0.0 ~ 1000.0",
            en_us, "Converts explosion damage points into block durability units when judging terrain destruction. Block thresholds are about 100 * (0.01 + hardness) (stone ~151, dirt ~102), so this factor sets the crater radius. Default: 8.0. Range: 0.0 ~ 1000.0"
    )),
    CONFIGURATION_COLLISION_APPROACH_EPSILON("machine_max.configuration.collision_approach_epsilon", ImmutableMap.of(
            zh_cn, "撞击速度阈值",
            en_us, "Collision Approach Epsilon"
    )),
    CONFIGURATION_COLLISION_APPROACH_EPSILON_TOOLTIP("machine_max.configuration.collision_approach_epsilon.tooltip", ImmutableMap.of(
            zh_cn, "撞击资格门的下限，也是单点即时破坏唯一的速度门槛（m/s）。低于该值的接触按静止处理。默认值：0.05。范围：0.0 ~ 10.0",
            en_us, "Lower bound of the normal-approach speed (m/s) used as the impact gate and the sole speed threshold of the single-point instant-break branch. Below it a contact counts as resting. Default: 0.05. Range: 0.0 ~ 10.0"
    )),
    CONFIGURATION_COLLISION_IMPULSE_PER_DURABILITY("machine_max.configuration.collision_impulse_per_durability", ImmutableMap.of(
            zh_cn, "撞击冲量系数",
            en_us, "Collision Impulse Per Durability"
    )),
    CONFIGURATION_COLLISION_IMPULSE_PER_DURABILITY_TOOLTIP("machine_max.configuration.collision_impulse_per_durability.tooltip", ImmutableMap.of(
            zh_cn, "C_J：撞碎一点方块耐久所需的法向冲量（N·s/耐久点）。默认值：100.0。范围：0.0001 ~ 1000000.0",
            en_us, "C_J: normal impulse (N*s) needed to break one point of block durability. Default: 100.0. Range: 0.0001 ~ 1000000.0"
    )),
    CONFIGURATION_COLLISION_DAMAGE_PER_IMPULSE("machine_max.configuration.collision_damage_per_impulse", ImmutableMap.of(
            zh_cn, "撞击伤害系数",
            en_us, "Collision Damage Per Impulse"
    )),
    CONFIGURATION_COLLISION_DAMAGE_PER_IMPULSE_TOOLTIP("machine_max.configuration.collision_damage_per_impulse.tooltip", ImmutableMap.of(
            zh_cn, "C_D：部件自承冲量换算成碰撞伤害的比例（HP per N·s）。默认值：0.003。范围：0.0 ~ 10.0",
            en_us, "C_D: collision damage (HP) per N*s of the part's own impulse share in ordinary impacts. Default: 0.003. Range: 0.0 ~ 10.0"
    )),
    CONFIGURATION_IMPACT_IMPULSE_PER_DAMAGE_RATIO("machine_max.configuration.impact_impulse_per_damage_ratio", ImmutableMap.of(
            zh_cn, "命中冲量：弹丸",
            en_us, "Impact Impulse: Projectile"
    )),
    CONFIGURATION_IMPACT_IMPULSE_PER_DAMAGE_RATIO_TOOLTIP("machine_max.configuration.impact_impulse_per_damage_ratio.tooltip", ImmutableMap.of(
            zh_cn, "弹丸以及未能识别为近战或爆炸的来源，每 1.0 点“伤害/最大耐久”比对应的冲量（N·s）。默认值：6.0。范围：0.0 ~ 1000000.0",
            en_us, "Impulse (N*s) per 1.0 of the damage-to-max-durability ratio for projectile hits and any source not recognised as melee or explosion. Default: 6.0. Range: 0.0 ~ 1000000.0"
    )),
    CONFIGURATION_MELEE_IMPULSE_PER_DAMAGE_RATIO("machine_max.configuration.melee_impulse_per_damage_ratio", ImmutableMap.of(
            zh_cn, "命中冲量：近战",
            en_us, "Impact Impulse: Melee"
    )),
    CONFIGURATION_MELEE_IMPULSE_PER_DAMAGE_RATIO_TOOLTIP("machine_max.configuration.melee_impulse_per_damage_ratio.tooltip", ImmutableMap.of(
            zh_cn, "近战命中每 1.0 点“伤害/最大耐久”比对应的冲量（N·s）。挥砍把体重带进这一击，因此比弹丸高一个数量级。默认值：80.0。范围：0.0 ~ 10000000.0",
            en_us, "Impulse (N*s) per 1.0 of the damage-to-max-durability ratio for a melee strike. A swing brings body weight into the blow, hence an order of magnitude above a projectile. Default: 80.0. Range: 0.0 ~ 10000000.0"
    )),
    CONFIGURATION_IMPACT_MAX_SPEED("machine_max.configuration.impact_max_speed", ImmutableMap.of(
            zh_cn, "命中速度上限",
            en_us, "Impact Max Speed"
    )),
    CONFIGURATION_IMPACT_MAX_SPEED_TOOLTIP("machine_max.configuration.impact_max_speed.tooltip", ImmutableMap.of(
            zh_cn, "一次弹丸或近战命中能把零件推到的速度渐近线（m/s），实际按零件质量缩放且永远达不到。默认值：5.0。范围：0.0 ~ 1000.0",
            en_us, "Speed (m/s) that one projectile or melee hit approaches asymptotically, scaled by the part's mass and never reached. Default: 5.0. Range: 0.0 ~ 1000.0"
    )),
    CONFIGURATION_BLAST_IMPULSE_PER_DAMAGE_RATIO("machine_max.configuration.blast_impulse_per_damage_ratio", ImmutableMap.of(
            zh_cn, "命中冲量：爆炸",
            en_us, "Impact Impulse: Explosion"
    )),
    CONFIGURATION_BLAST_IMPULSE_PER_DAMAGE_RATIO_TOOLTIP("machine_max.configuration.blast_impulse_per_damage_ratio.tooltip", ImmutableMap.of(
            zh_cn, "爆炸每 1.0 点“伤害/最大耐久”比对应的冲量（N·s）。爆轰把动量铺在很大的迎流面积与更长的时间上，因此远高于弹丸。默认值：3000.0。范围：0.0 ~ 1000000000.0",
            en_us, "Impulse (N*s) per 1.0 of the damage-to-max-durability ratio for an explosion. A detonation spreads its momentum over a wide frontal area and a longer time, hence far above a projectile. Default: 3000.0. Range: 0.0 ~ 1000000000.0"
    )),
    CONFIGURATION_BLAST_MAX_SPEED("machine_max.configuration.blast_max_speed", ImmutableMap.of(
            zh_cn, "爆炸速度上限",
            en_us, "Blast Max Speed"
    )),
    CONFIGURATION_BLAST_MAX_SPEED_TOOLTIP("machine_max.configuration.blast_max_speed.tooltip", ImmutableMap.of(
            zh_cn, "一次爆炸能把零件推到的速度渐近线（m/s），实际按零件质量缩放且永远达不到。默认值：25.0。范围：0.0 ~ 1000.0",
            en_us, "Speed (m/s) that one explosion approaches asymptotically, scaled by the part's mass and never reached. Default: 25.0. Range: 0.0 ~ 1000.0"
    )),
    // 伤害类型死亡信息（键为 death.attack.<MMDamageTypes 的 message_id>）
    DEATH_ATTACK_PROJECTILE("death.attack.machine_max.projectile", ImmutableMap.of(
            zh_cn, "%1$s 被炮弹撕成碎片",
            en_us, "%1$s was torn apart by a shell"
    )),
    DEATH_ATTACK_PROJECTILE_PLAYER("death.attack.machine_max.projectile.player", ImmutableMap.of(
            zh_cn, "%1$s 被 %2$s 的炮弹撕成碎片",
            en_us, "%1$s was torn apart by %2$s's shell"
    )),
    DEATH_ATTACK_BLAST("death.attack.machine_max.blast", ImmutableMap.of(
            zh_cn, "%1$s 被炸得支离破碎",
            en_us, "%1$s was blown to pieces"
    )),
    DEATH_ATTACK_BLAST_PLAYER("death.attack.machine_max.blast.player", ImmutableMap.of(
            zh_cn, "%1$s 被 %2$s 炸得支离破碎",
            en_us, "%1$s was blown to pieces by %2$s"
    )),
    DEATH_ATTACK_COOKOFF("death.attack.machine_max.cookoff", ImmutableMap.of(
            zh_cn, "%1$s 在弹药殉爆中灰飞烟灭",
            en_us, "%1$s was consumed by an ammo cook-off"
    )),
    DEATH_ATTACK_COOKOFF_PLAYER("death.attack.machine_max.cookoff.player", ImmutableMap.of(
            zh_cn, "%1$s 被 %2$s 打出的殉爆吞没",
            en_us, "%1$s was consumed by an ammo cook-off caused by %2$s"
    )),
    DEATH_ATTACK_PART_COLLISION("death.attack.machine_max.part_collision", ImmutableMap.of(
            zh_cn, "%1$s 被碾碎",
            en_us, "%1$s was crushed"
    )),
    DEATH_ATTACK_PART_COLLISION_PLAYER("death.attack.machine_max.part_collision.player", ImmutableMap.of(
            zh_cn, "%1$s 被 %2$s 碾碎",
            en_us, "%1$s was crushed by %2$s"
    )),
    // 研发菜单（仅中文）
    GUI_RESEARCH_RECIPE_ON_HOLD_1("gui.machine_max.research.recipe.on_hold_1", ImmutableMap.of(
            zh_cn, "⏸ 暂停研究"
    )),
    GUI_RESEARCH_RECIPE_ON_HOLD_2("gui.machine_max.research.recipe.on_hold_2", ImmutableMap.of(
            zh_cn, "后续获得的研发点将全部转化为自由研发点"
    )),
    GUI_RESEARCH_RECIPE_START_1("gui.machine_max.research.recipe.start_1", ImmutableMap.of(
            zh_cn, "▶ 开始研究"
    )),
    GUI_RESEARCH_RECIPE_START_2("gui.machine_max.research.recipe.start_2", ImmutableMap.of(
            zh_cn, "获得经验、组装、维修或伤害载具部件以获取研发点"
    )),
    GUI_RESEARCH_RECIPE_CONTINUE("gui.machine_max.research.recipe.continue", ImmutableMap.of(
            zh_cn, "▶ 继续研究"
    )),
    GUI_RESEARCH_RECIPE_CANT_APPLY_FREE_RP_1("gui.machine_max.research.recipe.cant_apply_free_rp_1", ImmutableMap.of(
            zh_cn, "⚠ 无法加速研究"
    )),
    GUI_RESEARCH_RECIPE_CANT_APPLY_FREE_RP_2("gui.machine_max.research.recipe.cant_apply_free_rp_2", ImmutableMap.of(
            zh_cn, "研究项目未开始"
    )),
    GUI_RESEARCH_RECIPE_NO_APPLY_FREE_RP_1("gui.machine_max.research.recipe.no_apply_free_rp_1", ImmutableMap.of(
            zh_cn, "⚠ 无法加速研究"
    )),
    GUI_RESEARCH_RECIPE_NO_APPLY_FREE_RP_2("gui.machine_max.research.recipe.no_apply_free_rp_2", ImmutableMap.of(
            zh_cn, "无可用自由研发点"
    )),
    GUI_RESEARCH_RECIPE_APPLY_FREE_RP_COMPLETE_1("gui.machine_max.research.recipe.apply_free_rp_complete_1", ImmutableMap.of(
            zh_cn, "⏭ 立即完成研究"
    )),
    GUI_RESEARCH_RECIPE_APPLY_FREE_RP_COMPLETE_2("gui.machine_max.research.recipe.apply_free_rp_complete_2", ImmutableMap.of(
            zh_cn, "自由研发点消耗: %1$s"
    )),
    GUI_RESEARCH_RECIPE_APPLY_FREE_RP_1("gui.machine_max.research.recipe.apply_free_rp_1", ImmutableMap.of(
            zh_cn, "⏭ 加速研究"
    )),
    GUI_RESEARCH_RECIPE_APPLY_FREE_RP_2("gui.machine_max.research.recipe.apply_free_rp_2", ImmutableMap.of(
            zh_cn, "预计进度: %1$s/%2$s"
    )),
    GUI_RESEARCH_RECIPE_INSUFFICIENT_MATERIAL_1("gui.machine_max.research.recipe.insufficient_material_1", ImmutableMap.of(
            zh_cn, "⚠ 无法开始研究"
    )),
    GUI_RESEARCH_RECIPE_INSUFFICIENT_MATERIAL_2("gui.machine_max.research.recipe.insufficient_material_2", ImmutableMap.of(
            zh_cn, "材料不足"
    )),
    GUI_AI_RELATIONS_ADD("gui.machine_max.ai_relations.add", ImmutableMap.of(zh_cn, "添加规则", en_us, "Add rule")),
    GUI_AI_RELATIONS_ACTIONS("gui.machine_max.ai_relations.actions", ImmutableMap.of(zh_cn, "操作")),
    GUI_AI_RELATIONS_APPLY("gui.machine_max.ai_relations.apply", ImmutableMap.of(zh_cn, "应用", en_us, "Apply")),
    GUI_AI_RELATIONS_BACK("gui.machine_max.ai_relations.back", ImmutableMap.of(zh_cn, "返回规则", en_us, "Back to rule")),
    GUI_AI_RELATIONS_CANCEL("gui.machine_max.ai_relations.cancel", ImmutableMap.of(zh_cn, "取消", en_us, "Cancel")),
    GUI_AI_RELATIONS_CHOOSE("gui.machine_max.ai_relations.choose", ImmutableMap.of(zh_cn, "选择：%s", en_us, "Select: %s")),
    GUI_AI_RELATIONS_CHOOSE_OBJECT("gui.machine_max.ai_relations.choose_object", ImmutableMap.of(zh_cn, "选择匹配项", en_us, "Select a match")),
    GUI_AI_RELATIONS_CLEAR("gui.machine_max.ai_relations.clear", ImmutableMap.of(zh_cn, "清空", en_us, "Clear")),
    GUI_AI_RELATIONS_CONDITION("gui.machine_max.ai_relations.condition", ImmutableMap.of(zh_cn, "匹配条件", en_us, "Condition")),
    GUI_AI_RELATIONS_DEFAULT("gui.machine_max.ai_relations.default", ImmutableMap.of(zh_cn, "内容包默认", en_us, "Pack defaults")),
    GUI_AI_RELATIONS_DOWN("gui.machine_max.ai_relations.down", ImmutableMap.of(zh_cn, "下移规则", en_us, "Move down")),
    GUI_AI_RELATIONS_EMPTY("gui.machine_max.ai_relations.empty", ImmutableMap.of(zh_cn, "空规则表", en_us, "No rules")),
    GUI_AI_RELATIONS_FIRST_MATCH("gui.machine_max.ai_relations.first_match", ImmutableMap.of(zh_cn, "⚠仅首条匹配生效，未能匹配视作未知", en_us, "⚠ First match wins; no match is treated as unknown")),
    GUI_AI_RELATIONS_HOSTILITY_ENEMY("gui.machine_max.ai_relations.hostility.enemy", ImmutableMap.of(zh_cn, "敌对生物", en_us, "Hostile mobs")),
    GUI_AI_RELATIONS_HOSTILITY_NEUTRAL("gui.machine_max.ai_relations.hostility.neutral", ImmutableMap.of(zh_cn, "中立生物", en_us, "Neutral mobs")),
    GUI_AI_RELATIONS_HOSTILITY_PASSIVE("gui.machine_max.ai_relations.hostility.passive", ImmutableMap.of(zh_cn, "被动生物", en_us, "Passive mobs")),
    GUI_AI_RELATIONS_INVALID("gui.machine_max.ai_relations.invalid", ImmutableMap.of(zh_cn, "规则未通过校验，未保存", en_us, "Invalid rules; not saved")),
    GUI_AI_RELATIONS_LEGACY("gui.machine_max.ai_relations.legacy", ImmutableMap.of(zh_cn, "使用原有目标判定", en_us, "Using legacy targeting")),
    GUI_AI_RELATIONS_LOADING("gui.machine_max.ai_relations.loading", ImmutableMap.of(zh_cn, "正在读取配置", en_us, "Loading configuration")),
    GUI_AI_RELATIONS_MISSING("gui.machine_max.ai_relations.missing", ImmutableMap.of(zh_cn, "还有规则未指定匹配项", en_us, "A rule is missing a match")),
    GUI_AI_RELATIONS_NO_CHOICES("gui.machine_max.ai_relations.no_choices", ImmutableMap.of(zh_cn, "没有匹配的选项", en_us, "No matching options")),
    GUI_AI_RELATIONS_OBJECT("gui.machine_max.ai_relations.object", ImmutableMap.of(zh_cn, "匹配项", en_us, "Match")),
    GUI_AI_RELATIONS_ORDER("gui.machine_max.ai_relations.order", ImmutableMap.of(zh_cn, "序", en_us, "No.")),
    GUI_AI_RELATIONS_OVERRIDE("gui.machine_max.ai_relations.override", ImmutableMap.of(zh_cn, "本机覆盖", en_us, "Local override")),
    GUI_AI_RELATIONS_PENDING("gui.machine_max.ai_relations.pending", ImmutableMap.of(zh_cn, "有未保存更改", en_us, "Unsaved changes")),
    GUI_AI_RELATIONS_RELATION("gui.machine_max.ai_relations.relation", ImmutableMap.of(zh_cn, "关系", en_us, "Relation")),
    GUI_AI_RELATIONS_RELATION_FRIENDLY("gui.machine_max.ai_relations.relation.friendly", ImmutableMap.of(zh_cn, "友方", en_us, "Friendly")),
    GUI_AI_RELATIONS_RELATION_HOSTILE("gui.machine_max.ai_relations.relation.hostile", ImmutableMap.of(zh_cn, "敌方", en_us, "Hostile")),
    GUI_AI_RELATIONS_RELATION_NEUTRAL("gui.machine_max.ai_relations.relation.neutral", ImmutableMap.of(zh_cn, "中立", en_us, "Neutral")),
    GUI_AI_RELATIONS_RELATION_UNKNOWN("gui.machine_max.ai_relations.relation.unknown", ImmutableMap.of(zh_cn, "未知", en_us, "Unknown")),
    GUI_AI_RELATIONS_REMOVE("gui.machine_max.ai_relations.remove", ImmutableMap.of(zh_cn, "删除规则", en_us, "Delete rule")),
    GUI_AI_RELATIONS_RESTORE("gui.machine_max.ai_relations.restore", ImmutableMap.of(zh_cn, "恢复默认", en_us, "Restore defaults")),
    GUI_AI_RELATIONS_RESTORE_ALL("gui.machine_max.ai_relations.restore_all", ImmutableMap.of(zh_cn, "全部恢复默认")),
    GUI_AI_RELATIONS_ROW("gui.machine_max.ai_relations.row", ImmutableMap.of(zh_cn, "规则 %s", en_us, "Rule %s")),
    GUI_AI_RELATIONS_SEARCH("gui.machine_max.ai_relations.search", ImmutableMap.of(zh_cn, "搜索显示名", en_us, "Search by display name")),
    GUI_AI_RELATIONS_TAG_SEARCH("gui.machine_max.ai_relations.tag_search", ImmutableMap.of(zh_cn, "搜索显示名或标签 ID", en_us, "Search name or tag ID")),
    GUI_AI_RELATIONS_TITLE("gui.machine_max.ai_relations.title", ImmutableMap.of(zh_cn, "AI 维护", en_us, "AI maintenance")),
    GUI_AI_RELATIONS_ACTIVATE("gui.machine_max.ai_relations.activate", ImmutableMap.of(zh_cn, "启用", en_us, "Enable")),
    GUI_AI_RELATIONS_BURST_LABEL("gui.machine_max.ai_relations.burst_label", ImmutableMap.of(zh_cn, "连射时长（tick）", en_us, "Fire duration (ticks)")),
    GUI_AI_RELATIONS_CONTINUOUS("gui.machine_max.ai_relations.continuous", ImmutableMap.of(zh_cn, "持续射击", en_us, "Continuous fire")),
    GUI_AI_RELATIONS_CUSTOM("gui.machine_max.ai_relations.custom", ImmutableMap.of(zh_cn, "自定义", en_us, "Custom")),
    GUI_AI_RELATIONS_CYCLIC("gui.machine_max.ai_relations.cyclic", ImmutableMap.of(zh_cn, "周期射击", en_us, "Cyclic fire")),
    GUI_AI_RELATIONS_DEACTIVATE("gui.machine_max.ai_relations.deactivate", ImmutableMap.of(zh_cn, "停用", en_us, "Disable")),
    GUI_AI_RELATIONS_DEVICE("gui.machine_max.ai_relations.device", ImmutableMap.of(zh_cn, "设备状态", en_us, "Device status")),
    GUI_AI_RELATIONS_DISABLED("gui.machine_max.ai_relations.disabled", ImmutableMap.of(zh_cn, "已停用", en_us, "Disabled")),
    GUI_AI_RELATIONS_DISTANCE_ERROR("gui.machine_max.ai_relations.distance_error", ImmutableMap.of(zh_cn, "交战距离必须大于 0，且不超过探测上限（%s 格）", en_us, "Engagement range must be above 0 and at most %s blocks")),
    GUI_AI_RELATIONS_DISTANCE_LABEL("gui.machine_max.ai_relations.distance_label", ImmutableMap.of(zh_cn, "交战距离（格）", en_us, "Engagement range (blocks)")),
    GUI_AI_RELATIONS_DISTANCE_VALUE("gui.machine_max.ai_relations.distance_value", ImmutableMap.of(zh_cn, "%s 格", en_us, "%s blocks")),
    GUI_AI_RELATIONS_ENABLED("gui.machine_max.ai_relations.enabled", ImmutableMap.of(zh_cn, "已启用", en_us, "Enabled")),
    GUI_AI_RELATIONS_FIRE_LABEL("gui.machine_max.ai_relations.fire_label", ImmutableMap.of(zh_cn, "开火策略", en_us, "Fire strategy")),
    GUI_AI_RELATIONS_FIRE_VALUE("gui.machine_max.ai_relations.fire_value", ImmutableMap.of(zh_cn, "连射 %s tick / 间歇 %s tick", en_us, "Fire %s ticks / Pause %s ticks")),
    GUI_AI_RELATIONS_INVALID_ENGAGEMENT("gui.machine_max.ai_relations.invalid_engagement", ImmutableMap.of(zh_cn, "交战策略未通过服务端校验", en_us, "The server rejected the engagement settings")),
    GUI_AI_RELATIONS_LOCATE("gui.machine_max.ai_relations.locate", ImmutableMap.of(zh_cn, "定位", en_us, "Locate")),
    GUI_AI_RELATIONS_LOCATOR_PART("gui.machine_max.ai_relations.locator_part", ImmutableMap.of(zh_cn, "零件：%s", en_us, "Part: %s")),
    GUI_AI_RELATIONS_LOCATOR_SUBSYSTEM("gui.machine_max.ai_relations.locator_subsystem", ImmutableMap.of(zh_cn, "子系统：%s", en_us, "Subsystem: %s")),
    GUI_AI_RELATIONS_PAUSE_LABEL("gui.machine_max.ai_relations.pause_label", ImmutableMap.of(zh_cn, "停火间歇（tick）", en_us, "Pause duration (ticks)")),
    GUI_AI_RELATIONS_RULES_HEADING("gui.machine_max.ai_relations.rules_heading", ImmutableMap.of(zh_cn, "目标关系", en_us, "Target relations")),
    GUI_AI_RELATIONS_SCAN_RANGE("gui.machine_max.ai_relations.scan_range", ImmutableMap.of(zh_cn, "探测上限：%s 格", en_us, "Detection limit: %s blocks")),
    GUI_AI_RELATIONS_STRATEGY("gui.machine_max.ai_relations.strategy", ImmutableMap.of(zh_cn, "交战策略", en_us, "Engagement strategy")),
    GUI_AI_RELATIONS_RETARGET_LABEL("gui.machine_max.ai_relations.retarget_label", ImmutableMap.of(zh_cn, "目标重选周期（tick）")),
    GUI_AI_RELATIONS_RETARGET_OFF("gui.machine_max.ai_relations.retarget_off", ImmutableMap.of(zh_cn, "关闭周期重选")),
    GUI_AI_RELATIONS_RETARGET_PERIODIC("gui.machine_max.ai_relations.retarget_periodic", ImmutableMap.of(zh_cn, "定时复评")),
    GUI_AI_RELATIONS_RETARGET_VALUE("gui.machine_max.ai_relations.retarget_value", ImmutableMap.of(zh_cn, "每 %s tick 复评")),
    GUI_AI_RELATIONS_INVALID_TARGETING("gui.machine_max.ai_relations.invalid_targeting", ImmutableMap.of(zh_cn, "评分表或重选间隔超出配置限制")),
    GUI_AI_RELATIONS_SCORE_HEADING("gui.machine_max.ai_relations.score_heading", ImmutableMap.of(zh_cn, "目标排序（%s 条）")),
    GUI_AI_RELATIONS_SCORE_EFFECT("gui.machine_max.ai_relations.score_effect", ImmutableMap.of(zh_cn, "效果")),
    GUI_AI_RELATIONS_SCORE_EDIT_DEFAULT("gui.machine_max.ai_relations.score_edit_default", ImmutableMap.of(zh_cn, "复制型号评分")),
    GUI_AI_RELATIONS_SCORE_START_EMPTY("gui.machine_max.ai_relations.score_start_empty", ImmutableMap.of(zh_cn, "从空表自定义")),
    GUI_AI_RELATIONS_SCORE_NEAREST("gui.machine_max.ai_relations.score_nearest", ImmutableMap.of(zh_cn, "按距离择近")),
    GUI_AI_RELATIONS_SCORE_TYPE("gui.machine_max.ai_relations.score_type", ImmutableMap.of(zh_cn, "评分类型")),
    GUI_AI_RELATIONS_SCORE_OPERATION("gui.machine_max.ai_relations.score_operation", ImmutableMap.of(zh_cn, "结算方式")),
    GUI_AI_RELATIONS_SCORE_CONSTANT("gui.machine_max.ai_relations.score_constant", ImmutableMap.of(zh_cn, "常量")),
    GUI_AI_RELATIONS_SCORE_DISTANCE("gui.machine_max.ai_relations.score_distance", ImmutableMap.of(zh_cn, "距离")),
    GUI_AI_RELATIONS_SCORE_DIRECTION("gui.machine_max.ai_relations.score_direction", ImmutableMap.of(zh_cn, "运动方向")),
    GUI_AI_RELATIONS_SCORE_CLOSING_SPEED("gui.machine_max.ai_relations.score_closing_speed", ImmutableMap.of(zh_cn, "接近速度")),
    GUI_AI_RELATIONS_SCORE_MAX_HEALTH("gui.machine_max.ai_relations.score_max_health", ImmutableMap.of(zh_cn, "生命或耐久上限")),
    GUI_AI_RELATIONS_SCORE_ADD("gui.machine_max.ai_relations.score_add", ImmutableMap.of(zh_cn, "加减分")),
    GUI_AI_RELATIONS_SCORE_MULTIPLY("gui.machine_max.ai_relations.score_multiply", ImmutableMap.of(zh_cn, "倍率（1 + 调整量）")),
    GUI_AI_RELATIONS_SCORE_VALUE("gui.machine_max.ai_relations.score_value", ImmutableMap.of(zh_cn, "调整量")),
    GUI_AI_RELATIONS_SCORE_START_AT("gui.machine_max.ai_relations.score_start_at", ImmutableMap.of(zh_cn, "零分距离（格）")),
    GUI_AI_RELATIONS_SCORE_FULL_AT("gui.machine_max.ai_relations.score_full_at", ImmutableMap.of(zh_cn, "满分距离（格）")),
    GUI_AI_RELATIONS_SCORE_SPEED_AT("gui.machine_max.ai_relations.score_speed_at", ImmutableMap.of(zh_cn, "满分速度幅值（格/秒）")),
    GUI_AI_RELATIONS_SCORE_APPROACHING("gui.machine_max.ai_relations.score_approaching", ImmutableMap.of(zh_cn, "接近时调整量")),
    GUI_AI_RELATIONS_SCORE_LATERAL("gui.machine_max.ai_relations.score_lateral", ImmutableMap.of(zh_cn, "横向经过时调整量")),
    GUI_AI_RELATIONS_SCORE_RECEDING("gui.machine_max.ai_relations.score_receding", ImmutableMap.of(zh_cn, "远离时调整量")),
    GUI_AI_RELATIONS_SCORE_MIN("gui.machine_max.ai_relations.score_min", ImmutableMap.of(zh_cn, "生命或耐久上限阈值")),
    GUI_AI_RELATIONS_SCORE_ADVANCED("gui.machine_max.ai_relations.score_advanced", ImmutableMap.of(zh_cn, "组合条件")),
    GUI_AI_RELATIONS_SCORE_ADD_CONDITION("gui.machine_max.ai_relations.score_add_condition", ImmutableMap.of(zh_cn, "添加条件")),
    GUI_AI_RELATIONS_SCORE_REMOVE_CONDITION("gui.machine_max.ai_relations.score_remove_condition", ImmutableMap.of(zh_cn, "删除条件")),
    GUI_AI_RELATIONS_SCORE_AND("gui.machine_max.ai_relations.score_and", ImmutableMap.of(zh_cn, "全部满足")),
    GUI_AI_RELATIONS_SCORE_OR("gui.machine_max.ai_relations.score_or", ImmutableMap.of(zh_cn, "任一满足")),
    GUI_AI_RELATIONS_SCORE_NOT("gui.machine_max.ai_relations.score_not", ImmutableMap.of(zh_cn, "反转条件")),
    GUI_AI_RELATIONS_SCORE_NUMBER_ERROR("gui.machine_max.ai_relations.score_number_error", ImmutableMap.of(zh_cn, "第 %s 条：%s 必须是有限数字")),
    GUI_AI_RELATIONS_SWITCHING("gui.machine_max.ai_relations.switching", ImmutableMap.of(zh_cn, "正在切换", en_us, "Switching")),
    GUI_AI_RELATIONS_TIME_ERROR("gui.machine_max.ai_relations.time_error", ImmutableMap.of(zh_cn, "时长必须为 1 至 %s tick 的整数", en_us, "Duration must be a whole number from 1 to %s ticks")),
    GUI_AI_RELATIONS_UNAVAILABLE_STATE("gui.machine_max.ai_relations.unavailable_state", ImmutableMap.of(zh_cn, "不可工作", en_us, "Unavailable")),
    GUI_AI_RELATIONS_TYPE("gui.machine_max.ai_relations.type", ImmutableMap.of(zh_cn, "条件类型", en_us, "Condition type")),
    GUI_AI_RELATIONS_TYPE_ANY("gui.machine_max.ai_relations.type.any", ImmutableMap.of(zh_cn, "任意目标", en_us, "Any target")),
    GUI_AI_RELATIONS_TYPE_ENTITY_TYPE("gui.machine_max.ai_relations.type.entity_type", ImmutableMap.of(zh_cn, "实体类型", en_us, "Entity type")),
    GUI_AI_RELATIONS_TYPE_ENTITY_TYPE_TAG("gui.machine_max.ai_relations.type.entity_type_tag", ImmutableMap.of(zh_cn, "实体类型标签", en_us, "Entity type tag")),
    GUI_AI_RELATIONS_TYPE_HOSTILITY("gui.machine_max.ai_relations.type.hostility", ImmutableMap.of(zh_cn, "生物敌意分类", en_us, "Mob temperament")),
    GUI_AI_RELATIONS_TYPE_TEAM("gui.machine_max.ai_relations.type.team", ImmutableMap.of(zh_cn, "计分板队伍", en_us, "Scoreboard team")),
    GUI_AI_RELATIONS_UNAVAILABLE("gui.machine_max.ai_relations.unavailable", ImmutableMap.of(zh_cn, "当前不可用", en_us, "Unavailable")),
    GUI_AI_RELATIONS_UNMATCHED("gui.machine_max.ai_relations.unmatched", ImmutableMap.of(zh_cn, "未命中：未知", en_us, "Unmatched: Unknown")),
    GUI_AI_RELATIONS_UP("gui.machine_max.ai_relations.up", ImmutableMap.of(zh_cn, "上移规则", en_us, "Move up")),
    GUI_AI_RELATIONS_WAITING("gui.machine_max.ai_relations.waiting", ImmutableMap.of(zh_cn, "正在保存", en_us, "Saving")),
    GUI_STORAGE_PREVIEW_UNAVAILABLE("gui.machine_max.storage.preview_unavailable", ImmutableMap.of(zh_cn, "暂无预览", en_us, "Preview unavailable")),
    GUI_STORAGE_SLOTS("gui.machine_max.storage.slots", ImmutableMap.of(zh_cn, "储物格", en_us, "Cargo slots")),
    GUI_STORAGE_TITLE("gui.machine_max.storage.title", ImmutableMap.of(zh_cn, "储物", en_us, "Storage")),
    HUD_TARGET_SHORTFALL("hud.machine_max.target_shortfall", ImmutableMap.of(zh_cn, "还差 %s m", en_us, "%s m SHORT")),
    HUD_TARGET_UNKNOWN("hud.machine_max.target_unknown", ImmutableMap.of(zh_cn, "未知", en_us, "UNKNOWN")),
    ;

    public enum Locale {
        zh_cn,
        en_us,
    }

    public final String tag;
    public final Map<Locale, String> content;

    private final org.apache.logging.log4j.Logger log = org.apache.logging.log4j.LogManager.getLogger(MMLanguageRegistry.class);

    public MutableComponent translated() {
        return Component.translatable(tag);
    }

    /**
     * 带英文兜底的可翻译组件，用于内容包装载期抛出的诊断。
     *
     * <p>装载发生在语言表加载之前，纯 {@link Component#translatable} 在日志里只会渲染出键名、
     * 参数全部丢失；这里以 {@code en_us} 文案为兜底，参数照常格式化，日志因此能读到具体是哪个
     * 模型、变体或名字出错。语言表可用时（客户端）仍走正常翻译。</p>
     *
     * @param args 翻译参数，按 {@code %1$s}、{@code %2$s} 顺序填入
     * @return 可翻译组件，键缺失时退化为英文文案
     */
    public MutableComponent component(Object... args) {
        return Component.translatableWithFallback(tag, content.getOrDefault(Locale.en_us, tag), args);
    }

    public static List<LanguageProvider> register(PackOutput output) {
        List<LanguageProvider> li = new ArrayList<>();

        for (Locale locale : Locale.values()) {
            li.add(new LanguageProvider(output, MachineMax.MOD_ID, locale.name()) {
                @Override
                protected void addTranslations() {
                    for (MMLanguageRegistry instance : values()) {
                        String content = instance.content.get(locale);
                        if (content != null) {
                            add(instance.tag, content);
                        }
                    }
                }
            });
        }

        return li;
    }

    public static void check() {
        Map<Locale, Integer> count = new HashMap<>();
        for (MMLanguageRegistry registry : MMLanguageRegistry.values()) {
            for (Locale locale : registry.content.keySet()) {
                count.put(locale, count.getOrDefault(locale, 0) + 1);
            }
        }

        // 二次扫描，低于平均数的说明可能缺少语言翻译进行预警
        for (MMLanguageRegistry registry : MMLanguageRegistry.values()) {
            count.forEach((key, value) -> {
                if (!registry.content.containsKey(key)) {
                    registry.log.warn("{} 缺少翻译语言 {} 的内容", registry, key);
                }
            });
        }
    }

}
