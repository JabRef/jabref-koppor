package org.jabref.logic.overleaf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.Sequence;
import org.eclipse.jgit.diff.SequenceComparator;
import org.eclipse.jgit.merge.MergeAlgorithm;
import org.eclipse.jgit.merge.MergeChunk;
import org.jspecify.annotations.NullMarked;

/// Line-based merging and diffing of texts, with the algorithms Git uses.
@NullMarked
final class TextMerge {

    private static final Pattern AFTER_LINE_BREAK = Pattern.compile("(?<=\n)");

    /// A text as lines including their terminators, so that a missing final line break is a difference like any other
    private static final class Lines extends Sequence {
        private final String[] lines;

        Lines(String text) {
            this.lines = text.isEmpty() ? new String[0] : AFTER_LINE_BREAK.split(text);
        }

        @Override
        public int size() {
            return lines.length;
        }

        String join(int begin, int end) {
            return String.join("", Arrays.asList(lines).subList(begin, end));
        }
    }

    private static final SequenceComparator<Lines> COMPARATOR = new SequenceComparator<>() {
        @Override
        public boolean equals(Lines a, int ai, Lines b, int bi) {
            return a.lines[ai].equals(b.lines[bi]);
        }

        @Override
        public int hash(Lines sequence, int index) {
            return sequence.lines[index].hashCode();
        }
    };

    private static final int THEIRS = 2;

    private TextMerge() {
    }

    /// Three-way merge. Where both sides changed the same lines differently, `theirs` wins.
    static String merge(String base, String ours, String theirs) {
        if (ours.equals(base) || ours.equals(theirs)) {
            return theirs;
        }
        if (theirs.equals(base)) {
            return ours;
        }
        Lines baseLines = new Lines(base);
        Lines ourLines = new Lines(ours);
        Lines theirLines = new Lines(theirs);
        // In the order of the sequence indexes of the chunks
        List<Lines> sequences = List.of(baseLines, ourLines, theirLines);
        StringBuilder merged = new StringBuilder();
        for (MergeChunk chunk : new MergeAlgorithm().merge(COMPARATOR, baseLines, ourLines, theirLines)) {
            // ponytail: conflicting lines are taken from Overleaf, where the collaborators see them; the local version
            // stays reachable by undo in JabRef. Merge entry-wise (org.jabref.logic.git.merge) if that loses too much.
            if (chunk.getConflictState() == MergeChunk.ConflictState.NO_CONFLICT || chunk.getSequenceIndex() == THEIRS) {
                merged.append(sequences.get(chunk.getSequenceIndex()).join(chunk.getBegin(), chunk.getEnd()));
            }
        }
        return merged.toString();
    }

    /// @return the components of a ShareJS text operation turning `from` into `to`: `{p: position, d: deleted text}` and `{p: position, i: inserted text}`, each position referring to the text as left by the components before
    static List<Map<String, Object>> operations(String from, String to) {
        Lines fromLines = new Lines(from);
        Lines toLines = new Lines(to);
        List<Map<String, Object>> operations = new ArrayList<>();
        int position = 0;
        int line = 0;
        for (Edit edit : new HistogramDiff().diff(COMPARATOR, fromLines, toLines)) {
            position += fromLines.join(line, edit.getBeginA()).length();
            line = edit.getEndA();
            String deleted = fromLines.join(edit.getBeginA(), edit.getEndA());
            String inserted = toLines.join(edit.getBeginB(), edit.getEndB());
            if (!deleted.isEmpty()) {
                operations.add(Map.of("p", position, "d", deleted));
            }
            if (!inserted.isEmpty()) {
                operations.add(Map.of("p", position, "i", inserted));
                position += inserted.length();
            }
        }
        return operations;
    }
}
