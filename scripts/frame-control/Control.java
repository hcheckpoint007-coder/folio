package studio.folio.control;
import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;

// No Ink, no persistence. A single hardware-accelerated View changes once on each lift.
public final class Control extends Activity {
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new View(this) {
            final Paint paint = new Paint();
            boolean dark;
            protected void onDraw(Canvas canvas) {
                canvas.drawColor(Color.WHITE);
                paint.setColor(dark ? Color.BLACK : Color.BLUE);
                canvas.drawRect(630, 600, 650, 620, paint);
            }
            public boolean onTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    dark = !dark;
                    invalidate();
                }
                return true;
            }
        });
    }
}
