---
parent: Requirements
---
# JabRef Online

The synchronization itself is specified in [JabDrive](jabdrive.md): JabRef Online is one of the servers it talks to.

## Log in to JabRef Online
`req~jabref-online.login~1`

JabRef asks for the email address and the password of the account and logs in with them.
The password is not stored. What is kept is the session JabRef Online answers with: in the system keyring if the user wants the login to be remembered, otherwise until JabRef is closed.
"Log out" ends the session at JabRef Online and forgets it, also if JabRef Online cannot be reached.

Needs: impl, utest

## The password only travels encrypted
`req~jabref-online.encrypted-connection~1`

The address of JabRef Online has to be an HTTPS address. Plain HTTP is accepted for a server on the same computer only (`localhost`, `127.0.0.1`, `[::1]`).

Needs: impl, utest

## A session is not sent to another server
`req~jabref-online.session-bound-to-server~1`

Changing the address of JabRef Online ends the login.

Needs: impl, utest

## Synchronize a library with JabRef Online
`req~jabref-online.synchronize~1`

"Synchronize library" pulls the changes of the account, merges them into the current library and pushes the changes of the library.
Without a login - or with one JabRef Online does not know any more - JabRef asks for it first.
An entry changed on both sides is offered in the merge dialog of the shared SQL database; entries deleted in the account are removed and can be brought back with "Undo".
The library is marked as changed afterwards, because the state of the synchronization is stored in it.
A library in a shared SQL database is not synchronized: the two synchronizations cannot run on the same library at the same time.

Needs: impl

## The first synchronization of a library is confirmed
`req~jabref-online.first-synchronization-confirmation~1`

Before a library is synchronized for the first time, JabRef says that its entries and those of the account are brought together, and asks.

Needs: impl

<!-- markdownlint-disable-file MD022 -->
