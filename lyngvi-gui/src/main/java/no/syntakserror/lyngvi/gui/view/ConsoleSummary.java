package no.syntakserror.lyngvi.gui.view;

import java.util.List;
import no.syntakserror.lyngvi.gui.viewmodel.AppLog;

/**
 * What the console says about itself while it is shut: the last thing that happened, and how much of the log
 * behind it is worth opening for. The whole of the status line's content, kept as a value so it can be worked
 * out and tested without a toolkit.
 *
 * <p>The message alone, not {@link AppLog.Entry#line()}: the line starts with a full ISO timestamp, which on a
 * single line of chrome would push the one part that matters off the right-hand edge.
 */
public record ConsoleSummary(String message, AppLog.Level level, int warnings, int errors) {

    /** Nothing logged yet, or the console was cleared: the line shows its own invitation instead. */
    public static final ConsoleSummary EMPTY = new ConsoleSummary("", AppLog.Level.INFO, 0, 0);

    /** How much of a message the line keeps; the label ellipsises what the window is too narrow for anyway. */
    private static final int MAX_LENGTH = 300;

    public ConsoleSummary {
        message = oneLine(message);
    }

    public static ConsoleSummary of(List<AppLog.Entry> entries) {
        ConsoleSummary summary = EMPTY;
        for (AppLog.Entry e : entries) summary = summary.plus(e);
        return summary;
    }

    /** The summary this one becomes when a line is logged: the new line is the last, and may add to a count. */
    public ConsoleSummary plus(AppLog.Entry e) {
        return new ConsoleSummary(e.message(), e.level(),
                warnings + (e.level() == AppLog.Level.WARN ? 1 : 0),
                errors + (e.level() == AppLog.Level.ERROR ? 1 : 0));
    }

    public boolean isEmpty() {
        return message.isEmpty();
    }

    /**
     * A message is written for the console, where it may run over several lines — a rendered configuration, a
     * stack trace's first line and its cause. On one line of chrome every break is a space, so the bar keeps
     * its height whatever is logged.
     */
    static String oneLine(String message) {
        if (message == null) return "";
        StringBuilder sb = new StringBuilder(message.length());
        boolean space = false;
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                space = !sb.isEmpty();
            } else {
                if (space) sb.append(' ');
                space = false;
                sb.append(c);
            }
        }
        return sb.length() <= MAX_LENGTH ? sb.toString() : sb.substring(0, MAX_LENGTH) + "…";
    }
}
