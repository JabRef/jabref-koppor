package org.jabref.gui.overleaf;

import java.util.List;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import org.jabref.gui.AbstractViewModel;
import org.jabref.gui.DialogService;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.overleaf.OverleafClient;
import org.jabref.logic.overleaf.OverleafProject;
import org.jabref.logic.preferences.CliPreferences;
import org.jabref.logic.util.BackgroundTask;
import org.jabref.logic.util.TaskExecutor;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public class OverleafLoginDialogViewModel extends AbstractViewModel {

    /// The project to synchronize with, and the session to reach it
    public record Selection(OverleafClient client, OverleafProject project) {
    }

    // ponytail: server and email are remembered until JabRef exits; move to the preferences when retyping annoys
    /// No default: overleaf.com does not permit access by other means than its publicly supported interfaces
    private static String lastServer = "";
    private static String lastEmail = "";

    private final StringProperty server = new SimpleStringProperty(lastServer);
    private final StringProperty email = new SimpleStringProperty(lastEmail);
    private final StringProperty password = new SimpleStringProperty("");
    private final StringProperty sessionCookie = new SimpleStringProperty("");
    private final BooleanProperty loggingIn = new SimpleBooleanProperty();
    private final ObservableList<OverleafProject> projects = FXCollections.observableArrayList();
    private final ObjectProperty<@Nullable OverleafProject> selectedProject = new SimpleObjectProperty<>();

    private final DialogService dialogService;
    private final TaskExecutor taskExecutor;
    private final CliPreferences preferences;
    private @Nullable OverleafClient client;

    public OverleafLoginDialogViewModel(DialogService dialogService, TaskExecutor taskExecutor, CliPreferences preferences) {
        this.preferences = preferences;
        this.dialogService = dialogService;
        this.taskExecutor = taskExecutor;
    }

    /// Logs in, with the session cookie if one is given, and lists the projects of the user.
    public void logIn() {
        String serverAddress = server.get();
        String emailAddress = email.get();
        String passwordText = password.get();
        String cookie = sessionCookie.get();
        // Of the previous login; a failed attempt must not leave them selectable
        client = null;
        projects.clear();
        if (OverleafClient.isHostedByOverleaf(serverAddress) && !preferences.isOverleafComEnabled()) {
            dialogService.showInformationDialogAndWait(
                    Localization.lang("Synchronize with Overleaf project"),
                    Localization.lang("Synchronizing with overleaf.com is not offered, because its Acceptable Use Policy only permits access through its publicly supported interfaces. Use a self-hosted Overleaf server instead."));
            return;
        }
        BackgroundTask.wrap(() -> {
                          OverleafClient loggedIn = cookie.isBlank()
                                                    ? OverleafClient.login(serverAddress, emailAddress, passwordText)
                                                    : OverleafClient.withSessionCookie(serverAddress, cookie);
                          return new LoggedIn(loggedIn, loggedIn.getProjects());
                      })
                      .onRunning(() -> loggingIn.set(true))
                      .onFinished(() -> loggingIn.set(false))
                      .onSuccess(loggedIn -> {
                          lastServer = serverAddress;
                          lastEmail = emailAddress;
                          client = loggedIn.client();
                          projects.setAll(loggedIn.projects());
                      })
                      .onFailure(exception -> dialogService.showErrorDialogAndWait(Localization.lang("Could not log in to Overleaf"), exception))
                      .executeWith(taskExecutor);
    }

    private record LoggedIn(OverleafClient client, List<OverleafProject> projects) {
    }

    public @Nullable Selection getSelection() {
        OverleafProject project = selectedProject.get();
        return client == null || project == null ? null : new Selection(client, project);
    }

    public StringProperty serverProperty() {
        return server;
    }

    public StringProperty emailProperty() {
        return email;
    }

    public StringProperty passwordProperty() {
        return password;
    }

    public StringProperty sessionCookieProperty() {
        return sessionCookie;
    }

    public BooleanProperty loggingInProperty() {
        return loggingIn;
    }

    public ObservableList<OverleafProject> getProjects() {
        return projects;
    }

    public ObjectProperty<@Nullable OverleafProject> selectedProjectProperty() {
        return selectedProject;
    }
}
