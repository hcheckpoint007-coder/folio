import AppKit

// Draw at each requested size to keep the serif and dog-ear crisp in Finder.
let output = URL(fileURLWithPath: CommandLine.arguments[1])
for nominal in [16,32,128,256,512] {
    for scale in [1,2] {
        let n = nominal * scale
        let pixels = NSBitmapImageRep(bitmapDataPlanes: nil,pixelsWide: n,pixelsHigh: n,bitsPerSample: 8,
            samplesPerPixel: 4,hasAlpha: true,isPlanar: false,colorSpaceName: .deviceRGB,bytesPerRow: n*4,bitsPerPixel: 32)!
        let context = NSGraphicsContext(bitmapImageRep: pixels)!
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = context
        context.cgContext.scaleBy(x: Double(n)/1024,y: Double(n)/1024)
        let tile = NSBezierPath(roundedRect: NSRect(x: 92,y: 92,width: 840,height: 840),xRadius: 191,yRadius: 191)
        let shadow = NSShadow()
        shadow.shadowOffset = NSSize(width:0,height:-11)
        shadow.shadowBlurRadius = 26; shadow.shadowColor = NSColor.black.withAlphaComponent(0.22)
        NSGraphicsContext.saveGraphicsState()
        shadow.set()
        NSColor(srgbRed:0.09,green:0.404,blue:0.36,alpha:1).setFill()
        tile.fill()
        NSGraphicsContext.restoreGraphicsState()
        let paper = NSColor(srgbRed:1,green:0.996,blue:0.98,alpha:1)
        let letter = NSBezierPath()
        letter.move(to: NSPoint(x:306,y:785))
        letter.line(to: NSPoint(x:726,y:785))
        letter.line(to: NSPoint(x:726,y:653))
        letter.line(to: NSPoint(x:700,y:653))
        letter.curve(to:NSPoint(x:573,y:749),controlPoint1:NSPoint(x:686,y:732),controlPoint2:NSPoint(x:655,y:749))
        letter.line(to:NSPoint(x:475,y:749)); letter.line(to:NSPoint(x:475,y:540))
        letter.line(to:NSPoint(x:553,y:540))
        letter.curve(to:NSPoint(x:625,y:612),controlPoint1:NSPoint(x:606,y:540),controlPoint2:NSPoint(x:613,y:560))
        letter.line(to:NSPoint(x:650,y:612)); letter.line(to:NSPoint(x:650,y:430))
        letter.line(to:NSPoint(x:625,y:430))
        letter.curve(to:NSPoint(x:553,y:503),controlPoint1:NSPoint(x:615,y:493),controlPoint2:NSPoint(x:606,y:503))
        letter.line(to:NSPoint(x:475,y:503));letter.line(to:NSPoint(x:475,y:331))
        letter.curve(to:NSPoint(x:569,y:276),controlPoint1:NSPoint(x:475,y:287),controlPoint2:NSPoint(x:498,y:282))
        letter.line(to:NSPoint(x:569,y:249));letter.line(to:NSPoint(x:303,y:249))
        letter.line(to:NSPoint(x:303,y:276))
        letter.curve(to:NSPoint(x:370,y:331),controlPoint1:NSPoint(x:360,y:282),controlPoint2:NSPoint(x:370,y:289))
        letter.line(to:NSPoint(x:370,y:705))
        letter.curve(to:NSPoint(x:306,y:759),controlPoint1:NSPoint(x:370,y:747),controlPoint2:NSPoint(x:361,y:752))
        letter.close(); paper.setFill(); letter.fill()
        let corner = NSBezierPath()
        corner.move(to:NSPoint(x:606,y:249));corner.line(to:NSPoint(x:762,y:405));corner.line(to:NSPoint(x:762,y:249));corner.close()
        NSColor(srgbRed:0.54,green:0.84,blue:0.74,alpha:1).setFill();corner.fill()
        context.flushGraphics()
        NSGraphicsContext.restoreGraphicsState()
        let filename = "icon_\(nominal)x\(nominal)" + (scale == 2 ? "@2x" : "") + ".png"
        try pixels.representation(using:.png,properties:[:])!.write(to:output.appendingPathComponent(filename))
    }
}
