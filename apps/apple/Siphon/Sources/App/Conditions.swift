import Foundation
import Network
import Observation
import SiphonCore
#if os(iOS)
import UIKit
#else
import IOKit.ps
#endif

/// Watches the network and the charger, so downloads can wait for Wi-Fi or power when the person asks for that.
@MainActor
@Observable
final class ConditionsMonitor {
    private(set) var current = DeviceConditions(online: true, metered: false, constrained: false, charging: true)
    /// Called on the main thread whenever `current` changes.
    var onChange: (() -> Void)?

    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "siphon.conditions")
    private var started = false
    #if os(macOS)
    private var powerTimer: Timer?
    #endif

    func start() {
        guard !started else { return }
        started = true
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            let metered = path.isExpensive
            let constrained = path.isConstrained
            Task { @MainActor in self?.update(online: online, metered: metered, constrained: constrained) }
        }
        monitor.start(queue: queue)
        #if os(iOS)
        UIDevice.current.isBatteryMonitoringEnabled = true
        NotificationCenter.default.addObserver(forName: UIDevice.batteryStateDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.updatePower() }
        }
        #else
        // macOS has no simple notification without a run-loop source; a slow poll is plenty for "on the charger".
        powerTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.updatePower() }
        }
        #endif
        updatePower()
    }

    private func update(online: Bool? = nil, metered: Bool? = nil, constrained: Bool? = nil, charging: Bool? = nil) {
        var next = current
        if let online { next.online = online }
        if let metered { next.metered = metered }
        if let constrained { next.constrained = constrained }
        if let charging { next.charging = charging }
        guard next != current else { return }
        current = next
        Log.info("Conditions: \(next.online ? "online" : "offline")\(next.metered ? ", metered" : "")\(next.constrained ? ", low data" : "")\(next.charging ? ", charging" : ", on battery")")
        onChange?()
    }

    private func updatePower() {
        #if os(iOS)
        let state = UIDevice.current.batteryState
        // The simulator reports .unknown: treat it, like a Mac on mains power, as charging.
        update(charging: state == .charging || state == .full || state == .unknown)
        #else
        update(charging: ConditionsMonitor.onMains())
        #endif
    }

    #if os(macOS)
    nonisolated static func onMains() -> Bool {
        guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let type = IOPSGetProvidingPowerSourceType(info)?.takeUnretainedValue() as String? else { return true }
        return type != kIOPMBatteryPowerKey
    }
    #endif
}
