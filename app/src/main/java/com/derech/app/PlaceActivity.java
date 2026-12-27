package com.derech.app;

import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Picks a saved place, stop, address or point on the map. */
public class PlaceActivity extends BaseActivity {
    static Prefs.Place result;

    private PlaceFinder finder;
    private View listScroll;
    private LinearLayout mapHolder;
    private TileMap map;

    @Override
    void onTimetableReady(Bundle state) {
        Ui.Page screen = ui.screen(this, "");
        screen.bar.removeView(screen.title);
        finder = new PlaceFinder(this, ui, this, getIntent().getStringExtra("hint"), true, new PlaceFinder.Listener() {
            @Override
            public void onPlacePicked(Prefs.Place place) {
                finishWith(place);
            }

            @Override
            public void onChooseOnMap() {
                chooseOnMap();
            }
        });
        screen.bar.addView(finder.input, Ui.fillWeight());
        screen.bar.addView(ui.iconButton("✕", "Clear", view -> finder.input.setText("")));
        LinearLayout column = ui.column();
        ui.pad(column, 16, 0, 16, 0);
        column.setGravity(Gravity.CENTER_VERTICAL);
        column.setMinimumHeight(ui.dp(54));
        column.addView(ui.text("Choose on the map", 17, ui.INK, Ui.MEDIUM));
        ui.tappable(column, 0, view -> chooseOnMap());
        finder.header = column;
        screen.list.addView(finder.list);
        listScroll = screen.scroll;
        mapHolder = ui.column();
        mapHolder.setVisibility(View.GONE);
        screen.root.addView(mapHolder, new LinearLayout.LayoutParams(-1, 0, 1));
        finder.render();
        if (getIntent().getBooleanExtra("map", false)) {
            chooseOnMap();
            return;
        }
        getWindow()
                .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        finder.input.requestFocus();
    }

    private void chooseOnMap() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(finder.input.getWindowToken(), 0);
        listScroll.setVisibility(View.GONE);
        mapHolder.setVisibility(View.VISIBLE);
        if (map == null) {
            map = new TileMap(this);
            map.showCrosshair = true;
            Location location = LocationTracker.lastKnown;
            if (location != null) {
                map.moveTo(location.getLatitude(), location.getLongitude(), 15);
                map.userLat = location.getLatitude();
                map.userLon = location.getLongitude();
                map.userAccuracy = location.getAccuracy();
            }
            mapHolder.addView(map, new LinearLayout.LayoutParams(-1, 0, 1));
            mapHolder.addView(ui.primaryButton("Use the point in the middle", view -> useMapCentre()));
        }
    }

    @SuppressWarnings("deprecation")
    private void useMapCentre() {
        double lat = map.lat;
        double lon = map.lon;
        String[] name = {null};
        runInBackground(
                () -> {
                    try {
                        List<Address> addresses = Geocoder.isPresent()
                                ? new Geocoder(this, Names.hebrew ? new Locale("iw", "IL") : Locale.ENGLISH)
                                        .getFromLocation(lat, lon, 1)
                                : null;
                        if (addresses != null
                                && !addresses.isEmpty()
                                && addresses.get(0).getMaxAddressLineIndex() >= 0) {
                            name[0] = addresses.get(0).getAddressLine(0);
                            int suffix = name[0].lastIndexOf(", Israel");
                            if (suffix > 0) {
                                name[0] = name[0].substring(0, suffix);
                            }
                        }
                    } catch (IOException e) {
                        name[0] = null;
                    } catch (RuntimeException e) {
                        name[0] = null;
                    }
                    if (name[0] == null) {
                        int[] closest = lines.closestStops(lat, lon, 1);
                        name[0] = closest.length > 0 && closest[1] < 1000
                                ? "Near " + Names.stopWithCode(timetable, closest[0])
                                : "Point on the map";
                    }
                },
                () -> finishWith(new Prefs.Place(name[0], "", lat, lon)));
    }

    private void finishWith(Prefs.Place place) {
        result = place;
        Prefs.addRecent(this, place);
        setResult(RESULT_OK);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (mapHolder != null
                && mapHolder.getVisibility() == View.VISIBLE
                && !getIntent().getBooleanExtra("map", false)) {
            mapHolder.setVisibility(View.GONE);
            listScroll.setVisibility(View.VISIBLE);
            return;
        }
        super.onBackPressed();
    }
}
