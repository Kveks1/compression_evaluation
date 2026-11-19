#!/usr/bin/env python3
"""Run TCP benchmarks through isolated Linux namespaces and bidirectional netem."""
import argparse
from datetime import datetime, timezone
import itertools
import json
import math
import os
from pathlib import Path
import platform
import shlex
import shutil
import signal
import subprocess
import sys
import time


def numbers(value, minimum, maximum=None):
    try:
        parts = [float(part) for part in value.split(",")]
    except ValueError:
        raise argparse.ArgumentTypeError("Expected comma-separated numbers") from None
    if not parts or any(not math.isfinite(x) or x < minimum or
                        maximum is not None and x > maximum for x in parts):
        raise argparse.ArgumentTypeError(f"Values must be finite and >= {minimum}" +
                                        (f" and <= {maximum}" if maximum is not None else ""))
    if len(parts) != len(set(parts)):
        raise argparse.ArgumentTypeError("Duplicate matrix values are not allowed")
    return parts


def positive(value):
    parsed = int(value)
    if parsed < 1:
        raise argparse.ArgumentTypeError("Must be positive")
    return parsed


def nonnegative(value):
    parsed = int(value)
    if parsed < 0:
        raise argparse.ArgumentTypeError("Must not be negative")
    return parsed


def topology_commands(sender, router, receiver):
    commands = [["ip", "netns", "add", n] for n in (sender, router, receiver)]
    commands += [
        ["ip", "-n", sender, "link", "add", "s0", "type", "veth", "peer", "name", "rs0", "netns", router],
        ["ip", "-n", receiver, "link", "add", "r0", "type", "veth", "peer", "name", "rr0", "netns", router],
    ]
    for ns in (sender, router, receiver):
        commands.append(["ip", "-n", ns, "link", "set", "lo", "up"])
    for ns, dev, address in ((sender, "s0", "10.203.0.1/24"),
                              (router, "rs0", "10.203.0.2/24"),
                              (router, "rr0", "10.203.1.1/24"),
                              (receiver, "r0", "10.203.1.2/24")):
        commands += [["ip", "-n", ns, "address", "add", address, "dev", dev],
                     ["ip", "-n", ns, "link", "set", dev, "up"],
                     ["ip", "netns", "exec", ns, "ethtool", "-K", dev,
                      "tso", "off", "gso", "off", "gro", "off"]]
    commands += [
        ["ip", "-n", sender, "route", "add", "10.203.1.0/24", "via", "10.203.0.2"],
        ["ip", "-n", receiver, "route", "add", "10.203.0.0/24", "via", "10.203.1.1"],
        ["ip", "netns", "exec", router, "sysctl", "-q", "-w", "net.ipv4.ip_forward=1"],
    ]
    return commands


def shape_commands(router, bandwidth, latency, loss, queue_limit):
    return [["ip", "netns", "exec", router, "tc", "qdisc", "replace", "dev", dev,
             "root", "netem", "limit", str(queue_limit), "delay", f"{latency:g}ms",
             "loss", "random", f"{loss:g}%", "rate", f"{bandwidth:g}mbit"]
            for dev in ("rs0", "rr0")]


def runner_command(args, sender, output, bandwidth, latency, loss):
    cmd = ["ip", "netns", "exec", sender, "java", f"-Xmx{args.sender_heap_mib}m", "-jar", str(args.jar.resolve()),
           "run", "--host", "10.203.1.2", "--port", str(args.port),
           "--input", str(args.input.resolve()), "--output", str(output),
           "--algorithms", args.algorithms, "--threads", args.threads,
           "--warmups", str(args.warmups), "--repetitions", str(args.repetitions),
           "--chunk-bytes", str(args.chunk_bytes), "--seed", str(args.seed),
           "--network-label", "linux-netem-router-bidirectional",
           "--bandwidth-mbps", f"{bandwidth:g}", "--latency-ms", f"{latency:g}",
           "--loss-percent", f"{loss:g}", "--timeout-ms", str(args.timeout_ms)]
    if args.files:
        cmd += ["--files", args.files]
    if args.max_bytes:
        cmd += ["--max-bytes", str(args.max_bytes)]
    return cmd


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=Path("target/experiment.jar"))
    parser.add_argument("--input", type=Path, default=Path("data/silesia"))
    parser.add_argument("--output-dir", type=Path, default=Path("results") / datetime.now(timezone.utc).strftime("netem-%Y%m%dT%H%M%SZ"))
    parser.add_argument("--bandwidths", type=lambda s: numbers(s, 0.000001), default=[10.0, 100.0, 1000.0], help="Mbps, comma-separated")
    parser.add_argument("--latencies", type=lambda s: numbers(s, 0), default=[0.0, 20.0], help="One-way delay in ms, comma-separated")
    parser.add_argument("--losses", type=lambda s: numbers(s, 0, 100), default=[0.0, 1.0, 2.0, 5.0], help="Independent loss percent in each direction")
    parser.add_argument("--algorithms", default="none,deflate,lz4,zstd,brotli,lzma2")
    parser.add_argument("--threads", default="1,2,4,8,16,32,64")
    parser.add_argument("--sender-heap-mib", type=positive, default=8192,
                        help="Maximum sender JVM heap in MiB (default 8192 for parallel LZMA2)")
    parser.add_argument("--warmups", type=nonnegative, default=1)
    parser.add_argument("--repetitions", type=positive, default=5)
    parser.add_argument("--chunk-bytes", type=positive, default=1048576)
    parser.add_argument("--seed", type=nonnegative, default=2026, help="Java trial order seed; netem loss is stochastic")
    parser.add_argument("--port", type=positive, default=9000)
    parser.add_argument("--timeout-ms", type=positive, default=1800000,
                        help="Per-connection deadline; 30 minutes allows slow high-loss transfers")
    parser.add_argument("--queue-limit", type=positive, default=100000, help="netem queue capacity in packets")
    parser.add_argument("--files", help="Comma-separated corpus filenames")
    parser.add_argument("--max-bytes", type=positive, help="Prefix sample size for smoke tests only")
    parser.add_argument("--dry-run", action="store_true", help="Print commands without creating files or namespaces")
    args = parser.parse_args(argv)
    if args.port > 65535:
        parser.error("--port must be <= 65535")
    if "none" not in args.algorithms.split(","):
        parser.error("--algorithms must include none for the uncompressed baseline")
    if not args.dry_run:
        if platform.system() != "Linux" or os.geteuid() != 0:
            parser.error("Execution needs Linux and root privileges (sudo); --dry-run works elsewhere")
        for executable in ("ip", "tc", "ethtool", "sysctl", "ss", "java"):
            if shutil.which(executable) is None:
                parser.error(f"Missing required executable: {executable}")
        if not args.jar.is_file() or not args.input.exists():
            parser.error("Build the jar and provide an existing input path first")
        if args.output_dir.exists():
            parser.error("--output-dir must not already exist (raw results are never overwritten)")
    tag = "dryrun" if args.dry_run else f"{os.getpid()}-{os.urandom(3).hex()}"
    sender, router, receiver = (f"compression-{tag}-{role}" for role in ("s", "n", "r"))
    output_dir = args.output_dir.resolve()
    receiver_cmd = ["ip", "netns", "exec", receiver, "java", "-jar", str(args.jar.resolve()),
                    "receive", "--bind", "10.203.1.2", "--port", str(args.port),
                    "--timeout-ms", str(args.timeout_ms)]
    matrices = list(itertools.product(args.bandwidths, args.latencies, args.losses))
    created = []
    receiver_process = None
    receiver_log = None
    command_log = []
    completed_conditions = 0

    def execute(command, capture=False):
        print(shlex.join(command), flush=True)
        command_log.append(command)
        if not args.dry_run:
            process = subprocess.Popen(command, text=True,
                                       stdout=subprocess.PIPE if capture else None,
                                       stderr=subprocess.PIPE if capture else None)
            try:
                stdout, stderr = process.communicate()
            except BaseException:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                raise
            result = subprocess.CompletedProcess(command, process.returncode, stdout, stderr)
            result.check_returncode()
            return result
        return None

    def interrupt(signum, frame):
        raise KeyboardInterrupt

    previous_term = signal.signal(signal.SIGTERM, interrupt)
    try:
        if not args.dry_run:
            output_dir.mkdir(parents=True)
        for command in topology_commands(sender, router, receiver):
            execute(command)
            if command[:3] == ["ip", "netns", "add"]:
                created.append(command[3])
        print(shlex.join(receiver_cmd) + " > receiver.log 2>&1 &", flush=True)
        command_log.append(receiver_cmd)
        if not args.dry_run:
            receiver_log = (output_dir / "receiver.log").open("w", encoding="utf-8")
            receiver_process = subprocess.Popen(receiver_cmd, stdout=receiver_log, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 15
            while True:
                if receiver_process.poll() is not None:
                    raise RuntimeError("Receiver exited; inspect receiver.log")
                state = subprocess.run(["ip", "netns", "exec", receiver, "ss", "-ltnH",
                                        "sport", "=", f":{args.port}"], check=True,
                                       capture_output=True, text=True)
                if state.stdout.strip():
                    break
                if time.monotonic() > deadline:
                    raise RuntimeError("Receiver did not start within 15 seconds")
                time.sleep(0.1)
        for index, (bandwidth, latency, loss) in enumerate(matrices):
            for command in shape_commands(router, bandwidth, latency, loss, args.queue_limit):
                execute(command)
            stem = f"{index:03d}-bw{bandwidth:g}-delay{latency:g}-loss{loss:g}"
            execute(runner_command(args, sender, output_dir / (stem + ".csv"), bandwidth, latency, loss))
            for dev in ("rs0", "rr0"):
                result = execute(["ip", "netns", "exec", router, "tc", "-j", "-s", "qdisc", "show", "dev", dev], capture=True)
                if result:
                    (output_dir / f"{stem}-{dev}-qdisc.json").write_text(result.stdout, encoding="utf-8")
                # Recreate netem for the next condition: changing an existing qdisc
                # can retain counters, which would make these snapshots cumulative.
                execute(["ip", "netns", "exec", router, "tc", "qdisc", "del", "dev", dev, "root"])
            completed_conditions += 1
    except (OSError, subprocess.CalledProcessError, RuntimeError, KeyboardInterrupt) as error:
        print(f"Matrix stopped: {error}", file=sys.stderr)
        return 1
    finally:
        if receiver_process is not None:
            receiver_process.terminate()
            try:
                receiver_process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                receiver_process.kill()
                receiver_process.wait()
        if receiver_log:
            receiver_log.close()
        for namespace in reversed(created):
            command = ["ip", "netns", "delete", namespace]
            print(shlex.join(command), flush=True)
            command_log.append(command)
            if not args.dry_run:
                subprocess.run(command, check=False)
        if not args.dry_run and output_dir.exists():
            metadata = {"created_utc": datetime.now(timezone.utc).isoformat(),
                        "completed_conditions": completed_conditions, "planned_conditions": len(matrices),
                        "platform": platform.platform(), "arguments": {k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                        "commands": command_log,
                        "note": "Targets apply independently in both directions. Delay is one way. Seed controls Java ordering only; netem loss is stochastic."}
            (output_dir / "matrix.json").write_text(json.dumps(metadata, indent=2), encoding="utf-8")
        signal.signal(signal.SIGTERM, previous_term)
    print(f"{'Planned' if args.dry_run else 'Completed'} {len(matrices)} network conditions.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
