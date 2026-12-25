package org.jabref.gui.overleaf;

import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;

import org.jabref.gui.DialogService;
import org.jabref.gui.preferences.GuiPreferences;
import org.jabref.gui.util.BaseDialog;
import org.jabref.gui.util.ViewModelListCellFactory;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.overleaf.OverleafProject;
import org.jabref.logic.util.TaskExecutor;

import com.airhacks.afterburner.views.ViewLoader;
import jakarta.inject.Inject;
import org.jspecify.annotations.NullMarked;

@NullMarked
public class OverleafLoginDialogView extends BaseDialog<OverleafLoginDialogViewModel.Selection> {

    @FXML private TextField server;
    @FXML private TextField email;
    @FXML private PasswordField password;
    @FXML private PasswordField sessionCookie;
    @FXML private Button logInButton;
    @FXML private ListView<OverleafProject> projects;
    @FXML private ButtonType synchronizeButton;

    @Inject private DialogService dialogService;
    @Inject private TaskExecutor taskExecutor;
    @Inject private GuiPreferences preferences;

    private OverleafLoginDialogViewModel viewModel;

    public OverleafLoginDialogView() {
        this.setTitle(Localization.lang("Synchronize with Overleaf project"));

        ViewLoader.view(this)
                  .load()
                  .setAsDialogPane(this);

        getDialogPane().lookupButton(synchronizeButton).disableProperty().bind(viewModel.selectedProjectProperty().isNull());
        setResultConverter(button -> button == synchronizeButton ? viewModel.getSelection() : null);
    }

    @FXML
    private void initialize() {
        viewModel = new OverleafLoginDialogViewModel(dialogService, taskExecutor, preferences);

        server.textProperty().bindBidirectional(viewModel.serverProperty());
        email.textProperty().bindBidirectional(viewModel.emailProperty());
        password.textProperty().bindBidirectional(viewModel.passwordProperty());
        sessionCookie.textProperty().bindBidirectional(viewModel.sessionCookieProperty());
        logInButton.disableProperty().bind(viewModel.loggingInProperty());

        new ViewModelListCellFactory<OverleafProject>()
                .withText(OverleafProject::name)
                .install(projects);
        projects.setItems(viewModel.getProjects());
        viewModel.selectedProjectProperty().bind(projects.getSelectionModel().selectedItemProperty());
    }

    @FXML
    private void logIn() {
        viewModel.logIn();
    }
}
