package com.derech.app;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The place that a link from Google Maps, Waze, Apple Maps or a location pin points at. */
final class MapLink {
    private static final String NUMBER = "(-?\\d{1,3}\\.\\d+)";
    private static final Pattern POINT = Pattern.compile("^\\s*(?:loc:)?" + NUMBER + "\\s*,\\s*" + NUMBER);
    private static final Pattern WRITTEN_POINT =
            Pattern.compile("(?<![\\d.])(\\d{1,3}\\.\\d{3,})\\s*,\\s*(\\d{1,3}\\.\\d{3,})");
    private static final Pattern DEGREES = Pattern.compile(
            "(\\d{1,2})°\\s*(\\d{1,2})['′]\\s*([\\d.]+)[\"″]\\s*N[\\s,]+(\\d{1,3})°\\s*(\\d{1,2})['′]\\s*([\\d.]+)[\"″]\\s*E");
    private static final Pattern PIN = Pattern.compile("!3d" + NUMBER + "!4d" + NUMBER);
    private static final Pattern LABEL = Pattern.compile("\\((.+)\\)\\s*$");
    private static final Pattern GOOGLE =
            Pattern.compile("(?:[a-z0-9-]+\\.)*google\\.(?:com|[a-z]{2}|(?:co|com)\\.[a-z]{2})");
    private static final Pattern WAZE_HASH = Pattern.compile("/ul/h([0-9b-hjkmnp-z]{6,12})/?");
    private static final String HASH_DIGITS = "0123456789bcdefghjkmnpqrstuvwxyz";
    private static final int MOST_REDIRECTS = 4;

    boolean hasPoint;
    double lat;
    double lon;
    String name = "";
    // Words to look up when the link has no coordinates, such as "Café, Main St 5, Haifa".
    String words = "";
    // Set instead of the above for a short link, which has to be followed to see where it goes.
    String shortUrl;

    /** Returns null if the link isn't a map link that this app can read. */
    static MapLink parse(String link) {
        MapLink result = new MapLink();
        if (link.regionMatches(true, 0, "geo:", 0, 4)) {
            result.readGeo(link.substring(4));
        } else if (link.regionMatches(true, 0, "waze:", 0, 5)) {
            result.readWaze("", queryOf(link));
        } else {
            URL url;
            try {
                url = new URL(link);
            } catch (MalformedURLException e) {
                return null;
            }
            String host = url.getHost().toLowerCase();
            String path = url.getPath();
            if (isShort(host, path)) {
                // The rest of the address only says who shared it.
                result.shortUrl = "https://" + host + path;
            } else if (GOOGLE.matcher(host).matches() && (host.startsWith("maps.") || path.startsWith("/maps"))) {
                result.readGoogle(path, url.getQuery());
            } else if (host.equals("waze.com") || host.endsWith(".waze.com")) {
                result.readWaze(path, url.getQuery());
            } else if (host.equals("maps.apple.com")) {
                result.readApple(url.getQuery());
            }
        }
        return result.hasPoint || result.words.length() > 0 || result.shortUrl != null ? result : null;
    }

    /** Reads coordinates written as text, such as "31.7767, 35.2345". Returns null if there are none. */
    static MapLink parsePoint(String text) {
        MapLink result = new MapLink();
        Matcher point = WRITTEN_POINT.matcher(text);
        if (point.find()) {
            result.setPoint(point.group(1), point.group(2));
        } else {
            result.readPoint(text);
        }
        return result.hasPoint ? result : null;
    }

    private static boolean isShort(String host, String path) {
        return path.length() > 1
                && (host.equals("maps.app.goo.gl")
                        || host.equals("goo.gl") && path.startsWith("/maps/")
                        || host.equals("maps.apple"));
    }

    /**
     * Asks where a short link goes, without opening the page. Only the link is sent. Returns null if
     * it doesn't lead to a place.
     */
    static MapLink follow(String shortUrl) throws IOException {
        String url = shortUrl;
        for (int i = 0; i < MOST_REDIRECTS; i++) {
            HttpURLConnection connection = Http.open(url, 10000);
            String target;
            try {
                connection.setInstanceFollowRedirects(false);
                // A phone's browser gets a page that opens the map app, and anything else gets the address.
                connection.setRequestProperty("User-Agent", "Derech");
                int code = connection.getResponseCode();
                target = code >= 300 && code < 400 ? connection.getHeaderField("Location") : null;
            } finally {
                connection.disconnect();
            }
            if (target == null) {
                return null;
            }
            try {
                url = withoutConsentPage(new URL(new URL(url), target).toString());
            } catch (MalformedURLException e) {
                // An address for one app only, such as "intent://".
                return null;
            }
            MapLink link = parse(url);
            if (link == null) {
                URL next = new URL(url);
                if (!next.getProtocol().equals("https")
                        || !GOOGLE.matcher(next.getHost()).matches()) {
                    return null;
                }
            } else if (link.shortUrl == null) {
                return link;
            } else {
                url = link.shortUrl;
            }
        }
        return null;
    }

    private static String withoutConsentPage(String url) throws MalformedURLException {
        URL parsed = new URL(url);
        String wanted = parsed.getHost().startsWith("consent.google.") ? parameter(parsed.getQuery(), "continue") : "";
        return wanted.startsWith("https://") ? wanted : url;
    }

    private void readGeo(String rest) {
        int question = rest.indexOf('?');
        String wanted = question < 0 ? "" : parameter(rest.substring(question + 1), "q");
        // In "geo:0,0?q=Main St 5" only the query means something.
        if (readPoint(wanted)) {
            Matcher label = LABEL.matcher(wanted);
            name = label.find() ? label.group(1).trim() : "";
        } else if (wanted.trim().length() > 0) {
            words = wanted.trim();
        } else {
            readPoint(question < 0 ? rest : rest.substring(0, question));
        }
    }

    private void readGoogle(String path, String query) {
        String[] parts = path.split("/");
        String place = "";
        String view = "";
        for (int i = 2; i < parts.length; i++) {
            String part = decode(parts[i]);
            boolean named = i >= 3 && (parts[2].equals("place") || parts[2].equals("search") || parts[2].equals("dir"));
            if (part.startsWith("@")) {
                view = part.substring(1);
            } else if (named && !part.startsWith("data=") && !part.startsWith("am=") && part.length() > 0) {
                place = part;
            }
        }
        for (String key : new String[] {"q", "query", "destination", "daddr"}) {
            place = place.length() == 0 ? parameter(query, key) : place;
        }
        Matcher pin = PIN.matcher(path);
        while (pin.find()) {
            setPoint(pin.group(1), pin.group(2));
        }
        if (hasPoint) {
            name = POINT.matcher(place).find() || DEGREES.matcher(place).find() ? "" : place.trim();
        } else if (!readPoint(place)) {
            words = place.trim();
            if (words.length() == 0 && !readPoint(parameter(query, "ll"))) {
                readPoint(view);
            }
        }
    }

    private void readWaze(String path, String query) {
        Matcher hash = WAZE_HASH.matcher(path);
        String wanted = parameter(query, "q").trim();
        String to = parameter(query, "to");
        if (readPoint(parameter(query, "ll")) || to.startsWith("ll.") && readPoint(to.substring(3))) {
            name = wanted;
        } else if (hash.matches()) {
            readHash(hash.group(1));
        } else if (!readPoint(wanted)) {
            words = wanted;
        }
    }

    private void readApple(String query) {
        String address = parameter(query, "address").trim();
        String title = parameter(query, "name").trim();
        if (title.length() == 0) {
            title = parameter(query, "q").trim();
        }
        if (readPoint(parameter(query, "coordinate"))
                || readPoint(parameter(query, "ll"))
                || readPoint(parameter(query, "daddr"))) {
            name = title.length() > 0 ? title : address;
        } else if (!readPoint(title)) {
            words = address.length() > 0
                    ? address
                    : title.length() > 0 ? title : parameter(query, "daddr").trim();
        }
    }

    private boolean readPoint(String text) {
        Matcher point = POINT.matcher(text);
        if (point.find()) {
            setPoint(point.group(1), point.group(2));
            return true;
        }
        Matcher degrees = DEGREES.matcher(text);
        if (degrees.find()) {
            try {
                lat = degrees(degrees, 1);
                lon = degrees(degrees, 4);
                hasPoint = true;
            } catch (NumberFormatException e) {
                // Such as "31°46'1.2.3".
                hasPoint = false;
            }
        }
        return hasPoint;
    }

    private static double degrees(Matcher match, int group) {
        return Integer.parseInt(match.group(group))
                + Integer.parseInt(match.group(group + 1)) / 60.0
                + Double.parseDouble(match.group(group + 2)) / 3600;
    }

    private void setPoint(String latitude, String longitude) {
        lat = Double.parseDouble(latitude);
        lon = Double.parseDouble(longitude);
        hasPoint = true;
    }

    /** Waze's own short links hold the place as a geohash. */
    private void readHash(String hash) {
        double[] low = {-180, -90};
        double[] high = {180, 90};
        int axis = 0;
        for (int i = 0; i < hash.length(); i++) {
            int digit = HASH_DIGITS.indexOf(hash.charAt(i));
            for (int bit = 16; bit > 0; bit >>= 1) {
                double middle = (low[axis] + high[axis]) / 2;
                if ((digit & bit) != 0) {
                    low[axis] = middle;
                } else {
                    high[axis] = middle;
                }
                axis = 1 - axis;
            }
        }
        lon = (low[0] + high[0]) / 2;
        lat = (low[1] + high[1]) / 2;
        hasPoint = true;
    }

    private static String queryOf(String link) {
        int question = link.indexOf('?');
        return question < 0 ? "" : link.substring(question + 1);
    }

    private static String parameter(String query, String key) {
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith(key + "=")) {
                    return decode(pair.substring(key.length() + 1));
                }
            }
        }
        return "";
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text, "UTF-8");
        } catch (IOException e) {
            return text;
        } catch (IllegalArgumentException e) {
            // A stray % sign.
            return text;
        }
    }
}
