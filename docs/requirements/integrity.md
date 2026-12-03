---
parent: Requirements
---
# Integrity check

## Integrity check must report URL and visit date made redundant by the DOI
`req~integrity.url-redundant-to-doi~1`

For an entry with a valid DOI, the integrity check reports the `url` field when it points to the same DOI,
and the `urldate` field when the entry has no other URL.
Bibliography styles otherwise print "URL: ... (visited on ...)" next to the persistent DOI link.

Needs: impl

<!-- markdownlint-disable-file MD022 -->
