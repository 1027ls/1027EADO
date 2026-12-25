#!/usr/bin/env python3
"""macOS/CLT checks. Uses synthetic GPX only; never connects to a phone/car."""
import json
import pathlib
import shutil
import socket
import subprocess
import sys
import tempfile

project = pathlib.Path(__file__).resolve().parents[1]
workspace = tempfile.TemporaryDirectory(prefix="eado-recovery-")
evidence = pathlib.Path(workspace.name)
swift = ["swiftc"]
results = []


def run(command):
    done = subprocess.run([str(x) for x in command], cwd=project, capture_output=True, text=True, timeout=90)
    if done.returncode:
        raise RuntimeError(done.stdout + done.stderr)
    if done.stdout.strip():
        results.append(done.stdout.strip())
        print(done.stdout.strip(), flush=True)


production = (project / "EADO1027/Features/PhoneTrackViews.swift").read_text()
transfer = production[production.index("struct CarHotspotTrust {"):production.index("private struct CarHotspotSyncSheet: View {")]
extracted = evidence / "ProductionTransfer.swift"
core = project / "EADO1027/Core"
app = project / "EADO1027/App"
tests = project / "Tests"
# Keep the real logger while the fixture replaces the network client.
client_source = (core / "CarHotspotClient.swift").read_text()
logging = client_source[client_source.index("enum CarHotspotLogging {"):client_source.index("enum CarHotspotError:")]
extracted.write_text("import CryptoKit\nimport Foundation\nimport Network\nimport OSLog\n" + logging + transfer)
coordinator = evidence / "ProductionCoordinator.swift"
coordinator.write_text("import OSLog\n" + (app / "CarHotspotSyncCoordinator.swift").read_text())
run(swift + [core / "CarHotspotSyncQueue.swift", tests / "CarHotspotSyncQueueChecks.swift", "-o", evidence / "queue-checks"])
run([evidence / "queue-checks"])
models = [core / "VehicleModels.swift", core / "PhoneTripTrack.swift"]
run(swift + models + [core / "DiagnosticJournal.swift", core / "CarHotspotGPX.swift", core / "CarHotspotSyncQueue.swift",
    coordinator, extracted, tests / "CarHotspotTransferRecoveryChecks.swift",
    "-o", evidence / "transfer-checks"])
run([evidence / "transfer-checks"])
run(swift + models + [tests / "OnboardAcknowledgementChecks.swift", "-o", evidence / "store-checks"])
run([evidence / "store-checks"])
run(swift + ["-parse", core / "CarHotspotSyncQueue.swift", app / "CarHotspotSyncCoordinator.swift",
    project / "EADO1027/Features/PhoneTrackViews.swift", app / "EADO1027App.swift"])

if "--interop" in sys.argv:
    # Build the current server and actual Swift encrypted client from source.
    android = project.parent / "launcher/src/cn/eado1027/track"
    classes = evidence / "java-classes"
    classes.mkdir(exist_ok=True)
    javac, java_bin = shutil.which("javac"), shutil.which("java")
    if not javac or not java_bin:
        raise RuntimeError("Install a JDK and put javac and java on PATH")
    run([javac, "-d", classes, android / "TripStore.java", android / "TrackHotspotServer.java",
         tests / "CarHotspotJavaFixture.java"])
    run(swift + models + [core / "CarHotspotGPX.swift", core / "CarHotspotClient.swift",
        tests / "CarHotspotAcknowledgementInterop.swift", "-o", evidence / "interop-checks"])
    private_ips = [value[4][0] for value in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)
                   if value[4][0].startswith(("192.168.", "10.", "172."))]
    if not private_ips:
        raise RuntimeError("No private Mac IPv4 for a synthetic local Java/Swift fixture")
    java = client = None
    try:
        java = subprocess.Popen([java_bin, "-cp", str(classes), "cn.eado1027.track.CarHotspotJavaFixture", private_ips[0]],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
        address = java.stdout.readline().strip()
        if ":" not in address: raise RuntimeError("Local fixture did not publish endpoint")
        client = subprocess.Popen([str(evidence / "interop-checks"), address], stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, bufsize=1)
        if client.stdout.readline().strip() != "paired": raise RuntimeError("Synthetic pairing failed")
        if not java.stdout.readline().startswith("Java pairing code:"): raise RuntimeError("Fixture comparison failed")
        java.stdin.write("approve\n"); java.stdin.flush()
        if java.stdout.readline().strip() != "approved": raise RuntimeError("Fixture approval failed")
        client.stdin.write("approve\n"); client.stdin.flush()
        if client.stdout.readline().strip() != "request-restart": raise RuntimeError("GET/save stage failed")
        java.stdin.write("restart\n"); java.stdin.flush()
        address = java.stdout.readline().strip()
        if ":" not in address: raise RuntimeError("Synthetic server restart failed")
        client.stdin.write(address + "\n"); client.stdin.flush()
        out, err = client.communicate(timeout=40)
        if client.returncode: raise RuntimeError(err)
        results.append(out.strip()); print(out.strip(), flush=True)
        java.stdin.write("done\n"); java.stdin.flush(); java.communicate(timeout=5)
    finally:
        for process in [client, java]:
            if process is not None and process.poll() is None: process.kill()

(evidence / "checks.json").write_text(json.dumps({"success": True, "checks": results,
    "actualCurrentTransferExtracted": True, "syntheticGPXOnly": True, "phoneOrCarAccessed": False,
    "releaseBuiltOrInstalled": False, "wireProtocolChanged": False}, ensure_ascii=False, indent=2) + "\n")
