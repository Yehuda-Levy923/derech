package com.derech.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A map view for OpenStreetMap's standard tiles. Follows the tile usage policy: identifies the app,
 * loads only visible tiles, caches them for a week and shows attribution.
 */
final class TileMap extends View {
    static String tileUrl = "https://tile.openstreetmap.org/";
    private static final long KEEP_MILLIS = 7 * 86400000L;
    private static final LruCache<String, Bitmap> MEMORY_CACHE = new LruCache<>(60);
    private static final ExecutorService DISK_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService NETWORK_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Set<String> loading = new HashSet<>();
    // Number of failures and when to try again.
    private static final Map<String, long[]> failed = new ConcurrentHashMap<>();
    private static volatile String problem;

    // Queued requests for tiles that are no longer visible are dropped.
    private volatile Set<String> visibleTiles = new HashSet<>();
    private final RectF noteBounds = new RectF();
    private long waitingSince;

    private final Ui ui;
    private final float density;
    private final Paint tile = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF creditBounds = new RectF();
    private final RectF zoomInBounds = new RectF();
    private final RectF zoomOutBounds = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    double lat = 31.78;
    double lon = 35.21;
    double zoom = 12;
    List<Marker> markers = new ArrayList<>();
    List<Track> tracks = new ArrayList<>();
    List<Label> labels = new ArrayList<>();
    int shownLabels;
    // For tests.
    int shownCodes;
    double userLat = Double.NaN;
    double userLon;
    float userAccuracy;
    boolean showCrosshair;
    Listener listener;
    private double[] pendingFit;

    String noteText; // for tests

    static final class Marker {
        double lat;
        double lon;
        int color;
        int kind; // 0 stop, 1 bus, 2 end point
        String text;
        Object tag;
        int bearing = -1;
        int stopCode;

        Marker withStopCode(int stopCode) {
            this.stopCode = stopCode;
            return this;
        }

        Marker(double lat, double lon, int color, int kind, String text, Object tag) {
            this.lat = lat;
            this.lon = lon;
            this.color = color;
            this.kind = kind;
            this.text = text;
            this.tag = tag;
        }
    }

    static final class Label {
        double lat;
        double lon;
        String text;
        boolean isWalk;

        Label(double lat, double lon, String text, boolean isWalk) {
            this.lat = lat;
            this.lon = lon;
            this.text = text;
            this.isWalk = isWalk;
        }
    }

    static final class Track {
        int[] points;
        int color;
        boolean dashed;

        Track(int[] points, int color, boolean dashed) {
            this.points = points;
            this.color = color;
            this.dashed = dashed;
        }
    }

    interface Listener {
        void onTap(Marker marker, double lat, double lon);

        void onMoved();
    }

    TileMap(Context context) {
        super(context);
        ui = new Ui(context);
        density = ui.density;
        if (ui.night) {
            tile.setColorFilter(new ColorMatrixColorFilter(new ColorMatrix(new float[] {
                -0.25f, -0.49f, -0.09f, 0, 222, -0.25f, -0.49f, -0.09f, 0, 226, -0.25f, -0.49f, -0.09f, 0, 234, 0, 0, 0,
                1, 0
            })));
        }
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        text.setTypeface(Ui.BOLD);
        text.setTextAlign(Paint.Align.CENTER);
        setContentDescription("Map");
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                zoomBy(Math.log(detector.getScaleFactor()) / Math.log(2), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent event) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent down, MotionEvent current, float dx, float dy) {
                if (!pinch.isInProgress()) {
                    pan(dx, dy);
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent event) {
                zoomBy(1, event.getX(), event.getY());
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent event) {
                tap(event.getX(), event.getY());
                return true;
            }
        });
    }

    static double worldX(double lon) {
        return (lon + 180) / 360;
    }

    static double worldY(double lat) {
        double sine = Math.sin(Math.toRadians(Math.max(-85, Math.min(85, lat))));
        return 0.5 - Math.log((1 + sine) / (1 - sine)) / (4 * Math.PI);
    }

    static double lonAt(double x) {
        return x * 360 - 180;
    }

    static double latAt(double y) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y))));
    }

    private double worldSize() {
        // Size of the world in pixels at this zoom.
        return 256 * Math.pow(2, zoom) * Math.max(1, density / 2);
    }

    private float screenX(double lon) {
        return (float) ((worldX(lon) - worldX(this.lon)) * worldSize() + getWidth() / 2.0);
    }

    private float screenY(double lat) {
        return (float) ((worldY(lat) - worldY(this.lat)) * worldSize() + getHeight() / 2.0);
    }

    void moveTo(double lat, double lon, double zoom) {
        this.lat = lat;
        this.lon = lon;
        this.zoom = zoom;
        pendingFit = null;
        invalidate();
        if (listener != null) {
            listener.onMoved();
        }
    }

    /** Shows all of these points (lat, lon in millionths) once the view has a size. */
    void fitTo(int[] pts) {
        if (pts.length < 2) {
            return;
        }
        double south = 90;
        double north = -90;
        double west = 180;
        double east = -180;
        for (int i = 0; i < pts.length; i += 2) {
            south = Math.min(south, pts[i] / 1e6);
            north = Math.max(north, pts[i] / 1e6);
            west = Math.min(west, pts[i + 1] / 1e6);
            east = Math.max(east, pts[i + 1] / 1e6);
        }
        pendingFit = new double[] {south, north, west, east};
        applyFit();
    }

    private void applyFit() {
        if (pendingFit == null || getWidth() == 0 || getHeight() == 0) {
            return;
        }
        double width = Math.max(1e-7, worldX(pendingFit[3]) - worldX(pendingFit[2]));
        double height = Math.max(1e-7, worldY(pendingFit[0]) - worldY(pendingFit[1]));
        double tileSize = 256 * Math.max(1, density / 2);
        double wanted = Math.min(
                        Math.log(Math.max(40, getWidth() - 72 * density) / width / tileSize),
                        Math.log(Math.max(40, getHeight() - 72 * density) / height / tileSize))
                / Math.log(2);
        zoom = Math.max(6, Math.min(17, wanted));
        lon = lonAt((worldX(pendingFit[2]) + worldX(pendingFit[3])) / 2);
        lat = latAt((worldY(pendingFit[0]) + worldY(pendingFit[1])) / 2);
        pendingFit = null;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        applyFit();
        if (listener != null) {
            listener.onMoved();
        }
    }

    /** South, north, west and east edges. */
    double[] visibleBox() {
        double size = worldSize();
        double x = worldX(lon);
        double y = worldY(lat);
        double halfWidth = getWidth() / 2.0 / size;
        double halfHeight = getHeight() / 2.0 / size;
        return new double[] {latAt(y + halfHeight), latAt(y - halfHeight), lonAt(x - halfWidth), lonAt(x + halfWidth)};
    }

    private void pan(float dx, float dy) {
        double size = worldSize();
        lon = lonAt(Math.max(0, Math.min(1, worldX(lon) + dx / size)));
        lat = latAt(Math.max(0, Math.min(1, worldY(lat) + dy / size)));
        invalidate();
        if (listener != null) {
            listener.onMoved();
        }
    }

    private void zoomBy(double change, float focusX, float focusY) {
        double size = worldSize();
        double offsetX = focusX - getWidth() / 2.0;
        double offsetY = focusY - getHeight() / 2.0;
        double x = worldX(lon) + offsetX / size;
        double y = worldY(lat) + offsetY / size;
        zoom = Math.max(6, Math.min(19, zoom + change));
        size = worldSize();
        lon = lonAt(x - offsetX / size);
        lat = latAt(y - offsetY / size);
        invalidate();
        if (listener != null) {
            listener.onMoved();
        }
    }

    private void tap(float x, float y) {
        if (creditBounds.contains(x, y)) {
            try {
                getContext()
                        .startActivity(
                                new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")));
            } catch (RuntimeException e) {
                return;
            }
            return;
        }
        if (noteBounds.contains(x, y) && !failed.isEmpty()) {
            retryTiles();
            return;
        }
        if (zoomInBounds.contains(x, y)) {
            zoomBy(1, getWidth() / 2f, getHeight() / 2f);
            return;
        }
        if (zoomOutBounds.contains(x, y)) {
            zoomBy(-1, getWidth() / 2f, getHeight() / 2f);
            return;
        }
        if (listener == null) {
            return;
        }
        Marker nearest = null;
        double nearestDistance = 28 * density;
        for (Marker marker : markers) {
            double distance =
                    Math.hypot(screenX(marker.lon) - x, screenY(marker.lat) - y) - (marker.kind == 1 ? 6 * density : 0);
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = marker;
            }
        }
        double size = worldSize();
        listener.onTap(
                nearest,
                latAt(worldY(lat) + (y - getHeight() / 2.0) / size),
                lonAt(worldX(lon) + (x - getWidth() / 2.0) / size));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        pinch.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width == 0) {
            return;
        }
        canvas.drawColor(ui.SURFACE);
        int level = (int) Math.max(6, Math.min(19, Math.floor(zoom + 0.25)));
        int n = 1 << level;
        Set<String> seen = new HashSet<>();
        int missing = 0;
        int broken = 0;
        long next = Long.MAX_VALUE;
        long now = System.currentTimeMillis();
        double worldPixels = worldSize();
        double size = worldPixels / n;
        double left = worldX(lon) * worldPixels - width / 2.0;
        double top = worldY(lat) * worldPixels - height / 2.0;
        for (int tileY = (int) Math.floor(top / size); tileY * size < top + height; tileY++) {
            for (int tileX = (int) Math.floor(left / size); tileX * size < left + width; tileX++) {
                if (tileX < 0 || tileY < 0 || tileX >= n || tileY >= n) {
                    continue;
                }
                RectF bounds = new RectF(
                        (float) (tileX * size - left),
                        (float) (tileY * size - top),
                        (float) ((tileX + 1) * size - left),
                        (float) ((tileY + 1) * size - top));
                String key = level + "/" + tileX + "/" + tileY;
                seen.add(key);
                Bitmap bitmap = MEMORY_CACHE.get(key);
                if (bitmap != null) {
                    canvas.drawBitmap(bitmap, null, bounds, tile);
                    continue;
                }
                missing++;
                long[] failure = failed.get(key);
                if (failure != null) {
                    broken++;
                    next = Math.min(next, failure[1]);
                }
                // Until the tile arrives, scale up a part of a coarser one.
                for (int up = 1; up <= 4; up++) {
                    bitmap = MEMORY_CACHE.get(level - up + "/" + (tileX >> up) + "/" + (tileY >> up));
                    if (bitmap == null) {
                        continue;
                    }
                    int scale = 1 << up;
                    int side = 256 / scale;
                    int insetX = (tileX & scale - 1) * side;
                    int insetY = (tileY & scale - 1) * side;
                    canvas.drawBitmap(bitmap, new Rect(insetX, insetY, insetX + side, insetY + side), bounds, tile);
                    break;
                }
            }
        }
        visibleTiles = seen;
        for (String tileKey : seen) {
            if (MEMORY_CACHE.get(tileKey) == null) {
                String[] parts = tileKey.split("/");
                requestTile(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            }
        }
        if (next != Long.MAX_VALUE) {
            postInvalidateDelayed(Math.max(200, next - now + 50));
        }
        for (Track track : tracks) {
            if (track.points.length < 4) {
                continue;
            }
            Path line = new Path();
            for (int i = 0; i < track.points.length; i += 2) {
                float x = screenX(track.points[i + 1] / 1e6);
                float y = screenY(track.points[i] / 1e6);
                if (i == 0) {
                    line.moveTo(x, y);
                } else {
                    line.lineTo(x, y);
                }
            }
            if (track.dashed) {
                stroke.setPathEffect(null);
                stroke.setColor(ui.night ? 0xAA000000 : 0xCCFFFFFF);
                stroke.setStrokeWidth(8 * density);
                canvas.drawPath(line, stroke);
            } else {
                stroke.setPathEffect(null);
                stroke.setColor(ui.night ? 0xFF000000 : 0xFFFFFFFF);
                stroke.setStrokeWidth(8 * density);
                canvas.drawPath(line, stroke);
            }
            stroke.setPathEffect(track.dashed ? new DashPathEffect(new float[] {1, 8 * density}, 0) : null);
            stroke.setColor(track.color);
            stroke.setStrokeWidth(5 * density);
            canvas.drawPath(line, stroke);
        }
        stroke.setPathEffect(null);
        for (int pass = 0; pass < 3; pass++) {
            for (Marker marker : markers) {
                if (marker.kind != (pass == 0 ? 0 : pass == 1 ? 2 : 1)) {
                    continue;
                }
                float x = screenX(marker.lon);
                float y = screenY(marker.lat);
                if (x < -60 || y < -60 || x > width + 60 || y > height + 60) {
                    continue;
                }
                if (marker.kind == 1) {
                    text.setTextSize(12 * density);
                    text.setColor(0xFFFFFFFF);
                    String label = marker.text == null ? "" : marker.text;
                    float half = Math.max(11 * density, text.measureText(label) / 2 + 5 * density);
                    if (marker.bearing >= 0) {
                        canvas.save();
                        canvas.translate(x, y);
                        canvas.rotate(marker.bearing);
                        Path arrow = new Path();
                        float arrowOffset = half > 14 * density ? half + 2 * density : 15 * density;
                        arrow.moveTo(0, -arrowOffset - 7 * density);
                        arrow.lineTo(6 * density, -arrowOffset + 3 * density);
                        arrow.lineTo(-6 * density, -arrowOffset + 3 * density);
                        arrow.close();
                        fill.setColor(marker.color);
                        canvas.drawPath(arrow, fill);
                        canvas.restore();
                    }
                    fill.setColor(0xFFFFFFFF);
                    canvas.drawRect(
                            x - half - 1.5f * density,
                            y - 11.5f * density,
                            x + half + 1.5f * density,
                            y + 11.5f * density,
                            fill);
                    fill.setColor(marker.color);
                    canvas.drawRect(x - half, y - 10 * density, x + half, y + 10 * density, fill);
                    canvas.drawText(label, x, y + 4.3f * density, text);
                } else {
                    float radius = marker.kind == 2 ? 8 * density : 5.5f * density;
                    fill.setColor(marker.color);
                    canvas.drawCircle(x, y, radius + 1.5f * density, fill);
                    fill.setColor(0xFFFFFFFF);
                    canvas.drawCircle(x, y, radius - 1.5f * density, fill);
                    if (marker.kind == 2) {
                        fill.setColor(marker.color);
                        canvas.drawCircle(x, y, radius - 4 * density, fill);
                    }
                }
            }
        }
        if (!Double.isNaN(userLat)) {
            float x = screenX(userLon);
            float y = screenY(userLat);
            float accuracyRadius =
                    (float) (userAccuracy / (40075016.0 * Math.cos(Math.toRadians(userLat))) * worldPixels);
            fill.setColor(0x22176BFF);
            canvas.drawCircle(x, y, Math.min(accuracyRadius, width), fill);
            fill.setColor(0xFFFFFFFF);
            canvas.drawCircle(x, y, 9 * density, fill);
            fill.setColor(0xFF176BFF);
            canvas.drawCircle(x, y, 6.5f * density, fill);
        }
        if (showCrosshair) {
            float x = width / 2f;
            float y = height / 2f;
            fill.setColor(ui.INK);
            canvas.drawRect(x - 1.5f * density, y - 26 * density, x + 1.5f * density, y, fill);
            canvas.drawCircle(x, y - 28 * density, 10 * density, fill);
            fill.setColor(ui.BG);
            canvas.drawCircle(x, y - 28 * density, 4 * density, fill);
        }
        float buttonSize = 44 * density;
        zoomInBounds.set(
                width - buttonSize - 10 * density, 10 * density, width - 10 * density, 10 * density + buttonSize);
        zoomOutBounds.set(
                width - buttonSize - 10 * density,
                11 * density + buttonSize,
                width - 10 * density,
                11 * density + 2 * buttonSize);
        fill.setColor(ui.BG);
        canvas.drawRect(zoomInBounds, fill);
        canvas.drawRect(zoomOutBounds, fill);
        fill.setColor(ui.INK);
        canvas.drawRect(
                zoomInBounds.centerX() - 8 * density,
                zoomInBounds.centerY() - density,
                zoomInBounds.centerX() + 8 * density,
                zoomInBounds.centerY() + density,
                fill);
        canvas.drawRect(
                zoomInBounds.centerX() - density,
                zoomInBounds.centerY() - 8 * density,
                zoomInBounds.centerX() + density,
                zoomInBounds.centerY() + 8 * density,
                fill);
        canvas.drawRect(
                zoomOutBounds.centerX() - 8 * density,
                zoomOutBounds.centerY() - density,
                zoomOutBounds.centerX() + 8 * density,
                zoomOutBounds.centerY() + density,
                fill);
        String credits = "© OpenStreetMap contributors";
        text.setTextSize(11 * density);
        text.setTypeface(Ui.REGULAR);
        float creditsWidth = text.measureText(credits);
        creditBounds.set(width - creditsWidth - 12 * density, height - 20 * density, width, height);
        fill.setColor(ui.night ? 0xCC101214 : 0xCCFFFFFF);
        canvas.drawRect(creditBounds, fill);
        text.setColor(ui.INK);
        canvas.drawText(credits, creditBounds.centerX(), height - 6 * density, text);
        // Explain an empty background; markers and lines are drawn either way.
        if (missing == 0) {
            waitingSince = 0;
        } else if (waitingSince == 0) {
            waitingSince = now;
            postInvalidateDelayed(700);
        }
        String say = missing == 0
                ? null
                : broken > 0 && problem != null
                        ? "No map background: " + problem + ". Tap to try again"
                        : now - waitingSince >= 600 ? "Loading the map…" : null;
        noteBounds.setEmpty();
        if (say != null) {
            text.setTextSize(13 * density);
            String[] messageLines = say.startsWith("No map")
                    ? new String[] {"No map background: " + problem, "Tap to try again"}
                    : new String[] {say};
            float noteWidth = 0;
            float most = width - 74 * density;
            for (String messageLine : messageLines) {
                noteWidth = Math.max(noteWidth, text.measureText(messageLine) + 20 * density);
            }
            if (noteWidth > most) {
                text.setTextSize(13 * density * most / noteWidth);
                noteWidth = most;
            }
            noteBounds.set(
                    10 * density,
                    10 * density,
                    10 * density + noteWidth,
                    (messageLines.length == 1 ? 40 : 58) * density);
            fill.setColor(ui.BG);
            canvas.drawRect(noteBounds, fill);
            text.setColor(broken > 0 ? ui.WARN : ui.INK);
            for (int i = 0; i < messageLines.length; i++) {
                canvas.drawText(messageLines[i], noteBounds.centerX(), (29.5f + 18 * i) * density, text);
            }
        }
        noteText = say;
        drawLabels(canvas, width, height);
        text.setTypeface(Ui.BOLD);
    }

    /** Draws walking times next to walks where they don't overlap anything. */
    private void drawLabels(Canvas canvas, int width, int height) {
        shownLabels = shownCodes = 0;
        boolean near = zoom >= 15.8;
        boolean any = !labels.isEmpty();
        for (Marker marker : markers) {
            any |= marker.stopCode > 0 && (marker.kind == 2 || near);
        }
        if (!any) {
            return;
        }
        List<RectF> taken = new ArrayList<>();
        for (Marker marker : markers) {
            float x = screenX(marker.lon);
            float y = screenY(marker.lat);
            float radius = (marker.kind == 1 ? 15 : 8) * density;
            taken.add(new RectF(x - radius, y - radius, x + radius, y + radius));
        }
        taken.add(zoomInBounds);
        taken.add(zoomOutBounds);
        taken.add(creditBounds);
        if (!noteBounds.isEmpty()) {
            taken.add(noteBounds);
        }
        if (!Double.isNaN(userLat)) {
            float x = screenX(userLon);
            float y = screenY(userLat);
            float step = 9 * density;
            taken.add(new RectF(x - step, y - step, x + step, y + step));
        }
        List<RectF> feet = new ArrayList<>();
        for (Track track : tracks) {
            if (track.dashed) {
                for (int i = 2; i < track.points.length; i += 2) {
                    float x = screenX(track.points[i - 1] / 1e6);
                    float y = screenY(track.points[i - 2] / 1e6);
                    float x2 = screenX(track.points[i + 1] / 1e6);
                    float y2 = screenY(track.points[i] / 1e6);
                    int n = (int) Math.min(60, 1 + Math.hypot(x2 - x, y2 - y) / (8 * density));
                    for (int step = 0; step <= n; step++) {
                        float pointX = x + (x2 - x) * step / n;
                        float pointY = y + (y2 - y) * step / n;
                        feet.add(new RectF(
                                pointX - 3 * density,
                                pointY - 3 * density,
                                pointX + 3 * density,
                                pointY + 3 * density));
                    }
                }
            }
        }
        text.setTypeface(Ui.BOLD);
        text.setTextSize(13 * density);
        Drawable man = getContext().getDrawable(R.drawable.walk).mutate();
        man.setTint(ui.INK);
        for (Label label : labels) {
            float x = screenX(label.lon);
            float y = screenY(label.lat);
            float textStart = (label.isWalk ? 21 : 6) * density;
            float boxWidth = text.measureText(label.text) + textStart + 6 * density;
            float boxHeight = 24 * density;
            if (x < 0 || y < 0 || x > width || y > height) {
                continue;
            }
            RectF placed = null;
            for (int attempt = 0; attempt < 6 && placed == null; attempt++) {
                float gap = (attempt % 3 == 0 ? 9 : attempt % 3 == 1 ? 18 : 28) * density;
                float[][] at = {
                    {x + gap, y - boxHeight / 2},
                    {x - gap - boxWidth, y - boxHeight / 2},
                    {x - boxWidth / 2, y - gap - boxHeight},
                    {x - boxWidth / 2, y + gap},
                    {x + gap, y - gap - boxHeight},
                    {x + gap, y + gap},
                    {x - gap - boxWidth, y - gap - boxHeight},
                    {x - gap - boxWidth, y + gap}
                };
                for (float[] position : at) {
                    RectF candidate =
                            new RectF(position[0], position[1], position[0] + boxWidth, position[1] + boxHeight);
                    boolean free = candidate.left >= 2 * density
                            && candidate.top >= 2 * density
                            && candidate.right <= width - 2 * density
                            && candidate.bottom <= height - 2 * density;
                    for (RectF other : taken) {
                        if (free && RectF.intersects(other, candidate)) {
                            free = false;
                        }
                    }
                    if (attempt < 3) {
                        for (RectF other : feet) {
                            if (free && RectF.intersects(other, candidate)) {
                                free = false;
                            }
                        }
                    }
                    if (free) {
                        placed = candidate;
                        break;
                    }
                }
            }
            if (placed == null) {
                continue;
            }
            taken.add(placed);
            fill.setColor(ui.INK);
            canvas.drawRect(
                    placed.left - density, placed.top - density, placed.right + density, placed.bottom + density, fill);
            fill.setColor(ui.BG);
            canvas.drawRect(placed, fill);
            man.setBounds(
                    (int) (placed.left + 3 * density),
                    (int) (placed.top + 3 * density),
                    (int) (placed.left + 21 * density),
                    (int) (placed.bottom - 3 * density));
            if (label.isWalk) {
                man.draw(canvas);
            }
            text.setColor(ui.INK);
            text.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(label.text, placed.left + textStart, placed.centerY() + 4.6f * density, text);
            text.setTextAlign(Paint.Align.CENTER);
            shownLabels++;
        }
        // Stop codes go in the remaining space, starting with the trip's own stops.
        text.setTextSize(12 * density);
        Set<Integer> done = new HashSet<>();
        for (int pass = 2; pass >= 0; pass -= 2) {
            for (Marker marker : markers) {
                if (marker.kind != pass
                        || marker.stopCode <= 0
                        || pass == 0 && !near
                        || done.contains(marker.stopCode)) {
                    continue;
                }
                String code = String.valueOf(marker.stopCode);
                float x = screenX(marker.lon);
                float y = screenY(marker.lat);
                float codeWidth = text.measureText(code) + 8 * density;
                float codeHeight = 17 * density;
                if (x < 0 || y < 0 || x > width || y > height) {
                    continue;
                }
                RectF codeBox = null;
                {
                    float codeGap = (pass == 0 ? 8 : 10) * density;
                    float diagonal = codeGap * 0.6f;
                    float[][] at = {
                        {x + codeGap, y - codeHeight / 2},
                        {x - codeGap - codeWidth, y - codeHeight / 2},
                        {x - codeWidth / 2, y + codeGap},
                        {x - codeWidth / 2, y - codeGap - codeHeight},
                        {x + diagonal, y + diagonal},
                        {x + diagonal, y - diagonal - codeHeight},
                        {x - diagonal - codeWidth, y + diagonal},
                        {x - diagonal - codeWidth, y - diagonal - codeHeight}
                    };
                    for (float[] position : at) {
                        RectF candidate =
                                new RectF(position[0], position[1], position[0] + codeWidth, position[1] + codeHeight);
                        boolean free = candidate.left >= 2 * density
                                && candidate.top >= 2 * density
                                && candidate.right <= width - 2 * density
                                && candidate.bottom <= height - 2 * density;
                        for (int i = 0; free && i < taken.size(); i++) {
                            if (RectF.intersects(taken.get(i), candidate)) {
                                free = false;
                            }
                        }
                        if (free) {
                            codeBox = candidate;
                            break;
                        }
                    }
                }
                if (codeBox == null) {
                    continue;
                }
                taken.add(codeBox);
                done.add(marker.stopCode);
                fill.setColor(ui.night ? 0xE6101214 : 0xE6FFFFFF);
                canvas.drawRect(codeBox, fill);
                text.setColor(ui.INK);
                canvas.drawText(code, codeBox.centerX(), codeBox.centerY() + 4.2f * density, text);
                shownCodes++;
            }
        }
    }

    void retryTiles() {
        failed.clear();
        problem = null;
        waitingSince = 0;
        invalidate();
    }

    /** Uses cached tiles without waiting for the network. */
    private void requestTile(int level, int x, int y) {
        String key = level + "/" + x + "/" + y;
        long[] failure = failed.get(key);
        if (failure != null && System.currentTimeMillis() < failure[1]) {
            return;
        }
        synchronized (loading) {
            if (!loading.add(key)) {
                return;
            }
        }
        File cached = new File(getContext().getCacheDir(), "tiles/" + key.replace('/', '_') + ".png");
        DISK_EXECUTOR.execute(() -> {
            Bitmap bitmap = cached.exists() ? BitmapFactory.decodeFile(cached.getPath()) : null;
            if (bitmap != null) {
                MEMORY_CACHE.put(key, bitmap);
                postInvalidate();
                if (System.currentTimeMillis() - cached.lastModified() <= KEEP_MILLIS) {
                    releaseTile(key);
                    return;
                }
            }
            NETWORK_EXECUTOR.execute(() -> fetchTile(key, level, x, y, cached));
        });
    }

    private static void releaseTile(String key) {
        synchronized (loading) {
            loading.remove(key);
        }
    }

    private void fetchTile(String key, int level, int x, int y, File cached) {
        try {
            if (!visibleTiles.contains(key)) {
                // No longer visible.
                return;
            }
            Bitmap bitmap = loadTile(level, x, y, cached);
            if (bitmap != null) {
                MEMORY_CACHE.put(key, bitmap);
            }
            failed.remove(key);
            problem = null;
        } catch (IOException e) {
            long[] failure = failed.get(key);
            long tries = failure == null ? 1 : failure[0] + 1;
            int code = e instanceof Http.HttpError ? ((Http.HttpError) e).code : 0;
            // Back off with each failure, and for longer if the server refuses.
            long wait = code == 403 || code == 429
                    ? Math.max(300, ((Http.HttpError) e).retryAfter) * 1000L
                    : Math.min(60000, 1500L << Math.min(6, tries));
            failed.put(key, new long[] {tries, System.currentTimeMillis() + wait});
            problem = AppData.describe(e);
        } finally {
            releaseTile(key);
            postInvalidate();
        }
    }

    /**
     * Returns null if the cached copy is still valid. The connection is left open for the next
     * tile.
     */
    private static Bitmap loadTile(int level, int x, int y, File cached) throws IOException {
        HttpURLConnection connection = Http.open(tileUrl + level + "/" + x + "/" + y + ".png", 10000);
        boolean ok = false;
        try {
            Bitmap old = cached.exists() ? BitmapFactory.decodeFile(cached.getPath()) : null;
            if (old != null) {
                connection.setIfModifiedSince(cached.lastModified());
            }
            int code = connection.getResponseCode();
            if (code == 304) {
                cached.setLastModified(System.currentTimeMillis());
                ok = true;
                return null;
            }
            if (code != 200) {
                throw new Http.HttpError(code, connection.getHeaderFieldInt("Retry-After", 0));
            }
            byte[] bytes = Http.read(connection.getInputStream(), 1 << 20);
            connection.getInputStream().close();
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bitmap == null) {
                throw new IOException("the server sent something that isn't a map");
            }
            cached.getParentFile().mkdirs();
            FileOutputStream output = new FileOutputStream(cached);
            try {
                output.write(bytes);
            } finally {
                output.close();
            }
            ok = true;
            return bitmap;
        } finally {
            if (!ok) {
                connection.disconnect();
            }
        }
    }
}
