package org.jabref.logic.jabrefonline;

import java.io.IOException;
import java.util.Optional;

import org.jabref.logic.util.URLUtil;

import org.jspecify.annotations.NullMarked;

/// The login at JabRef Online. It lives in the [JabRefOnlinePreferences], which keep it between the sessions of
/// JabRef if the user wants that.
@NullMarked
public class JabRefOnlineSession {

    private final JabRefOnlinePreferences preferences;

    public JabRefOnlineSession(JabRefOnlinePreferences preferences) {
        this.preferences = preferences;
    }

    public boolean isLoggedIn() {
        return getCookie().isPresent();
    }

    /// @throws IOException if JabRef Online cannot be reached or does not accept the credentials
    public void login(String email, String password, boolean remember) throws IOException {
        store(email, authenticate(email, password), remember);
    }

    /// The part of the login that asks JabRef Online. It leaves the preferences alone, so the user interface can
    /// run it in the background.
    ///
    /// @return the session, for [#store(String, String, boolean)]
    /// @throws IOException if JabRef Online cannot be reached or does not accept the credentials
    public String authenticate(String email, String password) throws IOException {
        String apiUrl = preferences.getApiUrl();
        if (!JabRefOnlinePreferences.isAcceptableUrl(apiUrl)) {
            throw new IOException("The password is not sent to " + apiUrl + ": the connection is not encrypted");
        }
        JabRefOnlineClient client = new JabRefOnlineClient(URLUtil.createUri(apiUrl));
        client.login(email, password);
        String cookie = client.getSessionCookie().orElseThrow(() -> new IOException("JabRef Online accepted the login without starting a session"));
        // With the address asked, not the one in the preferences when the session is stored or used
        return apiUrl + " " + cookie;
    }

    /// @param session what [#authenticate(String, String)] returned
    public void store(String email, String session, boolean remember) {
        preferences.setEmail(email);
        // First: it decides whether the session goes to the keyring
        preferences.setRememberLogin(remember);
        preferences.setSession(session);
    }

    /// Forgets the login - also if JabRef Online cannot be told so.
    public void logout() throws IOException {
        Optional<JabRefOnlineClient> client = getClient();
        forget();
        if (client.isPresent()) {
            client.get().logout();
        }
    }

    /// Forgets the login without telling JabRef Online - which does not know it any more, or is told by the caller.
    public void forget() {
        preferences.setSession("");
    }

    /// @return a client continuing the session; empty if nobody is logged in
    public Optional<JabRefOnlineClient> getClient() {
        return getCookie().map(cookie -> new JabRefOnlineClient(URLUtil.createUri(preferences.getApiUrl()), cookie));
    }

    /// The session names the address it was issued for, and is sent there only - whatever brought the two apart
    /// (imported preferences, an address changed while the login was on its way).
    ///
    /// [impl->req~jabref-online.session-bound-to-server~1]
    private Optional<String> getCookie() {
        String apiUrl = preferences.getApiUrl();
        String session = preferences.getSession();
        if (!session.startsWith(apiUrl + " ") || !JabRefOnlinePreferences.isAcceptableUrl(apiUrl)) {
            return Optional.empty();
        }
        return Optional.of(session.substring(apiUrl.length() + 1));
    }
}
