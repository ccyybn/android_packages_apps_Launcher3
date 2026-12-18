/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.icons;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.util.Log;

import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders legacy (non-adaptive) icons whose artwork is a square or a rounded square so that the
 * artwork fills the configured launcher icon shape and is clipped by it, instead of being scaled
 * down and drawn on top of a background plate.
 *
 * <p>Only icons that already cover their own bounds with a square silhouette take part, so the
 * artwork is drawn 1:1 and is never scaled or stretched. Everything else, including adaptive
 * icons, keeps the regular wrapping behavior.
 */
public final class SquareIconShapeClipper {

    private static final String TAG = "SquareIconClipper";

    /** Raster size used to analyze the icon silhouette. */
    private static final int DETECT_SIZE = 48;

    /** Alpha value above which a pixel is considered part of the artwork. */
    private static final int ALPHA_THRESHOLD = 40;

    /** The artwork has to reach the drawable edges, otherwise it is not a full bleed icon. */
    private static final float MIN_COVERAGE = 0.98f;

    /** The silhouette has to be square up to this tolerance. */
    private static final float MIN_ASPECT = 0.98f;
    private static final float MAX_ASPECT = 1.02f;

    /** Minimum fraction of the silhouette's bounding box that the artwork has to cover. */
    private static final float MIN_FILL_RATIO = 0.85f;

    /**
     * Adaptive icon layers are laid out bigger than the icon bounds by the extra inset fraction,
     * so the artwork is inset by the matching ratio to fill the icon bounds exactly.
     */
    private static final float INSET =
            AdaptiveIconDrawable.getExtraInsetFraction()
                    / (1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction());

    private static final Map<String, Analysis> sCache = new ConcurrentHashMap<>();

    private SquareIconShapeClipper() { }

    /**
     * Returns {@code icon} wrapped into an adaptive icon that fills the configured launcher icon
     * shape when it is a full bleed square legacy icon, and the drawable unchanged otherwise.
     *
     * @param cacheKey identifier used to cache the silhouette analysis, can be {@code null}
     */
    @Nullable
    public static Drawable wrapIfSquare(@Nullable String cacheKey, @Nullable Drawable icon) {
        // Adaptive icons are already rendered through the configured icon shape, so they keep the
        // regular path and are never analyzed or wrapped here.
        if (icon == null || icon instanceof AdaptiveIconDrawable) {
            return icon;
        }
        Analysis analysis = cacheKey == null ? null : sCache.get(cacheKey);
        if (analysis == null) {
            long start = System.nanoTime();
            analysis = analyze(icon);
            long tookNanos = System.nanoTime() - start;
            String key = cacheKey == null ? "<no-key>" : cacheKey;
            if (cacheKey != null) {
                sCache.put(cacheKey, analysis);
            }
            // Only the icons that reach this point are logged: the list is exactly the set of
            // icons the algorithm looked at.
            Log.d(TAG, key + " " + analysis.detail + " -> " + (analysis.isSquare ? "CLIP" : "keep")
                    + (analysis.fast ? " (fast)"
                    : String.format(Locale.ENGLISH, " (%.2fms)", tookNanos / 1_000_000f)));
        } else {
            Log.v(TAG, (cacheKey == null ? "<no-key>" : cacheKey) + " cached");
        }
        return analysis.isSquare ? createShapeFillingIcon(icon, analysis) : icon;
    }

    /**
     * Wraps the artwork into an adaptive icon whose foreground covers the whole icon shape, so
     * that the shape mask clips the artwork instead of shrinking it. The artwork is drawn 1:1.
     */
    private static Drawable createShapeFillingIcon(Drawable icon, Analysis analysis) {
        AdaptiveIconDrawable result = new AdaptiveIconDrawable(
                new ColorDrawable(analysis.backgroundColor),
                new InsetDrawable(icon, INSET, INSET, INSET, INSET));
        result.setBounds(0, 0, 1, 1);
        return result;
    }

    /** Decides whether the icon is a full bleed square icon, without reading pixels when possible. */
    private static Analysis analyze(Drawable icon) {
        int width = icon.getIntrinsicWidth();
        int height = icon.getIntrinsicHeight();
        if (width <= 0 || height <= 0) {
            return notSquare("no-intrinsic-size");
        }
        float boundsAspect = (float) width / height;
        if (boundsAspect < MIN_ASPECT || boundsAspect > MAX_ASPECT) {
            return notSquare(String.format(Locale.ENGLISH, "bounds-aspect=%.2f", boundsAspect));
        }

        // An opaque bitmap without padding covers its bounds by definition: it does not have to be
        // rasterized to know that it is a full bleed square icon.
        if (icon instanceof BitmapDrawable bitmapDrawable) {
            Bitmap bitmap = bitmapDrawable.getBitmap();
            if (bitmap != null && !bitmap.hasAlpha() && hasNoPadding(bitmapDrawable)
                    && bitmap.getWidth() == width && bitmap.getHeight() == height) {
                // The background is never visible for an opaque icon drawn 1:1.
                return Analysis.square(Color.BLACK, "opaque-square", true);
            }
        }

        int rasterWidth = width;
        int rasterHeight = height;
        if (rasterWidth > DETECT_SIZE || rasterHeight > DETECT_SIZE) {
            float scale = (float) DETECT_SIZE / Math.max(rasterWidth, rasterHeight);
            rasterWidth = Math.max(1, Math.round(rasterWidth * scale));
            rasterHeight = Math.max(1, Math.round(rasterHeight * scale));
        }

        Bitmap bitmap = Bitmap.createBitmap(rasterWidth, rasterHeight, Bitmap.Config.ARGB_8888);
        Rect oldBounds = new Rect(icon.getBounds());
        try {
            icon.setBounds(0, 0, rasterWidth, rasterHeight);
            icon.draw(new Canvas(bitmap));
        } catch (Throwable t) {
            Log.d(TAG, "Unable to render icon for silhouette analysis", t);
            return notSquare("render-failed");
        } finally {
            icon.setBounds(oldBounds);
        }

        int[] pixels = new int[rasterWidth * rasterHeight];
        bitmap.getPixels(pixels, 0, rasterWidth, 0, 0, rasterWidth, rasterHeight);
        bitmap.recycle();

        int minX = rasterWidth;
        int minY = rasterHeight;
        int maxX = -1;
        int maxY = -1;
        int visibleCount = 0;
        for (int y = 0; y < rasterHeight; y++) {
            int rowOffset = y * rasterWidth;
            for (int x = 0; x < rasterWidth; x++) {
                if ((pixels[rowOffset + x] >>> 24) <= ALPHA_THRESHOLD) {
                    continue;
                }
                visibleCount++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < 0 || maxY < 0) {
            return notSquare("no-visible-artwork");
        }

        int visibleWidth = maxX - minX + 1;
        int visibleHeight = maxY - minY + 1;
        float coverageX = visibleWidth / (float) rasterWidth;
        float coverageY = visibleHeight / (float) rasterHeight;
        if (coverageX < MIN_COVERAGE || coverageY < MIN_COVERAGE) {
            return notSquare(String.format(Locale.ENGLISH, "coverage=%.2fx%.2f",
                    coverageX, coverageY));
        }

        float aspect = (float) visibleWidth / visibleHeight;
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) {
            return notSquare(String.format(Locale.ENGLISH, "aspect=%.2f", aspect));
        }

        float fill = (float) visibleCount / (visibleWidth * visibleHeight);
        if (fill < MIN_FILL_RATIO) {
            return notSquare(String.format(Locale.ENGLISH, "fill=%.2f", fill));
        }

        return Analysis.square(sampleBorderColor(pixels, rasterWidth, minX, minY, maxX, maxY),
                String.format(Locale.ENGLISH, "coverage=%.2fx%.2f aspect=%.2f fill=%.2f",
                        coverageX, coverageY, aspect, fill),
                false);
    }

    private static boolean hasNoPadding(BitmapDrawable drawable) {
        Rect padding = new Rect();
        drawable.getPadding(padding);
        return padding.left == 0 && padding.top == 0
                && padding.right == 0 && padding.bottom == 0;
    }

    /**
     * Samples the color of the artwork along the border of its silhouette, so that any remaining
     * transparency is filled with a color that blends with the artwork.
     */
    private static int sampleBorderColor(
            int[] pixels, int width, int minX, int minY, int maxX, int maxY) {
        long sumR = 0;
        long sumG = 0;
        long sumB = 0;
        int count = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y : new int[]{minY, maxY}) {
                int pixel = pixels[y * width + x];
                if ((pixel >>> 24) <= ALPHA_THRESHOLD) {
                    continue;
                }
                sumR += Color.red(pixel);
                sumG += Color.green(pixel);
                sumB += Color.blue(pixel);
                count++;
            }
        }
        for (int y = minY; y <= maxY; y++) {
            for (int x : new int[]{minX, maxX}) {
                int pixel = pixels[y * width + x];
                if ((pixel >>> 24) <= ALPHA_THRESHOLD) {
                    continue;
                }
                sumR += Color.red(pixel);
                sumG += Color.green(pixel);
                sumB += Color.blue(pixel);
                count++;
            }
        }
        if (count == 0) {
            return Color.WHITE;
        }
        return Color.rgb((int) (sumR / count), (int) (sumG / count), (int) (sumB / count));
    }

    private static Analysis notSquare(String detail) {
        return new Analysis(false, Color.WHITE, detail, false);
    }

    /** Result of the silhouette analysis of a single icon. */
    private static final class Analysis {

        final boolean isSquare;
        final int backgroundColor;
        final String detail;
        /** True when the decision was taken without rasterizing the icon. */
        final boolean fast;

        Analysis(boolean isSquare, int backgroundColor, String detail, boolean fast) {
            this.isSquare = isSquare;
            this.backgroundColor = backgroundColor;
            this.detail = detail;
            this.fast = fast;
        }

        static Analysis square(int backgroundColor, String detail, boolean fast) {
            return new Analysis(true, backgroundColor, detail, fast);
        }
    }
}
