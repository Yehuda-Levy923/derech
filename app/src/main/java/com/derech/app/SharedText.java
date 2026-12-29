package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the map links and addresses in a message. The rest of a message can be private, so only words
 * that clearly belong to an address are picked, and everything here works without a connection.
 */
final class SharedText {
    static final int MAX_LENGTH = 4000;

    private static final Pattern LINK =
            Pattern.compile("(?:https?://|geo:|waze://)[^\\s<>\"]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD = Pattern.compile("[^\\s,]+|,");
    private static final Pattern HOUSE = Pattern.compile("(\\d{1,3})([א-ת]?|[a-dA-D]?)['׳]?(?:[/-]\\d{1,3})?");
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]");
    private static final int LONGEST_NAME = 4;
    private static final int LONGEST_GUESS = 3;

    private static final Set<String> STREET_BEFORE =
            words("רחוב רח שדרות שד סמטת סמטה כיכר ככר street st rehov rechov sderot sderoth kikar simtat");
    private static final Set<String> STREET_AFTER =
            words("street st road rd avenue ave boulevard blvd lane ln square sq");
    private static final Set<String> LEADING_IN = words("at on to in near is address the from");
    private static final Set<String> NUMBER_WORDS = words("מספר מס no number");
    private static final Set<String> INSIDE =
            words("קומה דירה כניסה בניין בנין floor apt apartment entrance building flat");
    private static final Set<String> NOT_HOUSES = words(
            "קו קווים אוטובוס רכבת רציף שער חדר אולם שולחן מושב תחנה שעה בשעה גיל כיתה עמוד line bus train stop table"
                    + " seat room gate platform age page chapter around about");
    private static final Set<String> UNITS =
            words("דקות דק דקה שעות שעה שח שקל שקלים ימים אנשים איש מטר קמ min mins minutes"
                    + " minute hour hours pm am nis shekels people days weeks m km percent");
    private static final Set<String> COUNTRY = words("ישראל israel");

    final List<MapLink> links = new ArrayList<>();
    /** Addresses with a town, which can be looked up as they are. */
    final List<String> addresses = new ArrayList<>();
    /** What is most likely an address, for the user to correct. The message without its links if nothing is. */
    String guess = "";
    /** The whole message, if it is only the name of a town, a street or a stop. */
    String knownName = "";

    private static final class Word {
        String raw;
        String plain;
        boolean isComma;
        // Whether a sentence or a bracket ends before or after this word.
        boolean startsPart;
        boolean endsPart;
    }

    private final PlaceNames names;

    private SharedText(PlaceNames names) {
        this.names = names;
    }

    static SharedText read(String message, PlaceNames names) {
        SharedText result = new SharedText(names);
        String text = message.length() > MAX_LENGTH ? message.substring(0, MAX_LENGTH) : message;
        text = INVISIBLE.matcher(text).replaceAll("").replace('\u00A0', ' ');
        StringBuffer rest = new StringBuffer();
        Matcher link = LINK.matcher(text);
        while (link.find()) {
            MapLink found = MapLink.parse(link.group().replaceFirst("[.,;:!?)\\]]+$", ""));
            if (found != null) {
                result.links.add(found);
            }
            link.appendReplacement(rest, "\n");
        }
        link.appendTail(rest);
        String plainText = rest.toString();
        if (result.links.isEmpty()) {
            for (String line : plainText.split("\n")) {
                MapLink point = MapLink.parsePoint(line);
                if (point != null) {
                    result.links.add(point);
                }
            }
        }
        result.findAddresses(plainText);
        if (result.guess.length() == 0) {
            result.guess = plainText.trim().replaceAll("\\s+", " ");
        }
        return result;
    }

    private void findAddresses(String text) {
        List<List<Word>> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            List<Word> words = split(line);
            if (!words.isEmpty()) {
                lines.add(words);
            }
        }
        String onlyTown = onlyTown(lines);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            List<Word> line = lines.get(i);
            for (int at = 0; at < line.size(); at++) {
                Matcher house = HOUSE.matcher(line.get(at).raw);
                if (!house.matches() || at > 0 && !isHouse(line, at)) {
                    continue;
                }
                String number = house.group(1) + house.group(2);
                String street = streetBefore(line, at);
                int after = at + 1;
                if (street == null && !line.get(at).endsPart) {
                    int end = streetAfter(line, at + 1);
                    street = end < 0 ? null : raw(line, at + 1, end);
                    after = end < 0 ? after : end;
                }
                String town = townFrom(line, after);
                if (town == null && i + 1 < lines.size() && restIsAddress(line, after)) {
                    town = townAt(lines.get(i + 1), 0);
                }
                if (street == null && town != null && at <= LONGEST_GUESS && wholeLine(line, at, after)) {
                    street = raw(line, 0, at);
                }
                town = town == null ? onlyTown : town;
                if (street == null || town == null) {
                    // Without a town it can be anywhere, and "שיש 5" can be marble and not a street.
                    int start = Math.max(partStart(line, at), at - LONGEST_GUESS);
                    String likely = street == null && start < at ? raw(line, start, at) : street;
                    if (guess.length() == 0 && likely != null) {
                        guess = likely + " " + number + (town == null ? "" : ", " + town);
                    }
                    continue;
                }
                String address = street + " " + number + ", " + town;
                if (seen.add(Names.normalize(address))) {
                    addresses.add(address);
                }
            }
            addStreetsWithoutNumber(line, seen);
        }
        // A message that is nothing but the name of a town or a stop.
        if (addresses.isEmpty() && lines.size() == 1) {
            String all = Names.normalize(text);
            if (names.isTown(all) || names.isStreet(all)) {
                knownName = text.trim().replaceAll("\\s+", " ");
            }
        }
    }

    /** Adds places such as "רחוב הגפן, אפרת". */
    private void addStreetsWithoutNumber(List<Word> line, Set<String> seen) {
        for (int i = 0; i < line.size(); i++) {
            int marker = markerPrefix(line.get(i).plain);
            if (marker < 0 || line.get(i).plain.charAt(0) < 0x250) {
                continue;
            }
            for (int end = i + 2; end <= line.size() && end <= i + 1 + LONGEST_GUESS; end++) {
                if (line.get(end - 1).isComma || line.get(end - 2).endsPart || line.get(end - 1).startsPart) {
                    break;
                }
                String town = townAt(line, end < line.size() && line.get(end).isComma ? end + 1 : end);
                if (town != null) {
                    String address = line.get(i).raw.substring(marker) + " " + raw(line, i + 1, end) + ", " + town;
                    if (seen.add(Names.normalize(address))) {
                        addresses.add(address);
                    }
                    break;
                }
            }
        }
    }

    /** Whether the number at this position can be a house number, going by the words around it. */
    private static boolean isHouse(List<Word> line, int at) {
        Word before = line.get(at - 1);
        for (int prefix = 0; prefix <= hebrewPrefix(before.plain); prefix++) {
            String plain = before.plain.substring(prefix);
            if (NOT_HOUSES.contains(plain) || INSIDE.contains(plain)) {
                return false;
            }
        }
        return at + 1 >= line.size() || line.get(at).endsPart || !UNITS.contains(line.get(at + 1).plain);
    }

    /** Returns the street's name if it ends right before this position and clearly is one, or null. */
    private String streetBefore(List<Word> line, int number) {
        int end = number;
        while (end > 0 && NUMBER_WORDS.contains(line.get(end - 1).plain)) {
            end--;
        }
        int start = partStart(line, number);
        if (start >= end) {
            return null;
        }
        for (int i = Math.max(start, end - LONGEST_NAME); i < end - 1; i++) {
            int prefix = markerPrefix(line.get(i).plain);
            if (prefix >= 0) {
                return line.get(i).raw.substring(prefix) + " " + raw(line, i + 1, end);
            }
        }
        for (int i = Math.max(start, end - LONGEST_NAME); i < end; i++) {
            String plain = plain(line, i, end);
            for (int prefix = 0; prefix <= hebrewPrefix(plain); prefix++) {
                if (names.isStreet(plain.substring(prefix)) && !names.isTown(plain.substring(prefix))) {
                    return raw(line, i, end).substring(prefix);
                }
            }
        }
        // "at Ben Yehuda 50" and "Dizengoff St 50".
        int first = end;
        while (first > start && end - first < LONGEST_GUESS && isCapitalized(line.get(first - 1).raw)) {
            first--;
        }
        if (first == end) {
            return null;
        }
        boolean afterIn = first > 0 && LEADING_IN.contains(line.get(first - 1).plain);
        while (first < end - 1 && LEADING_IN.contains(line.get(first).plain)) {
            first++;
            afterIn = true;
        }
        boolean endsInStreet = end - first > 1 && STREET_AFTER.contains(line.get(end - 1).plain);
        return (afterIn || endsInStreet) && first < end ? raw(line, first, end) : null;
    }

    /** Returns where a name such as "Dizengoff Street" that starts here ends, or -1. */
    private static int streetAfter(List<Word> line, int start) {
        for (int i = start; i < line.size() && i <= start + LONGEST_GUESS; i++) {
            Word word = line.get(i);
            if (word.isComma || word.startsPart && i > start) {
                return -1;
            }
            if (i > start && STREET_AFTER.contains(word.plain)) {
                return i + 1;
            }
            if (word.endsPart || !isCapitalized(word.raw)) {
                return -1;
            }
        }
        return -1;
    }

    /** Looks for a town after the house number, past the floor, the flat and the postcode. */
    private String townFrom(List<Word> line, int start) {
        int i = skipInside(line, start);
        return i > start || start == 0 || !line.get(start - 1).endsPart ? townAt(line, i) : null;
    }

    private static int skipInside(List<Word> line, int start) {
        int i = start;
        while (i < line.size()) {
            Word word = line.get(i);
            if (word.isComma || word.raw.matches("\\d{5,7}")) {
                i++;
            } else if (INSIDE.contains(word.plain) && i + 1 < line.size()) {
                i += 2;
            } else {
                break;
            }
        }
        return i;
    }

    private static boolean restIsAddress(List<Word> line, int start) {
        return skipInside(line, start) >= line.size();
    }

    /** Whether the line holds nothing but words, a house number and a town. */
    private boolean wholeLine(List<Word> line, int number, int after) {
        if (number == 0 || partStart(line, number) > 0) {
            return false;
        }
        int i = skipInside(line, after);
        int end = i >= line.size() ? i : townEnd(line, i);
        while (end < line.size() && end >= 0) {
            Word word = line.get(end);
            if (!word.isComma && !COUNTRY.contains(word.plain) && !word.raw.matches("\\d{5,7}")) {
                return false;
            }
            end++;
        }
        return end >= 0;
    }

    private String townAt(List<Word> line, int start) {
        int end = townEnd(line, start);
        if (end < 0) {
            return null;
        }
        String town = raw(line, start, end);
        return town.substring(townPrefix(plain(line, start, end)));
    }

    /** Returns where the longest town name that starts here ends, or -1. */
    private int townEnd(List<Word> line, int start) {
        int found = -1;
        for (int end = start + 1; end <= line.size() && end <= start + LONGEST_NAME; end++) {
            if (line.get(end - 1).isComma || end - 1 > start && line.get(end - 2).endsPart) {
                break;
            }
            if (townPrefix(plain(line, start, end)) >= 0) {
                found = end;
            }
        }
        return found;
    }

    /** Returns how many letters stand before the town's name, as in "בחיפה", or -1 if this isn't a town. */
    private int townPrefix(String plain) {
        for (int prefix = 0; prefix <= hebrewPrefix(plain); prefix++) {
            if (names.isTown(plain.substring(prefix))) {
                return prefix;
            }
        }
        return -1;
    }

    /**
     * The one town that the message says something is in, or null. One-word names also have to follow
     * "in", since many of them are people's names as well.
     */
    private String onlyTown(List<List<Word>> lines) {
        String only = null;
        String onlyPlain = "";
        for (List<Word> line : lines) {
            for (int i = 0; i < line.size(); i++) {
                boolean canBeTown = !line.get(i).isComma && markerPrefix(line.get(i).plain) < 0;
                int end = canBeTown ? townEnd(line, i) : -1;
                if (end < 0) {
                    continue;
                }
                String plain = plain(line, i, end);
                int prefix = townPrefix(plain);
                boolean said = prefix > 0 || i > 0 && line.get(i - 1).plain.equals("in") || line.size() == end - i;
                if (plain.indexOf(' ') < 0 && !said) {
                    continue;
                }
                String town = plain.substring(prefix);
                if (only != null && !town.equals(onlyPlain)) {
                    return null;
                }
                only = raw(line, i, end).substring(prefix);
                onlyPlain = town;
                i = end - 1;
            }
        }
        return only;
    }

    private static int partStart(List<Word> line, int from) {
        int start = from;
        while (start > 0
                && !line.get(start).startsPart
                && !line.get(start - 1).endsPart
                && !line.get(start - 1).isComma) {
            start--;
        }
        return start;
    }

    /** Returns how many letters stand before a word for "street", as in "ברחוב", or -1 if it isn't one. */
    private static int markerPrefix(String plain) {
        for (int prefix = 0; prefix <= hebrewPrefix(plain); prefix++) {
            if (STREET_BEFORE.contains(plain.substring(prefix))) {
                return prefix;
            }
        }
        return -1;
    }

    /** Whether the word may start with a one-letter "in", "to", "from" or "the": 1 if so and 0 if not. */
    private static int hebrewPrefix(String plain) {
        return plain.length() > 3 && "בלמהו".indexOf(plain.charAt(0)) >= 0 ? 1 : 0;
    }

    private static boolean isCapitalized(String raw) {
        return raw.length() > 0 && Character.isUpperCase(raw.charAt(0));
    }

    private static String plain(List<Word> line, int from, int to) {
        StringBuilder result = new StringBuilder();
        for (int i = from; i < to; i++) {
            result.append(i > from && result.length() > 0 ? " " : "").append(line.get(i).plain);
        }
        return result.toString();
    }

    private static String raw(List<Word> line, int from, int to) {
        StringBuilder result = new StringBuilder();
        for (int i = from; i < to; i++) {
            result.append(i > from ? " " : "").append(line.get(i).raw);
        }
        return result.toString();
    }

    private static List<Word> split(String line) {
        List<Word> result = new ArrayList<>();
        Matcher matcher = WORD.matcher(line);
        boolean startsPart = false;
        while (matcher.find()) {
            String whole = matcher.group();
            Word word = new Word();
            word.isComma = whole.equals(",");
            word.raw = whole.replaceFirst("^[^\\p{L}\\p{N}]+", "").replaceFirst("[^\\p{L}\\p{N}'׳]+$", "");
            word.plain = Names.normalize(word.raw);
            if (!word.isComma && word.plain.length() == 0) {
                // A dash, a bullet or an emoji between words.
                startsPart = true;
                if (!result.isEmpty()) {
                    result.get(result.size() - 1).endsPart = true;
                }
                continue;
            }
            boolean abbreviated = STREET_AFTER.contains(word.plain) || markerPrefix(word.plain) >= 0;
            word.startsPart = startsPart || !word.isComma && !whole.startsWith(word.raw);
            word.endsPart = !word.isComma && !whole.endsWith(word.raw) && !(abbreviated && whole.endsWith("."));
            startsPart = false;
            result.add(word);
        }
        return result;
    }

    private static Set<String> words(String list) {
        Set<String> result = new HashSet<>();
        for (String word : Arrays.asList(list.split(" "))) {
            result.add(Names.normalize(word));
        }
        return result;
    }
}
