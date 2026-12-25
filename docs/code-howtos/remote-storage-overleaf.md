---
parent: Remote Storage
grand_parent: Code Howtos
---
# Remote Overleaf storage

JabRef can keep a library and a BibTeX file of a project on a self-hosted [Overleaf](https://github.com/overleaf/overleaf) server the same while both are edited (File > Overleaf).
The code is in `org.jabref.logic.overleaf` and `org.jabref.gui.overleaf`.

## Design

`OverleafSync` synchronizes the library *file* with the Overleaf document.
It never touches the open library.
The open library follows its file through "Automatically merge external changes" (`org.jabref.logic.sync`), which merges what another program wrote into the file without asking, unless both sides changed the same field.
Connecting a library to Overleaf switches that option on for the library.

A round of synchronization is a three-way merge by lines.
The common ancestor is the text file and document both held after the previous round.

1. Read the file, fetch the document (`joinDoc`).
2. Merge both with the ancestor. Lines changed differently on both sides are taken from Overleaf.
3. Send what the merge adds to the document as an update (`applyOtUpdate`) and wait until the server confirms it.
4. Write what the merge adds to the file, unless the file was saved again meanwhile. In that case, the ancestor stays and the round is repeated.

A round is started when the file changes and when a collaborator has stopped typing for three seconds.

## Protocol

Overleaf has no public API for editing.
JabRef uses the endpoints of Overleaf's own web editor, as found in [overleaf/overleaf](https://github.com/overleaf/overleaf) (`services/web`, `services/real-time`).
They may change without notice.

- Log in: `GET /login` for the `_csrf` token, then `POST /login` with `_csrf`, `email`, and `password` as JSON.
- List projects: `GET /user/projects`.
- Open the real-time connection: `GET /socket.io/1/?projectId=<id>` for the session id, then WebSocket `/socket.io/1/websocket/<session id>`.
- Join the project: no request. The server joins the project of the handshake and sends `joinProjectResponse`.
- Fetch the document: `joinDoc(<doc id>)`, answered with lines and version.
- Change the document: `applyOtUpdate(<doc id>, {doc, op, v})`, confirmed by an `otUpdateApplied` event without `op`.
- Learn of others' changes: `otUpdateApplied` event with `op`.

The real-time connection speaks version 0.9 of the socket.io protocol.
For servers with single sign-on, the session cookie of a browser is used instead of email and password.

The feature is meant for self-hosted servers (Community Edition, Server Pro).
The [Acceptable Use Policy](https://www.overleaf.com/legal) of overleaf.com forbids access "by any means other than our publicly supported interfaces" and use that is not "consistent with normal, manual human interaction".
JabRef therefore offers no default server and refuses to connect to overleaf.com, unless the hidden preference `enableOverleafCom` is set to `true` (not available in the GUI; for users who have Overleaf's permission).

Known limitations:

- Documents that Overleaf has migrated to its newer operation format (`history-ot`) are refused by the server.
- Files linked from a reference manager or another project are read-only in Overleaf and not offered.

## Local test server

Run the [Overleaf Community Edition](https://github.com/overleaf/overleaf/wiki/Quick-Start-Guide) with Docker:

1. Download <https://github.com/overleaf/overleaf/blob/main/docker-compose.yml>. Add `OVERLEAF_INVITE_TOKEN_SECRET` with a random value to the environment of the `sharelatex` service if the container asks for it.
2. Execute `docker compose up`.
3. Create a user: `docker compose exec sharelatex /bin/bash -c "cd /overleaf/services/web && node modules/server-ce-scripts/scripts/create-user --admin --email=jabref@example.org"`
4. Open the printed URL and set a password.
5. Create a project from the example template. It contains `sample.bib`.

In JabRef, use `http://localhost` as server.
After the session, execute `docker compose down`.
