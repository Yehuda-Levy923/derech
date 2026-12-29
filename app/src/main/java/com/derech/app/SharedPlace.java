package com.derech.app;

import android.app.Activity;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a message shared from another app into a place. Only a map link or an address found in it is ever
 * looked up, and when it isn't clear which place is meant, the user chooses.
 */
final class SharedPlace {
    // Two links to one place can differ by a little.
    private static final int SAME_PLACE_METRES = 300;
    private static final int MOST_LINKS = 4;
    private static final int LONGEST_SELECTION = 80;
    private static final int LONGEST_GUESS = 300;

    interface Listener {
        void onPlace(Prefs.Place place);

        /** Called with an address that needs the user to pick one of the results. */
        void onAddress(String address);
    }

    private final Activity activity;
    private final Lines lines;
    private final Listener listener;

    private SharedText text;
    private final List<Prefs.Place> places = new ArrayList<>();
    private final List<String> addresses = new ArrayList<>();
    // Words that the user picks a result for.
    private String words = "";
    private boolean isAbroad;
    private boolean linkFailed;

    private SharedPlace(Activity activity, Lines lines, Listener listener) {
        this.activity = activity;
        this.lines = lines;
        this.listener = listener;
    }

    /**
     * @param isSelection whether the user picked out these words, so that they can be looked up as they are
     */
    static void open(Activity activity, Lines lines, String message, boolean isSelection, Listener listener) {
        SharedPlace shared = new SharedPlace(activity, lines, listener);
        shared.inBackground(() -> shared.read(message, isSelection), shared::choose);
    }

    /** Whether text put in a search box is a message, and not something the user typed to search for. */
    static boolean isMessage(String text, int inserted) {
        return inserted > 1
                && (text.contains("://") || text.trim().indexOf('\n') > 0 || inserted > 30 && text.length() > 60);
    }

    private void inBackground(Runnable background, Runnable afterwards) {
        AppData.BACKGROUND.execute(() -> {
            background.run();
            AppData.onMainThread(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    afterwards.run();
                }
            });
        });
    }

    private void read(String message, boolean isSelection) {
        text = SharedText.read(message, PlaceNames.of(lines.timetable));
        for (MapLink link : text.links) {
            addPlace(link);
        }
        for (int i = 0; i < text.links.size() && i < MOST_LINKS && places.isEmpty(); i++) {
            MapLink link = text.links.get(i);
            if (link.shortUrl != null) {
                try {
                    link = MapLink.follow(link.shortUrl);
                } catch (IOException e) {
                    link = null;
                }
                linkFailed |= link == null;
            }
            if (link != null) {
                addPlace(link);
                addAddress(link);
            }
        }
        if (places.isEmpty() && addresses.isEmpty()) {
            addresses.addAll(text.addresses);
        }
        for (Prefs.Place place : places) {
            if (place.name.length() == 0) {
                place.name = Places.nameOf(activity, lines, place.lat, place.lon);
            }
        }
        boolean isName = text.knownName.length() > 0 || isSelection && text.links.isEmpty();
        if (isName && addresses.isEmpty() && message.length() <= LONGEST_SELECTION) {
            words = message.trim();
        }
    }

    private void addPlace(MapLink link) {
        if (!link.hasPoint) {
            return;
        }
        if (!Places.isInIsrael(link.lat, link.lon)) {
            isAbroad = true;
            return;
        }
        for (Prefs.Place place : places) {
            if (RideGuide.metresBetween(new double[] {place.lat, place.lon}, new double[] {link.lat, link.lon})
                    < SAME_PLACE_METRES) {
                place.name = place.name.length() == 0 ? link.name : place.name;
                return;
            }
        }
        places.add(new Prefs.Place(link.name, "", link.lat, link.lon));
    }

    private void addAddress(MapLink link) {
        if (link.words.length() > 0 && !addresses.contains(link.words)) {
            addresses.add(link.words);
        }
    }

    private void choose() {
        int found = places.size() + addresses.size();
        if (words.length() > 0) {
            listener.onAddress(words);
        } else if (found == 0) {
            askForAddress();
        } else if (found == 1) {
            pick(0);
        } else {
            String[] rows = new String[found];
            for (int i = 0; i < found; i++) {
                rows[i] = i < places.size() ? places.get(i).name : addresses.get(i - places.size());
            }
            BottomSheet.choose(activity, "Go where?", rows, -1, this::pick);
        }
    }

    private void askForAddress() {
        if (isAbroad) {
            Ui.toast(activity, "That place isn't in Israel.");
        } else if (text.guess.length() > 0) {
            String guess = text.guess.length() > LONGEST_GUESS ? text.guess.substring(0, LONGEST_GUESS) : text.guess;
            BottomSheet.askToShorten(activity, "Leave only the address", guess, "Search", address -> {
                if (address.length() > 0) {
                    listener.onAddress(address);
                }
            });
        } else {
            Ui.toast(
                    activity,
                    linkFailed ? "Couldn't open that link. Check the connection." : "There's no address in that.");
        }
    }

    private void pick(int index) {
        if (index < places.size()) {
            listener.onPlace(places.get(index));
            return;
        }
        String address = addresses.get(index - places.size());
        Ui.toast(activity, "Finding " + address);
        List<Prefs.Place> results = new ArrayList<>();
        inBackground(
                () -> {
                    results.addAll(Places.find(activity, address));
                    int comma = address.indexOf(',');
                    // A map app puts the business first, which the geocoder may not know.
                    if (results.isEmpty() && address.substring(comma + 1).matches(".*\\d.*,.*")) {
                        results.addAll(Places.find(
                                activity, address.substring(comma + 1).trim()));
                    }
                },
                () -> {
                    Ui.hideToast(activity);
                    if (isCertain(address, results)) {
                        listener.onPlace(results.get(0));
                    } else {
                        listener.onAddress(address);
                    }
                });
    }

    /** Whether every result is the same place, and it has the house number that was asked for. */
    static boolean isCertain(String address, List<Prefs.Place> results) {
        if (results.isEmpty()) {
            return false;
        }
        Prefs.Place first = results.get(0);
        for (Prefs.Place place : results) {
            if (RideGuide.metresBetween(new double[] {first.lat, first.lon}, new double[] {place.lat, place.lon})
                    > SAME_PLACE_METRES) {
                return false;
            }
        }
        String answer = " " + Names.normalize(first.name + " " + first.detail) + " ";
        boolean hasNumber = false;
        boolean sharesWord = false;
        for (String word : Names.normalize(address).split(" ")) {
            boolean isNumber = word.matches("\\d{1,3}[^\\d]?");
            hasNumber |= isNumber;
            if (isNumber && answer.matches(".* " + word.replaceAll("\\D", "") + "\\D.*")) {
                return true;
            }
            sharesWord |= word.length() > 2 && answer.contains(" " + word + " ");
        }
        return !hasNumber && sharesWord;
    }
}
