import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from proc_observer import Observer, atomic_json, fields, process_identity, sample_loop
from wait_tcp_drain import active_connections, wait_for_drain


class ObserverTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.proc = self.root / "proc/42"
        self.cg = self.proc / "root/sys/fs/cgroup"
        self.cg.mkdir(parents=True)
        self.own = self.root / "own"
        self.own.mkdir()
        (self.cg / "cgroup.controllers").write_text("cpu memory")
        (self.proc / "stat").write_text("42 (name (with spaces)) S " + "0 " * 18 + "123 0\n")
        (self.proc / "smaps_rollup").write_text("Rss: 8192 kB\nPss: 4096 kB\nAnonymous: 2000 kB\nPrivate_Dirty: 1000 kB\n")
        (self.proc / "status").write_text("VmHWM: 9999 kB\nThreads: 2\n")
        (self.cg / "memory.current").write_text("10485760")
        (self.cg / "memory.stat").write_text("anon 100\nfile 200\nsock 300\nshmem 0\n")
        (self.cg / "cpu.stat").write_text("usage_usec 100\nthrottled_usec 5\nnr_periods 10\nnr_throttled 1\n")

    def observer(self):
        return Observer(42, self.root / "proc", self.own)

    def test_fields_and_process_name(self):
        self.assertEqual(process_identity(self.proc), 123)
        self.assertEqual(fields(self.proc / "status")["Threads"], 2)

    def test_metric_scopes_and_optional_kernel(self):
        row = self.observer().sample()
        self.assertEqual(row["rss_kib"], 8192)
        self.assertEqual(row["lifetime_hwm_kib"], 9999)
        self.assertEqual(row["container_bytes"], 10485760)
        self.assertIsNone(row["container_kernel"])
        self.assertGreaterEqual(row["sample_seconds"], 0)

    def test_shared_cgroup_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "share a cgroup"):
            Observer(42, self.root / "proc", self.cg)

    def test_missing_required_counter_is_not_zero(self):
        (self.cg / "cpu.stat").write_text("usage_usec 1\n")
        with self.assertRaisesRegex(ValueError, "absent"):
            self.observer().sample()

    def test_pid_reuse_is_rejected(self):
        observer = self.observer()
        text = (self.proc / "stat").read_text().replace("123", "124")
        (self.proc / "stat").write_text(text)
        with self.assertRaisesRegex(ValueError, "reused"):
            observer.sample()

    def test_non_cgroup_v2_is_rejected(self):
        (self.cg / "cgroup.controllers").unlink()
        with self.assertRaisesRegex(ValueError, "cgroup v2"):
            self.observer()

    def test_invalid_schedule(self):
        for interval, duration in ((0, 1), (1, float("nan")), (1, 7201), (float("nan"), 1)):
            with self.assertRaises(ValueError):
                sample_loop(42, self.root / "out", interval, duration)

    def test_atomic_publication_and_stop(self):
        out = self.root / "out"
        out.mkdir()
        stop = out / "stop"
        stop.touch()
        with patch("proc_observer.Observer", return_value=self.observer()):
            sample_loop(42, out, 1, 2, stop)
        latest = json.loads((out / "latest.json").read_text())
        self.assertEqual(latest["sample_index"], 1)
        self.assertEqual(len((out / "memory.csv").read_text().splitlines()), 2)
        self.assertTrue((out / "observer-complete.json").exists())
        self.assertFalse((out / "latest.json.tmp").exists())

    def test_existing_evidence_not_overwritten(self):
        out = self.root / "out"
        out.mkdir()
        atomic_json(out / "latest.json", {"old": True})
        with self.assertRaisesRegex(ValueError, "already exists"):
            sample_loop(42, out, 1, 1)
        self.assertEqual(json.loads((out / "latest.json").read_text()), {"old": True})

    def test_drain_excludes_listen_and_time_wait_not_close_wait(self):
        net = self.root / 'net'
        net.mkdir()
        (net / 'tcp').write_text('header\n0: 00000000:1F90 00000000:0000 0A\n1: 00000000:1F90 00000000:0000 06\n2: 00000000:1F90 00000000:0000 08\n3: 00000000:1F91 00000000:0000 01\n')
        (net / 'tcp6').write_text('header\n0: 00000000:1F90 00000000:0000 01\n')
        self.assertEqual(active_connections(8080, net), 2)

    def test_drain_is_bounded(self):
        with patch('wait_tcp_drain.active_connections', return_value=1), \
                patch('wait_tcp_drain.time.sleep'), \
                patch('wait_tcp_drain.time.monotonic', side_effect=[0, 0, 0, 11]):
            with self.assertRaises(TimeoutError):
                wait_for_drain(8080)

    def test_drain_requires_a_quiet_period(self):
        with patch('wait_tcp_drain.active_connections', return_value=0), \
                patch('wait_tcp_drain.time.sleep'), \
                patch('wait_tcp_drain.time.monotonic', side_effect=[0, 0, 0, .6, .6]):
            wait_for_drain(8080)


if __name__ == "__main__":
    unittest.main()
