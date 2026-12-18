# Read actual Folio palette declarations. System dialogs, images and custom ink
# need a separate visual review. Decorative rules are not text backgrounds.
Dir.chdir(File.expand_path("..", __dir__))
def luminance(hex)
  rgb = hex.scan(/../).map do |byte|
    c = byte.to_i(16) / 255.0
    c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055)**2.4
  end
  rgb.zip([0.2126, 0.7152, 0.0722]).sum { |c, weight| c * weight }
end

def check(platform, colors, foregrounds, backgrounds)
  %w[light dark].each_with_index do |mode, index|
    ratios = foregrounds.product(backgrounds).map do |fg,bg|
      low,high = [fg,bg].map { |k| luminance(colors.fetch(k).fetch(index)) }.sort
      [(high + 0.05) / (low + 0.05), fg, bg]
    end
    ratio,fg,bg = ratios.min
    puts "%s %s, %d pairs, minimum %.3f (%s on %s)" % [platform,mode,ratios.length,ratio,fg,bg]
    abort "Text contrast below 4.5" if ratio < 4.5
  end
end

mac = File.read("app-desktop/src/main/kotlin/studio/folio/desktop/Design.kt")
tablet = File.read("app-android/src/main/kotlin/studio/folio/tablet/Controls.kt")
desktop = mac.scan(/val (\w+) get\(\) = tone\(0x(\h{6}), 0x(\h{6})\)/).map { |n,a,b| [n,[a,b]] }.to_h
android = tablet.scan(/val (\w+) = if \(night\) 0xff(\h{6})\.toInt\(\) else 0xff(\h{6})/).map { |n,a,b| [n,[b,a]] }.to_h
check("Android",android,%w[ink soft accent warn],%w[paper desk selected surface])
check("Mac",desktop,%w[ink sub accent ochre],%w[paper desk mint hover])
check("Mac section headings",desktop,%w[faint],%w[paper desk])
