"""Compare the two native probe runs on ONE host at the precision written by the probe."""
import csv
import math
from pathlib import Path
import sys


def load_table(path, mode, keys):
    rows = {}
    with path.open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            if row["mode"] != mode:
                continue
            key = tuple(row.pop(field) for field in keys)
            if key in rows:
                raise ValueError(f"Duplicate sample {path} {key}")
            for diagnostic in ("cmdL", "cmdR", "cap_excess"):
                row.pop(diagnostic, None)
            if any(value is None or value.lower() in {"", "nan", "infinity", "-infinity"} for value in row.values()):
                raise ValueError(f"Missing measurement {path} {key}")
            rows[key] = row
    return rows


def compare(reference, direct, name, mode, keys, count):
    full = load_table(reference / name, mode, keys)
    bare = load_table(direct / name, mode, keys)
    if len(full) != count or full.keys() != bare.keys():
        raise ValueError(f"{mode} expected {count} matching samples, found {len(full)} and {len(bare)}")
    for key, row in full.items():
        if row != bare[key]:
            raise ValueError(f"{mode} {key} reference={row}, direct={bare[key]}")
    error = max(abs(float(row["err"])) for row in bare.values())
    if not math.isfinite(error) or error > 1e-3:
        raise ValueError(f"{mode} impulse check failed {error}")
    print(f"{mode}  {count} matching steps  max impulse check error {error:.9f} N m s")


if __name__ == "__main__":
    base = Path(__file__).resolve().parents[2] / "build/reports/powertrain-review"
    if len(sys.argv) == 1:
        reference, direct = base / "impulse-native", base / "impulse-direct"
    elif len(sys.argv) == 3:
        reference, direct = map(Path, sys.argv[1:])
    else:
        sys.exit("Usage: python compare-direct.py [reference_dir direct_dir]")
    compare(reference, direct, "open.csv", "GROUP_FULL", ("event", "start", "iters", "k"), 3800)
    compare(reference, direct, "merge.csv", "JOINT", ("event", "iters", "k"), 1600)
