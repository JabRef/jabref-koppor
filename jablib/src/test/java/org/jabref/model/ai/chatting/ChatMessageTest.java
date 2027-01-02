package org.jabref.model.ai.chatting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ChatMessageTest {

    @Test
    void errorMessageWithoutExceptionMessageNamesTheException() {
        assertEquals(
                "java.lang.IllegalStateException",
                ChatMessage.errorMessage(new IllegalStateException()).content());
    }
}
