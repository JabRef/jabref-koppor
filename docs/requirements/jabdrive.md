---
parent: Requirements
---
# JabDrive synchronization

The algorithm is described at [Remote JabDrive storage](../code-howtos/remote-storage-jabdrive.md).

## JabDrive synchronization must detect concurrent edits
`req~jabdrive.concurrent-edit-detection~1`

Two clients changing the same entry cannot overwrite each other unnoticed: the change synchronized second is refused and offered for merging. Until it is merged, the entry keeps its local state.

Needs: impl, utest

## JabDrive synchronization must be repeatable
`req~jabdrive.idempotent-push~1`

Synchronizing again after a failure - for example a lost answer of the server - neither duplicates an entry nor creates a version of an entry that did not change.

Needs: impl, utest

## JabDrive synchronization and shared SQL databases must not mix up their entry ids
`req~jabdrive.sql-compatibility~1`

A library that was shared through an SQL database can be synchronized with JabDrive afterwards, and the other way round. An entry carrying an id of the other kind is treated as an entry that is not shared yet - it is never taken for another entry.

Needs: impl, utest

<!-- markdownlint-disable-file MD022 -->
