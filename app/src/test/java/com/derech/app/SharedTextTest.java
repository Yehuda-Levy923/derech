package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SharedTextTest {
    private final PlaceNames names = new PlaceNames();

    public SharedTextTest() {
        for (String town : new String[] {"חיפה", "אפרת", "תל אביב יפו", "Tel Aviv - Yafo", "Haifa", "אורה"}) {
            names.addTown(town);
        }
        names.addStop("דיזנגוף/פרישמן");
        names.addStop("בן יהודה/גורדון");
        names.addStop("Dizengoff/Frishman");
    }

    private SharedText read(String message) {
        return SharedText.read(message, names);
    }

    /** Asserts what would be looked up, with the addresses separated by "|". */
    private void finds(String expected, String message) {
        StringBuilder found = new StringBuilder();
        for (String address : read(message).addresses) {
            found.append(found.length() == 0 ? "" : "|").append(address);
        }
        assertEquals(message, expected, found.toString());
    }

    @Test
    public void picksOnlyTheAddressOutOfAHebrewMessage() {
        finds("דיזנגוף 50, תל אביב", "היי, אני אצל דנה בדיזנגוף 50 תל אביב, תביא את התרופות שלה");
        finds("רחוב הגפן 7, אפרת", "הבדיקה של אמא מחר ב-8:30 ברחוב הגפן 7, אפרת. אל תספר לאף אחד");
        finds("בן יהודה 12א, חיפה", "אנחנו בבן יהודה 12א קומה 3 דירה 8, חיפה");
        finds("רח' הרצל 5, תל אביב", "הכתובת: רח' הרצל 5\nתל אביב\nקוד לדלת 1234");
        finds("דיזנגוף 50, תל אביב", "גר עכשיו בתל אביב. דיזנגוף 50. נתראה");
        finds("רחוב הגפן, אפרת", "תבוא לרחוב הגפן, אפרת בערב");
    }

    @Test
    public void picksOnlyTheAddressOutOfAnEnglishMessage() {
        finds("Dizengoff 50, Tel Aviv", "Meet Dana at Dizengoff 50, Tel Aviv at 8pm, bring her pills");
        finds("Dizengoff St 50, Tel Aviv-Yafo", "Dizengoff St 50, Tel Aviv-Yafo, 6433222, Israel");
        finds("Herzl Street 12, Haifa", "Come to 12 Herzl Street, Haifa please");
        finds("Ben Gurion 3, Petach Tikva", "we moved to Ben Gurion 3 Petach Tikva, don't tell Mom");
    }

    @Test
    public void severalAddressesAreAllKept() {
        finds("דיזנגוף 50, תל אביב|רחוב הרצל 3, חיפה", "מדיזנגוף 50 תל אביב לרחוב הרצל 3 חיפה");
        finds("דיזנגוף 50, תל אביב", "דיזנגוף 50 תל אביב, שוב: דיזנגוף 50 תל אביב");
    }

    @Test
    public void numbersThatAreNotAddressesAreLeftAlone() {
        finds("", "קו 480 יוצא בעוד 5 דקות");
        finds("", "קומה 3 דירה 8");
        finds("", "I'll be there around 20 minutes, bus 480");
        finds("", "נשארו 5 מקומות, 100 ש\"ח לאדם");
        finds("", "call me 050-1234567 at 18:30");
        finds("", "בדרך 5 דקות");
    }

    @Test
    public void whatIsUnclearIsNeverPickedByItself() {
        SharedText text = read("דנה שמחה מאוד 50 פעם");
        assertTrue(text.addresses.isEmpty());
        text = read("Dana is sick, meet in Haifa");
        assertTrue(text.addresses.isEmpty());
        assertEquals("Dana is sick, meet in Haifa", text.guess);
    }

    @Test
    public void aLineWithOnlyAnUnknownStreetAndATownIsAnAddress() {
        finds("הזית 14, אפרת", "הזית 14 אפרת");
        finds("הזית 14, אפרת", "הנה הכתובת\nהזית 14, אפרת\nתודה");
    }

    @Test
    public void aStreetWithoutATownIsNotCertain() {
        SharedText text = read("ניפגש בדיזנגוף 50");
        assertTrue(text.addresses.isEmpty());
        assertEquals("דיזנגוף 50", text.guess);
    }

    @Test
    public void oneWordTownsThatAreAlsoNamesNeedTheWordIn() {
        // אורה is a village and a first name.
        assertEquals("דיזנגוף 50", read("אורה מחכה בדיזנגוף 50").guess);
        assertEquals("דיזנגוף 50, חיפה", read("אני בחיפה, דיזנגוף 50").addresses.get(0));
    }

    @Test
    public void readsWhatMapAppsShare() {
        SharedText text = read("Cafe Greg\nDizengoff St 50, Tel Aviv-Yafo\nhttps://maps.app.goo.gl/AbCdEf123?g_st=ac");
        assertEquals("https://maps.app.goo.gl/AbCdEf123", text.links.get(0).shortUrl);
        assertEquals("Dizengoff St 50, Tel Aviv-Yafo", text.addresses.get(0));
        text = read("נוסעים? https://waze.com/ul?ll=32.0809,34.7749&navigate=yes.");
        assertEquals(32.0809, text.links.get(0).lat, 1e-6);
        assertEquals(34.7749, text.links.get(0).lon, 1e-6);
        text = read("אני פה 31.7767, 35.2345");
        assertEquals(31.7767, text.links.get(0).lat, 1e-6);
    }

    @Test
    public void otherLinksAreIgnored() {
        assertTrue(read("https://example.com/maps?q=31.7,35.2 https://maps.google.com@evil.example/maps?q=31.7,35.2")
                .links
                .isEmpty());
    }

    @Test
    public void copesWithAnything() {
        StringBuilder junk = new StringBuilder();
        String letters = "א, 5\n°'\"()!3d.%:/?&=@ב רחוב geo: https://waze.com/ul/h";
        java.util.Random random = new java.util.Random(7);
        for (int round = 0; round < 3000; round++) {
            junk.setLength(0);
            int length = random.nextInt(60);
            for (int i = 0; i < length; i++) {
                int from = random.nextInt(letters.length());
                junk.append(letters, from, Math.min(letters.length(), from + 1 + random.nextInt(9)));
            }
            read(junk.toString());
        }
        read("");
        char[] huge = new char[200000];
        java.util.Arrays.fill(huge, '5');
        read(new String(huge));
        java.util.Arrays.fill(huge, '-');
        read(new String(huge));
    }
}
