package org.jabref.gui.overleaf;

import java.util.Objects;
import java.util.function.Supplier;

import javafx.beans.binding.BooleanExpression;
import javafx.beans.property.SimpleObjectProperty;

import org.jabref.gui.DialogService;
import org.jabref.gui.LibraryTab;
import org.jabref.gui.StateManager;
import org.jabref.gui.actions.SimpleCommand;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.overleaf.OverleafSync;

import org.jspecify.annotations.NullMarked;

@NullMarked
public class OverleafDisconnectAction extends SimpleCommand {

    private final Supplier<LibraryTab> tabSupplier;
    private final DialogService dialogService;

    public OverleafDisconnectAction(Supplier<LibraryTab> tabSupplier, DialogService dialogService, StateManager stateManager) {
        this.tabSupplier = tabSupplier;
        this.dialogService = dialogService;
        this.executable.bind(BooleanExpression.booleanExpression(
                stateManager.activeTabProperty()
                            .flatMap(tab -> tab.map(LibraryTab::overleafSyncProperty).orElseGet(SimpleObjectProperty::new))
                            .map(Objects::nonNull)
                            .orElse(false)));
    }

    @Override
    public void execute() {
        LibraryTab tab = tabSupplier.get();
        OverleafSync sync = tab.overleafSyncProperty().get();
        if (sync != null) {
            sync.close();
            tab.overleafSyncProperty().set(null);
            dialogService.notify(Localization.lang("Stopped synchronizing with Overleaf."));
        }
    }
}
