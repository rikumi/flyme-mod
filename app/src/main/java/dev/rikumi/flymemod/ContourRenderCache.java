package dev.rikumi.flymemod;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RenderNode;

final class ContourRenderCache {
    private final RenderNode node = new RenderNode("FlymeMod contour cache");
    private final Rect recordedBounds = new Rect();
    private long recordedGeneration = -1;

    void draw(Canvas canvas, Rect bounds, Paint paint, long generation, int alpha) {
        if (!node.hasDisplayList() || generation != recordedGeneration || !recordedBounds.equals(bounds)) {
            node.setPosition(bounds.left, bounds.top, bounds.right, bounds.bottom);
            // Keep as a lightweight display list instead of an offscreen compositing layer:
            // offscreen layers allocate 126MB+ of GPU scratch surfaces and stall RenderThread in kgsl_ioctl_gpuobj_alloc.
            node.setUseCompositingLayer(false, null);
            Canvas recording = node.beginRecording(bounds.width(), bounds.height());
            try {
                recording.translate(-bounds.left, -bounds.top);
                paint.setAlpha(255);
                recording.drawRect(bounds, paint);
            } finally { node.endRecording(); }
            recordedBounds.set(bounds); recordedGeneration = generation;
        }
        node.setAlpha(Math.max(0, Math.min(255, alpha)) / 255f);
        canvas.drawRenderNode(node);
    }

    void clear() {
        node.discardDisplayList(); node.setUseCompositingLayer(false, null);
        recordedGeneration = -1; recordedBounds.setEmpty();
    }
}
