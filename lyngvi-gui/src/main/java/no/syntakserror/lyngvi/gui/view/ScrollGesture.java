package no.syntakserror.lyngvi.gui.view;

import javafx.animation.AnimationTimer;
import javafx.event.Event;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.ScrollEvent;

/**
 * Scrolling that behaves the way it does on a Mac: one gesture owns one surface from beginning to end, only the axis
 * the gesture is about is used, and a mouse wheel's notches are handed over across a few frames instead of in one
 * jump.
 *
 * <p>The reason this is needed is that JavaFX sends every scroll event to whatever node is under the pointer at that
 * moment, and the skins of the nested panes consume more than they use. Two of them bite in a reading surface like
 * the transcript, which is full of smaller scrollable things:
 *
 * <ul>
 *   <li>{@code ScrollPaneSkin} consumes the whole event as soon as it can move sideways by {@code deltaX} — and the
 *       vertical part of that same event is then lost. A markdown code block is a pane that scrolls horizontally
 *       only ({@link MarkdownArea}, {@link DiffArea#block}), so it swallows any gesture with a horizontal
 *       component.</li>
 *   <li>{@code VirtualFlow} consumes unconditionally whenever {@code deltaX != 0} and it has a breadth bar, even
 *       when it sits at both of its ends. A diff card is such a list ({@link DiffArea}), and its lines are wider
 *       than the card, so it has a breadth bar.</li>
 * </ul>
 *
 * <p>On a trackpad, where two fingers almost never move in a perfectly straight line, {@code deltaX} is rarely
 * exactly zero — so the page stops dead whenever the pointer passes over a code block or a diff. That is what makes
 * the scrolling feel unlike every other Mac application, more than the lack of any animation does.
 *
 * <p>What happens here instead: the events are filtered before any skin sees them, the gesture is locked to the
 * innermost surface that actually moves and to one axis, and the event is then re-fired at that surface. Re-firing,
 * rather than setting {@code vvalue} directly, is what keeps everything that already listens to the scroll working
 * as before: a list's virtualisation, and the transcript's follow-the-bottom in {@code ChatController}.
 *
 * <p>macOS' own momentum is passed straight through. Glass sends the whole gesture through
 * {@code MacGestureSupport}: {@code SCROLL_STARTED} … {@code SCROLL} … {@code SCROLL_FINISHED} while the fingers are
 * on the glass, and plain {@code SCROLL} events with {@link ScrollEvent#isInertia()} afterwards, both with
 * pixel-precise deltas. Easing those would only add lag to something the system already does well; a wheel's
 * discrete notches, which arrive as bare {@code SCROLL} events, are the ones that are worth easing out.
 */
final class ScrollGesture {

    /** A wheel gesture is over when no event has arrived for this long; a trackpad gesture says so itself. */
    static final long GAP_MS = 120;

    /** The time constant of the glide: a notch is {@code 1 - exp(-ms/TAU_MS)} handed over after {@code ms}. */
    static final double TAU_MS = 55;

    /** With less than this many pixels left of a notch the rest is handed over at once rather than crawling. */
    static final double MIN_STEP = 0.5;

    /** Gives a reading surface the scrolling described above. Call it once, on the outermost pane. */
    static void install(ScrollPane pane) {
        new ScrollGesture(pane);
    }

    private final ScrollPane pane;
    private final AnimationTimer glide;

    /** The surface this gesture owns, or null when no gesture is in progress. */
    private Node locked;
    /** Which axis the gesture is about; the other one is dropped for as long as it lasts. */
    private boolean vertical = true;
    /** Between {@code SCROLL_STARTED} and {@code SCROLL_FINISHED}: fingers on a trackpad, so no easing. */
    private boolean fingers;
    /** Set while an event of our own is on its way to a surface, so the filter lets it past. */
    private boolean dispatching;
    private long lastEvent;
    private long lastFrame;
    /** Wheel pixels not yet handed over to the locked surface. */
    private double pending;
    /** The last wheel event, which the glide's own events copy their flags and units from. */
    private ScrollEvent source;

    private ScrollGesture(ScrollPane pane) {
        this.pane = pane;
        this.glide = new AnimationTimer() {
            @Override public void handle(long now) {
                drive(now);
            }
        };
        // A filter, not a handler: ScrollPaneSkin puts its own handler on the viewport and VirtualFlow on itself,
        // both of which consume, so a handler on this pane would run after them — or not at all.
        pane.addEventFilter(ScrollEvent.ANY, this::onScroll);
    }

    private void onScroll(ScrollEvent e) {
        if (dispatching) return;  // one of ours, on its way to the surface
        if (e.getEventType() == ScrollEvent.SCROLL_STARTED) {
            fingers = true;
            release();
            return;
        }
        if (e.getEventType() == ScrollEvent.SCROLL_FINISHED) {
            fingers = false;
            return;
        }
        // macOS sends empty events at the edges of a gesture; they say nothing about where it is going
        if (e.getEventType() != ScrollEvent.SCROLL || (e.getDeltaX() == 0 && e.getDeltaY() == 0)) return;

        long now = System.nanoTime();
        // A trackpad gesture is delimited by its start and finish events, and its inertia belongs to it; a wheel has
        // nothing to say for itself, so a pause is taken to end the gesture.
        boolean fresh = locked == null || locked.getScene() == null
                || (!fingers && !e.isInertia() && !sameGesture(now - lastEvent));
        lastEvent = now;
        if (fresh) {
            vertical = vertical(e.getDeltaX(), e.getDeltaY());
            // what the last gesture did not get round to handing over was for its axis, and is stale anyway
            pending = 0;
            if (!lock(e)) {
                release();
                return;  // nothing from here up can move that way: leave the event to JavaFX
            }
        }
        e.consume();
        if (fingers || e.isInertia()) {
            send(locked, e, axis(e));
        } else {
            pending += axis(e);
            source = e;
            glide.start();
        }
    }

    /**
     * Finds the surface the gesture belongs to: the innermost one from the pointer outwards that moves when it is
     * asked to. Asking is the test — a pixel in the gesture's direction, which is invisible against a notch or a
     * swipe, and which no reading of the skins' scroll bars can be trusted to predict for both a pane and a list.
     */
    private boolean lock(ScrollEvent e) {
        double probe = Math.copySign(1, axis(e));
        for (Node n = e.getTarget() instanceof Node t ? t : pane; n != null; n = n.getParent()) {
            Node surface = surfaceOf(n);
            if (surface != null) {
                double before = position(surface);
                send(surface, e, probe);
                if (position(surface) != before) {
                    locked = surface;
                    return true;
                }
            }
            if (n == pane) break;  // the gesture is this pane's; what lies outside it is not ours to scroll
        }
        return false;
    }

    /** The node a scroll event must be fired at for a scrollable thing to see it, or null when it is not one. */
    private static Node surfaceOf(Node n) {
        if (n instanceof ScrollPane sp) return sp.lookup(".viewport");  // where ScrollPaneSkin listens
        return n instanceof VirtualFlow<?> ? n : null;                 // where VirtualFlow listens, on itself
    }

    /** Where a surface stands along the gesture's axis, in whatever unit it keeps; only changes in it are read. */
    private double position(Node surface) {
        if (surface instanceof VirtualFlow<?> flow) {
            // The position is set as the flow scrolls, while its scroll bars only catch up at the next layout.
            if (vertical == flow.isVertical()) return flow.getPosition();
            Orientation across = flow.isVertical() ? Orientation.HORIZONTAL : Orientation.VERTICAL;
            for (Node n : flow.getChildrenUnmodifiable()) {
                if (n instanceof ScrollBar b && b.getOrientation() == across) return b.getValue();
            }
            return 0;
        }
        for (Node n = surface; n != null; n = n.getParent()) {
            if (n instanceof ScrollPane sp) return vertical ? sp.getVvalue() : sp.getHvalue();
        }
        return 0;
    }

    /**
     * Hands a number of pixels to a surface as a scroll event of its own, along the gesture's axis alone. The
     * text-based delta is scaled with it, so a platform that measures a notch in lines rather than in pixels
     * (Windows, Linux) keeps its own step size.
     */
    private void send(Node surface, ScrollEvent src, double delta) {
        if (surface == null || surface.getScene() == null) return;
        double dx = vertical ? 0 : delta;
        double dy = vertical ? delta : 0;
        double share = ratio(delta, vertical ? src.getDeltaY() : src.getDeltaX());
        ScrollEvent copy = new ScrollEvent(ScrollEvent.SCROLL,
                src.getX(), src.getY(), src.getScreenX(), src.getScreenY(),
                src.isShiftDown(), src.isControlDown(), src.isAltDown(), src.isMetaDown(),
                src.isDirect(), src.isInertia(),
                dx, dy, dx, dy,
                src.getTextDeltaXUnits(), vertical ? 0 : src.getTextDeltaX() * share,
                src.getTextDeltaYUnits(), vertical ? src.getTextDeltaY() * share : 0,
                src.getTouchCount(), null);
        dispatching = true;
        try {
            Event.fireEvent(surface, copy);
        } finally {
            dispatching = false;
        }
    }

    /** One frame of the glide: hand over a share of what is left of the notches. */
    private void drive(long now) {
        if (locked == null || locked.getScene() == null || source == null) {
            release();
            return;
        }
        double dt = lastFrame == 0 ? 16 : (now - lastFrame) / 1_000_000.0;
        lastFrame = now;
        double step = step(pending, dt);
        pending -= step;
        if (step != 0) send(locked, source, step);
        if (pending == 0) {
            glide.stop();
            lastFrame = 0;
        }
    }

    private void release() {
        locked = null;
        source = null;
        pending = 0;
        lastFrame = 0;
        glide.stop();
    }

    private double axis(ScrollEvent e) {
        return vertical ? e.getDeltaY() : e.getDeltaX();
    }

    // ---- the arithmetic, which is all there is to test without a toolkit ----

    /** Which axis a gesture is about. A tie is vertical: reading is, and so is a gesture with no direction yet. */
    static boolean vertical(double deltaX, double deltaY) {
        return Math.abs(deltaY) >= Math.abs(deltaX);
    }

    /** Whether an event this long after the last one still belongs to the same wheel gesture. */
    static boolean sameGesture(long sinceNanos) {
        return sinceNanos <= GAP_MS * 1_000_000L;
    }

    /**
     * How much of what is left of a notch to hand over in a frame: an exponential follower, so new notches during
     * the glide simply raise what is left instead of restarting a curve. The last half pixel goes in one step, or
     * the remainder would never reach zero.
     */
    static double step(double pending, double dtMs) {
        if (pending == 0) return 0;
        double step = pending * (1 - Math.exp(-Math.max(0, dtMs) / TAU_MS));
        return Math.abs(pending - step) < MIN_STEP ? pending : step;
    }

    /** A part's share of a whole, and zero where there is no whole to take a share of. */
    static double ratio(double part, double whole) {
        return whole == 0 ? 0 : part / whole;
    }
}
