package com.steven.assets.externalmaterials.client;

import com.steven.assets.externalmaterials.service.FubonTaiexIndexContract;
import com.steven.assets.externalmaterials.service.MarketClock;

import java.time.Instant;

import static com.steven.assets.externalmaterials.service.FubonTaiexIndexContract.FRESH_SECONDS;

/** One consumer lifecycle, across HTTP reconnects. All calls are serialized by its owner. */
final class TaiexStreamFreshness {
    private Instant openSince;
    private Instant latest;
    private Instant lastRequest;
    private boolean pending;
    private boolean reported;

    boolean committed(Instant source, Instant now) {
        if (!FubonTaiexIndexContract.isFresh(source, now) || (latest != null && !source.isAfter(latest))) {
            return false;
        }
        latest = source;
        pending = false;
        reported = false;
        return true;
    }

    void pause() {
        openSince = null;
        pending = false;
    }

    boolean needsRecovery(Instant now, boolean knownOpen) {
        if (!knownOpen) {
            pause();
            return false;
        }
        if (openSince == null || now.isBefore(openSince)
                || !openSince.atZone(MarketClock.TW_ZONE).toLocalDate()
                        .equals(now.atZone(MarketClock.TW_ZONE).toLocalDate())) {
            openSince = now;
            pending = false;
        }
        return !now.isBefore(openSince.plusSeconds(FRESH_SECONDS))
                && !FubonTaiexIndexContract.isFresh(latest, now)
                && (lastRequest == null || !now.isBefore(lastRequest.plusSeconds(FRESH_SECONDS)));
    }

    boolean requestRecovery() {
        pending = true;
        boolean first = !reported;
        reported = true;
        return first;
    }

    boolean pending() {
        return pending;
    }

    boolean takeRecovery(Instant now, boolean knownOpen) {
        if (!pending) return false;
        pending = false;
        if (!needsRecovery(now, knownOpen)) return false;
        lastRequest = now;
        return true;
    }
}
