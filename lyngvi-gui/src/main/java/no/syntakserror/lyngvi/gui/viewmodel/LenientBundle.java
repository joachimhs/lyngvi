package no.syntakserror.lyngvi.gui.viewmodel;

import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The message bundle as the views see it. A key the runtime's core lacks (a GUI built against a newer core than the
 * one it runs with) yields {@code !key!} and one log line instead of a {@code MissingResourceException} on the FX
 * thread, so a stale build degrades to a visible marker rather than a crash.
 */
public final class LenientBundle extends ResourceBundle {

    private final ResourceBundle delegate;
    private final AppLog log;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    public LenientBundle(ResourceBundle delegate, AppLog log) {
        this.delegate = delegate;
        this.log = log;
    }

    @Override
    protected Object handleGetObject(String key) {
        if (delegate.containsKey(key)) return delegate.getObject(key);
        if (reported.add(key)) log.warn("missing message key " + key + " (the GUI is newer than the core it runs with; rebuild with mvn install)");
        return "!" + key + "!";
    }

    @Override
    public Enumeration<String> getKeys() {
        return Collections.enumeration(delegate.keySet());
    }

    /**
     * True for every key, so that FXML's {@code %key} lookups are lenient as well.
     *
     * <p>{@code FXMLLoader} asks {@code containsKey} before it asks for the value, and turns a {@code false}
     * into a {@link javafx.fxml.LoadException} that fails the whole document — so delegating here meant one
     * missing string stopped the window from opening at all, which is the very thing this class exists to
     * prevent. It happens for real: a GUI built against a newer core than the jar it runs with (a
     * {@code mvn install} that was not run at the root) died on the first {@code %key} the old bundle lacked.
     * The value still comes from {@link #handleGetObject}, so the screen shows {@code !key!} and the log says
     * what to rebuild. {@link #keySet()} and {@link #getKeys()} are left honest: callers that enumerate the
     * bundle want what is really in it.
     */
    @Override
    public boolean containsKey(String key) {
        return true;
    }

    @Override
    public Set<String> keySet() {
        return delegate.keySet();
    }

    @Override
    public Locale getLocale() {
        return delegate.getLocale();
    }
}
