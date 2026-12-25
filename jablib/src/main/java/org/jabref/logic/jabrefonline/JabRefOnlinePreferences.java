package org.jabref.logic.jabrefonline;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;

import org.jspecify.annotations.NullMarked;

@NullMarked
public class JabRefOnlinePreferences {

    /// Literal addresses and the one name that stays on the computer
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private final BooleanProperty enabled;
    /// The address of the GraphQL interface
    private final StringProperty apiUrl;
    private final StringProperty email;
    /// Stands for the login (see [JabRefOnlineClient#getSessionCookie()]); empty if nobody is logged in
    private final StringProperty sessionCookie;
    /// Whether the session is kept in the keyring, so that it outlives JabRef
    private final BooleanProperty rememberLogin;

    public JabRefOnlinePreferences(boolean enabled,
                                   String apiUrl,
                                   String email,
                                   String sessionCookie,
                                   boolean rememberLogin) {
        this.enabled = new SimpleBooleanProperty(enabled);
        this.apiUrl = new SimpleStringProperty(apiUrl);
        this.email = new SimpleStringProperty(email);
        this.sessionCookie = new SimpleStringProperty(sessionCookie);
        this.rememberLogin = new SimpleBooleanProperty(rememberLogin);
        // The session is the login at the old server and must not be sent to another one
        // [impl->req~jabref-online.session-bound-to-server~1]
        this.apiUrl.addListener((_, _, _) -> this.sessionCookie.set(""));
    }

    // Creates object with default preference values
    private JabRefOnlinePreferences() {
        this(
                false,                        // opt-in
                "https://www.jabref.org/api", // apiUrl
                "",                           // email: nobody logged in yet
                "",                           // sessionCookie: nobody logged in
                true                          // rememberLogin: in the keyring
        );
    }

    public static JabRefOnlinePreferences getDefault() {
        return new JabRefOnlinePreferences();
    }

    /// The address gets the password: it has to be reached through TLS - or be on this computer.
    ///
    /// [impl->req~jabref-online.encrypted-connection~1]
    public static boolean isAcceptableUrl(String url) {
        try {
            URI uri = new URI(url);
            if ((uri.getHost() == null) || uri.getHost().isBlank() || (uri.getRawUserInfo() != null)) {
                return false;
            }
            return "https".equalsIgnoreCase(uri.getScheme())
                    || ("http".equalsIgnoreCase(uri.getScheme()) && LOCAL_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)));
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public boolean isEnabled() {
        return enabled.get();
    }

    public void setEnabled(boolean enabled) {
        this.enabled.set(enabled);
    }

    public BooleanProperty enabledProperty() {
        return enabled;
    }

    public String getApiUrl() {
        return apiUrl.get();
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl.set(apiUrl);
    }

    public StringProperty apiUrlProperty() {
        return apiUrl;
    }

    public String getEmail() {
        return email.get();
    }

    public void setEmail(String email) {
        this.email.set(email);
    }

    public StringProperty emailProperty() {
        return email;
    }

    public String getSessionCookie() {
        return sessionCookie.get();
    }

    public void setSessionCookie(String sessionCookie) {
        this.sessionCookie.set(sessionCookie);
    }

    public StringProperty sessionCookieProperty() {
        return sessionCookie;
    }

    public boolean shouldRememberLogin() {
        return rememberLogin.get();
    }

    public void setRememberLogin(boolean rememberLogin) {
        this.rememberLogin.set(rememberLogin);
    }

    public BooleanProperty rememberLoginProperty() {
        return rememberLogin;
    }
}
