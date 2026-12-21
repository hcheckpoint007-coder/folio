package studio.folio.tablet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import folio.design.Symbols
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** The instruments as they were agreed, drawn by the agreed code itself in a web view, beside the ones Folio draws. Nothing is loaded from anywhere. */
@RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
internal class PorcelainTest : WindowWalk() {
    private val w = 120
    private val h = 320
    private val scale = 4f

    private fun native(kind: Int, ink: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        b.eraseColor(0xff8a8f99.toInt())
        Canvas(b).apply { translate(w / 2f, 130f); scale(scale, scale); Porcelain.draw(this, kind, ink) }
    }

    @Test fun theInstrumentsAreTheAgreedOnes() = walk {
        var web: WebView? = null
        var loaded = false
        on {
            web = WebView(this).apply { settings.javaScriptEnabled = true; settings.blockNetworkLoads = true; webViewClient = object : WebViewClient() { override fun onPageFinished(v: WebView, u: String?) { loaded = true } } }
            addContentView(web, FrameLayout.LayoutParams(200, 200))
            web!!.loadDataWithBaseURL(null, "<canvas id=c width=$w height=$h></canvas><script>$AGREED</script>", "text/html", "utf-8", null)
        }
        until("the drawing is ready") { loaded }
        val report = StringBuilder()
        for (kind in 0..3) {
            var data: String? = null
            on { web!!.evaluateJavascript("(function(){const e=document.getElementById('c'),c=e.getContext('2d');c.fillStyle='#8a8f99';c.fillRect(0,0,$w,$h);porcelain(c,${w / 2},130,$kind,$scale);return e.toDataURL('image/png')})()") { data = it } }
            until("drawing $kind") { data != null }
            val bytes = Base64.decode(data!!.trim('"').substringAfter(','), Base64.DEFAULT)
            val want = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val ink = if (kind == Porcelain.MARKER) 0xfff7ce49.toInt() else 0xff2456a4.toInt()
            val got = native(kind, ink)
            var sum = 0L
            var far = 0
            for (y in 0 until h) for (x in 0 until w) {
                val a = want.getPixel(x, y); val b = got.getPixel(x, y)
                val d = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))
                sum += d
                if (d > 40) far++
            }
            val mean = sum.toDouble() / (w * h)
            report.append("instrument $kind: mean ${"%.2f".format(mean)} of 255, ${far} of ${w * h} points further than 40\n")
            if (photos) {
                val both = Bitmap.createBitmap(w * 2, h, Bitmap.Config.ARGB_8888)
                Canvas(both).apply { drawBitmap(want, 0f, 0f, null); drawBitmap(got, w.toFloat(), 0f, null) }
                File(ins.targetContext.filesDir, "gallery").apply { mkdirs() }.resolve("e-porcelain-$kind.png").outputStream().use { both.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            assertTrue("$report", mean < 1.5 && far < w * h / 200)
        }
        println("PORCELAIN\n$report")
        on { (web!!.parent as android.view.ViewGroup).removeView(web); web!!.destroy() }
    }

    /** Every sign is inside its grid, says something, and is there at each size it is used in. */
    @Test fun everySignCanBeDrawnAtEverySize() {
        assertEquals(33, Symbols.paths.size)
        for ((name, _) in Symbols.paths) for (size in listOf(16, 20, 24, 28, 45)) {
            val b = Bitmap.createBitmap(size * 2, size * 2, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { translate(size.toFloat(), size.toFloat()); Porcelain.symbol(this, name, size * 1.5f, Color.BLACK) }
            val drawn = (0 until b.width * b.height).filter { Color.alpha(b.getPixel(it % b.width, it / b.width)) > 127 }
            assertTrue("$name at $size shows ${drawn.size} points", drawn.size > size * 2)
            assertTrue("$name at $size stays inside", drawn.none { it % b.width == 0 || it % b.width == b.width - 1 || it / b.width == 0 || it / b.width == b.height - 1 })
        }
    }

    private companion object {
        const val AGREED = """
function porcelain(c,x,y,k,scale,ink="#2456A4"){
 c.save();c.translate(x,y);c.scale(scale,scale);c.lineJoin="round";c.lineCap="round";
 function grad(r,stops){
  const g=c.createLinearGradient(-r,0,r,0);
  stops.forEach((s,i)=>Array.isArray(s)?g.addColorStop(...s):g.addColorStop(i/(stops.length-1),s));return g
 }
 function path(d,f,s,w=1){
  const p=new Path2D(d);if(f){c.fillStyle=f;c.fill(p)}
  if(s){c.lineWidth=w;c.strokeStyle=s;c.stroke(p)}
 }
 function rr(x,y,w,h,r,f,s,l=1){
  c.beginPath();c.roundRect(x,y,w,h,r);c.fillStyle=f;c.fill();
  if(s){c.lineWidth=l;c.strokeStyle=s;c.stroke()}
 }
 const barrel=grad(9,[[0,"#AEB8C0"],[.12,"#D9DFE3"],[.33,"#F7F8F8"],[.55,"#FFFFFF"],[.82,"#E5E9EC"],[1,"#ADB8C2"]]);
 const metal=grad(9,["#84909E","#D5DCE2","#FAFCFD","#B1BCC5","#E5EBEF","#84909B"]);
 const shade="#4A5D7565";
 if(k===0){
  path("M-8 40V-7Q-8 -10 -6.3 -12L-2.8 -22H2.8L6.3 -12Q8 -10 8 -7V40Z",barrel,shade,.55);
  path("M-2.8 -22L-1.1 -26.5Q0 -28 1.1 -26.5L2.8 -22Z",ink,"#20335055",.4);
  path("M-6.4 -12Q0 -10.7 6.4 -12",null,"#97A4AF",.7);
  path("M-8 1H8V7H-8Z",ink);
  path("M-6.5 1H-3.6V7H-6.5Z","#FFFFFF28");
  path("M-7.5 7.7H7.5",null,"#FFFFFFA0",.7);
  path("M-5.2 -6V-1M-5.2 11V34",null,"#FFFFFF95",.8)
 }else if(k===1){
  const yellow=grad(10,["#C69B25","#F0BF38","#FFDF6D","#F7CE49","#CA9C26"]);
  path("M-10 38V-6Q-10 -10 -7 -13H7Q10 -10 10 -6V38Z",barrel,shade,.55);
  path("M-8 -11L-6 -17H6L8 -11Z","#454D56");
  path("M-5.8 -16V-22L5.8 -26V-16Z",yellow,"#96711B88",.45);
  path("M-5 -21.5L5 -25",null,"#FFF1A4",.8);
  rr(-9.8,-4,19.6,10,1.4,yellow);
  path("M-7.5 -3H-3V5H-7.5Z","#FFF5AB40");
  path("M-6 10V34",null,"#FFFFFF95",1)
 }else if(k===2){
  const wood=grad(7,["#AD7951","#D8B184","#EACBA4","#BE9065"]);
  path("M-7.2 -7L-1.7 -22H1.7L7.2 -7V36H-7.2Z",wood,"#8B6D4D66",.5);
  path("M-2 -21L-.5 -26.5Q0 -27.7 .5 -26.5L2 -21Z","#353F4C");
  path("M-7.2 -7L-4.8 -10L-1.5 -7.8L1.5 -10L4.8 -7.8L7.2 -10V38H-7.2Z","#425365","#23303A55",.45);
  path("M-4.8 -10L-1.5 -7.8V38H-4.8Z","#71808D");
  path("M-1.5 -7.8L1.5 -10V38H-1.5Z","#56687A");
  path("M4.8 -7.8L7.2 -10V38H4.8Z","#283749");
  path("M-7.2 6H7.2V8H-7.2Z",grad(7,["#AD8C49","#EAD5A8","#BE9D5C"]))
 }else if(k===3){
  const rubber=grad(10,["#D39D91","#E7B5A8","#F1CCBE","#E7B2A3","#CC9286"]);
  rr(-10.2,-21,20.4,58,5,rubber,"#985F5040",.5);
  path("M-9.8 -4H9.8V38H-9.8Z",barrel,shade,.45);
  rr(-10.2,-6,20.4,7,1.15,metal,"#707B8433",.5);
  path("M-9 -4.2H9M-9 -1.1H9",null,"#5B64704F",.55);
  path("M-7 -16Q-6 -19 -2 -19H5",null,"#FFFFFF80",.85)
 }
 c.restore()
}
"""
    }
}
