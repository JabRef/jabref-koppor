package org.jabref.gui.jabrefonline;

import java.util.Optional;

import org.jabref.gui.DialogService;
import org.jabref.gui.actions.SimpleCommand;
import org.jabref.logic.jabrefonline.JabRefOnlineClient;
import org.jabref.logic.jabrefonline.JabRefOnlinePreferences;
import org.jabref.logic.jabrefonline.JabRefOnlineSession;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.util.BackgroundTask;
import org.jabref.logic.util.TaskExecutor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class JabRefOnlineLogoutAction extends SimpleCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(JabRefOnlineLogoutAction.class);

    private final DialogService dialogService;
    private final JabRefOnlinePreferences preferences;
    private final TaskExecutor taskExecutor;

    public JabRefOnlineLogoutAction(DialogService dialogService, JabRefOnlinePreferences preferences, TaskExecutor taskExecutor) {
        this.dialogService = dialogService;
        this.preferences = preferences;
        this.taskExecutor = taskExecutor;
        this.executable.bind(preferences.sessionCookieProperty().isNotEmpty());
    }

    @Override
    public void execute() {
        JabRefOnlineSession session = new JabRefOnlineSession(preferences);
        Optional<JabRefOnlineClient> client = session.getClient();
        // JabRef forgets the login, whether JabRef Online can be told or not
        session.forget();
        dialogService.notify(Localization.lang("Logged out of JabRef Online."));
        client.ifPresent(loggedIn -> BackgroundTask.wrap(() -> {
                                                       loggedIn.logout();
                                                       return null;
                                                   })
                                                   .onFailure(exception -> LOGGER.warn("JabRef Online could not be told about the logout", exception))
                                                   .executeWith(taskExecutor));
    }
}
