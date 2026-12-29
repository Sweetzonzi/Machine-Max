"""核验 axleImpulseProbe 的 CSV，输出按试验组聚合的数据和时序图。"""
from pathlib import Path

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2] / "build/reports/powertrain-review"
NATIVE = ROOT / "impulse-native"
STOCK = ROOT / "impulse"
KEY = ["event", "start", "iters", "k"]


def read(folder, name):
    d = pd.read_csv(folder / f"{name}.csv")
    if d.isnull().any().any() or not np.isfinite(d.select_dtypes("number")).all().all():
        raise ValueError(f"Invalid numbers in {name}")
    return d


def summarize():
    s = read(NATIVE, "sensor")
    outputs = []
    for (split, tagged), g in s.groupby(["split", "tagged"]):
        error = (g.direct - g.raw - g.reference).abs()
        hidden = g[g.hidden != 0]
        assert len(g) == 960
        outputs.append(dict(split=split, tagged=tagged, samples=len(g),
                            max_error=error.max(), mean_error=error.mean(), failures=(error > .001).sum(),
                            hidden_bias=(hidden.direct - hidden.raw - hidden.reference - hidden.hidden).abs().mean()))
    pd.DataFrame(outputs).to_csv(NATIVE / "sensor-summary.csv", index=False)

    full = read(NATIVE, "open")
    stock = read(STOCK, "open")
    baseline = stock[stock["mode"] == "ORIGINAL"].set_index(KEY)
    replay = full[full["mode"] == "TAG_CLAMP"].set_index(KEY)
    assert baseline.index.equals(replay.index)
    check = ["omegaL", "omegaR", "source_rpm", "yL", "yR"]
    difference = (baseline[check] - replay[check]).abs()
    difference.max().rename("max_difference").to_csv(NATIVE / "replay.csv")
    if difference[["omegaL", "omegaR", "source_rpm"]].to_numpy().max() > 1e-3:
        raise ValueError("Stock vs instrumented native dynamics diverged")
    tow = full[(full.start == 10) & (full.k == 30)].set_index("mode")
    paired = ["yL", "yR", "source_rpm"]
    delta = tow[tow.event == "TOW"][paired] - tow[tow.event == "TOW_BASE"][paired]
    delta["by_impulse_rpm"] = -(delta.yL + delta.yR) / (12.95 * .30) * 30 / np.pi
    delta.to_csv(NATIVE / "pulse.csv")
    opened = full[(full.iters == 50) & (full.event != "TOW_BASE")].copy()
    opened["delta"] = (opened.yL - opened.yR).abs()
    outputs = []
    for mode, data in opened.groupby("mode", sort=False):
        assert len(data) == 3000 and (data.groupby(["event", "start"]).size() == 200).all()
        for event, g in [("ALL", data), *data.groupby("event")]:
            air = g.airL & (g.event == "LIFT")
            outputs.append(dict(mode=mode, event=event, steps=len(g), infeasible=(~g.feasible).sum(),
                                airborne=air.sum(), air_infeasible=(air & ~g.feasible).sum(),
                                max_delta=g.delta.max(), max_sensor_error=g.err.max() if mode != "ORIGINAL" else None,
                                source_mae_Nm=g.defect_Nm.abs().mean(), gap_p95_rpm=g.gap_rpm.abs().quantile(.95),
                                abs_work_J=g.work_J.abs().sum() * 200 / len(g), work_J=g.work_J.sum() * 200 / len(g),
                                limited=g.limited.sum(), abs_diff_J=g.diff_J.abs().sum()))
    pd.DataFrame(outputs).to_csv(NATIVE / "open-summary.csv", index=False)

    raw = read(NATIVE, "merge")
    raw["link_J"] = raw.work_J + raw.clutch_J
    merge = raw[raw.iters == 50]
    outputs = []
    for mode, g in merge.groupby("mode", sort=False):
        assert len(g) == 1000 and (g.groupby("event").size() == 200).all()
        assert (g[g.limitB == 0].pB == 0).all()
        straight = g[(g.event == "FLAT") & (g.k < 25)]
        outputs.append(dict(mode=mode, steps=len(g), max_sensor_error=g.err.max(),
                            max_momentum_defect=g.momentum_defect.max(), limited=((g.limitB == 15)
                            & (g.pB.abs() > .14999)).sum(), open=(g.limitB == 0).sum(),
                            straight_rms_Nm=np.sqrt(np.mean((straight.turn * 100)**2)),
                            law_p95=g.law_defect.quantile(.95), abs_link_J=g.link_J.abs().sum() / 5,
                            link_J=g.link_J.sum() / 5))
    pd.DataFrame(outputs).to_csv(NATIVE / "merge-summary.csv", index=False)
    outputs = []
    for n, g in full[(full["mode"] == "GROUP_FULL") & (full.event == "STEP_ONE")
                     & (full.start == 10)].groupby("iters"):
        j = raw[(raw["mode"] == "JOINT") & (raw.iters == n) & (raw.event == "STEP_ONE")]
        assert len(g) == len(j) == 200
        locking = ~g.limited & ~g.limited.shift(fill_value=False)
        outputs.append(dict(iterations=n, saturated=g.limited.sum(),
                            free_gap_p95=g[~g.limited].gap_rpm.abs().quantile(.95),
                            locked_abs_work_J=g[locking].work_J.abs().sum(),
                            transition_work_J=g[~locking].work_J.sum(), dual_p95=j.law_defect.quantile(.95),
                            dual_abs_link_J=j.link_J.abs().sum()))
    pd.DataFrame(outputs).to_csv(NATIVE / "convergence.csv", index=False)
    return opened, merge


def plot(opened, merge):
    import matplotlib.pyplot as plt
    from matplotlib import font_manager

    for family in ("Microsoft YaHei", "Noto Sans CJK SC", "Source Han Sans SC", "SimHei"):
        if family in font_manager.get_font_names():
            plt.rcParams["font.family"] = family
            break
    plt.rcParams.update({"axes.unicode_minus": False, "font.size": 10, "axes.spines.right": False,
                         "axes.spines.top": False, "axes.edgecolor": "#acb6c3", "axes.labelcolor": "#34475a",
                         "xtick.color": "#415569", "ytick.color": "#415569", "text.color": "#102a42"})
    blue, orange, green = "#265cad", "#c34c24", "#007e70"
    fig, axs = plt.subplots(2, 2, figsize=(13, 8))
    fig.subplots_adjust(left=.075, right=.97, top=.83, bottom=.095, wspace=.23, hspace=.53)
    fig.text(.06, .935, "轮端交付与动力图响应", fontsize=20, weight="bold")
    fig.text(.06, .888, "100 Hz  /  50 次迭代  /  预载前 10 m/s     ·     每条曲线使用同一工况下独立闭环运行的数据", color="#42596d")
    for ax in axs.flat:
        ax.grid(axis="y", color="#dce5ea", lw=.7)
        ax.set_axisbelow(True)
        ax.margins(x=.015)

    ax = axs[0, 0]
    ax.set_title("A   单侧离地时，独立限速使两轮交付分离", loc="left", weight="bold", pad=10)
    cut = opened[(opened.event == "LIFT") & (opened.start == 10) & opened.k.between(13, 31)]
    for mode, col, color, label in [("TAG_POST", "yR", blue, "独立限速 · 右轮"),
                                     ("TAG_POST", "yL", orange, "独立限速 · 左轮"),
                                     ("GROUP_FULL", "yL", green, "联合求解 · 两轮相等")]:
        g = cut[cut["mode"] == mode]
        ax.plot((g.k - 15) * 10, g[col], ".-", color=color, lw=1.7, label=label)
    ax.set(xlabel="相对抬升冲击时间 (ms)", ylabel="每轮角冲量 (N·m·s)")
    ax.legend(frameon=False, loc="upper right", fontsize=9)

    ax = axs[0, 1]
    ax.set_title("B   未知轮端脉冲如何传回飞轮", loc="left", weight="bold", pad=10)
    traces = read(NATIVE, "open")
    for mode, color, label in [("TAG_POST", orange, "独立限速并回算"), ("GROUP_CAP", blue, "共用预测上限 (与橙线重合)"),
                               ("GROUP_FULL", green, "联合求解 · 离合双向传力")]:
        g = traces[(traces.start == 10) & (traces["mode"] == mode) & traces.k.between(28, 43)]
        a, b = (g[g.event == e].set_index("k") for e in ("TOW", "TOW_BASE"))
        style = "--" if mode == "GROUP_CAP" else ".-"
        ax.plot((a.index - 30) * 10, a.source_rpm - b.source_rpm, style, lw=1.7, color=color, label=label)
    ax.set(xlabel="相对左后轮脉冲时间 (ms)", ylabel="相对无脉冲对照的飞轮转速差 (rpm)")
    ax.legend(frameon=False, loc="best", fontsize=9)

    ax = axs[1, 0]
    ax.set_title("C   双流直行的转向轴反力", loc="left", weight="bold", pad=10)
    for mode, color, label in [("LOCAL_CAP", orange, "仅按汇合轴限速"), ("CAP", green, "按全图无载解限速")]:
        g = merge[(merge.event == "FLAT") & (merge["mode"] == mode) & (merge.k < 25)]
        ax.plot(g.k * 10, g.turn * 100, ".-", color=color, lw=1.5, label=label)
    ax.set(xlabel="时间 (ms)", ylabel="转向轴折算扭矩 (N·m)")
    ax.legend(frameon=False, loc="upper center", ncol=2, fontsize=9, bbox_to_anchor=(.5, 1.03))
    ax.set_ylim(-290, 355)

    ax = axs[1, 1]
    ax.set_title("D   双源汇合与双流传动越过 1 m 台阶", loc="left", weight="bold", pad=10)
    for mode, color, label in [("CAP", orange, "全图限速"), ("DIRECT", blue, "直接执行"),
                               ("JOINT", green, "联合求解")]:
        g = merge[(merge.event == "STEP_ONE") & (merge["mode"] == mode)]
        ax.semilogy(g.k * 10, g.law_defect, color=color, lw=1.15, label=label)
    ax.set(xlabel="时间 (ms)", ylabel="最大约束速度残差 (rad/s)")
    ax.legend(frameon=False, loc="upper left", ncol=3, fontsize=9)
    fig.savefig(NATIVE / "axle-impulse.png", dpi=160, facecolor="white")
    plt.close(fig)


if __name__ == "__main__":
    plot(*summarize())
