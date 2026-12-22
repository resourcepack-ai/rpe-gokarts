package ai.resourcepack.addons.gokarts.config;

import ai.resourcepack.addons.gokarts.text.Text;
import ai.resourcepack.common.text.MessagesFile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Every word the plugin says, out of {@code messages.yml}: {@code players} is
 * what a race says and shows, {@code commands} what {@code /kart} answers and
 * {@code console} the log. The words are in that file and nowhere in the code;
 * a line the server's copy does not have is the English one from the jar.
 *
 * <p>MiniMessage, with {@code {name}} placeholders filled from the pairs each
 * call passes. A value is escaped before it goes in, so a player called
 * {@code <red>} is a name and not a colour.
 *
 * <p>A key without a section is one of {@code players}.
 */
public final class Messages {

    /** Where the words were before they had a file of their own. */
    private static final Map<String, String> MOVED = Map.of("messages", "players", "messages.prefix", "prefix");

    /**
     * Messages a newer build reworded, by what they used to say. A config.yml
     * that still says exactly that gets the new wording; one somebody edited is
     * left as it is. (Q scrapping an item, 0.2.5.)
     */
    private static final Map<String, String> FORMER = Map.ofEntries(
            Map.entry("players.how-to", "{prefix} <#E8EAED><#FFD23F>W</#FFD23F>/<#FFD23F>S</#FFD23F> to drive, <#FFD23F>A</#FFD23F>/<#FFD23F>D</#FFD23F> to steer, hold <#FFD23F>Space</#FFD23F> in a corner to drift (let go for a boost), <#FFD23F>F</#FFD23F> or a click to use an item, <#FFD23F>Q</#FFD23F> if you're stuck."),
            Map.entry("players.item-banana", "Banana - F to drop it"),
            Map.entry("players.item-nitro", "Nitro - F to boost"),
            Map.entry("players.item-triple-nitro", "Triple Nitro - {left} left"),
            Map.entry("players.item-rocket", "Rocket - F to fire"),
            Map.entry("players.item-banana-bunch", "Banana Bunch - {left} left"),
            Map.entry("players.item-decoy", "Decoy Box - F to drop it"),
            Map.entry("players.item-orb", "Bumper Orb - F to roll it"),
            Map.entry("players.item-drone", "Storm Drone - F to send it at the leader"),
            Map.entry("players.item-overdrive", "Overdrive - F as often as you like"),
            Map.entry("players.item-shield", "Hyper Shield - F to switch it on"),
            Map.entry("players.item-smoke", "Smoke Bomb - F to blind the leaders"),
            Map.entry("players.item-horn", "Shockwave Horn - F to blow"),
            Map.entry("players.item-surge", "Static Surge - F to zap everybody")
    );

    /** Reads the server's messages.yml. Before config.yml, which older versions kept the words in. */
    public Messages(Plugin plugin) {
        ai.resourcepack.common.text.Messages.format(UnaryOperator.identity(), Text.MM::escapeTags);
        MessagesFile.load(plugin.getDataFolder().toPath(), MOVED, FORMER, plugin.getLogger()::warning);
    }

    /** A message as MiniMessage, its placeholders filled with escaped values. */
    public static String raw(String key, Object... values) {
        return ai.resourcepack.common.text.Messages.get(key.indexOf('.') < 0 ? "players." + key : key, values);
    }

    /** A message as a component. */
    public static Component text(String key, Object... values) {
        return Text.mm(raw(key, values));
    }

    /** A message to go into another one as a value, with its own colours. */
    public static Object markup(String key, Object... values) {
        return asMarkup(raw(key, values));
    }

    /** MiniMessage to go into a message as it is. */
    public static Object asMarkup(String miniMessage) {
        return ai.resourcepack.common.text.Messages.markup(miniMessage);
    }

    /** One of {@code commands} as plain words, to go into another message as a value. */
    public static String line(String key, Object... values) {
        return plainText("commands." + key, values);
    }

    /** A line for the console. */
    public static String console(String key, Object... values) {
        return ai.resourcepack.common.text.Messages.get("console." + key, values);
    }

    /** As a component: MiniMessage, placeholders filled with escaped values. */
    public Component component(String key, Object... values) {
        return text(key, values);
    }

    /**
     * As plain text, for an overlay value: the HUD draws its runs in their own
     * colours, so any formatting here is taken out rather than drawn.
     */
    public String plain(String key, Object... values) {
        return plainText(key, values);
    }

    private static String plainText(String key, Object... values) {
        return PlainTextComponentSerializer.plainText().serialize(text(key, values));
    }
}
