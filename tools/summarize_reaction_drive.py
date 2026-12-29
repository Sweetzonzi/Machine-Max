"""汇总 PowertrainResponseProbe.returnedReactionAndSlip 的逐步记录。需要 NumPy 和 pandas。"""
import argparse
from pathlib import Path

import numpy as np
import pandas as pd

DIRECTORY = Path(__file__).resolve().parents[1] / "build/reports/powertrain-review/reaction"
RUN = ["model", "speed", "height", "phase"]
DT_MS = 10
RATIO = 12.95
# 纯滚动解析参考只用于事后量测。
CAR = 1080 * .35 ** 2 + 4 * .4 * 20 * .35 ** 2
FLYWHEEL = .3 * RATIO ** 2


def crossing_ms(mask, last=False):
    indices = np.flatnonzero(mask)
    return DT_MS * indices[-1 if last else 0] if indices.size else np.nan


def flat_metrics(model, event, data, base):
    if len(data) != 300 or not data.index.equals(base.index):
        raise ValueError(f"missing paired steps: {model} {event}")
    delta = data - base
    axle = delta.actual_Nm
    m = dict(model=model, event=event, initial_rpm=data.rpm_pre[0],
             cmd_response_ms=crossing_ms(delta.cmd_Nm.abs() > 1),
             delivery_response_ms=crossing_ms(axle.abs() > 1),
             flywheel_response_ms=crossing_ms(delta.rpm_post.abs() > .01),
             delta0_Nm=axle[0], delta1_Nm=axle[1], max_gap_rpm=data.gap_rpm.abs().max(),
             work500_J=data.work_J.iloc[:50].sum(), work3000_J=data.work_J.sum(),
             sync_work500_J=data.sync_work_J.iloc[:50].sum(min_count=1),
             max_balance_Nm=data.bal_Nm.abs().max())
    if event in ("THROTTLE", "RELEASE", "TOW"):
        reference = RATIO * delta.net_Nm[0] * CAR / (FLYWHEEL + CAR)
        if event == "TOW":
            reference = -9000 * .35 * FLYWHEEL / (FLYWHEEL + CAR)
        rise = axle.iloc[:50] / reference
        m.update(reference_Nm=reference, first_pct=100 * rise[0], peak_pct=100 * rise.max(),
                 first_negative_ms=crossing_ms(data.actual_Nm.iloc[:50] < -1))
        for threshold in (10, 50, 90):
            m[f"t{threshold}_ms"] = crossing_ms(rise >= threshold / 100)
    if event in ("PUSH", "BRAKE"):
        m.update(last_over_50_ms=crossing_ms(axle.abs() > 50, last=True),
                 peak_delta_Nm=axle.abs().max(), rms_30_1490_Nm=np.sqrt(np.mean(axle.iloc[3:150] ** 2)))
    if event == "AIR":
        # 后轴至少连续卸载 10 步后，首次恢复向上载荷。
        free = (data.rear_load_N <= 1).rolling(10).sum().shift(1).eq(10)
        start = np.flatnonzero(free & (data.rear_load_N > 1))[0]
        window = slice(start, start + 100)
        gap = data.gap_rpm.iloc[window].abs()
        if len(gap) != 100:
            raise ValueError("incomplete landing")
        m.update(landing_ms=start * DT_MS, landing_peak_rpm=gap.max(),
                 landing_mean_rpm=gap.mean(), landing_over_100_ms=DT_MS * (gap > 100).sum(),
                 landing_jump_Nm=data.actual_Nm.diff().iloc[window].abs().max(),
                 landing_work_J=data.work_J.iloc[window].sum())
    return m


def terrain_metrics(data):
    # 最大跳变包含从首次接触的前一步到接触当步的变化。
    tr = data.sort_values(RUN + ["tick"]).copy()
    tr["jump"] = tr.groupby(RUN).actual_Nm.diff().abs()
    tr = tr.loc[tr.rear_tick >= 0].copy()
    tr["gap"] = tr.gap_rpm.abs()
    tr["outside"] = DT_MS * (tr.gap > 100)
    tr["positive_step"] = tr.work_J.clip(lower=0)
    tr["balance"] = tr.bal_Nm.abs()
    groups = tr.groupby(RUN)
    if not groups.size().eq(100).all() or len(groups) != data.groupby(RUN).ngroups:
        raise ValueError("incomplete rear contact window")
    runs = groups.agg(peak_gap_rpm=("gap", "max"), mean_gap_rpm=("gap", "mean"),
                      over_100_ms=("outside", "sum"), peak_jump_Nm=("jump", "max"),
                      peak_balance_Nm=("balance", "max"), positive_steps_J=("positive_step", "sum"),
                      work_J=("work_J", "sum"), source_J=("source_J", "sum"))
    runs["sync_work_J"] = groups.sync_work_J.sum(min_count=1)
    runs["abs_net_J"] = runs.work_J.abs()
    return runs


def summarize(phases):
    data = pd.read_csv(DIRECTORY / f"response-{phases}.csv")
    if data.duplicated(["event", *RUN, "tick"]).any():
        raise ValueError("duplicate step")
    rows = []
    flat = data[data.event != "STEP"]
    for model, frame in flat.groupby("model"):
        base = frame[frame.event == "BASE"].set_index("tick").select_dtypes("number")
        for event, samples in frame.groupby("event"):
            rows.append(flat_metrics(model, event, samples.set_index("tick").select_dtypes("number"), base))
    runs = terrain_metrics(data[data.event == "STEP"])
    if len(rows) != 42 or len(runs) != 6 * 5 * 4 * phases:
        raise ValueError("incomplete sweep")
    medians = runs.groupby(level="model").median()
    medians["positive_runs"] = (runs.work_J > 0).groupby(level="model").sum()
    medians["runs"] = runs.groupby(level="model").size()
    medians["p95_abs_net_J"] = runs.abs_net_J.groupby(level="model").quantile(.95)
    for name, table in [("flat", pd.DataFrame(rows).set_index(["model", "event"])),
                        ("terrain", runs), ("medians", medians)]:
        table.to_csv(DIRECTORY / f"{name}-{phases}.csv", float_format="%.5f")
    print(medians.round(2).to_string())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--phases", type=int, default=10)
    summarize(parser.parse_args().phases)
