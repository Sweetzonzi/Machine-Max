"""读取 CrossDriveTerrainGameTest 的逐步 CSV，核对双流传动和整车机械能，输出各车数据与时序图。"""
from pathlib import Path
import argparse

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
LANES = ("FLAT", "STEP", "LEDGE", "FREE", "DROP", "CLEAR", "TURN", "REFERENCE", "PARTIAL", "CONTROL")


def series(path):
    """以相邻两次 POST 为整车能量观测区间，时间和方向取自 GameTest。"""
    a = pd.read_csv(path)
    if a.empty or not np.isfinite(a.to_numpy()).all() or not (a.step.diff().iloc[1:] == 1).all():
        raise ValueError(f"空表、非有限数或解步缺口 {path}")
    if not np.allclose(a.t.diff().iloc[1:], a.dt.iloc[:-1]):
        raise ValueError(f"子步时钟不连续 {path}")
    a["delta"] = a.R - a.L
    a["wheel"] = a.L * a.JL + a.R * a.JR
    a["hold"] = -a.S * a.Jhold
    a["net"] = (a.omega0 + a.omega) * .5 * a.netNm * a.dt
    a["slip"] = a.omega * a.Jclutch - a.D * a.JD - a.S * (a.JS - a.Jhold)
    a["implicit"] = .5 * (a.netNm * a.dt - a.Jclutch) * (a.omega - a.omega0)
    a["change"] = a.energy.diff()
    a["other"] = a.net + a.extWork - a.change - a.slip - a.hold - a.implicit
    return a


def summarize(name, a):
    """曲轴与双流箱的逐步残差，整车的能量差额及左右轮系接触窗口。"""
    roll = a.iloc[1:]
    left_free = (a.NL < 1) & (a.NR >= 1) & (a.travel > 4)
    hit = a[(a.NL >= 1) | (a.NR >= 1)]
    if hit.empty:
        raise ValueError(f"未测到轮系支撑 {name}")
    sums = {f"{key}_kJ": roll[key].sum() / 1000
            for key in ("net", "extWork", "slip", "hold", "implicit", "wheel", "change", "other")}
    steering = a[a.steering > 0]
    reverse = (steering.Jmain * steering.Jsteer < 0)
    cut = (steering.netNm < 0) & (steering.netNm.shift() > 0)
    return dict(lane=name, samples=len(a), first_touch=hit.index[0],
                steering_steps=len(steering), opposite_steps=reverse.sum(),
                positive_to_negative_net_steering=cut.sum(),
                main_std_steering_Nms=steering.Jmain.std() if len(steering) else None,
                steering_return_kJ=(a.S * a.JS).clip(upper=0).sum() / 1000,
                unsupported_ms=a.dt[left_free].sum()*1000,
                left_free_diff_rad_s=a.delta[left_free].abs().max() if left_free.any() else 0,
                peak_diff_rad_s=a.delta.abs().max(), peak_body_Ns=a.Nbody.max(),
                peak_steering_Nms=a.JS.abs().max(), peak_hold_Nms=a.Jhold.abs().max(),
                peak_rpm=a.omega.max()*30/np.pi, peak_backdrive_Nms=a.Jmain.min(),
                max_rotor_error_Nms=a.rotErr.abs().max(),
                max_split_error_Nms=(a.Jclutch - a.Jmain - a.Jsteer).abs().max(),
                max_port_error_J=a.portErr.abs().max(), **sums)


def event_rows(data):
    """保留接触与外力发生前后各两步，便于直接核对物理步号。"""
    frames = []
    for name, a in data.items():
        events = {}
        if name == "DROP":
            events["touch"] = a.index[(a.NL >= 1) | (a.NR >= 1)][0]
        if name in ("LEDGE", "FREE"):
            ids = a.index[(a.NL < 1) & (a.NR >= 1) & (a.travel > 4)]
            events["unload"] = ids[0]
            events["reload"] = ids[-1] + 1
        if name in ("STEP", "TURN"):
            events["body_peak"] = a.Nbody.idxmax()
        if name in ("FLAT", "PARTIAL"):
            for j, i in enumerate(a.index[a.extJ != 0]):
                events[f"kick{j + 1}"] = i
            events["steer_on"] = a.index[a.steering > 0][0]
        for event, i in events.items():
            b = a.loc[i-2:i+2].copy()
            if event.startswith("kick"):
                ref = data["CONTROL" if name == "PARTIAL" else "REFERENCE"]
                for key in ("Jmain", "Jsteer", "Jclutch", "Jhold", "JS", "JD", "omega"):
                    b["delta_" + key] = b[key] - ref.loc[b.index, key]
            b.insert(0, "offset", b.index - i)
            b.insert(0, "event", event)
            b.insert(0, "lane", name)
            frames.append(b)
    return pd.concat(frames, ignore_index=True)


def plot(data, folder):
    """各图采用同列量纲，参考车和脉冲车按相同的相对步号对齐。"""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib import font_manager
    names = ["Microsoft YaHei", "Noto Sans CJK SC", "Source Han Sans SC", "PingFang SC"]
    installed = {f.name for f in font_manager.fontManager.ttflist}
    font = next((f for f in names if f in installed), None)
    if not font:
        raise RuntimeError("请安装中文绘图字体或使用 --no-plot")
    ink, blue, red, teal = "#183246", "#2964ac", "#bc4b29", "#08796b"
    plt.rcParams.update({"font.sans-serif": [font], "axes.unicode_minus": False,
                         "font.size": 10, "text.color": ink, "axes.labelcolor": ink,
                         "ytick.color": ink, "xtick.color": ink, "axes.edgecolor": "#bbcbd3"})
    fig, axes = plt.subplots(3, 2, figsize=(13, 10))
    fig.subplots_adjust(top=.87, bottom=.1, hspace=.62, wspace=.18, left=.073, right=.965)
    fig.text(.073, .951, "M1A2 SEP   /   双流传动整车地形试验", fontsize=20, weight="bold")
    fig.text(.073, .912, "单机分流   ·   主箱 6 挡   ·   转向箱 1 挡   ·   除脉冲对照图外均为全油门   ·   每点为一个物理子步", fontsize=11)
    for ax in axes.flat:
        ax.spines[["right", "top"]].set_visible(False)
        ax.grid(axis="y", color="#e2eaee")
        ax.set_axisbelow(True)
        ax.margins(x=.02, y=.16)
    def line(ax, a, y, label, color, x="t"):
        ax.plot(a[x], a[y], lw=1.35, color=color, label=label)
    def title(ax, text, unit, x="时间 / s"):
        ax.set_title(text, loc="left", fontsize=12, pad=9, weight="bold")
        ax.set_ylabel(unit)
        ax.set_xlabel(x)
        ax.legend(frameon=False, fontsize=9, loc="best", ncol=2, handlelength=1.5)
    drop, flat, ref = data["DROP"], data["PARTIAL"], data["CONTROL"]
    ax, bx, cx, dx, ex, fx = axes.flat
    touch = drop.index[(drop.NL >= 1) | (drop.NR >= 1)][0]
    a = drop.loc[touch-8:touch+16]
    ax.axvline(drop.t[touch], ls="--", color=ink, lw=1)
    ax.scatter([drop.t[touch]], [drop.Jmain[touch]], color=blue, s=26, zorder=4)
    line(ax, a, "Jmain", "主箱输入", blue)
    title(ax, "落地  /  虚线为轮系首次受力", "角冲量 / N·m·s")
    i = flat.index[flat.extJ != 0][-1]
    a = flat.loc[i-5:i+7]
    for key, label, color in (("Jmain", "行驶", blue), ("Jsteer", "转向", red)):
        bx.plot(a.index-i, a[key]-ref.loc[a.index, key], marker=".", color=color, label=label)
    title(bx, "10% 油门下左轮受力  /  相对无脉冲车", "输入角冲量差 / N·m·s", "相对施力步")
    for name, label, color in (("STEP", "车体接触", red), ("CLEAR", "仅轮系接触", blue)):
        a = data[name]
        line(cx, a[a.t.between(1.15, 3.6)], "Jmain", label, color)
    title(cx, "1 格台阶  /  主箱负荷", "输入角冲量 / N·m·s")
    a = data["TURN"]
    for key, label, color in (("Jmain", "行驶", blue), ("Jsteer", "转向", red)):
        line(dx, a[a.t.between(.9, 3.6)], key, label, color)
    title(dx, "带转向上台阶  /  两支路独立读回", "输入角冲量 / N·m·s")
    free = data["FREE"]
    unload = (free.NL < 1) & (free.NR >= 1) & (free.travel > 4)
    for i in free.index[unload]:
        ex.axvspan(free.t[i], free.t[i] + free.dt[i], color="#e3ebf2", lw=0, zorder=0)
    for name, label, color in (("FREE", "自由", red), ("LEDGE", "保持", teal)):
        a = data[name]
        line(ex, a[a.t.between(2.8, 3.2)], "delta", label, color)
        line(fx, a[a.t.between(2.6, 6)], "delta", label, color)
    title(ex, "单侧落差入口  /  阴影为自由车左侧卸载", "右减左 / rad/s")
    title(fx, "单侧落差全段  /  包含出口爬升", "右减左 / rad/s")
    fig.text(.073, .025, "输入角冲量负值表示正转时被反拖，右上图为两车差值。单侧卸载以左侧轮系法向冲量不足 1 N·s、右侧达到 1 N·s 判定。", fontsize=9)
    fig.savefig(folder / "m1-cross.png", dpi=150)
    plt.close(fig)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, nargs="?")
    parser.add_argument("--sweep", action="store_true", help="读取红线扫描中正式发动机的十组地形样本")
    parser.add_argument("--out", type=Path, default=ROOT / "build/reports/m1-cross")
    parser.add_argument("--no-plot", action="store_true")
    args = parser.parse_args()
    source = args.source or ROOT / "run/logs" / ("rev-limit" if args.sweep else "m1-cross")
    suffix = "_K25" if args.sweep else ""
    data = {name: series(source / f"{name}{suffix}.csv") for name in LANES}
    args.out.mkdir(parents=True, exist_ok=True)
    stats = pd.DataFrame(summarize(n, a) for n, a in data.items())
    stats.to_csv(args.out / "summary.csv", index=False)
    event_rows(data).to_csv(args.out / "events.csv", index=False)
    print(stats.to_string(index=False, float_format=lambda x: f"{x:.5g}"))
    if not args.no_plot:
        plot(data, args.out)


if __name__ == "__main__":
    main()
