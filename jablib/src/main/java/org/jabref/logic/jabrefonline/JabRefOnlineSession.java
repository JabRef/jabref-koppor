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
        return !preferences.getSessionCookie().isEmpty();
    }

    /// @throws IOException if JabRef Online cannot be reached or does not accept the credentials
    public void login(String email, String password, boolean remember) throws IOException {
        if (!JabRefOnlinePreferences.isAcceptableUrl(preferences.getApiUrl())) {
            throw new IOException("The password is not sent to " + preferences.getApiUrl() + ": the connection is not encrypted");
        }
        JabRefOnlineClient client = new JabRefOnlineClient(URLUtil.createUri(preferences.getApiUrl()));
        client.login(email, password);
        preferences.setEmail(email);
        // First: it decides whether the session goes to the keyring
        preferences.setRememberLogin(remember);
        preferences.setSessionCookie(client.getSessionCookie().orElse(""));
    }

    /// Forgets the login - also if JabRef Online cannot be told so.
    public void logout() throws IOException {
        Optional<JabRefOnlineClient> client = getClient();
        preferences.setSessionCookie("");
        if (client.isPresent()) {
            client.get().logout();
        }
    }

    /// Forgets a login JabRef Online does not know any more.
    public void expire() {
        preferences.setSessionCookie("");
    }

    /// @return a client continuing the session; empty if nobody is logged in
    public Optional<JabRefOnlineClient> getClient() {
        if (!isLoggedIn()) {
            return Optional.empty();
        }
        return Optional.of(new JabRefOnlineClient(URLUtil.createUri(preferences.getApiUrl()), preferences.getSessionCookie()));
    }
}
