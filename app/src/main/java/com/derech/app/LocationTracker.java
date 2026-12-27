package com.derech.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import java.util.List;

/** Provides the user's location. */
final class LocationTracker implements LocationListener {
    static volatile Location lastKnown;
    private static long savedAt;

    private LocationManager manager;
    private Listener listener;
    private Context appContext;

    interface Listener {
        void onLocation(Location location);
    }

    static boolean isAllowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
    }

    static void requestPermission(Activity activity, int code) {
        activity.requestPermissions(
                new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                code);
    }

    void start(Context context, long every, Listener newListener) {
        stop();
        if (!isAllowed(context)) {
            return;
        }
        listener = newListener;
        appContext = context.getApplicationContext();
        manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            return;
        }
        try {
            List<String> have = manager.getAllProviders();
            for (String provider :
                    new String[] {"fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                if (!have.contains(provider)) {
                    continue;
                }
                Location location = manager.getLastKnownLocation(provider);
                if (location != null && System.currentTimeMillis() - location.getTime() < 5 * 60000L) {
                    onLocationChanged(location);
                }
                manager.requestLocationUpdates(provider, every, 0, this, Looper.getMainLooper());
            }
        } catch (SecurityException e) {
            // Permission was revoked in the meantime.
        } catch (IllegalArgumentException e) {
            // The device has no such provider.
        }
    }

    void stop() {
        if (manager != null) {
            manager.removeUpdates(this);
            manager = null;
        }
        listener = null;
    }

    @Override
    public void onLocationChanged(Location location) {
        Location previous = lastKnown;
        // Don't let a rough fix replace a recent accurate one.
        if (previous != null
                && location.getTime() - previous.getTime() < 20000
                && location.getAccuracy() > previous.getAccuracy() * 1.5f) {
            return;
        }
        lastKnown = location;
        if (appContext != null && Math.abs(location.getTime() - savedAt) > 120000) {
            savedAt = location.getTime();
            Prefs.lastLocation(appContext, location.getLatitude(), location.getLongitude());
        }
        if (listener != null) {
            listener.onLocation(location);
        }
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle state) {}

    @Override
    public void onProviderEnabled(String provider) {}

    @Override
    public void onProviderDisabled(String provider) {}

    static Location recentLocation(long secs) {
        Location location = lastKnown;
        return location != null && System.currentTimeMillis() - location.getTime() < secs * 1000 ? location : null;
    }
}
