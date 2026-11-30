package cz.petr.bezpecnevideo.share;

import org.junit.Test;

import static org.junit.Assert.*;

public class TvTest {
    @Test public void findsLinkInSharedText() {
        assertEquals("https://youtu.be/16LuvR2CARA?si=x", Tv.firstLink("Super video https://youtu.be/16LuvR2CARA?si=x"));
        assertEquals("https://www.youtube.com/watch?v=16LuvR2CARA", Tv.firstLink("https://www.youtube.com/watch?v=16LuvR2CARA"));
        assertNull(Tv.firstLink("bez odkazu"));
        assertNull(Tv.firstLink(null));
    }

    @Test public void normalisesTypedAddresses() {
        assertEquals("http://192.168.1.20:32795", Tv.normaliseAddress("192.168.1.20"));
        assertEquals("http://192.168.1.20:32796", Tv.normaliseAddress(" http://192.168.1.20:32796/ "));
        assertEquals("http://10.0.0.5:32795", Tv.normaliseAddress("10.0.0.5:32795"));
        assertNull(Tv.normaliseAddress(""));
        assertNull(Tv.normaliseAddress("https://192.168.1.20"));
    }
}
