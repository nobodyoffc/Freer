package com.fc.freer.game;

/**
 * What time a Square's DOCK thinks it is (GAME_SPEC §4: its clock runs the
 * games). The DOCK does not tell the time, but every item bounds it: an item
 * here now was stored before now, and one of ours was stored after we sent it.
 * The phone's own clock is believed until those say it is wrong.
 */
final class DockClock {

    private long atLeast = Long.MIN_VALUE;
    private long atMost = Long.MAX_VALUE;

    /** An item stored at {@code dockTime} arrived when this phone's clock said {@code now}. */
    synchronized void arrived(long dockTime, long now) {
        atLeast = Math.max(atLeast, dockTime - now);
        if (atLeast > atMost) atMost = atLeast; // this phone's clock was set since: the newer word wins
    }

    /** Our own item, stored at {@code dockTime}, had left when this phone's clock said {@code sentAt}. */
    synchronized void sent(long dockTime, long sentAt) {
        atMost = Math.min(atMost, dockTime - sentAt);
        if (atLeast > atMost) atLeast = atMost;
    }

    /** The DOCK's time when this phone's clock says {@code now}. */
    synchronized long at(long now) {
        return now + Math.min(Math.max(0, atLeast), atMost);
    }
}
