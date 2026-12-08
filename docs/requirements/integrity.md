---
parent: Requirements
---
# Integrity check

## Integrity check must report URL and visit date that are not needed
`req~integrity.redundant-url~1`

Bibliography styles print "URL: ... (visited on ...)" for every `url` and `urldate`.
The integrity check reports both fields on articles, conference papers and collection chapters, which are found via their venue.
For other entry types with a valid DOI, it reports a `url` pointing to the same DOI, and a `urldate` when there is no other URL.

Needs: impl

<!-- markdownlint-disable-file MD022 -->
