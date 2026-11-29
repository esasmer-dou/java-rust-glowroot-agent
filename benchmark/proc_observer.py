"""Bounded, external Linux observer. Never execute this in the measured cgroup."""
import argparse
import csv
import json
import math
import os
from pathlib import Path
import sys
import time


def fields(path):
    result = {}
    for line in path.read_text(encoding="ascii").splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[1].isdigit():
            result[parts[0].rstrip(":")] = int(parts[1])
    return result


def required(values, key):
    if key not in values:
        raise ValueError(f"Required counter is absent: {key}")
    return values[key]


def process_identity(proc):
    # comm may contain spaces and parentheses. Field 22 is starttime.
    text = (proc / "stat").read_text(encoding="ascii")
    return int(text[text.rindex(")") + 2:].split()[19])


class Observer:
    def __init__(self, pid, proc_root=Path("/proc"), own_cgroup=Path("/sys/fs/cgroup")):
        self.pid = pid
        self.proc = proc_root / str(pid)
        self.identity = process_identity(self.proc)
        self.cgroup = self.proc / "root/sys/fs/cgroup"
        if os.path.samefile(self.cgroup, own_cgroup):
            raise ValueError("Observer and target share a cgroup; measurement refused")
        # Unified cgroup v2 is mandatory. No zero/default fallback for other layouts.
        if not (self.cgroup / "cgroup.controllers").exists():
            raise ValueError("A target cgroup v2 mount is required")
        self.cgroup_identity = self.cgroup.stat().st_ino

    def sample(self):
        started = time.monotonic()
        if process_identity(self.proc) != self.identity:
            raise ValueError("Target PID was reused")
        if self.cgroup.stat().st_ino != self.cgroup_identity:
            raise ValueError("Target cgroup changed")
        smaps = fields(self.proc / "smaps_rollup")
        status = fields(self.proc / "status")
        memory = fields(self.cgroup / "memory.stat")
        cpu = fields(self.cgroup / "cpu.stat")
        row = dict(
            epoch=time.time(), monotonic_seconds=started,
            pid=self.pid, process_start_ticks=self.identity,
            cgroup_inode=self.cgroup_identity,
            rss_kib=required(smaps, "Rss"), anon_kib=required(smaps, "Anonymous"),
            dirty_kib=required(smaps, "Private_Dirty"), pss_kib=required(smaps, "Pss"),
            lifetime_hwm_kib=required(status, "VmHWM"), threads=required(status, "Threads"),
            container_bytes=int((self.cgroup / "memory.current").read_text()),
            container_anon=required(memory, "anon"), container_file=required(memory, "file"),
            container_kernel=memory.get("kernel"), container_sock=required(memory, "sock"),
            container_shmem=required(memory, "shmem"),
            cpu_usec=required(cpu, "usage_usec"), throttle_usec=required(cpu, "throttled_usec"),
            nr_periods=required(cpu, "nr_periods"), nr_throttled=required(cpu, "nr_throttled"),
            observer_cpu_seconds=time.process_time(),
            sample_seconds=time.monotonic() - started,
        )
        if row["rss_kib"] <= 0 or row["threads"] <= 0:
            raise ValueError("Target is not a live userspace process")
        return row


def atomic_json(path, value):
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(value, allow_nan=False), encoding="utf-8")
    tmp.replace(path)


def sample_loop(pid, output, interval, duration, stop_file=None):
    if not math.isfinite(interval) or not 0.2 <= interval <= 10:
        raise ValueError("Interval must be between 0.2 and 10 seconds")
    if not math.isfinite(duration) or not 1 <= duration <= 7200:
        raise ValueError("Duration must be between 1 and 7200 seconds")
    output.mkdir(parents=True, exist_ok=True)
    if any((output / name).exists() for name in ("memory.csv", "latest.json", "observer-error.json")):
        raise ValueError("Observer output already exists; use a new run directory")
    observer = Observer(pid)
    deadline = time.monotonic() + duration
    next_sample = time.monotonic()
    with (output / "memory.csv").open("x", newline="", encoding="utf-8") as stream:
        writer = None
        index = 0
        while True:
            row = observer.sample()
            index += 1
            row["sample_index"] = index
            if writer is None:
                writer = csv.DictWriter(stream, fieldnames=list(row))
                writer.writeheader()
            writer.writerow(row)
            stream.flush()
            atomic_json(output / "latest.json", row)
            if stop_file and stop_file.exists():
                break
            next_sample += interval
            if next_sample >= deadline:
                break
            time.sleep(max(0, next_sample - time.monotonic()))
    atomic_json(output / "observer-complete.json", {"pid": pid, "interval_seconds": interval})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pid", type=int, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--interval", type=float, default=1)
    parser.add_argument("--duration", type=float, default=3600)
    parser.add_argument("--stop-file", type=Path)
    args = parser.parse_args()
    try:
        sample_loop(args.pid, args.output, args.interval, args.duration, args.stop_file)
    except (OSError, ValueError, IndexError) as error:
        args.output.mkdir(parents=True, exist_ok=True)
        atomic_json(args.output / "observer-error.json", {"error": str(error)})
        print(str(error), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
