package ai.resourcepack.addons.gokarts.config;

import ai.resourcepack.common.text.MessagesAudit;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MessagesTest {

    @Test
    void theCodeAndMessagesYmlAgree() throws Exception {
        assertEquals(List.of(), MessagesAudit.of(Path.of("src/main/java"))
                .within("players").within("commands").within("console")
                .built("players.item-", "players.hit-", "players.feed-", "players.hud-", "players.free-drift-", "players.colour-",
                        "commands.phase-", "commands.theme-")
                .filledElsewhere("players.hit-decoy", "players.hit-orb", "players.hit-drone", "players.hit-shield",
                        "players.place-st", "players.place-nd", "players.place-rd", "players.place-th")
                .problems());
    }
}
