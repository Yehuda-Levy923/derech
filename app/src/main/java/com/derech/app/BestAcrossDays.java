package com.derech.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds one time to leave the house that is good on several days. Someone who leaves then takes the best trip within
 * the next hour, and each day counts the time from leaving until arriving.
 */
final class BestAcrossDays {
    /** Someone who has to wait longer than this for the first bus should leave at another time. */
    private static final int LONGEST_WAIT = 3600;
    // As in BestDeparture, but each look is made on every day.
    private static final int LOOKS_PER_PART = 2;
    private static final int LOOKS_FOR_CHEAPEST = 3;
    private static final int CHEAP_LOOK_SECONDS = 3600;
    private static final int MOST_LOOKING_MILLIS = 10000;
    private static final ExecutorService HELPER = Executors.newSingleThreadExecutor();

    /** A time to leave, and how it does on each day. */
    static final class Choice {
        /** Since midnight. */
        int second;
        /** From leaving until arriving, on the days that have a trip then. */
        long averageSeconds;

        final List<Day> days = new ArrayList<>();

        /** The days with no trip at this time. */
        int[] missedDays() {
            int[] missed = new int[days.size()];
            int count = 0;
            for (Day day : days) {
                if (day.trip == null) {
                    missed[count++] = day.day;
                }
            }
            return Arrays.copyOf(missed, count);
        }
    }

    static final class Day {
        int day;
        /** Null if there is none within an hour. */
        Trip trip;
        /** From the time of the choice until arriving. */
        long seconds;
        /** The best trip of that day in the whole range, or null if there is none. */
        Trip best;
    }

    interface ProgressListener {
        /** Called on any thread when the search of another day starts. */
        void onDay(int count);
    }

    /** A trip on one day, with what the comparison needs to know of it. */
    private static final class Option {
        Trip trip;
        int second;
        double score;
        int price;
    }

    /** What leaving at one time comes to over all the days. */
    private static final class Total {
        int second;
        int daysCovered;
        double score;
        int price;
        Option[] picks;
    }

    /** The best time, followed by the best ones in other parts of the range, soonest first. */
    final List<Choice> choices = new ArrayList<>();
    /** How long the fastest trips in the range usually take, in seconds. */
    long usualSeconds;

    private TimeRange range;
    private int aim;
    private final List<DepartureSearch> searches = new ArrayList<>();
    // For each day, soonest first.
    private final List<List<Option>> options = new ArrayList<>();
    private final List<Trip> bestByDay = new ArrayList<>();
    private Planner planner;
    private long lookingSince;

    /**
     * @param planner for the kind of route the user chose
     * @return null if nothing leaves in the range on any of the days, or the search was cancelled
     */
    static BestAcrossDays find(
            Timetable timetable,
            Planner planner,
            Planner.Options options,
            double[] ends,
            TimeRange range,
            ProgressListener listener) {
        BestAcrossDays best = new BestAcrossDays();
        best.range = range;
        best.aim = options.aim;
        best.planner = planner;
        for (int day : range.days) {
            best.searches.add(new DepartureSearch(timetable, planner.forDay(day), options, ends));
        }
        best.findFastest(listener);
        List<Long> lengths = new ArrayList<>();
        for (DepartureSearch search : best.searches) {
            for (Trip trip : search.candidates) {
                lengths.add(trip.seconds());
            }
        }
        if (lengths.isEmpty() || planner.isCancelled()) {
            return null;
        }
        Collections.sort(lengths);
        best.usualSeconds = lengths.get(lengths.size() / 2);
        best.compare();
        return planner.isCancelled() ? null : best;
    }

    /** Searches two days at a time. More would need too much memory on some phones. */
    private void findFastest(ProgressListener listener) {
        AtomicInteger started = new AtomicInteger();
        Runnable searchDays = () -> {
            for (int i = started.getAndIncrement(); i < searches.size(); i = started.getAndIncrement()) {
                if (planner.isCancelled()) {
                    return;
                }
                listener.onDay(i + 1);
                TimeRange onDay = range.onDay(range.days[i]);
                searches.get(i).findFastest(onDay.start(), onDay.end());
            }
        };
        Future<?> other = HELPER.submit(searchDays);
        searchDays.run();
        try {
            other.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Which choice leaves at this time, or the best one if none does. */
    int indexOf(int second) {
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).second == second) {
                return i;
            }
        }
        return 0;
    }

    private void compare() {
        loadOptions();
        if (aim != Planner.FAST) {
            lookForOtherKinds();
            loadOptions();
        }
        List<Total> totals = totals();
        Total best = bestOf(totals);
        choices.add(describe(best));
        for (int part = 0; part < TimeRange.MOST_PARTS && !planner.isCancelled(); part++) {
            if (part == range.partOf(best.second)) {
                continue;
            }
            List<Total> inPart = new ArrayList<>();
            for (Total total : totals) {
                if (range.partOf(total.second) == part) {
                    inPart.add(total);
                }
            }
            if (inPart.isEmpty()) {
                continue;
            }
            Total other = bestOf(inPart);
            boolean isAsCheap = aim != Planner.CHEAP || averagePrice(other) <= averagePrice(best);
            Choice choice = describe(other);
            if (isAsCheap && choice.averageSeconds <= 2 * choices.get(0).averageSeconds + 1800) {
                choices.add(choice);
            }
        }
    }

    private static int averagePrice(Total total) {
        return total.price / total.daysCovered;
    }

    private void loadOptions() {
        options.clear();
        for (int i = 0; i < range.days.length; i++) {
            DepartureSearch search = searches.get(i);
            List<Option> onDay = new ArrayList<>();
            for (Trip trip : search.candidates) {
                Option option = new Option();
                option.trip = trip;
                option.second = TimeRange.secondOn(range.days[i], trip.departure());
                option.score = search.lowestScore(trip);
                option.price = aim == Planner.CHEAP ? search.priceOf(trip) : 0;
                onDay.add(option);
            }
            Collections.sort(onDay, (a, b) -> Integer.compare(a.second, b.second));
            options.add(onDay);
        }
    }

    /** The other kinds take longer to find, so looks for them only around the most promising times. */
    private void lookForOtherKinds() {
        lookingSince = System.nanoTime();
        if (aim == Planner.CHEAP) {
            findCheapHours();
            loadOptions();
        }
        int looksInAll = 0;
        int[] looks = new int[TimeRange.MOST_PARTS];
        for (Total total : totals()) {
            int part = range.partOf(total.second);
            if (aim == Planner.CHEAP ? looksInAll >= LOOKS_FOR_CHEAPEST : looks[part] >= LOOKS_PER_PART) {
                continue;
            }
            looksInAll++;
            looks[part]++;
            for (int i = 0; i < total.picks.length; i++) {
                if (total.picks[i] == null || !isTimeLeft(MOST_LOOKING_MILLIS)) {
                    continue;
                }
                if (aim == Planner.CHEAP) {
                    searches.get(i).lookFrom(TimeRange.at(range.days[i], total.second));
                } else {
                    searches.get(i).lookAround(total.picks[i].trip);
                }
            }
        }
    }

    /** The fastest trips don't show when it's cheap, so searches all the hours of one day first. */
    private void findCheapHours() {
        int index = 0;
        while (options.get(index).isEmpty()) {
            index++;
        }
        // Every other look first, in case there is no time for all of them.
        for (int start : new int[] {0, CHEAP_LOOK_SECONDS}) {
            for (int second = range.from + start; second < range.to; second += 2 * CHEAP_LOOK_SECONDS) {
                if (isTimeLeft(MOST_LOOKING_MILLIS / 2)) {
                    searches.get(index).lookFrom(TimeRange.at(range.days[index], second));
                }
            }
        }
    }

    private boolean isTimeLeft(int millis) {
        return (System.nanoTime() - lookingSince) / 1000000 < millis && !planner.isCancelled();
    }

    /** Every time at which something leaves on one of the days, the most promising first. */
    private List<Total> totals() {
        TreeSet<Integer> seconds = new TreeSet<>();
        for (List<Option> onDay : options) {
            for (Option option : onDay) {
                seconds.add(option.second);
            }
        }
        List<Total> totals = new ArrayList<>();
        for (int second : seconds) {
            Total total = new Total();
            total.second = second;
            total.picks = new Option[options.size()];
            addUp(total);
            totals.add(total);
        }
        Collections.sort(totals, BestAcrossDays::compare);
        return totals;
    }

    /** A time that suits more of the days comes first, then the lower price if that matters, then the shorter time. */
    private static int compare(Total a, Total b) {
        if (a.daysCovered != b.daysCovered) {
            return b.daysCovered - a.daysCovered;
        }
        return a.price != b.price ? Integer.compare(a.price, b.price) : Double.compare(a.score, b.score);
    }

    /** Picks the best trip of each day for someone who leaves at this time. */
    private void addUp(Total total) {
        total.daysCovered = 0;
        total.score = 0;
        total.price = 0;
        for (int i = 0; i < total.picks.length; i++) {
            Option pick = null;
            for (Option option : options.get(i)) {
                if (option.second > total.second + LONGEST_WAIT) {
                    break;
                }
                if (option.second >= total.second
                        && (pick == null
                                || option.price < pick.price
                                || option.price == pick.price
                                        && option.second + option.score < pick.second + pick.score)) {
                    pick = option;
                }
            }
            total.picks[i] = pick;
            if (pick != null) {
                total.daysCovered++;
                total.score += pick.second - total.second + pick.score;
                total.price += pick.price;
            }
        }
    }

    /** The best of some times. The risk is only worked out for those that could win. */
    private Total bestOf(List<Total> totals) {
        // Some may have been compared before, which changes their score.
        List<Total> sorted = new ArrayList<>(totals);
        Collections.sort(sorted, BestAcrossDays::compare);
        Total lowest = null;
        List<Total> likely = new ArrayList<>();
        for (Total total : sorted) {
            if (lowest != null && !isAboutAsGood(total, lowest) && compare(total, lowest) > 0
                    || planner.isCancelled()) {
                break;
            }
            assessRisks(total);
            if (lowest == null || compare(total, lowest) < 0) {
                lowest = total;
            }
            likely.add(total);
        }
        Total best = lowest == null ? sorted.get(0) : lowest;
        for (Total total : likely) {
            if (isAboutAsGood(total, lowest) && total.second < best.second) {
                best = total;
            }
        }
        return best;
    }

    private static boolean isAboutAsGood(Total total, Total lowest) {
        return total.daysCovered == lowest.daysCovered
                && total.price == lowest.price
                && total.score <= lowest.score + DepartureSearch.SAME * total.daysCovered;
    }

    /** Works out the risk of each day's trip. Another trip can turn out better that day because of it. */
    private void assessRisks(Total total) {
        boolean isChanged = true;
        while (isChanged && !planner.isCancelled()) {
            isChanged = false;
            addUp(total);
            for (int i = 0; i < total.picks.length; i++) {
                Option pick = total.picks[i];
                if (pick == null) {
                    continue;
                }
                searches.get(i).assessRisks(pick.trip);
                // The risk may have been known since the search for the best trip of that day.
                double score = searches.get(i).lowestScore(pick.trip);
                if (score != pick.score) {
                    pick.score = score;
                    isChanged = true;
                }
            }
        }
    }

    private Choice describe(Total total) {
        Choice choice = new Choice();
        choice.second = total.second;
        long seconds = 0;
        for (int i = 0; i < total.picks.length; i++) {
            Day day = new Day();
            day.day = range.days[i];
            day.best = bestOn(i);
            if (total.picks[i] != null) {
                day.trip = total.picks[i].trip;
                day.seconds = day.trip.arrival() - TimeRange.at(day.day, total.second);
                seconds += day.seconds;
            }
            choice.days.add(day);
        }
        choice.averageSeconds = seconds / total.daysCovered;
        return choice;
    }

    private Trip bestOn(int index) {
        while (bestByDay.size() <= index) {
            DepartureSearch search = searches.get(bestByDay.size());
            bestByDay.add(search.candidates.isEmpty() ? null : search.bestOf(search.candidates));
        }
        return bestByDay.get(index);
    }
}
