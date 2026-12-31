"""汇总单发动机双流履带车的正式车控试验。圆拟合取末 2.5 s 的世界坐标，速度和角速度另行测量。"""
from pathlib import Path
import argparse
import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
VEHICLES = {"m1": "M1A2 SEP", "2s38": "2S38", "mtlb": "MT-LB", "t90a": "T-90A"}
RUNS = ("SLOW", "MEDIUM", "FAST", "SPRINT", "ACCEL", "REVERSE", "LEFT", "RIGHT")
NAMES = ("低速", "中速", "高速", "冲刺", "弯中加速", "倒车", "原地左转", "原地右转")


def circle(a):
    """以车体水平方向轨迹拟合圆。返回半径和径向均方根误差，单位 m。"""
    x, z = a.x - a.x.mean(), a.z - a.z.mean()
    mat = np.column_stack((2*x, 2*z, np.ones(len(x))))
    p, _, rank, _ = np.linalg.lstsq(mat, x*x + z*z, rcond=None)
    if rank != 3:
        raise ValueError("轨迹不足以确定转弯半径")
    distances = np.hypot(x - p[0], z - p[1])
    return distances.mean(), distances.std(ddof=0)


def observe(folder, report):
    """区分稳定行进、加速换挡和原地转向，按实测子步统计。"""
    readings, rows, events = {}, [], []
    coast = []
    for name in RUNS + tuple("COAST_" + k for k in (*RUNS[:4], "REVERSE")):
        a = pd.read_csv(folder / (name + ".csv"), dtype={"main": str, "aux": str})
        if a.empty or not (a.step.diff().iloc[1:] == 1).all() or not (a.t.diff().iloc[1:] > 0).all():
            raise ValueError(name + " 缺少连续子步")
        if not np.isfinite(a[["x","z","v","yaw","rpm"]].to_numpy()).all():
            raise ValueError(name + " 位姿或转速无效")
        a["rate"] = np.degrees(a.yaw)
        a["ground"] = np.hypot(a.x.diff(), a.z.diff()) / a.t.diff()
        t0 = a.loc[a.steer.abs() > .05, "t"].iloc[0]
        a["time"] = a.t - t0
        readings[name] = a
        if name.startswith("COAST_"):
            p = a[a.steer.abs() > .05]
            first = p[p.time < 1 - 1e-6]
            three = p[p.time < 3 - 1e-6]
            released = a[a.index > p.index[-1]]
            if released.empty or p.gas.abs().max() > .01 or p.time.iloc[-1] < 2.95:
                raise ValueError(name + " 缺少完整的松油、转向与释放过程")
            # 保留横摆符号，以便核对倒车拉杆方向和近停模式切换。
            angle = a.rate * a.t.diff()
            coast.append(dict(run=name, entry_kmh=p.v.iloc[0]*3.6, speed_3s=three.v.iloc[-1]*3.6,
                yaw_1s=angle.loc[first.index].sum(), yaw_3s=angle.loc[three.index].sum(),
                opening_1s=first.opening.mean(), steer_Nms_1s=first.Jsteer.sum(),
                drive_Nms_1s=first.Jmain.sum(), held_s=a.t.diff().loc[p.index].sum(),
                pivot_s=a.t.diff().loc[p.index][p.HD > 0].sum(), parking_s=a.t.diff().loc[p.index][p.parking > 0].sum(),
                speed_rise_kmh=3.6*(p.ground.max() - p.ground.iloc[0]), released_opening=released.opening.max()))
            continue
        pivot = name in ("LEFT", "RIGHT")
        b = a[a.time >= 0]
        released = b[b.steer.abs() <= .05] if pivot else b.iloc[:0]
        if pivot:
            b = b[b.steer.abs() > .05]
        tail = b[b.t > b.t.iloc[-1] - 2.5 + 1e-6]
        stable = not pivot and name != "ACCEL"
        radius, rms = circle(tail) if stable else (None, None)
        switches = a.md.diff().eq(1) & (a.time >= 0)
        for i in a.index[switches]:
            ends = a.index[(a.index > i) & (a.md == 0)]
            if not len(ends):
                continue
            j = ends[0]
            interval = a.iloc[i:j]
            events.append(dict(run=name, t=a.t[i], before=a.main[i-1], after=a.main[i],
                duration_s=a.t[j]-a.t[i], aux_before=a.aux[i-1], aux_after=a.aux[j],
                main_engaged_s=interval.cd.sum()*(a.t[j]-a.t[i])/(j-i),
                steering_engaged_s=interval.cs.sum()*(a.t[j]-a.t[i])/(j-i),
                steering_powered_s=(interval.cs * (interval.Jsteer.abs() > .001)).sum()*(a.t[j]-a.t[i])/(j-i),
                main_impulse_Nms=interval.Jmain.sum(), steer_impulse_Nms=interval.Jsteer.sum(),
                steer_abs_impulse_Nms=interval.Jsteer.abs().sum(),
                both_open_s=(interval.cs.eq(0) & interval.cd.eq(0)).sum()*(a.t[j]-a.t[i])/(j-i),
                yaw_before=a.rate[i-1], yaw_min=interval.rate.min(), yaw_after=a.rate[j]))
        rows.append(dict(run=name, entry_kmh=a.v[a.time.between(-.3, 0)].mean()*3.6,
            ground_kmh=tail.ground.mean()*3.6, ground_sd=tail.ground.std()*3.6,
            speed_kmh=tail.v.mean()*3.6, speed_sd=tail.v.std()*3.6,
            response_s=b.time[b.rate.abs() >= .5 * abs(tail.rate.mean())].min() if name != "ACCEL" else None,
            stop_s=(released.time[released.rate.abs() >= 1].max() - released.time.iloc[0]
                    + a.t.diff().median()) if len(released) else None,
            yaw_deg_s=tail.rate.mean(), yaw_sd=tail.rate.std(), radius_m=radius, rms_m=rms,
            peak_drift_m=np.hypot(b.x - b.x.iloc[0], b.z - b.z.iloc[0]).max() if pivot else None,
            parked_drift_m=np.hypot(a.x.iloc[-1] - b.x.iloc[0], a.z.iloc[-1] - b.z.iloc[0]) if len(released) else None,
            main_shifts=switches.sum(), steer_shifts=a.ms.diff().eq(1).loc[b.index].sum(),
            engagement_s=b.time[b.cs.eq(1) & (b.Jsteer.abs() > .001)].min(),
            max_kmh=3.6*a.v.abs().max(), tail_main=tail.main.mode().iloc[0], tail_aux=tail.aux.mode().iloc[0], turn_s=b.time.iloc[-1]))
    summary = pd.DataFrame(rows).set_index("run")
    report.mkdir(parents=True, exist_ok=True)
    summary.to_csv(report / "summary.csv")
    pd.DataFrame(events).to_csv(report / "shifts.csv", index=False)
    coasting = pd.DataFrame(coast).set_index("run")
    coasting.to_csv(report / "coast.csv")
    print(summary.round(3).to_string())
    print(coasting.round(3).to_string())
    return readings, summary

def plot(data, stats, report, vehicle):
    """同程显示实际轨迹、横摆和离合窗口，弯中换挡以实测接合状态标记。"""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib import font_manager
    fonts = {f.name for f in font_manager.fontManager.ttflist}
    name = next((f for f in ("Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", "Source Han Sans SC")
                 if f in fonts), None)
    if not name:
        raise RuntimeError("请安装中文字体或使用 --no-plot")
    ink = "#152f44"
    colors = ["#09816b", "#a95821", "#2763a1", "#8051a3", "#8c6423"]
    plt.rcParams.update({"font.sans-serif": [name], "axes.unicode_minus": False,
                         "font.size": 10, "axes.labelcolor": ink, "axes.titlecolor": ink,
                         "axes.edgecolor": "#cfd9df", "text.color": ink, "xtick.color": ink, "ytick.color": ink})
    fig, axes = plt.subplots(2, 2, figsize=(13, 8.6))
    fig.subplots_adjust(top=.83, bottom=.113, wspace=.24, hspace=.42, left=.075, right=.976)
    title = VEHICLES[vehicle]
    fig.text(.075, .94, f"{title}   /   单发动机双流转向实测", fontsize=19, weight="bold")
    fig.text(.075, .9, "正式控制器   ·   平地石块路面   ·   输入经驾驶频道送达   ·   位置、挡位、冲量按物理子步记录", fontsize=11)
    left, right, lower, spin = axes.flat
    for ax in axes.flat:
        ax.grid(axis="y", color="#e3ebef")
        ax.set_axisbelow(True)
        ax.spines[["top", "right"]].set_visible(False)
    for i, key in enumerate((*RUNS[:4], "REVERSE")):
        a = data[key]
        b = a[a.time >= 0]
        label = f"{stats.at[key, 'entry_kmh']:.1f} km/h"
        left.plot(b.x - b.x.iloc[0], b.z - b.z.iloc[0], color=colors[i], lw=1.8,
                  ls="--" if key == "REVERSE" else "-", label=f"{label}    {stats.at[key, 'radius_m']:.1f} m")
        if key != "REVERSE":
            right.plot(b.time, b.rate, color=colors[i], lw=1.6, label=label)
    left.set_aspect("equal", adjustable="datalim")
    left.set(xlabel="右向位移 / m", ylabel="前向位移 / m")
    left.margins(y=.085)
    left.set_title("01   满舵轨迹，标注入弯车速与末段半径", loc="left", pad=10)
    right.set(xlabel="转向输入起算 / s", ylabel="横摆角速度 / (°/s)")
    right.set_title("02   前进满舵时的横摆响应", loc="left", pad=10)
    a = data["ACCEL"]
    for enabled, color in (("md", "#b3ccec"), ("ms", "#f3cd9b")):
        edges = a.t[a[enabled].diff().ne(0) & a[enabled].diff().notna()].to_list()
        if a[enabled].iloc[0]:
            edges.insert(0, a.t.iloc[0])
        if len(edges) % 2:
            edges.append(a.t.iloc[-1])
        for start, end in zip(edges[::2], edges[1::2]):
            lower.axvspan(start, end, color=color, alpha=.48, lw=0)
    lower.plot(a.t, a.main.astype(int), color=colors[2], drawstyle="steps-post", label="主箱")
    lower.plot(a.t, a.aux.astype(int).where(a.time >= 0), color=colors[1], drawstyle="steps-post", label="转向箱")
    lower.set(xlabel="试车时间 / s", ylabel="挡位")
    lower.set_title("03   弯中加速，阴影标出换挡窗口", loc="left", pad=10)
    for key, label, color in [("LEFT", "左转", colors[0]), ("RIGHT", "右转", colors[1])]:
        a = data[key]
        spin.plot(a.time, a.rate, color=color, lw=1.9, label=label)
    spin.set(xlabel="转向输入起算 / s", ylabel="横摆角速度 / (°/s)")
    spin.axvline(5, lw=1, ls="--", color=ink)
    spin.set_title("04   原地转向，第 5 秒松开方向", loc="left", pad=10)
    left.legend(frameon=False, loc="upper right", fontsize=9, labelspacing=.6)
    for ax in (right, lower, spin):
        ax.legend(frameon=False, ncol=2, loc="best", fontsize=9)
    fig.text(.075, .031, "轨迹从入弯时的位置起算，虚线为倒车。半径按最后 2.5 秒的轨迹拟合。弯中加速组为满油门、55% 转向，蓝色阴影为主箱换挡，橙色为转向箱换挡。", fontsize=9)
    fig.savefig(report / f"{vehicle}-control.png", dpi=145)
    plt.close(fig)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--vehicle", choices=VEHICLES, default="m1")
    parser.add_argument("source", type=Path, nargs="?")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--no-plot", action="store_true")
    args = parser.parse_args()
    folder = f"{args.vehicle}-control"
    report = args.out or ROOT / "build/reports" / folder
    runs, summary = observe(args.source or ROOT / "run/logs" / folder, report)
    if not args.no_plot:
        plot(runs, summary, report, args.vehicle)
