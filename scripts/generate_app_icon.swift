import AppKit
import CoreGraphics
import Foundation

let fileManager = FileManager.default
let root = URL(fileURLWithPath: fileManager.currentDirectoryPath)
let publicDir = root.appendingPathComponent("public", isDirectory: true)
let docsDir = root.appendingPathComponent("docs", isDirectory: true)
let outputPng = publicDir.appendingPathComponent("icon.png")
let outputReadmeWebp = docsDir.appendingPathComponent("icon-readme.webp")
let appIconSize: CGFloat = 2048
let readmeIconSize = 512

try fileManager.createDirectory(at: publicDir, withIntermediateDirectories: true)
try fileManager.createDirectory(at: docsDir, withIntermediateDirectories: true)

func color(_ red: CGFloat, _ green: CGFloat, _ blue: CGFloat, _ alpha: CGFloat = 1.0) -> NSColor {
  NSColor(calibratedRed: red / 255.0, green: green / 255.0, blue: blue / 255.0, alpha: alpha)
}

func roundedRect(_ rect: NSRect, radius: CGFloat) -> NSBezierPath {
  NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius)
}

func oval(_ rect: NSRect) -> NSBezierPath {
  NSBezierPath(ovalIn: rect)
}

func drawGradient(in path: NSBezierPath, colors: [NSColor], angle: CGFloat) {
  NSGradient(colors: colors)!.draw(in: path, angle: angle)
}

func pseudoRandom(_ seed: CGFloat) -> CGFloat {
  let value = sin(seed * 12.9898 + 78.233) * 43758.5453
  return value - floor(value)
}

func drawSpeckles(clippedTo path: NSBezierPath, in rect: NSRect, color: NSColor) {
  let speckles: [(CGFloat, CGFloat, CGFloat, CGFloat)] = [
    (0.26, 0.72, 0.022, 0.80),
    (0.36, 0.62, 0.017, 0.92),
    (0.48, 0.77, 0.016, 0.88),
    (0.60, 0.64, 0.02, 0.82),
    (0.72, 0.78, 0.015, 0.90),
    (0.79, 0.60, 0.018, 0.84)
  ]

  NSGraphicsContext.saveGraphicsState()
  path.addClip()
  for (x, y, w, h) in speckles {
    let dotRect = NSRect(
      x: rect.minX + rect.width * x - rect.width * w / 2,
      y: rect.minY + rect.height * y - rect.height * w * h / 2,
      width: rect.width * w,
      height: rect.height * w * h
    )
    color.setFill()
    oval(dotRect).fill()
  }
  NSGraphicsContext.restoreGraphicsState()
}

func drawGrain(clippedTo path: NSBezierPath, in rect: NSRect, count: Int, alpha: CGFloat) {
  NSGraphicsContext.saveGraphicsState()
  path.addClip()
  for index in 0..<count {
    let seed = CGFloat(index + 1)
    let x = rect.minX + rect.width * pseudoRandom(seed * 1.13)
    let y = rect.minY + rect.height * pseudoRandom(seed * 2.71)
    let diameter = rect.width * (0.0007 + pseudoRandom(seed * 3.97) * 0.0018)
    let tone = pseudoRandom(seed * 5.41)
    let tint: NSColor
    if tone > 0.52 {
      tint = color(255, 255, 255, alpha * (0.22 + tone * 0.18))
    } else {
      tint = color(24, 18, 12, alpha * (0.18 + (1.0 - tone) * 0.22))
    }
    tint.setFill()
    oval(NSRect(x: x, y: y, width: diameter, height: diameter)).fill()
  }
  NSGraphicsContext.restoreGraphicsState()
}

func jamBlobPath(in rect: NSRect) -> NSBezierPath {
  let path = NSBezierPath()
  path.move(to: NSPoint(x: rect.minX + rect.width * 0.03, y: rect.midY))
  path.curve(
    to: NSPoint(x: rect.minX + rect.width * 0.16, y: rect.maxY - rect.height * 0.10),
    controlPoint1: NSPoint(x: rect.minX + rect.width * 0.01, y: rect.maxY - rect.height * 0.04),
    controlPoint2: NSPoint(x: rect.minX + rect.width * 0.08, y: rect.maxY + rect.height * 0.02)
  )
  path.curve(
    to: NSPoint(x: rect.midX, y: rect.maxY),
    controlPoint1: NSPoint(x: rect.minX + rect.width * 0.26, y: rect.maxY - rect.height * 0.02),
    controlPoint2: NSPoint(x: rect.midX - rect.width * 0.10, y: rect.maxY + rect.height * 0.05)
  )
  path.curve(
    to: NSPoint(x: rect.maxX - rect.width * 0.16, y: rect.maxY - rect.height * 0.09),
    controlPoint1: NSPoint(x: rect.midX + rect.width * 0.12, y: rect.maxY - rect.height * 0.02),
    controlPoint2: NSPoint(x: rect.maxX - rect.width * 0.26, y: rect.maxY + rect.height * 0.02)
  )
  path.curve(
    to: NSPoint(x: rect.maxX, y: rect.midY + rect.height * 0.04),
    controlPoint1: NSPoint(x: rect.maxX - rect.width * 0.04, y: rect.maxY - rect.height * 0.02),
    controlPoint2: NSPoint(x: rect.maxX + rect.width * 0.01, y: rect.midY + rect.height * 0.18)
  )
  path.curve(
    to: NSPoint(x: rect.maxX - rect.width * 0.09, y: rect.minY + rect.height * 0.16),
    controlPoint1: NSPoint(x: rect.maxX - rect.width * 0.01, y: rect.minY + rect.height * 0.30),
    controlPoint2: NSPoint(x: rect.maxX - rect.width * 0.03, y: rect.minY + rect.height * 0.12)
  )
  path.curve(
    to: NSPoint(x: rect.midX + rect.width * 0.12, y: rect.minY + rect.height * 0.10),
    controlPoint1: NSPoint(x: rect.maxX - rect.width * 0.18, y: rect.minY + rect.height * 0.08),
    controlPoint2: NSPoint(x: rect.midX + rect.width * 0.20, y: rect.minY + rect.height * 0.01)
  )
  path.curve(
    to: NSPoint(x: rect.midX - rect.width * 0.08, y: rect.minY + rect.height * 0.18),
    controlPoint1: NSPoint(x: rect.midX + rect.width * 0.03, y: rect.minY + rect.height * 0.15),
    controlPoint2: NSPoint(x: rect.midX - rect.width * 0.01, y: rect.minY + rect.height * 0.28)
  )
  path.curve(
    to: NSPoint(x: rect.minX + rect.width * 0.06, y: rect.minY + rect.height * 0.20),
    controlPoint1: NSPoint(x: rect.minX + rect.width * 0.20, y: rect.minY + rect.height * 0.04),
    controlPoint2: NSPoint(x: rect.minX + rect.width * 0.10, y: rect.minY + rect.height * 0.12)
  )
  path.curve(
    to: NSPoint(x: rect.minX + rect.width * 0.03, y: rect.midY),
    controlPoint1: NSPoint(x: rect.minX, y: rect.minY + rect.height * 0.26),
    controlPoint2: NSPoint(x: rect.minX + rect.width * 0.01, y: rect.midY - rect.height * 0.08)
  )
  path.close()
  return path
}

func drawIcon(size: CGFloat) -> NSImage {
  let image = NSImage(size: NSSize(width: size, height: size))
  image.lockFocus()
  NSGraphicsContext.current?.imageInterpolation = .high

  let canvas = NSRect(x: 0, y: 0, width: size, height: size)
  NSColor.clear.setFill()
  canvas.fill()

  let tileRect = canvas.insetBy(dx: size * 0.06, dy: size * 0.06)
  let tilePath = roundedRect(tileRect, radius: size * 0.23)

  let tileShadow = NSShadow()
  tileShadow.shadowColor = color(0, 0, 0, 0.23)
  tileShadow.shadowOffset = NSSize(width: 0, height: -size * 0.02)
  tileShadow.shadowBlurRadius = size * 0.045
  tileShadow.set()

  drawGradient(
    in: tilePath,
    colors: [
      color(74, 113, 102),
      color(56, 90, 81),
      color(40, 69, 62),
      color(28, 51, 46),
      color(20, 37, 33)
    ],
    angle: 90
  )

  NSGraphicsContext.saveGraphicsState()
  tilePath.addClip()
  drawGradient(
    in: oval(
      NSRect(
        x: tileRect.minX + size * 0.12,
        y: tileRect.midY + size * 0.08,
        width: tileRect.width * 0.40,
        height: tileRect.height * 0.22
      )
    ),
    colors: [
      color(235, 255, 246, 0.07),
      color(235, 255, 246, 0.02),
      color(235, 255, 246, 0.0)
    ],
    angle: 35
  )
  NSGraphicsContext.restoreGraphicsState()

  drawGrain(clippedTo: tilePath, in: tileRect, count: 5200, alpha: 0.05)

  color(255, 255, 255, 0.14).setStroke()
  tilePath.lineWidth = max(1, size * 0.009)
  tilePath.stroke()

  let shadowRect = NSRect(
    x: size * 0.16,
    y: size * 0.20,
    width: size * 0.68,
    height: size * 0.11
  )
  color(10, 18, 16, 0.23).setFill()
  oval(shadowRect).fill()

  let sconeRect = NSRect(
    x: size * 0.135,
    y: size * 0.265,
    width: size * 0.73,
    height: size * 0.34
  )
  let sconePath = roundedRect(sconeRect, radius: sconeRect.height * 0.48)

  let sconeShadow = NSShadow()
  sconeShadow.shadowColor = color(26, 15, 5, 0.28)
  sconeShadow.shadowOffset = NSSize(width: 0, height: -size * 0.02)
  sconeShadow.shadowBlurRadius = size * 0.03
  NSGraphicsContext.saveGraphicsState()
  sconeShadow.set()
  drawGradient(
    in: sconePath,
    colors: [
      color(249, 221, 154),
      color(247, 214, 141),
      color(244, 205, 126),
      color(226, 175, 94),
      color(194, 139, 71),
      color(154, 102, 50)
    ],
    angle: 92
  )
  NSGraphicsContext.restoreGraphicsState()

  color(149, 101, 50, 0.46).setStroke()
  sconePath.lineWidth = max(1, size * 0.0055)
  sconePath.stroke()

  drawSpeckles(clippedTo: sconePath, in: sconeRect, color: color(168, 110, 50, 0.23))

  NSGraphicsContext.saveGraphicsState()
  sconePath.addClip()
  drawGradient(
    in: oval(
      NSRect(
        x: sconeRect.minX + size * 0.08,
        y: sconeRect.midY + size * 0.08,
        width: sconeRect.width * 0.62,
        height: sconeRect.height * 0.26
      )
    ),
    colors: [
      color(255, 247, 216, 0.28),
      color(255, 247, 216, 0.10),
      color(255, 247, 216, 0.0)
    ],
    angle: 90
  )

  drawGradient(
    in: sconePath,
    colors: [
      color(124, 74, 32, 0.0),
      color(124, 74, 32, 0.0),
      color(124, 74, 32, 0.10)
    ],
    angle: 90
  )

  drawGradient(
    in: sconePath,
    colors: [
      color(141, 87, 39, 0.07),
      color(141, 87, 39, 0.0),
      color(141, 87, 39, 0.07)
    ],
    angle: 0
  )

  let crumbGlowRect = NSRect(
    x: sconeRect.minX + size * 0.09,
    y: sconeRect.minY + size * 0.04,
    width: sconeRect.width * 0.50,
    height: sconeRect.height * 0.18
  )
  drawGradient(
    in: oval(crumbGlowRect),
    colors: [
      color(255, 243, 212, 0.10),
      color(255, 242, 209, 0.0)
    ],
    angle: 0
  )

  let topBakeRect = NSRect(
    x: sconeRect.minX + size * 0.03,
    y: sconeRect.minY + sconeRect.height * 0.45,
    width: sconeRect.width - size * 0.08,
    height: sconeRect.height * 0.42
  )
  drawGradient(
    in: oval(topBakeRect),
    colors: [
      color(255, 234, 172, 0.12),
      color(227, 171, 88, 0.08),
      color(191, 132, 62, 0.0)
    ],
    angle: 90
  )

  NSGraphicsContext.restoreGraphicsState()

  drawGrain(clippedTo: sconePath, in: sconeRect, count: 1600, alpha: 0.024)

  let jamRect = NSRect(
    x: size * 0.19,
    y: size * 0.420,
    width: size * 0.62,
    height: size * 0.155
  )
  let jamBase = jamBlobPath(in: jamRect)
  drawGradient(
    in: jamBase,
    colors: [
      color(220, 58, 90),
      color(188, 28, 60),
      color(137, 16, 45),
      color(98, 10, 32)
    ],
    angle: 92
  )

  let jamPools = [
    NSRect(x: size * 0.235, y: size * 0.446, width: size * 0.14, height: size * 0.10),
    NSRect(x: size * 0.390, y: size * 0.458, width: size * 0.21, height: size * 0.112),
    NSRect(x: size * 0.605, y: size * 0.446, width: size * 0.14, height: size * 0.10)
  ]
  for pool in jamPools {
    drawGradient(
      in: oval(pool),
      colors: [
        color(224, 71, 104, 0.90),
        color(171, 23, 53, 0.82),
        color(125, 13, 39, 0.74)
      ],
      angle: 90
    )
  }

  NSGraphicsContext.saveGraphicsState()
  jamBase.addClip()
  drawGradient(
    in: oval(
      NSRect(
        x: jamRect.minX + size * 0.02,
        y: jamRect.midY - size * 0.002,
        width: jamRect.width * 0.82,
        height: jamRect.height * 0.52
      )
    ),
    colors: [
      color(248, 148, 174, 0.16),
      color(248, 148, 174, 0.0)
    ],
    angle: 0
  )
  drawGradient(
    in: oval(
      NSRect(
        x: jamRect.minX + size * 0.03,
        y: jamRect.minY + size * 0.002,
        width: jamRect.width * 0.90,
        height: jamRect.height * 0.32
      )
    ),
    colors: [
      color(92, 6, 24, 0.20),
      color(92, 6, 24, 0.0)
    ],
    angle: 90
  )
  NSGraphicsContext.restoreGraphicsState()

  let jamGloss = roundedRect(
    NSRect(
      x: size * 0.255,
      y: size * 0.478,
      width: size * 0.49,
      height: size * 0.031
    ),
    radius: size * 0.012
  )
  drawGradient(
    in: jamGloss,
    colors: [
      color(255, 244, 247, 0.36),
      color(255, 244, 247, 0.08),
      color(255, 244, 247, 0.0)
    ],
    angle: 90
  )

  drawGradient(
    in: oval(
      NSRect(
        x: size * 0.330,
        y: size * 0.489,
        width: size * 0.33,
        height: size * 0.034
      )
    ),
    colors: [
      color(255, 239, 244, 0.22),
      color(255, 239, 244, 0.0)
    ],
    angle: 0
  )

  color(255, 216, 227, 0.50).setFill()
  oval(NSRect(x: size * 0.280, y: size * 0.486, width: size * 0.12, height: size * 0.026)).fill()
  oval(NSRect(x: size * 0.445, y: size * 0.478, width: size * 0.09, height: size * 0.022)).fill()
  oval(NSRect(x: size * 0.600, y: size * 0.486, width: size * 0.12, height: size * 0.026)).fill()

  drawGrain(clippedTo: jamBase, in: jamRect, count: 120, alpha: 0.020)

  let creamShadow = NSShadow()
  creamShadow.shadowColor = color(110, 79, 49, 0.16)
  creamShadow.shadowOffset = NSSize(width: 0, height: -size * 0.008)
  creamShadow.shadowBlurRadius = size * 0.014
  let creamBase = roundedRect(
    NSRect(
      x: size * 0.21,
      y: size * 0.470,
      width: size * 0.57,
      height: size * 0.123
    ),
    radius: size * 0.058
  )
  NSGraphicsContext.saveGraphicsState()
  creamShadow.set()
  drawGradient(
    in: creamBase,
    colors: [
      color(255, 252, 246),
      color(251, 245, 236),
      color(240, 231, 216),
      color(224, 212, 194)
    ],
    angle: 92
  )
  NSGraphicsContext.restoreGraphicsState()

  let creamPuffs = [
    NSRect(x: size * 0.22, y: size * 0.490, width: size * 0.16, height: size * 0.10),
    NSRect(x: size * 0.355, y: size * 0.520, width: size * 0.18, height: size * 0.115),
    NSRect(x: size * 0.49, y: size * 0.520, width: size * 0.18, height: size * 0.115),
    NSRect(x: size * 0.625, y: size * 0.490, width: size * 0.16, height: size * 0.10),
    NSRect(x: size * 0.285, y: size * 0.462, width: size * 0.39, height: size * 0.082)
  ]
  for puff in creamPuffs {
    NSGraphicsContext.saveGraphicsState()
    creamShadow.set()
    let puffPath = oval(puff)
    drawGradient(
      in: puffPath,
      colors: [
        color(255, 252, 246),
        color(251, 245, 236),
        color(239, 230, 214),
        color(223, 211, 192)
      ],
      angle: 92
    )
    NSGraphicsContext.restoreGraphicsState()
  }

  color(255, 255, 255, 0.34).setFill()
  roundedRect(
    NSRect(
      x: size * 0.29,
      y: size * 0.560,
      width: size * 0.14,
      height: size * 0.020
    ),
    radius: size * 0.009
  ).fill()
  oval(NSRect(x: size * 0.445, y: size * 0.580, width: size * 0.12, height: size * 0.024)).fill()
  roundedRect(
    NSRect(
      x: size * 0.585,
      y: size * 0.560,
      width: size * 0.14,
      height: size * 0.020
    ),
    radius: size * 0.009
  ).fill()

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

func writeReadmeWebp(from sourceURL: URL, to outputURL: URL) throws {
  let process = Process()
  process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
  process.arguments = [
    "cwebp",
    "-resize",
    "\(readmeIconSize)",
    "\(readmeIconSize)",
    "-q",
    "85",
    "-m",
    "6",
    sourceURL.path,
    "-o",
    outputURL.path
  ]

  let output = Pipe()
  process.standardOutput = output
  process.standardError = output

  try process.run()
  process.waitUntilExit()

  let outputData = output.fileHandleForReading.readDataToEndOfFile()
  let outputText = String(data: outputData, encoding: .utf8)?
    .trimmingCharacters(in: .whitespacesAndNewlines)

  if process.terminationStatus != 0 {
    let details = outputText.map { "\n\n\($0)" } ?? ""
    throw NSError(
      domain: "generate_app_icon",
      code: Int(process.terminationStatus),
      userInfo: [
        NSLocalizedDescriptionKey: "Failed to encode README WebP icon. Install cwebp and make sure it is on PATH.\(details)"
      ]
    )
  }
}

let master = drawIcon(size: appIconSize)
try writePng(image: master, to: outputPng)
try writeReadmeWebp(from: outputPng, to: outputReadmeWebp)

print("Generated app icon: \(outputPng.path)")
print("Generated README icon: \(outputReadmeWebp.path)")
