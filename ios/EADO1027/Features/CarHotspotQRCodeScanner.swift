@preconcurrency import AVFoundation
import SwiftUI
import UIKit

/// Optional fallback when the hotspot does not forward Bonjour. The code contains
/// only an IPv4 address and port; six-digit verification still follows on pairing.
struct CarHotspotQRCodeScanner: View {
    let onAddress: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var error: String?
    @State private var scanHint: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 16) {
                Text("对准车机「热点同步」页上的二维码")
                    .font(.callout)
                    .multilineTextAlignment(.center)
                if let error {
                    ContentUnavailableView("相机不可用", systemImage: "camera.slash", description: Text(error))
                    Button("打开设置") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                    }
                } else {
                    CarHotspotCameraPreview(onScan: { text in
                        guard let address = Self.address(from: text) else { return false }
                        onAddress(address)
                        dismiss()
                        return true
                    }, onInvalidScan: {
                        scanHint = "已识别到二维码，但内容不是车机同步地址。请对准车机「热点同步」页面，或使用下方手动输入。"
                    }, onError: { error = $0 })
                    .frame(maxWidth: .infinity, maxHeight: 360)
                    .clipShape(.rect(cornerRadius: 16))
                    .accessibilityLabel("车机二维码扫描区域")
                    if let scanHint {
                        Text(scanHint)
                            .font(.footnote)
                            .foregroundStyle(.orange)
                            .multilineTextAlignment(.center)
                    }
                    Text("二维码只提供连接地址。首次配对仍需要核对两端的 6 位数字。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .padding()
            .navigationTitle("扫描车机二维码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
        }
    }

    static func address(from text: String) -> String? {
        let prefix = "eado-track://"
        let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard cleaned.utf8.count <= 128,
              cleaned.lowercased().hasPrefix(prefix) else {
            CarHotspotLogging.ui.debug("QR payload rejected")
            return nil
        }
        let payload = String(cleaned.dropFirst(prefix.count))
            .split(separator: "/", maxSplits: 1, omittingEmptySubsequences: true)
            .first.map(String.init) ?? ""
        do {
            let address = try CarHotspotClient.normalizedAddress(payload)
            CarHotspotLogging.ui.info("QR address accepted")
            return address
        } catch {
            CarHotspotLogging.ui.error("QR address invalid \(String(describing: error), privacy: .public)")
            return nil
        }
    }
}

private struct CarHotspotCameraPreview: UIViewControllerRepresentable {
    let onScan: (String) -> Bool
    let onInvalidScan: () -> Void
    let onError: (String) -> Void

    func makeUIViewController(context: Context) -> CarHotspotCaptureController {
        CarHotspotCaptureController(onScan: onScan, onInvalidScan: onInvalidScan, onError: onError)
    }

    func updateUIViewController(_ controller: CarHotspotCaptureController, context: Context) {
        controller.onScan = onScan
        controller.onInvalidScan = onInvalidScan
        controller.onError = onError
    }

    static func dismantleUIViewController(_ controller: CarHotspotCaptureController, coordinator: ()) {
        controller.stopCapture()
    }
}

private final class CarHotspotCaptureController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onScan: (String) -> Bool
    var onInvalidScan: () -> Void
    var onError: (String) -> Void
    private let queue = DispatchQueue(label: "cn.eado1027.hotspot.qr")
    private var session: AVCaptureSession?
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var visible = false
    private var didScan = false
    private var didReportInvalidScan = false

    init(onScan: @escaping (String) -> Bool, onInvalidScan: @escaping () -> Void,
         onError: @escaping (String) -> Void) {
        self.onScan = onScan
        self.onInvalidScan = onInvalidScan
        self.onError = onError
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        visible = true
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: startCapture()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] allowed in
                Task { @MainActor in
                    guard let self, self.visible else { return }
                    if allowed { self.startCapture() }
                    else { self.reportAccessError() }
                }
            }
        default: reportAccessError()
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        stopCapture()
        super.viewWillDisappear(animated)
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    private func reportAccessError() {
        Task { @MainActor [weak self] in
            guard let self, self.visible else { return }
            self.onError("请允许 1027EADO 使用相机，或关闭扫码页面继续使用自动发现。")
        }
    }

    private func startCapture() {
        guard visible, !didScan else { return }
        didReportInvalidScan = false
        if let session { run(session); return }
        guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
              let input = try? AVCaptureDeviceInput(device: device) else {
            onError("未能启用后置相机。请关闭占用相机的其他功能后重试。")
            return
        }
        let capture = AVCaptureSession()
        let output = AVCaptureMetadataOutput()
        capture.beginConfiguration()
        guard capture.canAddInput(input), capture.canAddOutput(output) else {
            capture.commitConfiguration()
            onError("设备当前无法扫码，请返回使用自动发现。")
            return
        }
        capture.addInput(input)
        capture.addOutput(output)
        guard output.availableMetadataObjectTypes.contains(.qr) else {
            capture.commitConfiguration()
            onError("设备的相机不支持二维码识别。")
            return
        }
        output.setMetadataObjectsDelegate(self, queue: .main)
        output.metadataObjectTypes = [.qr]
        capture.commitConfiguration()
        let layer = AVCaptureVideoPreviewLayer(session: capture)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.addSublayer(layer)
        session = capture
        previewLayer = layer
        run(capture)
    }

    private func run(_ capture: AVCaptureSession) {
        queue.async { if !capture.isRunning { capture.startRunning() } }
    }

    func stopCapture() {
        visible = false
        guard let session else { return }
        queue.async { if session.isRunning { session.stopRunning() } }
    }

    nonisolated func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject],
                                   from connection: AVCaptureConnection) {
        let payloads = metadataObjects.compactMap { ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }
        if !payloads.isEmpty {
            Task { @MainActor [weak self] in self?.accept(payloads) }
        }
    }

    private func accept(_ payloads: [String]) {
        guard visible, !didScan else { return }
        for text in payloads where onScan(text) {
            didScan = true
            stopCapture()
            break
        }
        if !didScan && !didReportInvalidScan {
            didReportInvalidScan = true
            onInvalidScan()
        }
    }
}
