package org.jabref.gui.jabrefonline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;

import org.jabref.gui.DialogService;
import org.jabref.gui.StateManager;
import org.jabref.gui.actions.ActionHelper;
import org.jabref.gui.actions.SimpleCommand;
import org.jabref.gui.desktop.os.NativeDesktop;
import org.jabref.gui.preferences.GuiPreferences;
import org.jabref.gui.shared.SharedDatabaseUIManager;
import org.jabref.gui.util.UiTaskExecutor;
import org.jabref.logic.jabrefonline.JabRefOnlineClient;
import org.jabref.logic.jabrefonline.JabRefOnlinePreferences;
import org.jabref.logic.jabrefonline.JabRefOnlineSession;
import org.jabref.logic.jabrefonline.NotLoggedInException;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.shared.DatabaseLocation;
import org.jabref.logic.shared.event.SharedEntriesNotPresentEvent;
import org.jabref.logic.shared.event.UpdateRefusedEvent;
import org.jabref.logic.shared.jabdrive.EntryCodec;
import org.jabref.logic.shared.jabdrive.JabDriveSynchronizer;
import org.jabref.logic.shared.jabdrive.JabRefOnlineDrive;
import org.jabref.logic.util.BackgroundTask;
import org.jabref.logic.util.TaskExecutor;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.undo.UndoableRemoveEntries;

import com.google.common.eventbus.Subscribe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Synchronizes the current library with the account at JabRef Online: pulls what changed there, merges it and
/// pushes what changed here.
///
/// [impl->req~jabref-online.synchronize~1]
public class JabRefOnlineSyncAction extends SimpleCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(JabRefOnlineSyncAction.class);

    private final DialogService dialogService;
    private final StateManager stateManager;
    private final GuiPreferences preferences;
    private final JabRefOnlinePreferences onlinePreferences;
    private final TaskExecutor taskExecutor;
    private final BibEntryTypesManager entryTypesManager;
    private final NativeDesktop nativeDesktop;
    private final JabRefOnlineLoginAction loginAction;
    /// Two synchronizations of one library at the same time would both add its new entries.
    /// By [#getKey(BibDatabaseContext)]: the hash code of a library changes with its content.
    private final Set<String> running = new HashSet<>();

    public JabRefOnlineSyncAction(DialogService dialogService,
                                  StateManager stateManager,
                                  GuiPreferences preferences,
                                  TaskExecutor taskExecutor,
                                  BibEntryTypesManager entryTypesManager,
                                  NativeDesktop nativeDesktop) {
        this.dialogService = dialogService;
        this.stateManager = stateManager;
        this.preferences = preferences;
        this.onlinePreferences = preferences.getJabRefOnlinePreferences();
        this.taskExecutor = taskExecutor;
        this.entryTypesManager = entryTypesManager;
        this.nativeDesktop = nativeDesktop;
        this.loginAction = new JabRefOnlineLoginAction(dialogService, onlinePreferences, taskExecutor);
        this.executable.bind(ActionHelper.needsDatabase(stateManager));
    }

    @Override
    public void execute() {
        stateManager.getActiveDatabase().ifPresent(this::synchronize);
    }

    private void synchronize(BibDatabaseContext library) {
        JabRefOnlineSession session = new JabRefOnlineSession(onlinePreferences);
        Optional<JabRefOnlineClient> client = session.getClient();
        if (client.isEmpty()) {
            loginAction.login(() -> synchronize(library));
            return;
        }
        // The synchronizer replaces the ids the entries have in the SQL database, which then adds all of them again
        // [impl->req~jabref-online.synchronize~1]
        if (library.getLocation() == DatabaseLocation.SHARED) {
            dialogService.notify(Localization.lang("A library in a shared SQL database cannot be synchronized with JabRef Online."));
            return;
        }
        if (running.contains(getKey(library))) {
            dialogService.notify(Localization.lang("The library is already being synchronized with JabRef Online."));
            return;
        }
        // [impl->req~jabref-online.first-synchronization-confirmation~1]
        if (!library.getMetaData().getUnknownMetaData().containsKey(JabDriveSynchronizer.META_DATA_KEY)
                && !dialogService.showConfirmationDialogAndWait(
                Localization.lang("Synchronize with JabRef Online"),
                Localization.lang("This library has not been synchronized with JabRef Online yet.") + "\n"
                        + Localization.lang("Its entries are added to the account %0, and the entries of the account are added to this library.", onlinePreferences.getEmail()),
                Localization.lang("Synchronize"))) {
            return;
        }

        EntryCodec codec = new EntryCodec(preferences.getImportFormatPreferences(), entryTypesManager);
        JabDriveSynchronizer synchronizer = new JabDriveSynchronizer(library, new JabRefOnlineDrive(client.get(), codec), codec, JabRefOnlineSyncAction::runInJavaFXThread);
        Conflicts conflicts = new Conflicts();
        synchronizer.registerListener(conflicts);

        running.add(getKey(library));
        run(library, synchronizer, conflicts, session, synchronizer::synchronize);
    }

    /// The file, so that closing and opening the library again while it is synchronized does not start a second
    /// synchronization of it
    private static String getKey(BibDatabaseContext library) {
        return library.getDatabasePath().map(Path::toString).orElseGet(library::getUid);
    }

    /// The requests to JabRef Online run in the background, the changes to the library in the JavaFX thread.
    private void run(BibDatabaseContext library, JabDriveSynchronizer synchronizer, Conflicts conflicts, JabRefOnlineSession session, Step step) {
        List<String> stateBefore = library.getMetaData().getUnknownMetaData().get(JabDriveSynchronizer.META_DATA_KEY);
        BackgroundTask.wrap(() -> {
                          step.run();
                          return null;
                      })
                      .onFinished(() -> {
                          if (!Objects.equals(library.getMetaData().getUnknownMetaData().get(JabDriveSynchronizer.META_DATA_KEY), stateBefore)) {
                              // The state of the synchronization is part of the library: without it being saved, the next
                              // synchronization takes the entries for new ones
                              stateManager.getUndoManager(library).markChanged();
                          }
                      })
                      .onSuccess(_ -> {
                          List<BibEntry> merged = conflicts.resolve();
                          if (merged.isEmpty()) {
                              running.remove(getKey(library));
                              // One notification: a second one would cover the first
                              String message = conflicts.unresolved
                                               ? Localization.lang("Synchronized with JabRef Online. Conflicting changes are left unsynchronized.")
                                               : Localization.lang("Synchronized with JabRef Online.");
                              if (conflicts.removed > 0) {
                                  message += " " + Localization.lang("%0 entries were deleted on the shared side. Use \"Undo\" to restore them.", String.valueOf(conflicts.removed));
                              }
                              dialogService.notify(message);
                              return;
                          }
                          // A merged entry can be refused again, if it was changed once more meanwhile
                          run(library, synchronizer, conflicts, session, () -> {
                              for (BibEntry entry : merged) {
                                  synchronizer.synchronizeSharedEntry(entry);
                              }
                          });
                      })
                      .onFailure(exception -> {
                          running.remove(getKey(library));
                          if (exception instanceof NotLoggedInException) {
                              session.forget();
                              dialogService.notify(Localization.lang("The login to JabRef Online has expired."));
                              loginAction.login(() -> synchronize(library));
                              return;
                          }
                          LOGGER.warn("Synchronization with JabRef Online failed", exception);
                          dialogService.showErrorDialogAndWait(Localization.lang("Synchronization with JabRef Online failed"), Objects.requireNonNullElse(exception.getLocalizedMessage(), exception.toString()));
                      })
                      // A first synchronization pushes entry by entry
                      .showToUser(true)
                      .setTitle(Localization.lang("Synchronize with JabRef Online"))
                      .executeWith(taskExecutor);
    }

    private static void runInJavaFXThread(Runnable action) {
        try {
            UiTaskExecutor.runAndWaitInJavaFXThreadWithFailurePropagation(action);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Could not apply the changes of JabRef Online to the library", e.getCause());
        }
    }

    @FunctionalInterface
    private interface Step {
        void run() throws IOException;
    }

    /// Listens to the synchronizer, which posts its events in the JavaFX thread while it changes the library.
    /// The conflicts are kept until the synchronization is through: resolving one needs a request of its own.
    private class Conflicts {
        private final List<UpdateRefusedEvent> refused = new ArrayList<>();
        private boolean unresolved;
        private int removed;

        @Subscribe
        public void listen(UpdateRefusedEvent event) {
            refused.add(event);
        }

        @Subscribe
        public void listen(SharedEntriesNotPresentEvent event) {
            BibDatabaseContext library = event.bibDatabaseContext();
            stateManager.getUndoManager(library).addEdit(new UndoableRemoveEntries(library.getDatabase(), event.bibEntries()));
            removed += event.bibEntries().size();
        }

        /// Lets the user merge the entries changed on both sides.
        ///
        /// @return the merged entries, which still have to be sent to JabRef Online
        private List<BibEntry> resolve() {
            List<UpdateRefusedEvent> pending = List.copyOf(refused);
            refused.clear();
            List<BibEntry> merged = new ArrayList<>();
            for (UpdateRefusedEvent event : pending) {
                SharedDatabaseUIManager.askToMerge(event, dialogService, preferences, stateManager, nativeDesktop)
                                       .ifPresentOrElse(merged::add, () -> unresolved = true);
            }
            return merged;
        }
    }
}
