"""Wait for server connections from a preceding load phase to close.

Run outside the measured cgroup, in the same network namespace as the server.
TIME_WAIT is excluded: it no longer owns an accepted application connection.
"""
from pathlib import Path
import time


def active_connections(port, net=Path('/proc/net')):
    if not 1 <= port <= 65535:
        raise ValueError('Invalid server port')
    count = 0
    files = [net / 'tcp']
    if (net / 'tcp6').exists():
        files.append(net / 'tcp6')
    for file in files:
        for line in file.read_text().splitlines()[1:]:
            values = line.split()
            if len(values) < 4:
                raise ValueError('Malformed kernel TCP record')
            if int(values[1].rsplit(':', 1)[1], 16) == port and values[3] not in ('06', '07', '0A'):
                count += 1
    return count


def wait_for_drain(port, timeout=10, interval=.2, quiet_seconds=.5, net=Path('/proc/net')):
    if not 0 < interval <= quiet_seconds < timeout <= 30:
        raise ValueError('Invalid bounded drain schedule')
    end = time.monotonic() + timeout
    quiet = None
    while time.monotonic() < end:
        now = time.monotonic()
        if active_connections(port, net) == 0:
            if quiet is None:
                quiet = now
            if now - quiet >= quiet_seconds:
                return
        else:
            quiet = None
        time.sleep(interval)
    raise TimeoutError('Previous load phase still has active server connections')
