"""汇总 MM_REV_SWEEP=1 的红线外燃烧矩衰减试验。所有百分数以各发动机的标定红线或红线净矩为基准。"""
import argparse
import json
from pathlib import Path

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
MODES = ["HARD", "K5", "K10", "K20", "K25", "K30", "K40", "K60", "K100", "RPM100", "TARGET5"]


def read_table(path):
    data = pd.read_csv(path)
    if data.empty or not np.isfinite(data.select_dtypes("number").to_numpy()).all():
        raise ValueError(f"空表或非有限读数 {path}")
    return data


def analyze(source, out):
    """按型号和步长核对台架覆盖范围。整车仅在相同路面与驾驶阶段内比较。"""
    bench = read_table(source / "bench.csv")
    if bench.duplicated(["engine", "mode", "dt", "load"]).any():
        raise ValueError("同一试验条件出现重复记录")
    expected = pd.MultiIndex.from_product([bench.engine.unique(), MODES, [.005, .010, .020], [0., .5, .8, .9, .95]])
    if not expected.sort_values().equals(bench.set_index(["engine", "mode", "dt", "load"]).index.sort_values()):
        raise ValueError("型号、步长或载荷组合不完整")
    g = bench.groupby(["dt", "load", "mode"])
    summary = g.agg(minMean=("meanPct", "min"), maxMean=("meanPct", "max"),
                    medianMean=("meanPct", "median"), peak=("peakPct", "max"),
                    maxRipple=("spanPct", "max"), torqueSwing=("torqueSpanPct", "max"),
                    over1=("spanPct", lambda x: (x > 1).sum()))
    summary.to_csv(out / "bench_summary.csv")
    vehicles = {}
    rows = []
    red = bench[bench.engine.str.endswith(":m1a2_engine")].rpm.unique().item()
    for lane in ("REFERENCE", "STEP", "DROP"):
        for mode in MODES:
            a = read_table(source / f"{lane}_{mode}.csv")
            if not (a.step.diff().iloc[1:] == 1).all() or not np.allclose(a.dt, .01):
                raise ValueError(f"步号或步长异常 {lane} {mode}")
            if not np.allclose(a.throttle, 1) or a.t.iat[-1] < 8.98:
                raise ValueError(f"油门或时长异常 {lane} {mode}")
            a["rpm0"] = a.omega0 * 30 / np.pi
            a["rpm"] = a.omega * 30 / np.pi
            vehicles[lane, mode] = a
            b = a.iloc[-300:]
            c = a[a.t < 6 - 1e-6]
            if lane == "REFERENCE" and not (b.steering == 1).all():
                raise ValueError(f"未接合转向 {mode}")
            i = a.index[(a.NL >= 1) | (a.NR >= 1)][0]
            rows.append(dict(lane=lane, mode=mode, rpm=b.rpm.mean(),
                             meanPct=(b.rpm.mean()/red-1)*100, spanPct=np.ptp(b.rpm.to_numpy())*100/red,
                             peakPct=(a.rpm.max()/red-1)*100, torqueStd=b.netNm.std(ddof=0),
                             torqueJump=b.netNm.diff().abs().max(), mainStd=b.Jmain.std(ddof=0),
                             mainJump=b.Jmain.diff().abs().max(), steerStd=b.Jsteer.std(ddof=0),
                             switchCount=((b.netNm < 0) & (b.netNm.shift(1) > 0)).sum(),
                             touchStep=i, preTouchRPM=a.rpm0[i], touchMain=a.Jmain[i],
                             minMain=c.Jmain.min(), maxMain=c.Jmain.max(),
                             maxMomentum=a.rotErr.abs().max(), maxPort=a.portErr.abs().max()))
    road = pd.DataFrame(rows).set_index(["lane", "mode"])
    road.to_csv(out / "road_summary.csv")
    return bench, summary, vehicles, road



def plot(bench, summary, vehicles, road, out):
    """比较相同参数的跨型号分布与实车时序。"""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib import font_manager
    available = {f.name for f in font_manager.fontManager.ttflist}
    font = next((n for n in ("Microsoft YaHei", "Noto Sans CJK SC", "PingFang SC", "Source Han Sans SC")
                 if n in available), None)
    if not font:
        raise RuntimeError("请安装中文字体或使用 --no-plot")
    ink = "#192f44"
    plt.rcParams.update({"font.sans-serif": [font], "axes.unicode_minus": False,
                         "font.size": 10, "text.color": ink, "axes.labelcolor": ink,
                         "ytick.color": ink, "xtick.color": ink, "axes.edgecolor": "#b6c5d2"})
    fig, ((ax, bx), (cx, dx)) = plt.subplots(2, 2, figsize=(13, 8.1))
    fig.subplots_adjust(top=.835, bottom=.13, left=.075, right=.966, wspace=.21, hspace=.52)
    fig.text(.075, .94, "发动机红线   /   衰减系数怎样影响超转和振荡", weight="bold", fontsize=19)
    fig.text(.075, .885, f"{bench.engine.nunique()} 款发动机    ·    图 2、图 4 步长 10 ms    ·    满油门    ·    k 越大，超线后燃烧矩降得越快", fontsize=12)
    for a in (ax, bx, cx, dx):
        a.set_axisbelow(True)
        a.grid(axis="y", color="#e4ebf1")
        a.spines[["right", "top"]].set_visible(False)
        a.margins(x=.02, y=.1)

    blue, rust, green, violet, slate = "#2469b1", "#bd5328", "#007462", "#8460b2", "#596b7f"
    for k, color in [(10, blue), (25, green), (40, violet), (100, rust)]:
        over = np.linspace(0, 15, 301)
        ax.plot(over, 100 * 5 ** (-k * over / 100), lw=2, label=f"k = {k}", color=color)
    ax.set(xlabel="超出红线的比例 / %", ylabel="红线燃烧矩保留量 / %", ylim=(-1, 104))
    ax.set_title("01    同样超过红线 5%，燃烧矩还能保留多少？", loc="left", fontsize=12, pad=10)
    ax.axvline(5, color=slate, ls=":", lw=1)
    ax.legend(frameon=False)
    for name, color, label in [("RPM100", rust, "固定 100 rpm 衰减尺度"), ("K25", green, "按比例 k = 25")]:
        a = bench[(bench["mode"] == name) & (bench.dt == .01) & (bench.load == 0)]
        bx.scatter(a.rpm, a.meanPct, color=color, label=label, s=28, alpha=.8)
    bx.set(xlabel="各型号红线 / rpm", ylabel="空载末秒平均超转 / %", ylim=(0, 16))
    bx.set_title("02    不同红线下的空载结果", loc="left", fontsize=12, pad=10)
    bx.legend(frameon=False, loc="upper right")
    ks = ["K5", "K10", "K20", "K25", "K30", "K40", "K60", "K100"]
    for dt, color in [(.005, blue), (.01, green), (.02, rust)]:
        worst = summary.loc[dt].groupby("mode").torqueSwing.max().loc[ks]
        cx.plot(np.arange(len(ks)), worst, marker="o", label=f"{dt*1000:.0f} ms", lw=1.8, color=color)
    cx.set_xticks(np.arange(len(ks)), [k[1:] for k in ks])
    cx.set(xlabel="指数系数 k", ylabel="末秒净矩峰峰值 / 红线净矩 (%)", ylim=(-5, 130))
    cx.set_title("03    五档负载中波动最大的样本", loc="left", fontsize=12, pad=10)
    cx.legend(frameon=False, loc="upper left")
    for mode, color, label in [("HARD", slate, "硬断油"), ("K25", green, "k = 25"), ("K100", rust, "k = 100")]:
        a = vehicles["REFERENCE", mode].iloc[604:654]
        dx.plot(a.t, a.netNm, lw=1.75 if mode == "K25" else 1.15,
                label=label, color=color, zorder=4 if mode == "K25" else 2)
    dx.set(xlabel="试验时间 / s", ylabel="发动机净矩 / N·m", ylim=(-260, 2200))
    dx.set_title("04    M1A2 平路转向时的逐步扭矩", loc="left", fontsize=12, pad=10)
    dx.legend(frameon=False, loc="upper center", ncol=3)
    fig.text(.075, .033, "燃烧矩保留比例 = 5^(−k × 超转比例)。固定尺度每超 100 rpm 乘以 1/e。台架从红线起步，外载为红线净矩的 0%、50%、80%、90%、95%。", fontsize=9)
    fig.savefig(out / "rev-limit.png", dpi=145)
    plt.close(fig)


def interactive(bench, vehicles, road, out):
    """写出自包含的型号、载荷和采样步长对照页，读数均取实测 CSV。"""
    names = sorted(bench.engine.unique())
    groups = {}
    for (engine, dt, load), sample in bench.groupby(["engine", "dt", "load"]):
        key = f"{names.index(engine)}:{round(dt * 1000)}:{round(load * 100)}"
        columns = ["rpm", "inertia", "netRed", "dragRed", "rate", "meanPct", "peakPct", "spanPct", "torqueSpanPct"]
        groups[key] = sample.set_index("mode").loc[MODES, columns].round(8).values.tolist()
    curves = []
    for mode in MODES:
        p = road.loc[("REFERENCE", mode)]
        curves.append([float(p.rpm), float(p.torqueStd), float(road.loc[("STEP", mode), "peakPct"]),
                       float(road.loc[("DROP", mode), "preTouchRPM"]),
                       vehicles["REFERENCE", mode].netNm.iloc[604:655].round(5).tolist()])
    data = json.dumps([names, MODES, groups, curves], allow_nan=False, separators=(",", ":"))
    template = Path(__file__).with_suffix(".html.in").read_text(encoding="utf-8")
    (out / "index.html").write_text(template.replace("DATA_PAYLOAD", data.replace("<", "\\u003c")), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, nargs="?", default=ROOT / "run/logs/rev-limit")
    parser.add_argument("--out", type=Path, default=ROOT / "build/reports/rev-limit")
    parser.add_argument("--no-plot", action="store_true")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    bench, summary, vehicles, road = analyze(args.source, args.out)
    print(f"Models: {bench.engine.nunique()}  Bench runs: {len(bench)}  M1A2 runs: {len(road)}")
    for load in [0., .5, .8, .9, .95]:
        print(f"dt=10ms load={load}")
        print(summary.loc[(.01, load)].reindex(MODES).round(3))
    print(road.loc["REFERENCE"].round(3).to_string())
    interactive(bench, vehicles, road, args.out)
    if not args.no_plot:
        plot(bench, summary, vehicles, road, args.out)


if __name__ == "__main__":
    main()
