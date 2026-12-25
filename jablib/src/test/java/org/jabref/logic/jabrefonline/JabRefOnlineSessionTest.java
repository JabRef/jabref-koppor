package org.jabref.logic.jabrefonline;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JabRefOnlineSessionTest {

    private FakeJabRefOnline server;
    private JabRefOnlinePreferences preferences;
    private JabRefOnlineSession session;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeJabRefOnline();
        preferences = JabRefOnlinePreferences.getDefault();
        preferences.setApiUrl(server.getApi().toString());
        session = new JabRefOnlineSession(preferences);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /// [utest->req~jabref-online.login~1]
    @Test
    void loginIsContinuedByLaterClients() throws IOException {
        BibEntry honey = new BibEntry(StandardEntryType.Article).withCitationKey("honey").withField(StandardField.TITLE, "Honey");
        session.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD, false);
        session.getClient().orElseThrow().add("honey000000000000000000000", honey);

        // What a later synchronization does
        JabRefOnlineClient client = new JabRefOnlineSession(preferences).getClient().orElseThrow();

        assertEquals(List.of(honey), client.getChanges(null).documents().stream().map(OnlineDocument::entry).toList());
        assertEquals(FakeJabRefOnline.EMAIL, preferences.getEmail());
    }

    @Test
    void refusedLoginLeavesNobodyLoggedIn() {
        assertThrows(IOException.class, () -> session.login(FakeJabRefOnline.EMAIL, "chocolate", false));
        assertFalse(session.isLoggedIn());
        assertEquals(Optional.empty(), session.getClient());
    }

    /// [utest->req~jabref-online.login~1]
    @Test
    void logoutEndsTheSessionAtJabRefOnline() throws IOException {
        session.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD, false);
        JabRefOnlineClient client = session.getClient().orElseThrow();

        session.logout();

        assertFalse(session.isLoggedIn());
        assertThrows(NotLoggedInException.class, () -> client.getChanges(null));
    }

    /// [utest->req~jabref-online.session-bound-to-server~1]
    @Test
    void anotherAddressEndsTheLogin() throws IOException {
        session.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD, true);
        assertTrue(session.isLoggedIn());

        preferences.setApiUrl("https://jabref.example.org/api");

        assertFalse(session.isLoggedIn());
    }

    /// [utest->req~jabref-online.session-bound-to-server~1]
    @Test
    void sessionIsNotSentToAnotherAddress() throws IOException {
        session.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD, true);

        // As imported preferences: the address changes without the session being cleared
        JabRefOnlinePreferences imported = new JabRefOnlinePreferences(true, "https://jabref.example.org/api", FakeJabRefOnline.EMAIL, preferences.getSession(), true);

        assertEquals(Optional.empty(), new JabRefOnlineSession(imported).getClient());
    }

    /// [utest->req~jabref-online.encrypted-connection~1]
    @Test
    void passwordIsNotSentUnencrypted() {
        preferences.setApiUrl("http://jabref.example.org/api");

        assertThrows(IOException.class, () -> session.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD, false));
    }
}
