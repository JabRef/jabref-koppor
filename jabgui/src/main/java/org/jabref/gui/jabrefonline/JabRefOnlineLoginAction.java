package org.jabref.gui.jabrefonline;

import java.util.Objects;
import java.util.Optional;

import javafx.application.Platform;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;

import org.jabref.gui.DialogService;
import org.jabref.gui.actions.SimpleCommand;
import org.jabref.logic.jabrefonline.JabRefOnlinePreferences;
import org.jabref.logic.jabrefonline.JabRefOnlineSession;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.util.BackgroundTask;
import org.jabref.logic.util.TaskExecutor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Asks for the account at JabRef Online and logs in.
///
/// [impl->req~jabref-online.login~1]
public class JabRefOnlineLoginAction extends SimpleCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(JabRefOnlineLoginAction.class);

    private final DialogService dialogService;
    private final JabRefOnlinePreferences preferences;
    private final TaskExecutor taskExecutor;

    public JabRefOnlineLoginAction(DialogService dialogService, JabRefOnlinePreferences preferences, TaskExecutor taskExecutor) {
        this.dialogService = dialogService;
        this.preferences = preferences;
        this.taskExecutor = taskExecutor;
    }

    @Override
    public void execute() {
        login(() -> {
        });
    }

    /// @param onLoggedIn what to do once the login succeeded; not called if the user gives up
    public void login(Runnable onLoggedIn) {
        login(preferences.getEmail(), onLoggedIn);
    }

    private void login(String suggestedEmail, Runnable onLoggedIn) {
        TextField email = new TextField(suggestedEmail);
        PasswordField password = new PasswordField();
        CheckBox remember = new CheckBox(Localization.lang("Remember the login between sessions"));
        remember.setSelected(preferences.shouldRememberLogin());

        GridPane form = new GridPane(10, 10);
        form.addRow(0, new Label(Localization.lang("Email")), email);
        form.addRow(1, new Label(Localization.lang("Password")), password);
        form.add(remember, 1, 2);
        email.setPrefColumnCount(25);

        ButtonType loginButton = new ButtonType(Localization.lang("Log in"), ButtonBar.ButtonData.OK_DONE);
        DialogPane pane = new DialogPane();
        pane.setHeaderText(Localization.lang("Account at %0", preferences.getApiUrl()));
        pane.setContent(form);
        Platform.runLater(() -> (email.getText().isEmpty() ? email : password).requestFocus());

        Optional<ButtonType> answer = dialogService.showCustomDialogAndWait(Localization.lang("Log in to JabRef Online"), pane, loginButton, ButtonType.CANCEL);
        if (answer.filter(loginButton::equals).isEmpty()) {
            return;
        }

        String givenEmail = email.getText().trim();
        String givenPassword = password.getText();
        boolean shouldRemember = remember.isSelected();
        JabRefOnlineSession session = new JabRefOnlineSession(preferences);
        BackgroundTask.wrap(() -> session.authenticate(givenEmail, givenPassword))
                      .onSuccess(sessionCookie -> {
                          // Here and not in the background: the menu listens to the preferences
                          session.store(givenEmail, sessionCookie, shouldRemember);
                          dialogService.notify(Localization.lang("Logged in to JabRef Online as %0.", givenEmail));
                          onLoggedIn.run();
                      })
                      .onFailure(exception -> {
                          LOGGER.warn("Login to JabRef Online failed", exception);
                          dialogService.showErrorDialogAndWait(Localization.lang("Login to JabRef Online failed"), Objects.requireNonNullElse(exception.getLocalizedMessage(), exception.toString()));
                          // Not through the preferences: they name the account that is logged in
                          login(givenEmail, onLoggedIn);
                      })
                      .executeWith(taskExecutor);
    }
}
