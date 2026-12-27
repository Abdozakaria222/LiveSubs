package com.abdo.livesubs.ui;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** Carries lines and messages from the service to whichever of the app's own screens is open. */
public final class CaptionBus {

    public interface Listener {
        void onCaption(long id, String arabic, boolean last);
        void onStatus(String text, int ms);
        void onClosed();
    }

    private static final Set<Listener> LISTENERS = new CopyOnWriteArraySet<>();

    private CaptionBus() { }

    public static void add(Listener l) { LISTENERS.add(l); }
    public static void remove(Listener l) { LISTENERS.remove(l); }

    public static void caption(long id, String ar, boolean last) { for (Listener l : LISTENERS) l.onCaption(id, ar, last); }
    public static void status(String t, int ms) { for (Listener l : LISTENERS) l.onStatus(t, ms); }
    public static void closed() { for (Listener l : LISTENERS) l.onClosed(); }
}
