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
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.util.Log;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders legacy (non-adaptive) icons whose artwork is a square or a rounded square so that the
 * artwork fills the configured launcher icon shape and is clipped by it, instead of being scaled
 * down and drawn on top of a background plate.
 *
 * <p>Icons with any other silhouette, adaptive icons and icons whose artwork does not reach the
 * drawable edges keep the regular wrapping behavior.
 */
public final class SquareIconShapeClipper {

    private static final String TAG = "SquareIconClipper";

    /** Raster size used to analyze the icon silhouette. */
    private static final int DETECT_SIZE = 48;

    /** Alpha value above which a pixel is considered part of the artwork. */
    private static final int ALPHA_THRESHOLD = 40;

    /** Allowed aspect ratio range of the visible silhouette. */
    private static final float MIN_ASPECT_RATIO = 0.9f;
    private static final float MAX_ASPECT_RATIO = 1.1f;

    /** Minimum fraction of the silhouette's bounding box that the artwork has to cover. */
    private static final float MIN_FILL_RATIO = 0.85f;

    /** The artwork has to reach the drawable edges, otherwise it is not treated as a square. */
    private static final float MIN_BOUNDS_COVERAGE = 0.9f;

    /**
     * Bounds aspect ratio limits implied by the silhouette limits above: artwork that reaches the
     * drawable edges has the aspect ratio of the drawable itself.
     */
    private static final float MIN_BOUNDS_ASPECT_RATIO = MIN_ASPECT_RATIO * MIN_BOUNDS_COVERAGE;
    private static final float MAX_BOUNDS_ASPECT_RATIO = MAX_ASPECT_RATIO / MIN_BOUNDS_COVERAGE;

    private static final Map<String, Analysis> sCache = new ConcurrentHashMap<>();

    private SquareIconShapeClipper() { }

    /**
     * Returns {@code icon} wrapped into an adaptive icon that fills the configured launcher icon
     * shape when it is a square or rounded square legacy icon, and the drawable unchanged
     * otherwise.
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
            analysis = analyze(icon);
            if (cacheKey != null) {
                sCache.put(cacheKey, analysis);
            }
        }
        return analysis.isSquare ? createShapeFillingIcon(icon, analysis.backgroundColor) : icon;
    }

    /**
     * Wraps the artwork into an adaptive icon whose foreground covers the whole icon shape, so
     * that the shape mask clips the artwork instead of shrinking it.
     */
    private static Drawable createShapeFillingIcon(Drawable icon, int backgroundColor) {
        // Adaptive icon layers are laid out bigger than the icon bounds by the extra inset
        // fraction, so inset the artwork by the matching ratio to make it fill the icon bounds.
        float extraInset = AdaptiveIconDrawable.getExtraInsetFraction();
        float inset = extraInset / (1 + 2 * extraInset);
        AdaptiveIconDrawable result = new AdaptiveIconDrawable(
                new ColorDrawable(backgroundColor),
                new InsetDrawable(icon, inset, inset, inset, inset));
        result.setBounds(0, 0, 1, 1);
        return result;
    }

    /** Renders the icon into a small raster and measures its visible silhouette. */
    private static Analysis analyze(Drawable icon) {
        int width = icon.getIntrinsicWidth();
        int height = icon.getIntrinsicHeight();

        // Artwork that reaches the drawable edges has the aspect ratio of the drawable itself, so
        // a drawable with a clearly non-square aspect ratio can be rejected without rendering it.
        if (width > 0 && height > 0) {
            float boundsAspectRatio = (float) width / height;
            if (boundsAspectRatio < MIN_BOUNDS_ASPECT_RATIO
                    || boundsAspectRatio > MAX_BOUNDS_ASPECT_RATIO) {
                return Analysis.NOT_SQUARE;
            }
        }

        if (width <= 0 || height <= 0) {
            width = DETECT_SIZE;
            height = DETECT_SIZE;
        } else if (width > DETECT_SIZE || height > DETECT_SIZE) {
            float scale = (float) DETECT_SIZE / Math.max(width, height);
            width = Math.max(1, Math.round(width * scale));
            height = Math.max(1, Math.round(height * scale));
        }

        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Rect oldBounds = new Rect(icon.getBounds());
        try {
            icon.setBounds(0, 0, width, height);
            icon.draw(new Canvas(bitmap));
        } catch (Throwable t) {
            Log.d(TAG, "Unable to render icon for silhouette analysis", t);
            return Analysis.NOT_SQUARE;
        } finally {
            icon.setBounds(oldBounds);
        }

        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        bitmap.recycle();

        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        int visibleCount = 0;
        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            for (int x = 0; x < width; x++) {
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
            return Analysis.NOT_SQUARE;
        }

        int visibleWidth = maxX - minX + 1;
        int visibleHeight = maxY - minY + 1;
        if (visibleWidth < width * MIN_BOUNDS_COVERAGE
                || visibleHeight < height * MIN_BOUNDS_COVERAGE) {
            return Analysis.NOT_SQUARE;
        }

        float aspectRatio = (float) visibleWidth / visibleHeight;
        if (aspectRatio < MIN_ASPECT_RATIO || aspectRatio > MAX_ASPECT_RATIO) {
            return Analysis.NOT_SQUARE;
        }

        float fillRatio = (float) visibleCount / (visibleWidth * visibleHeight);
        if (fillRatio < MIN_FILL_RATIO) {
            return Analysis.NOT_SQUARE;
        }

        return new Analysis(true, sampleBorderColor(pixels, width, minX, minY, maxX, maxY));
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

    /** Result of the silhouette analysis of a single icon. */
    private static final class Analysis {

        static final Analysis NOT_SQUARE = new Analysis(false, Color.WHITE);

        final boolean isSquare;
        final int backgroundColor;

        Analysis(boolean isSquare, int backgroundColor) {
            this.isSquare = isSquare;
            this.backgroundColor = backgroundColor;
        }
    }
}
