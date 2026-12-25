---
parent: Requirements
---
# Overleaf

## Log in to Overleaf
`req~overleaf.login~1`

JabRef logs in to a self-hosted Overleaf server with email and password.
For servers whose login needs single sign-on, JabRef accepts the session cookie of a browser instead.
No server is preset.
Neither password nor session cookie is stored.

Needs: impl

## No synchronization with overleaf.com
`req~overleaf.overleaf-com~1`

JabRef refuses to connect to overleaf.com and sharelatex.com (including subdomains) with an information message, because their Acceptable Use Policy only permits access through the publicly supported interfaces.
The hidden preference `enableOverleafCom`, which is not offered in the GUI and off by default, lifts the refusal for users who have Overleaf's permission.

Needs: impl, utest

## Connect a library to an Overleaf project
`req~overleaf.connect~1`

"Synchronize with Overleaf project" connects the current local, saved library to a BibTeX file of a project of the user.
If the project has several BibTeX files, the user chooses one.
If library and BibTeX file differ at that moment, the user chooses which version both sides start with.
"Stop synchronizing with Overleaf" and closing the library end the connection.

Needs: impl

## Synchronize library file and Overleaf document
`req~overleaf.synchronize~1`

While connected, changes saved to the library file are sent to the Overleaf document, and changes made to the Overleaf document are written to the library file.
Changes made to different lines on both sides are both kept.
Where both sides changed the same lines differently, the version of Overleaf is taken.
Changes of a collaborator are taken over once the collaborator has paused typing.

Needs: impl, utest

## No review for changes coming from Overleaf
`req~overleaf.no-review~1`

Connecting a library to Overleaf enables "Automatically merge external changes" for it, so that changes coming from Overleaf are merged into the open library as described in `req~ux.external-library-changes.automatic-merge~1`.

Needs: impl

## Reconnect to Overleaf
`req~overleaf.reconnect~1`

If the connection to the server is lost, JabRef reconnects by itself and synchronizes what changed on either side meanwhile.
If reconnecting fails repeatedly, JabRef stops synchronizing and tells the user.

Needs: impl

<!-- markdownlint-disable-file MD022 -->
