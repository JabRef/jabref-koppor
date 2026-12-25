package org.jabref.logic.shared.jabdrive;

import java.io.IOException;

import org.jspecify.annotations.NullMarked;

/// A push failed after the server took over some of the changes. Without telling the client which, it would push
/// them again - as changes based on outdated versions, or as entries added a second time.
@NullMarked
public class PartialPushException extends IOException {

    private final transient PushResult result;
    private final IOException failure;

    /// @param result  what the server answered until the failure
    /// @param failure why the push did not go on
    public PartialPushException(PushResult result, IOException failure) {
        super(failure.getMessage(), failure);
        this.result = result;
        this.failure = failure;
    }

    public PushResult getResult() {
        return result;
    }

    public IOException getFailure() {
        return failure;
    }
}
