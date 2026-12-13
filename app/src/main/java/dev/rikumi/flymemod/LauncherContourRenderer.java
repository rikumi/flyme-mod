package dev.rikumi.flymemod;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.view.View;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

final class LauncherContourRenderer {
    private static volatile String cachedRoundSource, cachedIconPathSource;
    private static final Map<Bitmap, CoverageEntry> coverageCache = Collections.synchronizedMap(new WeakHashMap<>());
    private RuntimeShader round, nativeCurve;
    private final UniformState roundUniforms = new UniformState(), nativeUniforms = new UniformState();
    private Bitmap inputMask;
    private int inputGeneration;
    private BitmapShader maskInput;
    private final Matrix inputScale = new Matrix();
    private final Matrix shadeScale = new Matrix();
    private float inputWidth, inputHeight;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconShadePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint pathCoveragePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pathStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Bitmap shadedMask;
    private int shadedGeneration;
    private float shadedWidth, shadedHeight;
    private RenderNode iconNode;
    private Bitmap iconNodeMask;
    private int iconNodeGeneration;
    private float iconNodeWidth, iconNodeHeight, iconNodeDensity;
    private boolean iconNodeNight;
    private final RectF localBounds = new RectF();
    private final float[] near = {0, .4f, .2f, .2f, 0, 0};
    private final float[] far = {0, .2f, .2f, .2f, 0, 0};
    private Bitmap pathMask;
    private Bitmap coverageMask;
    private float coverageHeight;
    private int coverageGeneration;
    private final ContourMaskCache pathCache = new ContourMaskCache();

    LauncherContourRenderer(View view) throws Exception { this(view.getContext()); }
    LauncherContourRenderer(Context context) throws Exception {
        ensureSources(context);
        pathCoveragePaint.setColor(Color.RED);
        pathStrokePaint.setStyle(Paint.Style.STROKE);
    }
    private static void ensureSources(Context context) throws Exception {
        if (cachedRoundSource != null && cachedIconPathSource != null) return;
        synchronized (LauncherContourRenderer.class) {
            if (cachedRoundSource != null && cachedIconPathSource != null) return;
            Context module = context.createPackageContext("dev.rikumi.flymemod", 0);
            cachedRoundSource = source(module, "contour_round");
            cachedIconPathSource = source(module, "contour_icon_path");
        }
    }
    private RuntimeShader roundShader() {
        if (round == null) round = new RuntimeShader(cachedRoundSource);
        return round;
    }
    private RuntimeShader nativeCurveShader() {
        if (nativeCurve == null) nativeCurve = new RuntimeShader(cachedIconPathSource);
        return nativeCurve;
    }
    private static String source(Context context, String name) throws Exception {
        try (java.io.InputStream input = context.getAssets().open("coloros_material/" + name + ".agsl")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    void drawMenu(View view, Canvas canvas, RectF bounds, float radius) {
        draw(view, canvas, bounds, radius, 1f, null);
    }
    void drawIcon(View view, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        drawIcon(view.getContext(), canvas, bounds, alpha, mask);
    }
    void drawIcon(Context context, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        if (bounds.isEmpty() || alpha <= 0 || mask == null) return;
        float clampedAlpha = Math.max(0f, Math.min(1f, alpha));
        float width = bounds.width(), height = bounds.height();
        if (canvas.isHardwareAccelerated()) {
            float density = context.getResources().getDisplayMetrics().density;
            boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            int generation = mask.getGenerationId();
            if (iconNode == null || !iconNode.hasDisplayList() || iconNodeMask != mask || iconNodeGeneration != generation
                    || iconNodeWidth != width || iconNodeHeight != height
                    || iconNodeDensity != density || iconNodeNight != night) {
                if (iconNode == null) {
                    iconNode = new RenderNode("LauncherIconContour");
                    iconNode.setUseCompositingLayer(true, null);
                }
                int nodeW = Math.max(1, Math.round(width));
                int nodeH = Math.max(1, Math.round(height));
                iconNode.setPosition(0, 0, nodeW, nodeH);
                RecordingCanvas recording = iconNode.beginRecording(nodeW, nodeH);
                try {
                    localBounds.set(0f, 0f, width, height);
                    drawIconDirect(context, recording, localBounds, 1f, mask);
                } finally {
                    iconNode.endRecording();
                }
                iconNodeMask = mask;
                iconNodeGeneration = generation;
                iconNodeWidth = width;
                iconNodeHeight = height;
                iconNodeDensity = density;
                iconNodeNight = night;
            }
            iconNode.setAlpha(clampedAlpha);
            int saved = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            try { canvas.drawRenderNode(iconNode); }
            finally { canvas.restoreToCount(saved); }
            return;
        }
        drawIconDirect(context, canvas, bounds, clampedAlpha, mask);
    }
    private void drawIconDirect(Context context, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        if (shadedMask != mask || shadedGeneration != mask.getGenerationId()
                || shadedWidth != bounds.width() || shadedHeight != bounds.height()) {
            BitmapShader silhouette = new BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shadeScale.setScale(bounds.width()/mask.getWidth(), bounds.height()/mask.getHeight());
            silhouette.setLocalMatrix(shadeScale);
            Shader gradient = new LinearGradient(0, 0, 0, bounds.height(),
                    Color.TRANSPARENT, 0x1f000000, Shader.TileMode.CLAMP);
            // Mask the gradient to the icon, including transparent holes, before drawing its light.
            iconShadePaint.setShader(new ComposeShader(gradient, silhouette, BlendMode.DST_IN));
            shadedMask = mask; shadedGeneration = mask.getGenerationId();
            shadedWidth = bounds.width(); shadedHeight = bounds.height();
        }
        iconShadePaint.setAlpha(Math.round(255f * alpha));
        int saved = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        try { canvas.drawRect(0, 0, bounds.width(), bounds.height(), iconShadePaint); }
        finally { canvas.restoreToCount(saved); }
        draw(context, canvas, bounds, 0f, alpha, mask, true);
    }
    void draw(View view, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask) {
        draw(view.getContext(),canvas,bounds,radius,alpha,mask);
    }
    void drawIconContour(View view, Canvas canvas, RectF bounds, float alpha, Bitmap mask) {
        draw(view.getContext(), canvas, bounds, 0f, alpha, mask, true);
    }
    void draw(Context context, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask) {
        draw(context, canvas, bounds, radius, alpha, mask, false);
    }
    private void draw(Context context, Canvas canvas, RectF bounds, float radius, float alpha, Bitmap mask, boolean iconStroke) {
        if (bounds.isEmpty() || alpha <= 0) return;
        RuntimeShader shader = mask == null ? roundShader() : nativeCurveShader();
        if (mask != null) {
            boolean changed=inputMask!=mask || inputGeneration!=mask.getGenerationId();
            if(changed) {
                inputMask=mask; inputGeneration=mask.getGenerationId();
                maskInput=new BitmapShader(mask,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
            }
            if(changed || inputWidth!=bounds.width() || inputHeight!=bounds.height()) {
                inputWidth=bounds.width(); inputHeight=bounds.height();
                inputScale.setScale(inputWidth/mask.getWidth(),inputHeight/mask.getHeight());
                maskInput.setLocalMatrix(inputScale); shader.setInputBuffer("uMask",maskInput);
            }
        }
        float width = bounds.width(), height = bounds.height();
        radius = Math.min(radius, Math.min(width, height)/2f);
        float coverageCorner = mask == null ? radius : maskCoverageHeight(mask, width, height);
        float density=context.getResources().getDisplayMetrics().density;
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        UniformState state=mask==null?roundUniforms:nativeUniforms;
        if(!state.ready || state.width!=width || state.height!=height || state.radius!=radius
                || state.coverage!=coverageCorner || state.density!=density || state.night!=night || state.iconStroke!=iconStroke) {
            shader.setFloatUniform("u_size", width, height);
            shader.setFloatUniform("u_fadeDistance", ContourLightGeometry.fadeDistance(width, height, coverageCorner, false));
            shader.setFloatUniform("uRatio", .5f + width/(4f*(width+height)));
            shader.setFloatUniform("u_corner", radius); shader.setFloatUniform("u_weight", .2f);
            shader.setColorUniform("uColor", Color.WHITE);
            // Masks retain their 2dp distance encoding; only icon strokes become thinner.
            if (mask != null) shader.setFloatUniform("uMaskDepth", 2f*density);
            near[0] = far[0] = (iconStroke ? 1.2f : 2f)*density;
            near[1] = (iconStroke ? .65f : .4f) * (night ? .4f : 1f);
            far[1] = (iconStroke ? .35f : .2f) * (night ? .4f : 1f);
            ContourInnerLight.configure(shader,density,night);
            shader.setFloatUniform("uNearLineParams",near); shader.setFloatUniform("uFarLineParams",far);
            state.width=width; state.height=height; state.radius=radius; state.coverage=coverageCorner;
            state.density=density; state.night=night; state.iconStroke=iconStroke; state.ready=true;
        }
        paint.setShader(shader); paint.setAlpha(Math.round(255f*Math.max(0f, Math.min(1f, alpha))));
        int save = canvas.save(); canvas.translate(bounds.left, bounds.top);
        try { canvas.drawRect(0, 0, width, height, paint); }
        finally { canvas.restoreToCount(save); }
    }
    private float maskCoverageHeight(Bitmap mask, float width, float height) {
        int gen = mask.getGenerationId();
        if (coverageMask != mask || coverageGeneration != gen) {
            CoverageEntry cached = coverageCache.get(mask);
            if (cached != null && cached.generation == gen) {
                coverageHeight = cached.ratio;
            } else {
                int w=mask.getWidth(), h=mask.getHeight(); int[] pixels=new int[w*h];
                mask.getPixels(pixels,0,w,0,0,w,h);
                int left=w, right=-1, top=h, bottom=-1;
                for(int y=0;y<h;y++) for(int x=0;x<w;x++) if((pixels[y*w+x]>>>24)>=128) {
                    left=Math.min(left,x); right=Math.max(right,x); top=Math.min(top,y); bottom=Math.max(bottom,y);
                }
                int leftTop=top, rightTop=top;
                if(right>=left) {
                    while(leftTop<=bottom && (pixels[leftTop*w+left]>>>24)<128) leftTop++;
                    while(rightTop<=bottom && (pixels[rightTop*w+right]>>>24)<128) rightTop++;
                }
                coverageHeight=Math.max(0,Math.min(h/2f,Math.max(leftTop,rightTop)-top))/(float)h;
                coverageCache.put(mask, new CoverageEntry(gen, coverageHeight));
            }
            coverageMask=mask;
            coverageGeneration=gen;
        }
        return Math.min(width/2f,coverageHeight*height);
    }
    private record CoverageEntry(int generation, float ratio) {}
    private static final class UniformState {
        boolean ready, night, iconStroke;
        float width,height,radius,coverage,density;
    }
    Bitmap pathMask(View view, Path path, int width, int height) {
        float stroke = 2f * view.getResources().getDisplayMetrics().density;

        if (pathCache.matches(path,width,height,stroke)) return pathMask;
        Bitmap bitmap = pathMask;
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() != width || bitmap.getHeight() != height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } else {
            bitmap.eraseColor(Color.TRANSPARENT);
        }
        Canvas mask = new Canvas(bitmap); mask.clipPath(path);
        mask.drawPath(path, pathCoveragePaint);
        float step = Math.max(1f, stroke / 6f);
        // Same inward-distance mask encoding as ColorOsMaterialHooks. AGSL determines the light.
        for (float distance = stroke; distance > 0f; distance -= step) {
            pathStrokePaint.setColor(Color.argb(255, Math.round(255f*Math.min(1f, distance/stroke)), 0, 0));
            pathStrokePaint.setStrokeWidth(distance*2f); mask.drawPath(path, pathStrokePaint);
        }
        pathMask = bitmap; pathCache.remember(path,width,height,stroke);
        return bitmap;
    }
}
