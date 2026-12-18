/*
 * Copyright (C) 2022 The Android Open Source Project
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

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageItemInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.Log;

import androidx.annotation.Nullable;

import com.android.launcher3.R;
import com.android.launcher3.config.FeatureFlags;
import com.android.launcher3.dagger.ApplicationContext;
import com.android.launcher3.dagger.LauncherAppSingleton;
import com.android.launcher3.graphics.ThemeManager;

import org.xmlpull.v1.XmlPullParser;

import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.inject.Inject;

/**
 * Extension of {@link IconProvider} with support for overriding theme icons
 */
@LauncherAppSingleton
public class LauncherIconProvider extends IconProvider {

    private static final String TAG_ICON = "icon";
    private static final String ATTR_PACKAGE = "package";
    private static final String ATTR_DRAWABLE = "drawable";

    private static final String TAG = "LIconProvider";
    public static final String GOOGLE_CALENDAR_PACKAGE = "com.google.android.calendar";
    public static final String GOOGLE_CLOCK_PACKAGE = "com.google.android.deskclock";
    private static final ComponentName GOOGLE_CALENDAR_COMPONENT = new ComponentName(
            GOOGLE_CALENDAR_PACKAGE, "com.android.calendar.AllInOneActivity");
    private static final String DYNAMIC_ICONS_METADATA_KEY = ".dynamic_icons";
    private static final Map<String, ThemeData> DISABLED_MAP = Collections.emptyMap();

    /** Launcher activities per package, used to only clip real app icons. */
    private final Map<String, Set<String>> mLauncherActivities = new ArrayMap<>();

    private Map<String, ThemeData> mThemedIconMap;

    protected final ThemeManager mThemeManager;

    @Inject
    public LauncherIconProvider(
            @ApplicationContext Context context,
            ThemeManager themeManager) {
        super(context);
        mThemeManager = themeManager;
        mThemedIconMap = FeatureFlags.USE_LOCAL_ICON_OVERRIDES.get() ? null : DISABLED_MAP;
    }

    @Override
    protected ThemeData getThemeDataForPackage(String packageName) {
        return getThemedIconMap().get(packageName);
    }

    @Override
    public Drawable getIcon(ComponentInfo info, int iconDpi) {
        Drawable icon = loadGoogleDynamicIcon(info.packageName, iconDpi);
        if (icon == null) {
            icon = super.getIcon(info, iconDpi);
        }
        // Only real launcher entries (the icons shown in the drawer and on the workspace) take part
        // in the icon shape clipping: widget providers and shortcut providers are loaded through
        // the same provider but are not app icons.
        if (!isLauncherComponent(info)) {
            return icon;
        }
        return SquareIconShapeClipper.wrapIfSquare(getIconCacheKey(info), icon);
    }

    @Override
    public Drawable getIcon(ApplicationInfo info, int iconDpi) {
        Drawable icon = loadGoogleDynamicIcon(info.packageName, iconDpi);
        if (icon == null) {
            icon = super.getIcon(info, iconDpi);
        }
        return SquareIconShapeClipper.wrapIfSquare(getIconCacheKey(info), icon);
    }

    /**
     * Returns whether the given component is an activity that the launcher shows as an app entry,
     * i.e. it resolves for {@code MAIN}/{@code LAUNCHER}. The result is cached per package.
     */
    private boolean isLauncherComponent(ComponentInfo info) {
        ComponentName component = info.getComponentName();
        if (component == null) {
            return false;
        }
        // Icons are loaded for profiles as well (for example the private space), so the launcher
        // activities have to be queried for the user the icon belongs to, not for the main user.
        UserHandle user = info.applicationInfo != null
                ? UserHandle.getUserHandleForUid(info.applicationInfo.uid)
                : Process.myUserHandle();
        String packageName = component.getPackageName();
        String cacheKey = packageName + "#" + user.hashCode();
        Set<String> launcherActivities = mLauncherActivities.get(cacheKey);
        if (launcherActivities == null) {
            launcherActivities = new HashSet<>();
            LauncherApps launcherApps = mContext.getSystemService(LauncherApps.class);
            if (launcherApps != null) {
                for (LauncherActivityInfo activityInfo
                        : launcherApps.getActivityList(packageName, user)) {
                    launcherActivities.add(activityInfo.getComponentName().getClassName());
                }
            }
            mLauncherActivities.put(cacheKey, launcherActivities);
        }
        return launcherActivities.contains(component.getClassName());
    }

    /**
     * Key used to cache the silhouette analysis of an icon. It contains the component and the
     * version of the app, so that an app update is analyzed again instead of reusing the verdict
     * of its previous icon.
     */
    private static String getIconCacheKey(PackageItemInfo info) {
        String key = info instanceof ComponentInfo && !TextUtils.isEmpty(info.name)
                ? info.packageName + "/" + info.name
                : info.packageName;
        ApplicationInfo appInfo = info instanceof ComponentInfo componentInfo
                ? componentInfo.applicationInfo
                : (ApplicationInfo) info;
        if (appInfo != null) {
            key += "#" + Integer.toHexString(String.valueOf(appInfo.sourceDir).hashCode())
                    + ":" + appInfo.longVersionCode;
        }
        return key;
    }

    @Override
    public PersistedItemState getStateForApp(@Nullable ApplicationInfo appInfo) {
        if (appInfo != null) {
            if (GOOGLE_CALENDAR_PACKAGE.equals(appInfo.packageName)) {
                return getApplicationInfoHash(appInfo)
                        .withAdditionalValues(GOOGLE_CALENDAR_PACKAGE, Integer.toString(getDay()));
            }
            if (GOOGLE_CLOCK_PACKAGE.equals(appInfo.packageName)) {
                return getApplicationInfoHash(appInfo)
                        .withAdditionalValues(GOOGLE_CLOCK_PACKAGE);
            }
        }
        return super.getStateForApp(appInfo);
    }

    @Nullable
    private Drawable loadGoogleDynamicIcon(String packageName, int iconDpi) {
        if (GOOGLE_CALENDAR_PACKAGE.equals(packageName)) {
            return loadGoogleCalendarDrawable(iconDpi);
        }
        if (GOOGLE_CLOCK_PACKAGE.equals(packageName)) {
            return ClockDrawableWrapper.forPackage(mContext, packageName, iconDpi);
        }
        return null;
    }

    @Nullable
    private Drawable loadGoogleCalendarDrawable(int iconDpi) {
        PackageManager pm = mContext.getPackageManager();
        try {
            Bundle metadata = pm.getActivityInfo(GOOGLE_CALENDAR_COMPONENT,
                    PackageManager.MATCH_UNINSTALLED_PACKAGES
                            | PackageManager.GET_META_DATA).metaData;
            if (metadata == null) {
                return null;
            }
            int arrayId = metadata.getInt(
                    GOOGLE_CALENDAR_PACKAGE + DYNAMIC_ICONS_METADATA_KEY, Resources.ID_NULL);
            if (arrayId == Resources.ID_NULL) {
                return null;
            }
            Resources resources = pm.getResourcesForApplication(GOOGLE_CALENDAR_PACKAGE);
            TypedArray icons = resources.obtainTypedArray(arrayId);
            int iconId;
            try {
                iconId = icons.getResourceId(getDay(), Resources.ID_NULL);
            } finally {
                icons.recycle();
            }
            if (iconId == Resources.ID_NULL) {
                return null;
            }
            Drawable drawable = resources.getDrawableForDensity(iconId, iconDpi, null);
            if (drawable == null) {
                return null;
            }
            ThemeData td = getThemeDataForPackage(GOOGLE_CALENDAR_PACKAGE);
            if (ATLEAST_T && drawable instanceof AdaptiveIconDrawable && td != null) {
                AdaptiveIconDrawable aid = (AdaptiveIconDrawable) drawable;
                if (aid.getMonochrome() == null
                        && "array".equals(td.mResources.getResourceTypeName(td.mResID))) {
                    TypedArray themeIcons = td.mResources.obtainTypedArray(td.mResID);
                    int monoId;
                    try {
                        monoId = themeIcons.getResourceId(getDay(), Resources.ID_NULL);
                    } finally {
                        themeIcons.recycle();
                    }
                    if (monoId != Resources.ID_NULL) {
                        drawable = new AdaptiveIconDrawable(aid.getBackground(),
                                aid.getForeground(),
                                new ThemeData(td.mResources, monoId).loadPaddedDrawable());
                    }
                }
            }
            return drawable;
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            Log.d(TAG, "Unable to load Google Calendar dynamic icon", e);
            return null;
        }
    }

    private static int getDay() {
        return Calendar.getInstance().get(Calendar.DAY_OF_MONTH) - 1;
    }

    @Override
    public void updateSystemState() {
        super.updateSystemState();
        mSystemState = mSystemState.withTheme(
                mThemeManager.getIconState().getThemeCode(),
                mThemeManager.getIconState().isCircle());
    }

    private Map<String, ThemeData> getThemedIconMap() {
        if (mThemedIconMap != null) {
            return mThemedIconMap;
        }
        ArrayMap<String, ThemeData> map = new ArrayMap<>();
        Resources res = mContext.getResources();
        try (XmlResourceParser parser = res.getXml(R.xml.grayscale_icon_map)) {
            final int depth = parser.getDepth();
            int type;
            while ((type = parser.next()) != XmlPullParser.START_TAG
                    && type != XmlPullParser.END_DOCUMENT);

            while (((type = parser.next()) != XmlPullParser.END_TAG
                    || parser.getDepth() > depth) && type != XmlPullParser.END_DOCUMENT) {
                if (type != XmlPullParser.START_TAG) {
                    continue;
                }
                if (TAG_ICON.equals(parser.getName())) {
                    String pkg = parser.getAttributeValue(null, ATTR_PACKAGE);
                    int iconId = parser.getAttributeResourceValue(null, ATTR_DRAWABLE, 0);
                    if (iconId != 0 && !TextUtils.isEmpty(pkg)) {
                        map.put(pkg, new ThemeData(res, iconId));
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Unable to parse icon map", e);
        }
        mThemedIconMap = map;
        return mThemedIconMap;
    }
}
