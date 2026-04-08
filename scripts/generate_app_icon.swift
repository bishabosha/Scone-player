import AppKit
import CoreGraphics
import Foundation

let fileManager = FileManager.default
let root = URL(fileURLWithPath: fileManager.currentDirectoryPath)
let publicDir = root.appendingPathComponent("public", isDirectory: true)
let outputPng = publicDir.appendingPathComponent("icon.png")

try fileManager.createDirectory(at: publicDir, withIntermediateDirectories: true)

func color(_ red: CGFloat, _ green: CGFloat, _ blue: CGFloat, _ alpha: CGFloat = 1.0) -> NSColor {
  NSColor(calibratedRed: red / 255.0, green: green / 255.0, blue: blue / 255.0, alpha: alpha)
}

func roundedRect(_ rect: NSRect, radius: CGFloat) -> NSBezierPath {
  NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius)
}

func drawIcon(size: CGFloat) -> NSImage {
  let image = NSImage(size: NSSize(width: size, height: size))
  image.lockFocus()

  NSGraphicsContext.current?.imageInterpolation = .high

  let canvas = NSRect(x: 0, y: 0, width: size, height: size)
  NSColor.clear.setFill()
  canvas.fill()

  let outerInset = size * 0.06
  let outerRect = canvas.insetBy(dx: outerInset, dy: outerInset)
  let outerRadius = size * 0.23
  let outerPath = roundedRect(outerRect, radius: outerRadius)

  let shadow = NSShadow()
  shadow.shadowColor = color(0, 0, 0, 0.24)
  shadow.shadowOffset = NSSize(width: 0, height: -size * 0.022)
  shadow.shadowBlurRadius = size * 0.045
  shadow.set()

  let baseGradient = NSGradient(colors: [
    color(72, 76, 84),
    color(56, 60, 67),
    color(41, 44, 50)
  ])!
  baseGradient.draw(in: outerPath, angle: 90)

  NSGraphicsContext.saveGraphicsState()
  outerPath.addClip()

  let glowRect = NSRect(
    x: outerRect.minX + size * 0.08,
    y: outerRect.minY + outerRect.height * 0.46,
    width: outerRect.width - size * 0.16,
    height: outerRect.height * 0.32
  )
  let glowPath = NSBezierPath(ovalIn: glowRect)
  color(125, 165, 220, 0.035).setFill()
  glowPath.fill()

  let highlightPath = roundedRect(
    NSRect(
      x: outerRect.minX + size * 0.022,
      y: outerRect.midY + size * 0.14,
      width: outerRect.width - size * 0.044,
      height: outerRect.height * 0.18
    ),
    radius: outerRadius * 0.78
  )
  let highlightGradient = NSGradient(colors: [
    color(255, 255, 255, 0.11),
    color(255, 255, 255, 0.024),
    color(255, 255, 255, 0.0)
  ])!
  highlightGradient.draw(in: highlightPath, angle: 90)
  NSGraphicsContext.restoreGraphicsState()

  color(255, 255, 255, 0.12).setStroke()
  outerPath.lineWidth = max(1, size * 0.009)
  outerPath.stroke()

  let innerInset = size * 0.13
  let innerRect = canvas.insetBy(dx: innerInset, dy: innerInset)
  let innerPath = roundedRect(innerRect, radius: size * 0.15)
  let innerGradient = NSGradient(colors: [
    color(28, 30, 35, 0.985),
    color(16, 18, 22, 0.995)
  ])!
  innerGradient.draw(in: innerPath, angle: 90)

  color(255, 255, 255, 0.045).setStroke()
  innerPath.lineWidth = max(1, size * 0.006)
  innerPath.stroke()

  let ringRect = innerRect.insetBy(dx: size * 0.095, dy: size * 0.095)
  let ringPath = roundedRect(ringRect, radius: size * 0.11)
  color(255, 255, 255, 0.085).setStroke()
  ringPath.lineWidth = max(1, size * 0.011)
  ringPath.stroke()

  let centerX = size * 0.498
  let centerY = size * 0.50
  let triangleWidth = size * 0.31
  let triangleHeight = size * 0.255
  let triangleLeft = centerX - triangleWidth * 0.37
  let trianglePoint = centerX + triangleWidth * 0.63
  let triangleTop = centerY + triangleHeight * 0.5
  let triangleBottom = centerY - triangleHeight * 0.5

  let triangle = NSBezierPath()
  triangle.move(to: NSPoint(x: triangleLeft, y: triangleBottom))
  triangle.line(to: NSPoint(x: triangleLeft, y: triangleTop))
  triangle.line(to: NSPoint(x: trianglePoint, y: centerY))
  triangle.close()

  let triangleGlowRect = NSRect(
    x: centerX - size * 0.18,
    y: centerY - size * 0.17,
    width: size * 0.36,
    height: size * 0.34
  )
  let triangleGlow = NSBezierPath(ovalIn: triangleGlowRect)
  color(72, 168, 255, 0.12).setFill()
  triangleGlow.fill()

  let triangleInnerGlowRect = NSRect(
    x: centerX - size * 0.125,
    y: centerY - size * 0.118,
    width: size * 0.25,
    height: size * 0.236
  )
  let triangleInnerGlow = NSBezierPath(ovalIn: triangleInnerGlowRect)
  color(146, 206, 255, 0.09).setFill()
  triangleInnerGlow.fill()

  NSGraphicsContext.saveGraphicsState()
  let triangleShadow = NSShadow()
  triangleShadow.shadowColor = color(0, 0, 0, 0.24)
  triangleShadow.shadowOffset = NSSize(width: 0, height: -size * 0.008)
  triangleShadow.shadowBlurRadius = size * 0.022
  triangleShadow.set()
  let accentGradient = NSGradient(colors: [
    color(242, 248, 255),
    color(166, 216, 255),
    color(56, 154, 255)
  ])!
  accentGradient.draw(in: triangle, angle: 0)
  NSGraphicsContext.restoreGraphicsState()

  color(255, 255, 255, 0.24).setStroke()
  triangle.lineWidth = max(1, size * 0.006)
  triangle.stroke()

  let cutInset = size * 0.022
  let cutRect = NSRect(
    x: triangleLeft + cutInset,
    y: triangleBottom + cutInset,
    width: (trianglePoint - triangleLeft) * 0.49,
    height: (triangleTop - triangleBottom) - cutInset * 2
  )
  let cutPath = NSBezierPath()
  cutPath.move(to: NSPoint(x: cutRect.minX, y: cutRect.minY))
  cutPath.line(to: NSPoint(x: cutRect.minX, y: cutRect.maxY))
  cutPath.line(to: NSPoint(x: cutRect.maxX, y: cutRect.midY))
  cutPath.close()
  color(255, 255, 255, 0.12).setFill()
  cutPath.fill()

  image.unlockFocus()
  return image
}

func writePng(image: NSImage, to url: URL) throws {
  guard
    let tiffData = image.tiffRepresentation,
    let bitmap = NSBitmapImageRep(data: tiffData),
    let png = bitmap.representation(using: .png, properties: [:])
  else {
    throw NSError(domain: "generate_app_icon", code: 1, userInfo: [NSLocalizedDescriptionKey: "Failed to encode PNG"])
  }
  try png.write(to: url)
}

let master = drawIcon(size: 1024)
try writePng(image: master, to: outputPng)

print("Generated icon assets in \(publicDir.path)")
