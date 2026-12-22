import SwiftUI
import AVFoundation
import VideoToolbox
import SiphonCore
#if os(iOS)
import UIKit
typealias PlatformImage = UIImage
#else
import AppKit
typealias PlatformImage = NSImage
#endif

extension Image {
    init(platformImage: PlatformImage) {
        #if os(iOS)
        self.init(uiImage: platformImage)
        #else
        self.init(nsImage: platformImage)
        #endif
    }
}

enum Device {
    static var isPhone: Bool {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .phone
        #else
        return false
        #endif
    }

    /// Whether mobile data settings make sense here.
    static var hasCellular: Bool {
        #if os(iOS)
        return true
        #else
        return false
        #endif
    }

    static var deviceClass: String {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .pad ? "tablet" : "phone"
        #else
        return "desktop"
        #endif
    }

    static var platform: String {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .pad ? "iPadOS" : "iOS"
        #else
        return "macOS"
        #endif
    }

    static var model: String {
        #if os(iOS)
        return UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
        #else
        return "Mac"
        #endif
    }

    static var name: String {
        #if os(iOS)
        return UIDevice.current.name
        #else
        return Host.current().localizedName ?? "Mac"
        #endif
    }

    static var osVersion: String {
        let v = ProcessInfo.processInfo.operatingSystemVersion
        return "\(v.majorVersion).\(v.minorVersion).\(v.patchVersion)"
    }

    static var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0"
    }

    /// A random id for this install, kept for its lifetime; Plex lists devices by it.
    static var clientIdentifier: String {
        let key = "clientIdentifier"
        if let id = UserDefaults.standard.string(forKey: key) { return id }
        let id = UUID().uuidString.lowercased()
        UserDefaults.standard.set(id, forKey: key)
        return id
    }

    static var clientInfo: ClientInfo {
        ClientInfo(version: appVersion, identifier: clientIdentifier, platform: platform, platformVersion: osVersion,
                   device: model, deviceName: name)
    }

    @MainActor static var hasHDRDisplay: Bool {
        #if os(iOS)
        return UIScreen.main.potentialEDRHeadroom > 1.0
        #else
        return (NSScreen.screens.map { $0.maximumPotentialExtendedDynamicRangeColorComponentValue }.max() ?? 1) > 1.0
        #endif
    }
}

/// What this device's two players can play, measured where the system says so (hardware decoders, HDR screen).
enum DeviceProfile {
    @MainActor static func current() -> DeviceCaps {
        let hdr = Device.hasHDRDisplay
        func hw(_ codec: CMVideoCodecType) -> Bool { VTIsHardwareDecodeSupported(codec) }
        let big = Device.deviceClass == "desktop" ? (8192, 4320) : (4096, 2304)
        var hardware: [VideoDecoder] = [VideoDecoder(codec: "h264", hardware: true, maxWidth: big.0, maxHeight: big.1, maxBitDepth: 8)]
        if hw(kCMVideoCodecType_HEVC) {
            hardware.append(VideoDecoder(codec: "hevc", hardware: true, maxWidth: big.0, maxHeight: big.1, maxBitDepth: 10))
        }
        if hw(kCMVideoCodecType_AV1) {
            hardware.append(VideoDecoder(codec: "av1", hardware: true, maxWidth: big.0, maxHeight: big.1, maxBitDepth: 10))
        }
        if hw(kCMVideoCodecType_VP9) {
            hardware.append(VideoDecoder(codec: "vp9", hardware: true, maxWidth: big.0, maxHeight: big.1, maxBitDepth: 10))
        }
        let dv = hdr && hw(kCMVideoCodecType_HEVC) ? [5, 8] : []
        let native = EngineCaps(name: "native", containers: ["mp4", "mov", "m4v"],
                                video: hardware.filter { $0.codec != "vp9" },
                                softwareVideo: [], audio: ["aac", "ac3", "eac3", "alac", "mp3", "flac", "pcm", "opus"],
                                subtitles: ["mov_text"], dolbyVisionProfiles: dv, toneMapsHdr: true)
        let mpv = EngineCaps(name: "mpv", containers: ["*"], video: hardware, softwareVideo: ["*"], audio: ["*"], subtitles: ["*"],
                             dolbyVisionProfiles: dv, toneMapsHdr: true)
        return DeviceCaps(deviceClass: Device.deviceClass, hdrDisplay: hdr,
                          softwareBudget: Spec.softwareBudget[Device.deviceClass] ?? 62_208_000, engines: [native, mpv])
    }
}

extension View {
    /// A compact navigation title on iPhone and iPad; the Mac has no such mode.
    @ViewBuilder func inlineTitle() -> some View {
        #if os(iOS)
        self.navigationBarTitleDisplayMode(.inline)
        #else
        self
        #endif
    }
}
