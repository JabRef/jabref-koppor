package org.jabref.logic.overleaf;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.NullMarked;
import tools.jackson.databind.JsonNode;

/// An editable text file of an Overleaf project.
///
/// @param path the path within the project, for example `literature/references.bib`
@NullMarked
public record OverleafDocument(String id, String path) {
    /// @param project the project as described by the server when joining it
    /// @return the BibTeX files of the project. Files linked from elsewhere (a reference manager, another project) are not among them: Overleaf keeps them read-only
    static List<OverleafDocument> bibliographiesOf(JsonNode project) {
        List<OverleafDocument> result = new ArrayList<>();
        collect(project.path("rootFolder").path(0), "", result);
        return result;
    }

    private static void collect(JsonNode folder, String prefix, List<OverleafDocument> result) {
        for (JsonNode doc : folder.path("docs")) {
            String name = doc.path("name").asString("");
            if (name.toLowerCase(Locale.ROOT).endsWith(".bib")) {
                result.add(new OverleafDocument(doc.path("_id").asString(), prefix + name));
            }
        }
        for (JsonNode subfolder : folder.path("folders")) {
            collect(subfolder, prefix + subfolder.path("name").asString("") + "/", result);
        }
    }
}
