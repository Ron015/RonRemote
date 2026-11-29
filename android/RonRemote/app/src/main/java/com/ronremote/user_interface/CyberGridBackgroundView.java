package com.ronremote.user_interface;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.ronremote.R;

/**
 * Custom native Android View rendering a subtle dark-navy architectural grid
 * with sparse neon-purple intersection markers.
 */
public class CyberGridBackgroundView extends View {

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float spacingPx;

    public CyberGridBackgroundView(Context context) {
        super(context);
        init(context);
    }

    public CyberGridBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        spacingPx = 36f * density;
        gridPaint.setColor(ContextCompat.getColor(context, R.color.navy_border));
        gridPaint.setAlpha(45);
        gridPaint.setStrokeWidth(1f * density);

        nodePaint.setColor(ContextCompat.getColor(context, R.color.purple_accent));
        nodePaint.setAlpha(90);
        nodePaint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        for (float x = spacingPx; x < w; x += spacingPx) {
            canvas.drawLine(x, 0, x, h, gridPaint);
        }
        for (float y = spacingPx; y < h; y += spacingPx) {
            canvas.drawLine(0, y, w, y, gridPaint);
        }
        int col = 0;
        for (float x = spacingPx; x < w; x += spacingPx) {
            int row = 0;
            for (float y = spacingPx; y < h; y += spacingPx) {
                if ((col + row) % 4 == 0) {
                    canvas.drawCircle(x, y, 2.2f, nodePaint);
                }
                row++;
            }
            col++;
        }
    }
}
