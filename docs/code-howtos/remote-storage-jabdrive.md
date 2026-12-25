---
parent: Remote Storage
grand_parent: Code Howtos
---
# Remote JabDrive storage

This describes the synchronization to JabDrive.
JabRef's HTTP server offers it for the libraries it serves (see [Implementation](#implementation)).
JabRef can also use [JabRef Online](https://github.com/jabref/jabrefonline) as server, which offers the pull phase only so far (see [JabRef Online](#jabref-online)).

The concepts are shared with the synchronization to SQL databases; [Remote Storage](remote-storage.md) maps them onto each other.

The setting is that clients synchronize their local view with a server.
The server itself does not change data on itself.
If it does, it needs to create a separate client connecting to the server.
Thus, all changes are finally triggered by a client.

The following algorithm is highly inspired by the replication protocols of [CouchDB](https://docs.couchdb.org/en/stable/replication/protocol.html) and [RxDB](https://rxdb.info/replication.html).
For the explanation, we focus on the synchronization of entries.
Nevertheless, the synchronization of other data (such as the groups tree) works similarly.

From a high-level perspective, the sync algorithm is very similar with git:
both the server and the client have their own change histories, and the client has to first pull and merge changes from the server before pushing its new state to the server.
The sync process is incremental and only examines entries updated since the last sync.

We call this the "pull-merge-push cycle".

## Data structures

We start by providing information on data structures.
Short explanations of data structures are included.
Longer explanations are put below at "The 'pull-merge-push cycle'".

### Metadata for each item

In order to support synchronization, additional metadata is kept for each item:

- `ID`: An unique identifier for the entry: a [CUID2](https://github.com/paralleldrive/cuid2?tab=readme-ov-file#cuid2) (see [ADR-0087](../decisions/0087-use-cuid2-for-entry-ids.md)).
  The client generates it when it pushes the entry for the first time.
- `Version`: The version is a "generation Id" being increasing positive integer.
  This is based on [Multiversion concurrency control (MVCC)](http://en.wikipedia.org/wiki/Multiversion_concurrency_control), where an increasing identifier ("time stamp") is used. See also [Optimistic Offline Lock](https://patterns-kompakt.de/patterns/persistenz/optimisticofflinelock).
  Note that older versions called this "Revision". However, neither the page of MVCC nor the page of Optimistic Offline Lock use the term "Revision" (they do use "Version" though)
- `hash`: This is the hash of the item (i.e., of all the data except for `ID`, `Version` and `hash`): the entry type, the fields (including the citation key), and the comment before the entry.
  It does not depend on the serialization of the entry.
  The server computes it for every version it stores and sends it along ("checksum from the server").
- (Client only) `dirty`: Marks whether the user changed the entry.

`ID` and `Version` are handled in [`org.jabref.model.entry.SharedBibEntryData`](https://github.com/JabRef/jabref/blob/main/jablib/src/main/java/org/jabref/model/entry/SharedBibEntryData.java), the `hash` is computed by `org.jabref.logic.shared.jabdrive.EntryCodec#hash`.

{: .note-title }
> Dirty flags
>
> The client keeps the `ID`, the `Version` and the `hash` of every entry as of the last synchronization (see [Local state](#local-state)).
> An entry is dirty if its current hash differs from that hash.
> This is checked when a synchronization starts - not while the user works.
> Thus, there is no flag to keep up to date, and a change made outside of JabRef is found the same way as a change made in JabRef.
>
> The hash kept by the client is the one the client computed itself.
> The hash from the server is compared with it: if they differ, the entry did not arrive as it was sent, which is logged.

### Global time clock

The idea is that the server tracks a global (logical) monotone increasing "time clock" tracking the existing versions.
Each entry has its own version, increased "locally".
The "global version id" keeps track of the global synchronization state.
One can view it as aggregation on the synchronization state of all entries.
Similar to the version concept of Subversion.

### Tombstones

Deleted items are persisted as [tombstones](https://docs.couchbase.com/sync-gateway/current/managing-tombstones.html), which contain the metadata `ID` and `version` only.
Tombstones ensure that all synchronizing devices can identify that a previously existing entry has been deleted.
The client keeps a list of all entries of the last synchronization.
An entry of that list which is no longer in the library has been deleted - in JabRef or outside of it - and is sent to the server as tombstone.
It is removed from the list after the server acknowledged it.
On the server, tombstones are kept for a certain time span (world time) that is strictly larger than the time devices are allowed to not sign-in before removed as registered devices.
(JabRef's HTTP server keeps them as long as it runs.)

### Checkpoints

Checkpoints allow a sync task to be resumed from where it stopped, without having to start from the beginning.

The checkpoint locally stored by the client signals the logical time (generation Id) of the last server change that has been integrated into the local library.
Checkpoints are used to paginate the server-side changes.
For JabRef's HTTP server, the checkpoint is the value of the global time clock; it returns all changes since the given checkpoint in one batch.
For JabRef Online, the checkpoint is a tuple consisting of the server time of the latest change and the highest `ID` of the entry in the batch.
However, it is better to not depend on these semantics.

The client has to store a checkpoint `LastSync` in its local database, and it is updated after every merge.
The checkpoint is then used as the `Since` parameter in the next Pull phase.

## The "pull-merge-push cycle"

Each sync cycle is divided into three phases:

1. `Pull phase`: The server sends its local changes to the client.
2. `Merge phase`: The client and server merge their local changes.
3. `Push phase`: The client sends its local changes to the server.

We assume that the server has some view on the library and the client has a view on the library.

{: .note-title }
> Straight-forward synchronization
>
> When the client connects to the server, one option for synchronization is to ask the server for all up-to-date entries and then using the `Version` information to merge with the local data.
> However, this is highly inefficient as the whole database has to be sent over the wire.
> A small improvement is gained by first asking only for tuples of `ID` and `Version`, and only pull the complete entry if the local data is outdated or in conflict.
> However, this still requires to send quite a bit of data.
> Instead, we will use the following refinement.

### Pull Phase

The client pulls on first connect or when requested to pull.
The client asks the server for a list of documents that changed since the last checkpoint. (Creating a checkpoint is explained further below.)
The server responses with a batched list of these entries together with their `Version` information.
These entries could also be tombstones.
Each batch includes also a checkpoint `To` that has the meaning "all changes up to this time are included in the current batch".

{: .note }
Once the pull does not give any further changes, the client switches to an event-based strategy and observes new changes by subscribing to the event bus provided by the server.
This is more an implementation detail than a conceptual difference.

### Merge Phase

The pulled data from the server needs to be merged with the local view of the data.
The data is merged on a per-entry basis.
Based on the "generation ID" (`Version`) of server and client, following cases can occur:

1. The server's `Version` is higher than the client's `Version`: Three cases need to be distinguished:
   1. The client's entry is dirty. That means, the user has edited the entry in the meantime.
      Then the user is shown a message to resolve the conflict (see "Conflict Handling" below)
   2. The client's entry is dirty, but its hash is the hash from the server. That means, the same change was made on both sides.
      In this case, only the `Version` is taken over.
   3. The client's entry is clean. That means, the user has not edited the entry in the meantime.
      In this case, the client's entry is replaced by the server's one (including the Version).
2. The server's `Version` is equal to the client's `Version`: Both entries are up-to-date and nothing has to be done. This case may happen if the library is synchronized by other means.
3. The server's `Version` is lower than the client's `Version`: This should never be the case, as Version are only increased on the server. This is logged as error.

If the client does not have the entry returned by the server, then:

- If the client never had it, it is added.
  If there is an entry with the same hash that was never synchronized, that entry takes over `ID` and `Version` instead.
  This is the case if the library existed on both sides before the first synchronization.
- If the client deleted it and the server's `Version` is the one the client deleted, then nothing has to be done. The tombstone is sent in the "Push Phase".
- If the client deleted it and the server's `Version` is higher, then the entry is added again: The change made by somebody else is not lost.

If the entry returned by the server is a tombstone, then:

- If the client's entry is also a tombstone, then we do not have to do anything.
- If the client's entry is dirty, then it is kept as new entry (without `ID`) and thus pushed again in the "Push Phase": The change made by the user is not lost.
- Otherwise, the client's entry is deleted. No local tombstone needs to be kept for this.

The last three rules are the ones of the SQL synchronization.

#### Conflict Handling

The conflict is reported the same way as in the SQL synchronization: by an `UpdateRefusedEvent` holding the local and the server's entry, for which JabRef shows the merge dialog.
Until the user has merged, the entry keeps its local state: It is neither overwritten by a pull nor pushed.

The merged entry gets the `Version` provided by the server and is pushed at once (`JabDriveSynchronizer#synchronizeSharedEntry`).
If the server accepts it, the local entry is replaced by the merged one and is no longer dirty.
If the server's entry changed once more, the conflict is reported again.

A conflict which was not resolved before JabRef is closed is found again: the push of the dirty entry is rejected (see "Push Phase").

After the merging is done, the client sets its local checkpoint to the value of `To`.

### Push Phase

The client sends the following information back to the server:

- The list of entries that are dirty (along with their `Version` data).
- The list of entries that are new, i.e., that the server does not know yet. The client generates their `ID`.
- The list of tombstones, i.e., entries that have been deleted.

The server accepts only changes if the provided `Version` coincides with the `Version` stored on the server.
If this is not the case, then the entry has been modified on the server since the last pull operation.
The server then answers with its current version of the entry, which the client merges as in the "Merge Phase".

Pushing is idempotent: If the pushed entry has the hash of the entry stored on the server, the server accepts it without creating a new `Version`.
Thus, a client that did not receive the answer to its push can push again - a new entry is not duplicated, because it keeps the `ID` the client generated.

After the push operation, all entries accepted by the server are clean.
Moreover, the server generates a new `Version` and the hash for each accepted entry, which the client stores.
An entry the user edited while it was pushed stays dirty, because the client stores the hash of the entry as it was pushed.
Entries rejected by the server remain dirty, and their `Version` remains unchanged.

### Start the "pull-merge-push cycle" again

It is important to note that sync replicates the library only as it was at the point in time when the sync was started.
Any additions, modifications, or deletions on the server-side after the start of sync will not be replicated.
For this reason, a new cycle is started.

## Scenarios

Having discussed the general algorithm, we discuss scenarios which can happen during usage.
In the following, `T` denotes the "global generation Id".

We focus on JabRef as client and a "user" using JabRef.

### Sync stops after Pull

1. JabRef pulls changes since `T = 0`
2. JabRef starts with the merge and the user (in parallel) closes JabRef discarding any changes.
3. User opens JabRef again.
4. JabRef pulls changes again from `T = 0` (since the checkpoint is still `T = 0`) and JabRef has to redo the conflict resolution.

This is the best we can do, since the user decided to not save its previous work.

However, consider the same steps but now in step 2, the user decided to save their work.
The locally stored checkpoint is still `T = 0`.
Thus, the user has to redo the conflict resolution again.
The difference is that the local version is the previously merge result now.

*Future improvement:* We could send checkpoints for every entry and after each conflict resolution set the local checkpoint to the checkpoint of the entry.

### Sync stops after Merge

1. JabRef pulls changes since `T = 0`
2. JabRef finishes the merge (this sets the checkpoint `T = 1`).
3. User closes JabRef with discarding any changes (in particular, the checkpoint is not persisted as well).
4. User opens JabRef again.
5. JabRef pulls changes again from `T = 0` (since the checkpoint is still `T = 0`) and has to redo the conflict resolution.

This is the best we can do, since the user decided to not save their previous work.

If the user decides in step 3 to save their changes, then in step 5 JabRef would pull changes starting from `T = 1` and the user does not have to redo the conflict resolution.

### Sync after successful sync of client changes

1. JabRef modifies local data: `{id: 1, value: 0, _rev=1, _dirty=false}` to `{id: 1, value: 1, _rev=1, _dirty=true}`.
   `id` is `ID` from above, `value` summarizes all fields of the entry, `_rev` is `Version` from above, and `_dirty` the dirty flag.
2. JabRef pulls server changes. Suppose there are none.
3. Consequently, Merge is not necessary. JabRef sets checkpoint to `T = 1`.
4. JabRef pushes its changes to the server.
   Assume this corresponds to `T = 2` on the server.
   On the server, this updates `{id: 1, value: 0, _rev=1, updatedAt=1}` to `{id: 1, value: 1, _rev=2, updatedAt=2}` and on the client `{id: 1, value: 1, _rev=1, _dirty=true}` to `{id: 1, value: 1, _rev=2, _dirty=false}`.
5. Client pulls changes starting from `T = 1` (the last local checkpoint). Server responds with `{id: 1, value: 1, _rev=2}, checkpoint={2}`.
6. Client merges the 'changes', which in this case is trivial since the data on the server and client is the same.

This is not quite optimal since the last pull response contains the full data of the entry although this data is already at the client.

*Possible future improvements:*

- First pull only the `IDs` and `Versions` of the server-side changes, and then filter out the ones we already have locally before querying the complete entry.
  Downside is that this solution always needs one more request (per change batch) and it is not clear if this outweighs the costs of sending the full entry.
- The server can remember where a change came from and then not send these changes back to that client. Especially if the server's generation Id increased by one due to the update, this is straight-forward.

## FAQs

### Why do we need an identifier (`ID`)? Is the BibTeX key not enough?

The identifier needs to be unique at the very least across the library and should stay constant in time.
Both features cannot be ensured for BibTeX keys.
Note this is similar to the `shared_id` in the case of the SQL synchronization.

### Why do we need versions? Are `updatedAt` timeflags not enough?

The versions functions as "generation Id" known from [Lamport clocks](https://en.wikipedia.org/wiki/Lamport_timestamp) and common in synchronization.
For instance, the [Optimistic Offline Lock](https://martinfowler.com/eaaCatalog/optimisticOfflineLock.html) also uses these kinds of clocks.

A "generation Id" is essentially a clock local to the entry that ticks whenever the entry is synced with the server.
As for us there is only one server, strictly speaking, it would suffice to use the global server time for this.
Moreover, for the sync algorithm, the client would only need to store the version/server time during the pull-merge-push cycle (to make sure that during this time the entry is not modified again on the server).
Nevertheless, the generation Id is only a tiny data blob, and it gives a bit of additional security/consistency during the merge operation, so we keep it around all the time.

### Why do we need an entry hash?

On the client, the hash determines whether an entry has been changed since the last synchronization - in JabRef or outside of it.
After loading a library, it also tells which entry of the last synchronization an entry of the file is (see [Local state](#local-state)).

The hash from the server tells the client that an entry arrived as it was sent, and that a change made on the server is the change the client made itself.
On the server, it makes pushing idempotent.

### Why don't we need to keep the whole version history as it is done in CouchDB?

The version history is used by CouchDB to find a common ancestor of two given versions.
This is needed since CouchDB provides main-main sync.
However, in our setting, we have a central server and thus the last synced version is *the* common ancestor for both the new server and client versions.

### Why is a dirty flag enough on the client? Why don't we need local versions?

In CouchDB, every client has their own history of versions.
This is needed to have a deterministic conflict resolution that can run on both the server and client side independently.
In this setting, it is important to determine which version is older, which is then declared to be the winner.
However, we do not need an automatic conflict resolution:
Whenever there is a conflict, the user is asked to resolve it.
For this it is not important to know how many times (and when) the user changed the entry locally.
It suffices to know that it changed at some point from the last synced version.

Local version histories could be helpful in scenarios such as the following:

1. Device A is offline, and the user changes an entry.
2. The user sends this changed entry to Device B (say, via git).
3. The user further modifies the entry on Device B.
4. The user syncs Device B with the server.
5. The user syncs Device A with the server.

Without local versions, it is not possible for Device A to figure out that the entry from the server logically evolved from its own local version.
Instead, it shows a conflict message since the entry changed locally (step 1) and there is a newer version on the server (from step 4).

## Implementation

| Part | Class |
| ---- | ----- |
| Client: pull-merge-push cycle, conflict handling, local state | `org.jabref.logic.shared.jabdrive.JabDriveSynchronizer` |
| Server: versions, tombstones, global time clock | `org.jabref.logic.shared.jabdrive.SyncState` |
| What a server offers | `org.jabref.logic.shared.jabdrive.JabDrive` |
| Wire format and hash of an entry | `org.jabref.logic.shared.jabdrive.EntryCodec` |
| HTTP resource | `org.jabref.http.server.resources.UpdatesResource` |
| HTTP client | `org.jabref.http.client.SyncClient` |

There is no user interface yet.
`JabDriveSynchronizer#synchronize` runs on the thread of its caller.

### HTTP interface

[JabRef's HTTP server](http-server.md) offers the synchronization for each served library at `/libraries/{id}/updates`.
An entry is transferred as BibTeX string (see [ADR-0028](../decisions/0028-http-return-bibtex-string.md)).

Pull: `GET /libraries/{id}/updates?since={checkpoint}`

```json
{
  "state": "pfh0haxfpzowht3oi213cqos",
  "checkpoint": 5,
  "updates": [
    {
      "id": "tz4a98xxat96iws9zmbrgj3a",
      "version": 2,
      "hash": "68ac5352b13f70e9873675932b4baae1",
      "bibtex": "@Misc{key,\n  year = {2026},\n}\n"
    },
    {
      "id": "nc6bzmkmd014706rfda898to",
      "version": 3,
      "hash": ""
    }
  ]
}
```

An update without `bibtex` is a tombstone.
`state` identifies the state of the server.
A client refuses to synchronize with a server that answers with another `state` than before, because `ID`s, `Version`s and checkpoints do not carry over.

Push: `POST /libraries/{id}/updates` with a list of updates.
`version` is the `Version` the change is based on (`0` for a new entry), `hash` is ignored.

```json
{
  "accepted": [
    {
      "id": "tz4a98xxat96iws9zmbrgj3a",
      "version": 3,
      "hash": "41801351b01977cd209f360677278625"
    }
  ],
  "rejected": []
}
```

`rejected` contains the server's current versions of the entries whose pushed change was based on another `Version`.

The synchronized state starts with the entries of the served library and is kept in memory, apart from that library:
Pushed changes do not reach the served library (or its file), and it is gone when the server stops.

### Local state

The client stores the state of the last synchronization in the metadata of the library, so that it is saved - or discarded - together with the entries it describes:

```bibtex
@Comment{jabref-meta: jabDrive:
pfh0haxfpzowht3oi213cqos;
5;
tz4a98xxat96iws9zmbrgj3a:2:68ac5352b13f70e9873675932b4baae1:Wirthlin1994;
}
```

The items are the `state` of the server, the checkpoint, and `ID`, `Version`, hash and citation key of each entry.

The entries in the `.bib` file do not carry their `ID`.
After loading, an entry is assigned the `ID` of the entry with the same hash, a changed entry the `ID` of the entry with the same citation key.
Consequently, an entry whose content *and* citation key changed while JabRef did not run is pushed as deletion and as new entry.

### Open points

- User interface: binding a library to a server, starting the synchronization, wiring the events to the merge dialog.
  The pull has to fetch in the background and to merge on the JavaFX thread, as the SQL synchronization does.
- The server neither persists its state nor writes pushed changes to the served library. It has no authentication.
- Pagination of the changes, and switching to an event-based strategy after the pull.
- Only entries are synchronized - neither the groups tree nor other metadata.
- Storing the `ID` in the entry itself would keep an entry's identity regardless of how it was changed outside of JabRef.

## JabRef Online

[JabRef Online](https://github.com/jabref/jabrefonline) offers a GraphQL interface.
`org.jabref.logic.jabrefonline.JabRefOnlineClient` talks to it, and `org.jabref.logic.shared.jabdrive.JabRefOnlineDrive` makes it a JabDrive server: the documents of the logged-in user are the library.

| JabDrive   | JabRef Online                                                                                                                                                                               |
|------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| ID         | `id` of the document, generated by the client when adding it                                                                                                                                |
| `Version`  | `revision.generation`                                                                                                                                                                       |
| Hash       | Computed by the client from the entry as JabRef Online returns it. `revision.hash` is the hash of JabRef Online's own representation of a document and cannot be compared with an entry.    |
| Checkpoint | Modification date of the latest change in milliseconds. JabRef Online gives each change a later date than all changes before.                                                               |
| Pull       | `me.changes(first, after)`, page by page                                                                                                                                                    |
| Tombstone  | A change without `node`                                                                                                                                                                     |
| Push       | `addUserDocument`, `updateUserDocument`, and `deleteUserDocument`, one request per entry                                                                                                    |
| Conflict   | A change based on an outdated generation is refused with the error code `REVISION_CONFLICT`. The revision JabRef Online holds instead is taken from `me.changes` and merged as in any pull. |

A document is not a BibTeX entry, but a journal article, a proceedings article, a thesis, or something else, with typed properties (title, authors, journal, ...).
`org.jabref.logic.jabrefonline.DocumentMapper` fills the typed properties for the other clients of JabRef Online and puts everything they do not reproduce exactly into the `fields` of the document - the entry type, fields without typed property, values the typed properties write differently, and the comments in front of the entry.
Thus, an entry comes back as it was sent.

JabRef Online as it is deployed offers the pull phase only (as of December 2026), and it is deployed at `https://staging.www.jabref.org/api` only.
The address JabRef starts with, `https://www.jabref.org/api`, is where JabRef Online is meant to go live; until then, the address of a JabRef Online with the proposed changes has to be entered in the preferences.
The generation check of `updateUserDocument`, `deleteUserDocument`, ids generated by the client, and `fields` are proposed changes to JabRef Online.

In JabRef, JabRef Online is switched on in the preferences ("External storages").
<kbd>File</kbd> > <kbd>JabRef Online</kbd> then offers the login and <kbd>Synchronize library</kbd>, which runs one synchronization of the current library (`org.jabref.gui.jabrefonline`).
The login is the session cookie of JabRef Online together with the address it was issued for, kept in the keyring if the user wants that; the password is not stored.
The requests run in the background, whereas the synchronizer reads and changes the library in the JavaFX thread.
Conflicts are collected during the synchronization and offered afterwards in the merge dialog of the SQL synchronization.
The requirements are listed at [JabRef Online](../requirements/jabref-online.md).

Open points:

- A synchronization starts only when the user asks for it - not on saving and not periodically.
- An account holds one library: synchronizing a second library with the same account merges the two.
- Groups and other metadata of the library are not synchronized.
- Each entry is pushed with its own request.

## More Readings

- [CouchDB style sync and conflict resolution on Postgres with Hasura](https://hasura.io/blog/couchdb-style-conflict-resolution-rxdb-hasura/): Explains how to implement a sync algorithm in the style of CouchDB on your own
- [A Comparison of Offline Sync Protocols and Implementations](https://offlinefirst.org/sync/)
- [Offline data synchronization](https://developer.ibm.com/articles/offline-data-synchronization-strategies/): Discusses different strategies for offline data sync, and when to use which.
- [Transaction Processing: Concepts and Techniques](https://dl.acm.org/doi/10.5555/573304)
- [Transactional Information Systems: Theory, Algorithms, and the Practice of Concurrency Control and Recovery](https://www.sciencedirect.com/book/9781558605084/transactional-information-systems)
