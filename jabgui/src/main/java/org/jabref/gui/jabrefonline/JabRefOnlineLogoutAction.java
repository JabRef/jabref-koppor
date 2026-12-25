package org.jabref.gui.jabrefonline;

import org.jabref.gui.DialogService;
import org.jabref.gui.actions.SimpleCommand;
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
        BackgroundTask.wrap(() -> {
                          session.logout();
                          return null;
                      })
                      // JabRef has forgotten the login either way
                      .onFailure(exception -> LOGGER.warn("JabRef Online could not be told about the logout", exception))
                      .onFinished(() -> dialogService.notify(Localization.lang("Logged out of JabRef Online.")))
                      .executeWith(taskExecutor);
    }
}
