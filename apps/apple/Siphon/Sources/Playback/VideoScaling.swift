import AVFoundation
import CoreGraphics
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// How the picture sits on the screen, as in Plex: the whole picture with bars, filling the screen by trimming the
/// edges, or filling it by changing the picture's shape.
enum VideoScaling: String, CaseIterable, Identifiable {
    case fit, fill, stretch

    var id: String { rawValue }

    var label: String {
        switch self {
        case .fit: return "Fit"
        case .fill: return "Fill"
        case .stretch: return "Stretch"
        }
    }

    var detail: String {
        switch self {
        case .fit: return "The whole picture, with black bars"
        case .fill: return "Fills the screen, trimming the edges"
        case .stretch: return "Fills the screen, changing the shape"
        }
    }

    var icon: String {
        switch self {
        case .fit: return "arrow.down.right.and.arrow.up.left"
        case .fill: return "arrow.up.left.and.arrow.down.right"
        case .stretch: return "arrow.left.and.right"
        }
    }

    var videoGravity: AVLayerVideoGravity {
        switch self {
        case .fit: return .resizeAspect
        case .fill: return .resizeAspectFill
        case .stretch: return .resize
        }
    }

    /// The remembered choice (Settings › Playback › Picture, or the last one picked in the player).
    static var saved: VideoScaling { VideoScaling(rawValue: UserDefaults.standard.string(forKey: "videoScaling") ?? "") ?? .fit }

    /// Horizontal and vertical scale that put a picture of `canvas` size into `bounds` in this mode.
    func scale(canvas: CGSize, into bounds: CGSize) -> (CGFloat, CGFloat) {
        guard canvas.width > 0, canvas.height > 0, bounds.width > 0, bounds.height > 0 else { return (1, 1) }
        let sx = bounds.width / canvas.width, sy = bounds.height / canvas.height
        switch self {
        case .fit: let s = min(sx, sy); return (s, s)
        case .fill: let s = max(sx, sy); return (s, s)
        case .stretch: return (sx, sy)
        }
    }

    /// The canvas mpv draws on, in points: the picture's own shape, as large as the screen's longer side. It never
    /// changes while playing (MPVKit's mpv only reads its size when a video starts), and the layer is scaled to the
    /// view instead, so turning the device can't leave the picture at the old size.
    static func canvas(aspect: Double) -> CGSize {
        let a = aspect.isFinite && aspect > 0.2 && aspect < 6 ? aspect : 16.0 / 9.0
        #if os(iOS)
        let side = max(UIScreen.main.bounds.width, UIScreen.main.bounds.height)
        #else
        let frame = NSScreen.main?.frame ?? CGRect(x: 0, y: 0, width: 1920, height: 1080)
        let side = max(frame.width, frame.height)
        #endif
        let size = a >= 1 ? CGSize(width: side, height: side / a) : CGSize(width: side * a, height: side)
        return CGSize(width: size.width.rounded(), height: size.height.rounded())
    }
}
