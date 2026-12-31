"""整车：模板 → 子零件列表，以及驱动端解析。"""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from .driveline import DriveEnd, Gearbox, Material, Transmission
from .geometry import load_geo, wheel_material, wheel_radii
from .pack import Entry, Pack, Registry, model_path


@dataclass
class SubPartSpec:
    part_id: str
    variant: str | None
    name: str
    mass: float
    projected_area: tuple
    hitboxes: dict
    subsystems: dict
    geo: dict
    hydro: dict
    connectors: dict


@dataclass
class Vehicle:
    name: str
    template_path: Path
    sub_parts: list
    track_types: tuple = ()

    @property
    def mass(self) -> float:
        return sum(sp.mass for sp in self.sub_parts)

    def subsystem_refs(self, type_suffix: str):
        """遍历整车声明的子系统：产出 (子零件, 子系统名, 声明)。"""
        for sp in self.sub_parts:
            for name, ref in sp.subsystems.items():
                if str(ref.get("type", "")).endswith(type_suffix):
                    yield sp, name, ref

    def power_source_ref(self):
        """取动力源声明：返回 (类型, (子零件, 名称, 声明), 是否混动)。

        类型为 `None` 表示整车没有动力源；混动时按内燃机算，并把第二个返回值标为混动。
        """
        engine = next(self.subsystem_refs(":engine"), None)
        motor = next(self.subsystem_refs(":motor"), None)
        if engine:
            return "engine", engine, motor is not None
        if motor:
            return "motor", motor, False
        return None, None, False


def resolve_vehicle(registry: Registry, pack: Pack, template_id: str) -> Vehicle:
    entry = registry.get("templates", template_id)
    if entry is None:
        stem = template_id.split(":")[-1]
        entry = registry.get("templates", f"{pack.namespace}:{stem}")
    if entry is None:
        raise SystemExit(f"找不到模板 {template_id}")
    return build_vehicle(registry, entry)


def build_vehicle(registry: Registry, entry: Entry) -> Vehicle:
    data = entry.data
    raw_parts = data.get("parts") or []
    # 数组按下标确定安装顺序。对象按成员顺序读取，键为零件 UUID 的副本。
    if isinstance(raw_parts, dict):
        part_list = list(raw_parts.values())
    elif isinstance(raw_parts, list):
        part_list = raw_parts
    else:
        part_list = []
    if not part_list:
        raise SystemExit(f"{entry.path}: 模板里没有 parts")
    sub_parts = []
    geo_cache = {}
    for part in part_list:
        if not isinstance(part, dict):
            continue
        part_id = part.get("registry_key")
        if not part_id:
            continue
        part_entry = registry.need("parts", part_id, f"模板 {entry.path.name}")
        variant_name = part.get("variant")
        variants = part_entry.data.get("variants") or {}
        if "sub_parts" in variants:
            variant = variants
        else:
            variant = variants.get(variant_name) or {}
            if not variant and variants:
                variant = next(iter(variants.values()))
        if not variant:
            registry.warnings.append(f"{part_entry.path}: 变体 {variant_name} 不存在")
            continue
        model_id = variant.get("model")
        geo = {}
        if model_id:
            if model_id not in geo_cache:
                geo_cache[model_id] = load_geo(
                    model_path(part_entry.pack, model_id, part_entry.path.name))
            geo = geo_cache[model_id]
        parts_map = variant.get("sub_parts") or {}
        # sub_parts 也可写成单个无名子零件（字段直接平铺），此时不按名字匹配
        if "hit_boxes" in parts_map or "start_bone" in parts_map:
            wanted = [("main", parts_map)]
        else:
            wanted = [(name, sp) for name, sp in parts_map.items()
                      if name in (part.get("sub_parts") or {})]
        for sp_name, sp in wanted:
            if not isinstance(sp, dict):
                continue
            projected = sp.get("projected_area") or [-1, -1, -1]
            projected = [float(x) for x in (list(projected) + [-1, -1, -1])[:3]]
            sub_parts.append(SubPartSpec(
                part_id, variant_name, sp_name,
                float(sp.get("mass", 0.0)), tuple(projected),
                sp.get("hit_boxes") or {}, sp.get("subsystems") or {}, geo,
                sp.get("hydrodynamics") or {}, sp.get("connectors") or {}))
    if not sub_parts:
        raise SystemExit(f"{entry.path}: 没有解析出任何子零件")
    track_types = tuple(sorted({str(link.get("track_type"))
                                for link in (data.get("track_links") or [])
                                if link.get("track_type")}))
    return Vehicle(entry.path.stem, entry.path, sub_parts, track_types)


def drive_system(vehicle: Vehicle, registry: Registry) -> dict:
    """驱动端：车轮或履带主动轮，以及折算车速用的半径。

    返回 `kind` / `ends` / `radius` / `radii` / `total` / `notes`。`total` 是参与附着
    分摊的轮位数：轮式取整车全部轮子（含备胎、随动轮），履带取驱动端数——履带把
    车重摊在整条履带接地上，没有"只有两个轮子吃力"这回事。

    履带的半径取主动轮，负重轮半径不参与车速换算。主动轮在模板里没有显式
    指向，按 `track_driver`（遗留别名 `track_drive` 同样识别）的 `connector` 名去掉前缀后与子零件名精确匹配。
    """
    notes = []
    sources = sum(1 for kind in (":engine", ":motor") for _ in vehicle.subsystem_refs(kind))
    boxes = sum(1 for _ in vehicle.subsystem_refs(":gearbox"))
    transfers = sum(1 for _ in vehicle.subsystem_refs(":transmission"))
    # 常规车型通过同一部件内的子系统名接线。只把从动力源可达的端点计入驱动轴荷。
    nodes = {(sp.part_id, name): ref for sp in vehicle.sub_parts
             for name, ref in sp.subsystems.items()}
    pending = [key for key, ref in nodes.items()
               if str(ref.get("type", "")).endswith((":engine", ":motor"))]
    driven = set()
    occupied = {}
    cross_inputs = set()
    while pending:
        key = pending.pop()
        if key in driven:
            continue
        ref = nodes.get(key)
        if ref is None:
            raise SystemExit(f"无法在 {key[0]} 解析动力输出 {key[1]}，静态标定仅支持部件内接线")
        driven.add(key)
        addresses = list(ref.get("power_outputs") or {})
        if ref.get("power_output"):
            addresses.append(ref["power_output"])
        if ref.get("type") == "machine_max:cross_drive":
            addresses.extend([ref["left_output"], ref["right_output"]])
        for address in addresses:
            name, mark, pin = address.partition("#")
            target = nodes.get((key[0], name), {})
            cross = target.get("type") == "machine_max:cross_drive"
            if mark and (not cross or pin not in ("drive", "steering")):
                raise SystemExit(f"{key[1]} 的动力目标 {address} 引脚无效")
            if cross:
                pin = pin or "drive"
                cross_inputs.add(f"{name}#{pin}")
            slot = (key[0], name, pin)
            prior = occupied.setdefault(slot, key)
            if prior != key and target.get("type") != "machine_max:transmission":
                raise SystemExit(f"{prior[1]} 和 {key[1]} 重复占用 {name}#{pin}，多源请先通过分动箱汇合")
            pending.append((key[0], name))
    straight = None
    if cross_inputs:
        if (sources, boxes, transfers) == (1, 2, 1):
            straight = _straight_cross_drive(vehicle, registry, nodes, occupied)
        if straight is None:
            raise SystemExit(f"双流箱已接入 {sorted(cross_inputs)}。无法确定直行时的两轴状态，无法静态折算极速")
        notes.append("单机双流按转向箱空挡、转向轴保持、两侧等速估算直行，固定减速比含分动和双流箱。"
                     "转向、离合滑摩和保持力矩是否充足需整车实测。")
    elif boxes > 1:
        raise SystemExit("多个变速箱的接合状态和挡位组合无法用单箱标定表表达")
    elif sources == 1 and transfers > 1 and any(vehicle.subsystem_refs(":wheel_driver")):
        straight = _straight_wheel_tree(vehicle, nodes, driven)
    if straight and not cross_inputs:
        notes.append("多级分动按各轮等速、均分驱动力估算直行。差速锁的扭矩转移和打滑需整车实测。")
    elif not straight and (sources > 1 or transfers > 1):
        notes.append(f"检测到 {sources} 个动力源、{boxes} 个变速箱、{transfers} 个传动箱。"
                     "报告只按单源、单变速箱、单传动箱估算，不能据此验收整车性能。")
    if transfers > 1 and not straight:
        terminal = []
        for sp, name, ref in vehicle.subsystem_refs(":transmission"):
            ratios = ref["power_outputs"]
            if len(ratios) == 1 and next(iter(ratios.values())) == 1:
                downstream = nodes.get((sp.part_id, next(iter(ratios))), {}).get("type")
                if downstream in ("machine_max:gearbox", "machine_max:transmission"):
                    continue
            terminal.append(name)
        if len(terminal) > 1:
            raise SystemExit(f"分动支路 {terminal} 需要逐轴求解，无法静态折算极速")

    wheel_refs = list(vehicle.subsystem_refs(":wheel_driver"))
    if wheel_refs:
        ends = []
        for sub_part, name, ref in wheel_refs:
            if (sub_part.part_id, name) not in driven:
                continue
            definition = ref.get("definition")
            if not definition:
                continue
            entry = registry.need("subsystems", definition, sub_part.part_id)
            ends.append(DriveEnd.from_wheel_entry(entry, name))
        if not ends:
            raise SystemExit("找不到接入动力链且带有 definition 的车轮")
        wheel_subs = [sp for sp in vehicle.sub_parts if wheel_radii(sp)]
        if not wheel_subs:
            raise SystemExit("整车没有任何 type=wheel 的碰撞箱，无法取轮半径")
        radii = sorted({round(r, 5) for sp in wheel_subs for r in wheel_radii(sp)})
        if straight and not cross_inputs and (len(radii) != 1 or len(ends) != len(straight[1].ratios)):
            raise SystemExit("多级分动直行估算需要轮端定义齐全且轮径一致")
        return dict(kind="wheel", ends=ends, radius=radii[-1], radii=radii,
                    total=len(wheel_subs), notes=notes, straight=straight)

    track_refs = (list(vehicle.subsystem_refs(":track_driver"))
                  or list(vehicle.subsystem_refs(":track_drive")))
    if not track_refs:
        raise SystemExit("整车没有 machine_max:wheel_driver、machine_max:track_driver 或遗留 machine_max:track_drive 子系统")
    ends, radii = [], []
    for sub_part, name, ref in track_refs:
        if (sub_part.part_id, name) not in driven:
            continue
        definition = ref.get("definition")
        if not definition:
            raise SystemExit(f"履带子系统 {name} 没有 definition")
        ends.append(DriveEnd.from_track_entry(
            registry.need("subsystems", definition, sub_part.part_id), name))
        sprocket = _driven_wheel(vehicle, str(ref.get("connector") or ""), name)
        radii.append(round(max(wheel_radii(sprocket)), 5))
    if not ends:
        raise SystemExit("找不到接入动力链的履带")
    radii = sorted(set(radii))
    if len(radii) > 1:
        notes.append(f"两条履带的主动轮半径不一致 {radii}，按最大者 {radii[-1]:.5f} 计算")
    notes.append(f"履带 {len(ends)} 条、成员轮 {len([sp for sp in vehicle.sub_parts if wheel_radii(sp)])} 个"
                 f"全部走履带材质的滚阻与摩擦，与轮面碰撞箱的材质无关")
    return dict(kind="track", ends=ends, radius=radii[-1], radii=radii,
                total=len(track_refs), notes=notes, straight=straight)


def _straight_wheel_tree(vehicle, nodes, driven):
    """单源直行时逐段乘固定减速比和分支数，仅接受到各车轮等比、等份的树。"""
    source = next(key for key in driven if nodes[key]["type"].endswith((":engine", ":motor")))
    pid = source[0]
    gearbox = next(vehicle.subsystem_refs(":gearbox"), None)
    root = nodes[source].get("power_output")
    if gearbox:
        if (gearbox[0].part_id, gearbox[1]) != (pid, root):
            return None
        root = gearbox[2].get("power_output")
    pending = [(root, 1.0, 1)]
    seen, outputs, models = set(), {}, []
    while pending:
        name, ratio, shares = pending.pop()
        if name in seen:
            raise SystemExit("多级分动存在汇合或回路，无法按独立轮端估算")
        seen.add(name)
        ref = nodes.get((pid, name), {})
        if ref.get("type") == "machine_max:wheel_driver":
            outputs[name] = (ratio, shares)
            continue
        if ref.get("type") != "machine_max:transmission" or not ref.get("power_outputs"):
            return None
        models.append(ref["definition"])
        branches = ref["power_outputs"]
        for target, reduction in branches.items():
            pending.append((target, ratio * reduction, shares * len(branches)))
    if len({round(r, 8) for r, _ in outputs.values()}) != 1 or any(
            r <= 0 or n != len(outputs) for r, n in outputs.values()):
        raise SystemExit("各轮固定减速比或分动份额不同，需逐轴求解")
    return gearbox, Transmission({key: value[0] for key, value in outputs.items()},
                                 " / ".join(dict.fromkeys(models)))


def _straight_cross_drive(vehicle, registry, nodes, occupied):
    """按引脚选择单机刚性分流的直行主箱，转向轴保持时将两段固定速比折算到履带端。"""
    engine = next(vehicle.subsystem_refs(":engine"), None)
    part, split_name, split = next(vehicle.subsystem_refs(":transmission"))
    pid = part.part_id
    if not engine or engine[0].part_id != pid or engine[2].get("power_output") != split_name:
        return None
    branches = split["power_outputs"]
    boxes = {name: (sp, name, ref) for sp, name, ref in vehicle.subsystem_refs(":gearbox")
             if sp.part_id == pid}
    if len(branches) != 2 or branches.keys() != boxes.keys() or min(branches.values()) <= 0:
        return None
    for sp, name, cross in vehicle.subsystem_refs(":cross_drive"):
        main = occupied.get((pid, name, "drive"))
        aux = occupied.get((pid, name, "steering"))
        if sp.part_id != pid or not main or not aux or {main[1], aux[1]} != boxes.keys():
            continue
        tracks = {cross["left_output"], cross["right_output"]}
        if len(tracks) != 2 or any(nodes[pid, end]["type"] not in
                                   ("machine_max:track_driver", "machine_max:track_drive") for end in tracks):
            return None
        controlled = tracks | {engine[1], main[1]}
        controllers = (ref.get("control_outputs", {}) for owner, _, ref in vehicle.subsystem_refs(":track_controller")
                       if owner.part_id == pid)
        if not any(name in out.get("cross_control", ()) and controlled.issubset(out.get("car_control", ()))
                   for out in controllers):
            return None
        splitter = registry.need("subsystems", split["definition"], pid).data
        mixer = registry.need("subsystems", cross["definition"], pid).data
        ratio = branches[main[1]] * mixer.get("drive_ratio", 1)
        if splitter.get("mode") != "rigid" or mixer.get("steering_hold_torque", 0) <= 0 or ratio <= 0:
            return None
        return boxes[main[1]], Transmission(dict.fromkeys(sorted(tracks), ratio),
                                            f"{split['definition']} × {cross['definition']}#drive")
    return None


def longitudinal_gearing(vehicle, registry, drive):
    """根据驱动端解析直行变速箱与固定传动比，直驱时按单速计算。"""
    if drive.get("straight"):
        gearbox_ref, transmission = drive["straight"]
    else:
        gearbox_ref = next(vehicle.subsystem_refs(":gearbox"), None)
        ends = {end.name for end in drive["ends"]}
        transmission = next((Transmission.from_ref(ref) for _, _, ref in vehicle.subsystem_refs(":transmission")
                             if ends.intersection(ref["power_outputs"])), None)
    if not gearbox_ref:
        registry.warnings.append("整车没有 gearbox，挡位固定为 1.00")
        return Gearbox(1.0, [1.0], 0.0, ""), transmission
    part, _, ref = gearbox_ref
    entry = registry.need("subsystems", ref["definition"], part.part_id)
    return Gearbox.from_entry(entry, name=ref["definition"]), transmission


def contact_material(vehicle: Vehicle, registry: Registry, drive: dict):
    """接地材质：轮式取轮面碰撞箱，履带取履带配件的材质。

    对履带成员按 `track_type` → 配件 `material` 取滚阻和附着系数。
    """
    if drive["kind"] == "track":
        ids = {mat for mat in (registry.need("fittings", fitting, "履带配件").data.get("material")
                               for fitting in vehicle.track_types) if mat}
        where = "履带配件"
    else:
        ids = {wheel_material(sp) for sp in vehicle.sub_parts if wheel_material(sp)}
        where = "轮面碰撞箱"
    if not ids:
        raise SystemExit(f"找不到{where}的接地材质")
    if len(ids) > 1:
        registry.warnings.append(
            f"接地材质不唯一 {sorted(ids)}，按 {sorted(ids)[0]} 计算滚阻与附着")
    return Material.from_entry(registry.need("materials", sorted(ids)[0], where))



def _driven_wheel(vehicle: Vehicle, connector_name: str, where: str):
    """履带 drive 连接点对应的被驱动子零件。

    `connector.machine_max.hull_left_sprocket_wheel` → 子零件 `left_sprocket`：从连接点名
    逐段去掉前缀，取第一个能唯一定位到某个轮类子零件的后缀；连接点末尾多写的
    `_wheel` 可以省去。
    """
    tokens = connector_name.split(".")[-1].split("_")
    wheels = [sp for sp in vehicle.sub_parts if wheel_radii(sp)]
    for start in range(1, len(tokens)):
        suffix = "_".join(tokens[start:])
        candidates = [suffix]
        if suffix.endswith("_wheel"):
            candidates.append(suffix[:-len("_wheel")])
        for candidate in candidates:
            hits = [sp for sp in wheels if sp.name.split(".")[-1] == candidate]
            if len(hits) == 1:
                return hits[0]
    raise SystemExit(f"履带子系统 {where} 的连接点 {connector_name} 找不到同名主动轮子零件；"
                     f"主动轮子零件需以连接点名去掉 hull_ 之类前缀后的名字命名")

