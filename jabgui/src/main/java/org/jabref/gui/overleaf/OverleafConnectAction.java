package org.jabref.gui.overleaf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;

import org.jabref.gui.DialogService;
import org.jabref.gui.LibraryTab;
import org.jabref.gui.StateManager;
import org.jabref.gui.actions.ActionHelper;
import org.jabref.gui.actions.SimpleCommand;
import org.jabref.gui.preferences.GuiPreferences;
import org.jabref.gui.util.UiTaskExecutor;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.overleaf.OverleafDocument;
import org.jabref.logic.overleaf.OverleafSync;
import org.jabref.logic.util.BackgroundTask;
import org.jabref.logic.util.TaskExecutor;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.metadata.MetaData;
import org.jabref.model.util.FileUpdateMonitor;

import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Asks for an Overleaf project and keeps one of its BibTeX files and the file of the current library the same from
/// then on. The open library follows its file through "Automatically merge external changes", which is switched on
/// for the library.
@NullMarked
public class OverleafConnectAction extends SimpleCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(OverleafConnectAction.class);

    private final Supplier<LibraryTab> tabSupplier;
    private final DialogService dialogService;
    private final GuiPreferences preferences;
    private final TaskExecutor taskExecutor;
    private final FileUpdateMonitor fileUpdateMonitor;

    public OverleafConnectAction(Supplier<LibraryTab> tabSupplier,
                                 DialogService dialogService,
                                 StateManager stateManager,
                                 GuiPreferences preferences,
                                 TaskExecutor taskExecutor,
                                 FileUpdateMonitor fileUpdateMonitor) {
        this.tabSupplier = tabSupplier;
        this.dialogService = dialogService;
        this.preferences = preferences;
        this.taskExecutor = taskExecutor;
        this.fileUpdateMonitor = fileUpdateMonitor;
        this.executable.bind(ActionHelper.needsSavedLocalDatabase(stateManager));
    }

    // [impl->req~overleaf.connect~1]
    @Override
    public void execute() {
        LibraryTab tab = tabSupplier.get();
        dialogService.showCustomDialogAndWait(new OverleafLoginDialogView()).ifPresent(selection -> {
            OverleafSync previous = tab.overleafSyncProperty().get();
            if (previous != null) {
                previous.close();
                tab.overleafSyncProperty().set(null);
            }
            BibDatabaseContext context = tab.getBibDatabaseContext();
            // Filled below; the callback must not clear a synchronization that replaced its own
            OverleafSync[] own = new OverleafSync[1];
            OverleafSync sync = new OverleafSync(
                    selection.client(),
                    selection.project(),
                    context.getDatabasePath().orElseThrow(),
                    context.getMetaData().getEncoding().orElse(StandardCharsets.UTF_8),
                    fileUpdateMonitor,
                    reason -> UiTaskExecutor.runInJavaFXThread(() -> {
                        if (tab.overleafSyncProperty().get() == own[0]) {
                            tab.overleafSyncProperty().set(null);
                        }
                        dialogService.notify(Localization.lang("Stopped synchronizing with Overleaf: %0", reason));
                    }));
            own[0] = sync;
            BackgroundTask.wrap(sync::connect)
                          .onSuccess(documents -> chooseDocument(tab, sync, documents))
                          .onFailure(exception -> failed(sync, exception))
                          .executeWith(taskExecutor);
        });
    }

    private void chooseDocument(LibraryTab tab, OverleafSync sync, List<OverleafDocument> documents) {
        if (documents.isEmpty()) {
            sync.close();
            dialogService.showErrorDialogAndWait(Localization.lang("Synchronize with Overleaf project"), Localization.lang("The project contains no BibTeX file."));
            return;
        }
        selectDocument(documents).ifPresentOrElse(
                document -> BackgroundTask.wrap(() -> sync.join(document))
                                          .onSuccess(differs -> chooseStart(tab, sync, document, differs))
                                          .onFailure(exception -> failed(sync, exception))
                                          .executeWith(taskExecutor),
                sync::close);
    }

    /// @return the only BibTeX file of the project, or the one the user picked; empty if the user cancelled
    private Optional<OverleafDocument> selectDocument(List<OverleafDocument> documents) {
        if (documents.size() == 1) {
            return Optional.of(documents.getFirst());
        }
        return dialogService.showChoiceDialogAndWait(
                                    Localization.lang("Synchronize with Overleaf project"),
                                    Localization.lang("BibTeX file of the project"),
                                    Localization.lang("Synchronize"),
                                    documents.stream().map(OverleafDocument::path).toList())
                            .flatMap(path -> documents.stream().filter(candidate -> candidate.path().equals(path)).findFirst());
    }

    private void chooseStart(LibraryTab tab, OverleafSync sync, OverleafDocument document, boolean differs) {
        OverleafSync.Start start = OverleafSync.Start.MERGE;
        if (differs) {
            ButtonType useOverleaf = new ButtonType(Localization.lang("Use Overleaf version"), ButtonBar.ButtonData.YES);
            ButtonType useLibrary = new ButtonType(Localization.lang("Upload library"), ButtonBar.ButtonData.NO);
            ButtonType choice = dialogService.showCustomButtonDialogAndWait(
                                                     Alert.AlertType.CONFIRMATION,
                                                     Localization.lang("Synchronize with Overleaf project"),
                                                     Localization.lang("The library differs from %0 on Overleaf. Which version should both sides start with?", document.path()),
                                                     useOverleaf, useLibrary, ButtonType.CANCEL)
                                             .orElse(ButtonType.CANCEL);
            if (choice == ButtonType.CANCEL) {
                sync.close();
                return;
            }
            start = choice == useLibrary ? OverleafSync.Start.USE_LIBRARY : OverleafSync.Start.USE_OVERLEAF;
        }
        // Before the file is written for the first time: what comes from Overleaf is to be merged without a review
        // [impl->req~overleaf.no-review~1]
        MetaData metaData = tab.getBibDatabaseContext().getMetaData();
        if (!metaData.getSynchronizeWithFile().orElseGet(() -> preferences.getLibraryPreferences().shouldSynchronizeWithFile())) {
            metaData.setSynchronizeWithFile(true);
        }
        OverleafSync.Start chosen = start;
        BackgroundTask.wrap(() -> {
                          sync.start(chosen);
                          return document;
                      })
                      .onSuccess(_ -> {
                          if (tab.getTabPane() == null) {
                              // Closed meanwhile: nobody would stop the synchronization
                              sync.close();
                              return;
                          }
                          tab.overleafSyncProperty().set(sync);
                          dialogService.notify(Localization.lang("Synchronizing with %0 on Overleaf.", document.path()));
                      })
                      .onFailure(exception -> failed(sync, exception))
                      .executeWith(taskExecutor);
    }

    private void failed(OverleafSync sync, Exception exception) {
        LOGGER.warn("Could not synchronize with Overleaf", exception);
        sync.close();
        dialogService.showErrorDialogAndWait(Localization.lang("Synchronize with Overleaf project"), exception);
    }
}
