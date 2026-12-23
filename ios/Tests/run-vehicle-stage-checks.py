#!/usr/bin/env python3
"""Type-check the production SwiftUI illustration and exercise it with synthetic reports on macOS."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1]
app = base / "EADO1027"
root = (app / "Features/RootView.swift").read_text()
native = root[root.index("private struct TopViewTirePressureOverlay:"):]
tests = """
@main struct DiagramChecks {
    @MainActor static func main() {
        let pose = VehicleModelPose(vehicleData: [
            "leftRearDoor": 1, "rightFrontDoor": 0, "diverWindow": "1", "sunroof": 1, "trunk": 9
        ])
        precondition(SedanDiagram.openLabels(pose.parts) == ["左后门", "主驾窗", "天窗"])
        precondition(SedanDiagram.openLabels([:]).isEmpty)
        precondition(SedanDiagram.openLabels(["rightRearWindow": false]).isEmpty)
        let pressures = TirePressures(vehicleData: ["lfTyrePressure": 230, "rrTyrePressure": 0])
        precondition(pressures?.leftFront == 230 && pressures?.rightRear == nil)
        let stage = VehicleStage(paint: .blue, pose: pose, tirePressures: pressures,
                                 feedback: nil, isSelected: true, acknowledgeFeedback: { _ in })
        _ = stage
        for style in ["standard", "sport", "suv", "estate"] {
            for top in [false, true] {
                _ = SedanDiagram(paint: .mint, parts: pose.parts, top: top, bodyStyle: style).body
            }
        }
        _ = DrivingIllustration(speedKmh: 48, lighting: .braking, running: true, reducedMotion: false)
        print("Vehicle diagram checks passed")
    }
}
"""
with tempfile.TemporaryDirectory(prefix="eado-diagram-") as directory:
    source = Path(directory) / "Stage.swift"
    binary = Path(directory) / "checks"
    source.write_text("import SwiftUI\n" + native + tests)
    core = app / "Core"
    subprocess.run(["swiftc", "-parse-as-library", source, core / "VehicleModels.swift",
                    core / "PhoneTripTrack.swift", core / "TripIslandAttributes.swift",
                    "-o", binary], check=True)
    subprocess.run([binary], check=True)
