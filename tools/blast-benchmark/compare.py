"""按轮对照同一 GameTest 进程中交替生成的基线和实测结果。只需 Python 3 标准库。"""
import csv
import sys
from collections import defaultdict
from math import ceil
from statistics import median

SCENES = ("stone", "mixed", "cover")
PHASES = ("advance", "settle", "execute")
CHECKS = ("removed", "sections", "chipped", "alive", "digest", "probe_count", "threshold_sum", "remove_count")


def read(paths):
    samples = defaultdict(list)
    trace = {}
    for batch, path in enumerate(paths):
        rounds = {name: set() for name in SCENES}
        with open(path, newline="", encoding="utf-8") as stream:
            for row in csv.DictReader(stream):
                scene = row["scene"]
                tick = int(row["tick"])
                index = int(row["round"])
                rounds[scene].add(index)
                key = scene, batch, index
                if tick != len(samples[key]) + 1:
                    raise ValueError(f"{path}: {key} 第 {tick} 步缺失或重复")
                samples[key].append(row)
                state = tuple(row[field] for field in CHECKS)
                if trace.setdefault((scene, tick), state) != state:
                    raise ValueError(f"{path}: {key} 第 {tick} 步无法复现 {state}")
        expected = set(range(len(rounds["stone"])))
        if not expected or any(indices != expected for indices in rounds.values()):
            raise ValueError(f"{path}: 场景或轮次不全")
    for (scene, batch, index), rows in samples.items():
        if int(rows[-1]["alive"]) or (scene == "cover" and int(rows[-1]["remove_count"]) <= 0):
            raise ValueError(f"{paths[batch]}: {scene} 第 {index} 轮未完成")
    return samples, trace


def report(samples):
    result = {}
    for scene in SCENES:
        runs = [samples[key] for key in sorted(samples) if key[0] == scene]
        steps = [row for rows in runs for row in rows]
        totals = {p: [sum(int(r[p + "_ns"]) for r in rows) / 1e6 for rows in runs] for p in PHASES}
        combined = [sum(group) for group in zip(*totals.values())]
        result[scene] = combined
        times = sorted(sum(int(r[p + "_ns"]) for p in PHASES) / 1e6 for r in steps)
        alloc = median(sum(int(r[p + "_B"]) for r in rows for p in PHASES) for rows in runs)
        print(scene, f"n={len(runs)}", " ".join(f"{p}={median(t):.3f}" for p, t in totals.items()),
              f"total_ms={median(combined):.3f} step_p95_ms={times[ceil(.95 * len(times)) - 1]:.3f}",
              f"MiB={alloc / (1 << 20):.3f}", f"removed={sum(int(r['removed']) for r in runs[0])}",
              f"chipped={runs[0][-1]['chipped']}",
              *(f"{k}/op={median(int(rows[0][k]) / int(rows[0]['probe_count']) for rows in runs):.1f}"
                for k in ("durability_ns", "submit_ns")))
        if scene == "cover":
            costs = [int(rows[-1]["remove_ns"]) / int(rows[-1]["remove_count"]) for rows in runs]
            print(f"独立混合地形整块移除 remove_ns/op={median(costs):.1f}")
    return result


if __name__ == "__main__":
    if len(sys.argv) < 3 or len(sys.argv) % 2 != 1:
        sys.exit("python compare.py before.csv after.csv [before2.csv after2.csv ...]")
    before, reference = read(sys.argv[1::2])
    after, actual = read(sys.argv[2::2])
    if before.keys() != after.keys() or any(len(before[k]) != len(after[k]) for k in before):
        sys.exit("轮次或步数不一致")
    for key in sorted(reference.keys() | actual.keys()):
        if reference.get(key) != actual.get(key):
            sys.exit(f"行为差异 {key}: {reference.get(key)} -> {actual.get(key)}")
    print(f"逐步一致 ({sum(map(len, before.values()))} 步)")
    print("基线")
    base = report(before)
    print("实测")
    current = report(after)
    for name in SCENES:
        paired = [new / old - 1 for old, new in zip(base[name], current[name])]
        print(f"{name} 整发配对变化中位数 {median(paired):+.1%}，耗时降低 {sum(p < 0 for p in paired)}/{len(paired)}")
