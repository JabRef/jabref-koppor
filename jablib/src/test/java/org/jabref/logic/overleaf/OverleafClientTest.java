package org.jabref.logic.overleaf;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

// [utest->req~overleaf.overleaf-com~1]
class OverleafClientTest {

    @ParameterizedTest
    @CsvSource({
            "true, https://www.overleaf.com",
            "true, overleaf.com",
            "true, https://WWW.Overleaf.com/project",
            "true, https://de.overleaf.com/",
            "true, https://www.sharelatex.com",
            "true, https://www.overleaf.com.",
            "false, https://overleaf.example.org",
            "false, https://notoverleaf.com",
            "false, http://localhost:8080",
            "false, https://overleaf.com.example.org",
    })
    void recognizesTheHostedService(boolean expected, String server) {
        assertEquals(expected, OverleafClient.isHostedByOverleaf(server));
    }
}
