package cz.petr.youtube;

import java.util.Collections;
import java.util.List;

/** One page of results; {@link #nextPageToken} is empty on the last page. */
public final class Page<T> {
    public final List<T> items;
    public final String nextPageToken;

    public Page(List<T> items, String nextPageToken) {
        this.items = Collections.unmodifiableList(items);
        this.nextPageToken = nextPageToken == null ? "" : nextPageToken;
    }

    public boolean hasMore() { return !nextPageToken.isEmpty(); }
}
