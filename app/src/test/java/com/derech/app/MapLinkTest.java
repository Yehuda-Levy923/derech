package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class MapLinkTest {
    private static void leadsTo(double lat, double lon, String name, String url) {
        MapLink link = MapLink.parse(url);
        assertTrue(url, link.hasPoint);
        assertEquals(url, lat, link.lat, 1e-4);
        assertEquals(url, lon, link.lon, 1e-4);
        assertEquals(url, name, link.name);
    }

    private static void asksFor(String words, String url) {
        MapLink link = MapLink.parse(url);
        assertEquals(url, false, link.hasPoint);
        assertEquals(url, words, link.words);
    }

    @Test
    public void locationPins() {
        // What WhatsApp sends when a location is tapped.
        leadsTo(
                47.96981,
                25.9434,
                "",
                "geo:47.969818115234375,25.94340705871582?q=47.969818115234375,25.94340705871582");
        leadsTo(31.7767, 35.2345, "Western Wall", "geo:0,0?q=31.7767,35.2345(Western%20Wall)");
        leadsTo(31.7767, 35.2345, "", "geo:31.7767,35.2345?z=17");
        asksFor(
                "דיזנגוף 50, תל אביב",
                "geo:0,0?q=%D7%93%D7%99%D7%96%D7%A0%D7%92%D7%95%D7%A3+50,+%D7%AA%D7%9C+%D7%90%D7%91%D7%99%D7%91");
    }

    @Test
    public void googleMaps() {
        leadsTo(31.7767, 35.2345, "", "https://maps.google.com/maps?q=31.7767,35.2345&z=17");
        leadsTo(31.7767, 35.2345, "", "https://www.google.com/maps/search/?api=1&query=31.7767%2C35.2345");
        // The pin counts, not the middle of the map.
        leadsTo(
                32.0759,
                34.7753,
                "Dizengoff Center",
                "https://www.google.com/maps/place/Dizengoff+Center/@32.0700,34.7000,17z/data=!3m1!4b1!4m6!3m5!1s0x1:0x2!8m2!3d32.0759!4d34.7753!16s");
        leadsTo(
                31.7683,
                35.2169,
                "",
                "https://www.google.com/maps/place/31%C2%B046'06.0%22N+35%C2%B013'01.0%22E/@31.7,35.2,17z");
        asksFor(
                "Café Neto, Dizengoff St 50, Tel Aviv-Yafo",
                "https://maps.google.com?q=Caf%C3%A9+Neto,+Dizengoff+St+50,+Tel+Aviv-Yafo&ftid=0x1:0x2&entry=gps&shh=CAE");
        asksFor("Haifa", "https://www.google.co.il/maps/dir//Haifa/@32.8,34.9,12z");
        assertNull(MapLink.parse("https://www.google.com/search?q=private+words"));
    }

    @Test
    public void waze() {
        leadsTo(32.0809, 34.7749, "", "https://www.waze.com/ul?ll=32.08090000%2C34.77490000&navigate=yes&zoom=17");
        leadsTo(32.0809, 34.7749, "Home of Dan", "https://waze.com/ul?q=Home%20of%20Dan&ll=32.0809,34.7749");
        leadsTo(32.0809, 34.7749, "", "https://www.waze.com/live-map/directions?to=ll.32.0809%2C34.7749");
        asksFor("66 Acacia Avenue", "https://waze.com/ul?q=66%20Acacia%20Avenue");
        // The best known geohash: the middle of ezs42 is 42.605, -5.603.
        leadsTo(42.605, -5.603, "", "https://waze.com/ul/hezs42s000");
    }

    @Test
    public void apple() {
        leadsTo(31.7767, 35.2345, "Kotel", "https://maps.apple.com/?ll=31.7767,35.2345&q=Kotel");
        leadsTo(31.7767, 35.2345, "Kotel", "https://maps.apple.com/place?coordinate=31.7767,35.2345&name=Kotel");
        asksFor("Dizengoff 50, Tel Aviv", "https://maps.apple.com/?address=Dizengoff%2050,%20Tel%20Aviv");
    }

    @Test
    public void shortLinksLoseWhoSharedThem() {
        assertEquals("https://maps.app.goo.gl/Ab1", MapLink.parse("http://maps.app.goo.gl/Ab1?g_st=ic&x=y#z").shortUrl);
        assertEquals("https://goo.gl/maps/Ab1", MapLink.parse("https://goo.gl/maps/Ab1").shortUrl);
        assertNull(MapLink.parse("https://goo.gl/forms/Ab1"));
        assertNull(MapLink.parse("https://maps.app.goo.gl.example.com/Ab1"));
        assertNull(MapLink.parse("https://google.com.example.com/maps?q=31.7,35.2"));
    }

    @Test
    public void followsAShortLinkWithoutOpeningThePage() throws Exception {
        List<String> asked = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] target = new String[1];
        server.createContext("/", exchange -> {
            asked.add(exchange.getRequestURI() + " "
                    + exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.getResponseHeaders().set("Location", target[0]);
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/Ab1";
            target[0] = "https://maps.google.com?q=Caf%C3%A9+Neto,+Dizengoff+St+50,+Tel+Aviv-Yafo&ftid=0x1:0x2";
            assertEquals("Café Neto, Dizengoff St 50, Tel Aviv-Yafo", MapLink.follow(url).words);
            target[0] = "https://consent.google.com/m?continue=https://www.google.com/maps?q%3D31.7767,35.2345&gl=IL";
            assertEquals(31.7767, MapLink.follow(url).lat, 1e-6);
            // Never goes on to a site that isn't a map.
            target[0] = "https://example.com/maps?q=31.7,35.2";
            assertNull(MapLink.follow(url));
            target[0] = "intent://maps#Intent;end";
            assertNull(MapLink.follow(url));
            assertEquals(Collections.nCopies(4, "/Ab1 Derech"), asked);
        } finally {
            server.stop(0);
        }
    }
}
