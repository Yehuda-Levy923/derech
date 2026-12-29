package com.derech.app;

import java.util.HashSet;
import java.util.Set;

/** Names of towns and streets, taken from the timetable's stops, to recognize them without a connection. */
final class PlaceNames {
    // How English speakers spell towns that the timetable spells differently.
    private static final String[] OTHER_SPELLINGS = {
        "Tel Aviv",
        "Beer Sheva",
        "Beersheba",
        "Bet Shemesh",
        "Beit Shemesh",
        "Petah Tikva",
        "Petach Tikva",
        "Modiin",
        "Raanana",
        "Herzliya",
        "Rishon Lezion",
        "Nes Ziona",
        "Kfar Saba",
        "Bnei Brak",
        "Zichron Yaakov",
        "Hod Hasharon",
        "Kiryat Gat",
        "Tzfat",
        "Safed",
        "Acre",
        "Akko",
        "Nahariya",
        "Netanya",
        "Jerusalem",
        "תל אביב",
        "באר שבע",
        "מודיעין",
        "פתח תקווה",
        "פתח תקוה",
        "קרית גת",
        "קריית גת"
    };
    private static final int SHORTEST_SOUND = 5;

    private static PlaceNames cached;
    private static Timetable cachedFor;

    private final Set<String> towns = new HashSet<>();
    private final Set<String> townSounds = new HashSet<>();
    private final Set<String> streets = new HashSet<>();

    PlaceNames() {
        for (String town : OTHER_SPELLINGS) {
            addTown(town);
        }
    }

    static synchronized PlaceNames of(Timetable timetable) {
        if (cached == null || cachedFor != timetable) {
            PlaceNames names = new PlaceNames();
            for (int i = 0; i < timetable.cityName.length; i++) {
                names.addTown(timetable.text(timetable.cityName[i]));
                if (timetable.cityNameEn[i] >= 0) {
                    names.addTown(timetable.text(timetable.cityNameEn[i]));
                }
            }
            for (int i = 0; i < timetable.stopCount(); i++) {
                names.addStop(timetable.text(timetable.stopName[i]));
                if (timetable.stopNameEn[i] >= 0) {
                    names.addStop(timetable.text(timetable.stopNameEn[i]));
                }
            }
            cached = names;
            cachedFor = timetable;
        }
        return cached;
    }

    void addTown(String name) {
        String plain = Names.normalize(name);
        if (plain.length() < 2) {
            return;
        }
        towns.add(plain);
        String sound = Names.soundOf(plain);
        if (isLatin(plain) && sound.length() >= SHORTEST_SOUND && sound.indexOf(' ') > 0) {
            townSounds.add(sound);
        }
    }

    /** Most stops are named after the streets that meet there, as in "Dizengoff/Frishman". */
    void addStop(String name) {
        for (String part : name.split("/")) {
            String plain = Names.normalize(part);
            if (plain.length() >= 3 && !plain.matches(".*\\d.*")) {
                streets.add(plain);
            }
        }
    }

    boolean isTown(String plain) {
        return towns.contains(plain) || isLatin(plain) && townSounds.contains(Names.soundOf(plain));
    }

    boolean isStreet(String plain) {
        return streets.contains(plain);
    }

    private static boolean isLatin(String plain) {
        return plain.length() > 0 && plain.charAt(0) < 0x250;
    }
}
