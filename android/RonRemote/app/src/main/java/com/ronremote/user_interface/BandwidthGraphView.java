package com.ronremote.user_interface;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.ronremote.R;

/**
 * Custom native Android View plotting live stream bitrate (kbps) telemetry history.
 */
public class BandwidthGraphView extends View {

    private static final int MAX_SAMPLES = 32;
    private final int[] samples = new int[MAX_SAMPLES];
    private int count = 0;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();

    public BandwidthGraphView(Context context) {
        super(context);
        init(context);
    }

    public BandwidthGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        linePaint.setColor(ContextCompat.getColor(context, R.color.purple_accent_bright));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2f * density);

        axisPaint.setColor(ContextCompat.getColor(context, R.color.navy_border));
        axisPaint.setStrokeWidth(1f * density);
    }

    public void addBitrateSampleKbps(int kbps) {
        if (count < MAX_SAMPLES) {
            samples[count++] = Math.max(0, kbps);
        } else {
            System.arraycopy(samples, 1, samples, 0, MAX_SAMPLES - 1);
            samples[MAX_SAMPLES - 1] = Math.max(0, kbps);
        }
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        canvas.drawLine(0, h / 2f, w, h / 2f, axisPaint);
        canvas.drawLine(0, h - 1f, w, h - 1f, axisPaint);

        if (count < 2) return;
        int maxVal = 1000;
        for (int i = 0; i < count; i++) {
            if (samples[i] > maxVal) maxVal = samples[i];
        }

        linePath.reset();
        float stepX = (float) w / (MAX_SAMPLES - 1);
        for (int i = 0; i < count; i++) {
            float x = i * stepX;
            float ratio = (float) samples[i] / maxVal;
            float y = h - (ratio * (h - 12f)) - 6f;
            if (i == 0) linePath.moveTo(x, y);
            else linePath.lineTo(x, y);
        }
        canvas.drawPath(linePath, linePaint);
    }
}
