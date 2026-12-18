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
package com.android.launcher3.allapps;

import android.content.Context;
import android.content.SharedPreferences;

import com.android.launcher3.util.ComponentKey;

import java.util.HashMap;
import java.util.Map;

/**
 * Tracks how often every app was launched, so that the app drawer can order the apps by usage.
 *
 * <p>Counts are keyed by {@link ComponentKey}, which contains the user handle: the same package
 * installed in the personal space and in a profile (for example the private space) is therefore
 * counted separately.
 */
public final class AppLaunchCounts {

    private static final String PREFS_NAME = "app_launch_counts";

    private AppLaunchCounts() { }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Increments the launch count of the given app. */
    public static void record(Context context, ComponentKey key) {
        SharedPreferences prefs = getPrefs(context);
        String name = key.toString();
        prefs.edit().putInt(name, prefs.getInt(name, 0) + 1).apply();
    }

    /** Returns the launch count of every app, keyed by the string form of its component key. */
    public static Map<String, Integer> getCounts(Context context) {
        Map<String, ?> stored = getPrefs(context).getAll();
        Map<String, Integer> counts = new HashMap<>(stored.size());
        for (Map.Entry<String, ?> entry : stored.entrySet()) {
            if (entry.getValue() instanceof Integer) {
                counts.put(entry.getKey(), (Integer) entry.getValue());
            }
        }
        return counts;
    }
}
