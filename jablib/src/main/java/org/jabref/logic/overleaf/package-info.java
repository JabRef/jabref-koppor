/// Keeping a library file and a BibTeX file of an Overleaf project the same while both are edited.
///
/// [OverleafSync] only ever touches the library *file*. Bringing a changed file into the open library, without asking
/// unless both sides changed the same thing, is what `org.jabref.logic.sync` and the GUI's change monitor do for any
/// program that writes the file.
@NullMarked
package org.jabref.logic.overleaf;

import org.jspecify.annotations.NullMarked;
