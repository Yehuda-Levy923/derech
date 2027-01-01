# Derech

A free bus app for Israel with no ads: buses, trains and light rail, with live times. Android only.

**[Download Derech.apk](https://github.com/Yehuda-Levy923/derech/raw/main/Derech.apk)**

## Install

1. Tap the download link above on your phone, then open the file.
2. If your phone asks, turn on "Allow from this source" and go back.
3. Tap Install. If Play Protect asks, tap Scan app.
4. Open Derech on Wi-Fi and tap "Get the timetable" (150 MB, a few minutes, once).

Samsung says it's blocked? Turn off Auto Blocker in Settings > Security and privacy, install, then turn it back on.

After that, Derech tells you when there's a new version, and you tap Update.

## התקנה

<div dir="rtl">

1. לוחצים בטלפון על קישור ההורדה למעלה ופותחים את הקובץ.
2. אם הטלפון מבקש, מאשרים התקנה מהמקור הזה וחוזרים אחורה.
3. לוחצים על התקנה. אם Play Protect שואל, בוחרים לסרוק את האפליקציה.
4. פותחים את Derech עם Wi-Fi ולוחצים על "Get the timetable" (150 מגה, כמה דקות, פעם אחת).

בסמסונג זה נחסם? מכבים את Auto Blocker בהגדרות, תחת אבטחה ופרטיות, מתקינים ומפעילים אותו שוב.

</div>

## Features

- Finds the fastest route with any number of changes, leaving now, leaving later or arriving by a time.
- Finds the best time to leave between two times or any time that day, on one day or for several days at once.
- Uses the real way on foot to the first stop and from the last one, and says so when a walk is only a guess.
- Says when waiting a little makes the trip shorter.
- Says what each route costs, with free changes and discounts counted.
- Can also look for the lowest price, less walking, fewer changes, or a lower chance of missing a bus.
- Follows your ride and tells you when to leave, when the bus is coming and when to get off. If you miss a change, it finds a new route.
- Opens with the route when you share an address, a map link or a location from another app, or paste a message into the search box. Only the address or the link is looked up, never the rest of the message.
- Puts a button that opens Moovit on the notification when your bus comes, if you have it, so you can pay.
- Plans with a ride part of the way: say where the driver starts and ends, and it finds where to get in, when the driver should set off and where to get out.
- Combines them in one trip: start on the bus you are on, add a ride, and it guides you to the driver, out of the car and onto the next bus. It also shows where hitchhiking (a tremp) could beat the bus before or after the ride.
- Shows live buses on a map, and the next departures at any stop, in the app or in a widget.
- Finds the last way home before Shabbat, holidays and the end of the day.

Routes are calculated on the phone. There is no account and no tracking. To measure walks, the start and destination are sent to the walking server below. You can turn that off in the settings. If the app crashes, the reason stays on the phone unless you share it.

## Building

There's no Gradle project. `build.sh` compiles the app with the Android tools from Ubuntu's packages:

```sh
sudo apt install aapt dalvik-exchange zipalign apksigner android-framework-res \
    openjdk-17-jdk openjdk-8-jdk-headless curl
./build.sh   # makes build/Derech.apk
./test.sh    # builds the app and runs the unit tests
```

It signs with a new debug key. A phone that has the released app will only accept yours after you uninstall it.

The code is in `app/src/main/java/com/derech/app`. Good places to start:

- `GtfsImporter` turns the Ministry's GTFS feed (about 700 MB of text) into one compact file, and `Timetable` reads it.
- `Planner` finds the routes, using [RAPTOR](https://www.microsoft.com/en-us/research/?p=162045).
- `DoorWalks` gets the real walks around the start and the destination for it.
- `Fares` works out what a route costs, and `FareSearch` finds the cheapest one.
- `LiveFeed` matches live bus positions to the timetable.
- `GuideService` follows a ride in the background.
- `SharedText` finds the address in a shared message, and `MapLink` reads links from map apps.

## Data

- Timetable: [Ministry of Transport](https://gtfs.mot.gov.il/), with [Mobility Database](https://mobilitydatabase.org) as a backup
- Prices: the Ministry's fare files, checked against its [price list](https://bus.gov.il/FaresDistance)
- Live positions: [Open Bus](https://open-bus-siri-requester.hasadna.org.il/) by Hasadna
- Predicted arrivals: [curlbus](https://curlbus.app/)
- Walks: the [OpenStreetMap routing server](https://routing.openstreetmap.de) run by FOSSGIS
- Maps: © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors

Derech is not an official app.
