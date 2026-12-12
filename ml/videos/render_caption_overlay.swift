import AppKit
import CoreGraphics
import Foundation

// Renders native CoreText Indic-shaped transparent 720x900 RGBA PNG overlays for PaySpeak onboarding videos.
// Usage: swift render_caption_overlay.swift <spec.json>

struct OverlayItem: Decodable {
    let outPath: String
    let kind: String          // "caption", "badge_top", "toast_payment", "toast_ledger"
    let text: String
    let subtext: String?
    let accentText: String?
}

struct OverlaySpec: Decodable {
    let width: Int
    let height: Int
    let items: [OverlayItem]
}

func color(_ r: CGFloat, _ g: CGFloat, _ b: CGFloat, _ a: CGFloat = 1.0) -> NSColor {
    NSColor(srgbRed: r / 255.0, green: g / 255.0, blue: b / 255.0, alpha: a)
}

func makeContext(width: Int, height: Int) -> (CGContext, NSBitmapImageRep) {
    let rep = NSBitmapImageRep(
        bitmapDataPlanes: nil,
        pixelsWide: width,
        pixelsHigh: height,
        bitsPerSample: 8,
        samplesPerPixel: 4,
        hasAlpha: true,
        isPlanar: false,
        colorSpaceName: .deviceRGB,
        bytesPerRow: width * 4,
        bitsPerPixel: 32
    )!
    let ctx = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.current = ctx
    ctx.cgContext.setAllowsAntialiasing(true)
    ctx.cgContext.setShouldAntialias(true)
    ctx.cgContext.setShouldSmoothFonts(true)
    return (ctx.cgContext, rep)
}

func savePNG(_ rep: NSBitmapImageRep, to path: String) throws {
    guard let data = rep.representation(using: .png, properties: [:]) else {
        throw NSError(domain: "RenderError", code: 1)
    }
    try data.write(to: URL(fileURLWithPath: path))
}

func drawRoundedRect(_ rect: CGRect, radius: CGFloat, fill: NSColor, stroke: NSColor? = nil, lineWidth: CGFloat = 1.5) {
    let path = NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius)
    fill.setFill()
    path.fill()
    if let stroke = stroke {
        stroke.setStroke()
        path.lineWidth = lineWidth
        path.stroke()
    }
}

func renderItem(_ item: OverlayItem, width: Int, height: Int) throws {
    let (_, rep) = makeContext(width: width, height: height)
    let w = CGFloat(width)
    let h = CGFloat(height)

    // Note: AppKit NSGraphicsContext origin is bottom-left (y=0 at bottom, y=h at top).
    switch item.kind {
    case "badge_top":
        // Top-left frosted PaySpeak + language badge (y near top)
        let pillRect = CGRect(x: 28, y: h - 78, width: 252, height: 48)
        drawRoundedRect(
            pillRect,
            radius: 24,
            fill: color(11, 19, 43, 0.78),
            stroke: color(52, 211, 153, 0.55),
            lineWidth: 1.5
        )
        // Glowing emerald status dot
        let dotRect = CGRect(x: pillRect.minX + 16, y: pillRect.midY - 6, width: 12, height: 12)
        color(16, 185, 129, 1.0).setFill()
        NSBezierPath(ovalIn: dotRect).fill()

        let attrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 20, weight: .bold),
            .foregroundColor: NSColor.white,
        ]
        let str = NSAttributedString(string: item.text, attributes: attrs)
        str.draw(in: CGRect(x: pillRect.minX + 38, y: pillRect.minY + 10, width: pillRect.width - 48, height: 30))

    case "toast_payment":
        // Scene 2 floating UPI Payment Received glass card (below presenter face, above wave bar)
        let cardW: CGFloat = 460
        let cardH: CGFloat = 104
        let cardRect = CGRect(x: (w - cardW) / 2.0, y: 348, width: cardW, height: cardH)
        drawRoundedRect(
            cardRect,
            radius: 26,
            fill: color(255, 255, 255, 0.95),
            stroke: color(16, 185, 129, 0.85),
            lineWidth: 2.5
        )
        // Emerald check circle
        let iconRect = CGRect(x: cardRect.minX + 20, y: cardRect.midY - 28, width: 56, height: 56)
        color(5, 150, 105, 1.0).setFill()
        NSBezierPath(ovalIn: iconRect).fill()
        let checkAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 30, weight: .heavy),
            .foregroundColor: NSColor.white,
        ]
        NSAttributedString(string: "₹", attributes: checkAttrs)
            .draw(in: CGRect(x: iconRect.minX + 18, y: iconRect.minY + 10, width: 32, height: 38))

        let amtAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 34, weight: .heavy),
            .foregroundColor: color(5, 122, 85, 1.0),
        ]
        NSAttributedString(string: item.text, attributes: amtAttrs)
            .draw(in: CGRect(x: cardRect.minX + 92, y: cardRect.minY + 52, width: cardW - 110, height: 44))

        let subAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 19, weight: .semibold),
            .foregroundColor: color(51, 65, 85, 1.0),
        ]
        NSAttributedString(string: item.subtext ?? "", attributes: subAttrs)
            .draw(in: CGRect(x: cardRect.minX + 92, y: cardRect.minY + 16, width: cardW - 110, height: 32))

    case "toast_ledger":
        // Scene 3 dual Credit + Debit summary glass strip (below presenter face, above wave bar)
        let cardW: CGFloat = 520
        let cardH: CGFloat = 102
        let cardRect = CGRect(x: (w - cardW) / 2.0, y: 348, width: cardW, height: cardH)
        drawRoundedRect(
            cardRect,
            radius: 24,
            fill: color(11, 19, 43, 0.88),
            stroke: color(255, 255, 255, 0.22),
            lineWidth: 1.5
        )
        // Left half: Credit (emerald)
        let halfW = cardW / 2.0
        let crTitleAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 17, weight: .semibold),
            .foregroundColor: color(110, 231, 183, 1.0),
        ]
        let crAmtAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 30, weight: .heavy),
            .foregroundColor: NSColor.white,
        ]
        NSAttributedString(string: item.text, attributes: crTitleAttrs)
            .draw(in: CGRect(x: cardRect.minX + 22, y: cardRect.minY + 62, width: halfW - 30, height: 26))
        NSAttributedString(string: "+₹12,450", attributes: crAmtAttrs)
            .draw(in: CGRect(x: cardRect.minX + 22, y: cardRect.minY + 18, width: halfW - 30, height: 38))

        // Vertical divider
        color(255, 255, 255, 0.22).setFill()
        NSBezierPath(rect: CGRect(x: cardRect.midX - 0.75, y: cardRect.minY + 20, width: 1.5, height: cardH - 40)).fill()

        // Right half: Debit (warm coral)
        let dbTitleAttrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 17, weight: .semibold),
            .foregroundColor: color(253, 164, 175, 1.0),
        ]
        NSAttributedString(string: item.subtext ?? "", attributes: dbTitleAttrs)
            .draw(in: CGRect(x: cardRect.midX + 22, y: cardRect.minY + 62, width: halfW - 30, height: 26))
        NSAttributedString(string: "-₹1,800", attributes: crAmtAttrs)
            .draw(in: CGRect(x: cardRect.midX + 22, y: cardRect.minY + 18, width: halfW - 30, height: 38))

    case "caption":
        // Bottom high-contrast regional subtitle card sitting cleanly ABOVE OnboardingVideoCardView's controls
        // Controls occupy bottom ~135px (y=0..135 in AppKit coords). Place caption pill at y=148..272.
        let padX: CGFloat = 28
        let maxTextW = w - (padX * 2) - 44
        let para = NSMutableParagraphStyle()
        para.alignment = .center
        para.lineBreakMode = .byWordWrapping
        para.lineSpacing = 5

        let font = NSFont.systemFont(ofSize: 27, weight: .bold)
        let shadow = NSShadow()
        shadow.shadowColor = color(0, 0, 0, 0.55)
        shadow.shadowBlurRadius = 4
        shadow.shadowOffset = NSSize(width: 0, height: -2)

        let attrs: [NSAttributedString.Key: Any] = [
            .font: font,
            .foregroundColor: NSColor.white,
            .paragraphStyle: para,
            .shadow: shadow,
        ]
        let attrStr = NSAttributedString(string: item.text, attributes: attrs)
        let bounds = attrStr.boundingRect(
            with: NSSize(width: maxTextW, height: 200),
            options: [.usesLineFragmentOrigin, .usesFontLeading]
        )
        let boxH = max(84, ceil(bounds.height) + 34)
        let boxRect = CGRect(x: padX, y: 148, width: w - padX * 2, height: boxH)
        drawRoundedRect(
            boxRect,
            radius: 22,
            fill: color(11, 19, 43, 0.80),
            stroke: color(52, 211, 153, 0.45),
            lineWidth: 1.5
        )
        let textRect = CGRect(
            x: boxRect.minX + 22,
            y: boxRect.minY + (boxH - ceil(bounds.height)) / 2.0 - 2,
            width: maxTextW,
            height: ceil(bounds.height) + 8
        )
        attrStr.draw(with: textRect, options: [.usesLineFragmentOrigin, .usesFontLeading])

    default:
        break
    }

    try savePNG(rep, to: item.outPath)
}

guard CommandLine.arguments.count >= 2 else {
    fputs("Usage: swift render_caption_overlay.swift <spec.json>\n", stderr)
    exit(1)
}
let specData = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let spec = try JSONDecoder().decode(OverlaySpec.self, from: specData)
for item in spec.items {
    try renderItem(item, width: spec.width, height: spec.height)
}
print("Rendered \(spec.items.count) CoreText Indic overlays cleanly.")
