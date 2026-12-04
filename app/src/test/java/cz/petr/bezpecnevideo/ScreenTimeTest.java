package cz.petr.bezpecnevideo;

import org.junit.Test;

import static org.junit.Assert.*;

public class ScreenTimeTest {
    private final String[] day = {"2026-12-04"};
    private final ScreenTime time = new ScreenTime(HouseholdSyncTest.memoryPrefs(), () -> day[0]);

    @Test public void noLimitMeansUnlimited() {
        time.addWatched("matysek", 5);
        assertEquals(Long.MAX_VALUE, time.remainingSeconds("matysek", 0));
    }

    @Test public void onlyRealWatchingCounts() {
        for (int i = 0; i < 12; i++) time.addWatched("matysek", 5); // one minute of playback
        time.addWatched("matysek", 120);  // seeking forward
        time.addWatched("matysek", -30);  // seeking back
        assertEquals(60, time.watchedSeconds("matysek"), 0.01);
        assertEquals(29 * 60, time.remainingSeconds("matysek", 30));
        assertEquals("profiles are counted separately", 0, time.watchedSeconds("filipek"), 0.01);
    }

    @Test public void limitRunsOutAndParentCanAllowMoreForToday() {
        for (int i = 0; i < 360; i++) time.addWatched("filipek", 5); // 30 minutes
        assertEquals(0, time.remainingSeconds("filipek", 30));
        time.allowMore("filipek", 15);
        assertEquals(15 * 60, time.remainingSeconds("filipek", 30));
    }

    @Test public void newDayStartsFresh() {
        for (int i = 0; i < 360; i++) time.addWatched("filipek", 5);
        time.allowMore("filipek", 60);
        day[0] = "2026-12-05";
        assertEquals(0, time.watchedSeconds("filipek"), 0.01);
        assertEquals("yesterday's extra time does not carry over", 30 * 60, time.remainingSeconds("filipek", 30));
    }
}
