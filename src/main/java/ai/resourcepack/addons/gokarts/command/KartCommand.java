package ai.resourcepack.addons.gokarts.command;

import ai.resourcepack.addons.gokarts.config.Messages;
import ai.resourcepack.addons.gokarts.GoKartsPlugin;
import ai.resourcepack.addons.gokarts.race.KartColour;
import ai.resourcepack.addons.gokarts.race.Race;
import ai.resourcepack.addons.gokarts.text.Text;
import ai.resourcepack.addons.gokarts.track.Track;
import ai.resourcepack.addons.gokarts.track.TrackBuilder;
import ai.resourcepack.addons.gokarts.track.BlockUndo;
import ai.resourcepack.addons.gokarts.track.Prefab;
import ai.resourcepack.addons.gokarts.track.PrefabBuilder;
import ai.resourcepack.addons.gokarts.track.TrackStore;
import ai.resourcepack.addons.gokarts.track.TrackUndo;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * {@code /kart}: everything a racer and a member of staff does. Every
 * subcommand checks its own permission ({@link Perms}); {@code /kart leave}
 * needs none, so nobody can be stuck in a race.
 */
public final class KartCommand implements TabExecutor {
    private static final List<String> TRACK_SUBS = List.of("list", "generate", "undo", "create", "setlobby", "addgrid", "cleargrid",
            "addcheckpoint", "clearcheckpoints", "addbox", "clearboxes", "laps", "enable", "disable", "tp", "name", "delete");

    private final GoKartsPlugin plugin;
    /**
     * Tracks being generated or undone right now. Either takes seconds, and a
     * second one on the same track, or a reload, while the first is still going
     * wrote two builds into one track, or a finished build into a track a reload
     * had already thrown away.
     */
    private final java.util.Set<String> busy = new java.util.HashSet<>();

    private boolean busy(CommandSender s, String id) {
        if (!busy.contains(id)) return false;
        Text.send(s, Messages.text("commands.track-busy", "track", id));
        return true;
    }

    public KartCommand(GoKartsPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        String[] rest = Arrays.copyOfRange(args, Math.min(1, args.length), args.length);
        switch (sub) {
            case "join" -> join(sender, rest);
            case "leave" -> leave(sender);
            case "colour", "color" -> colour(sender, rest);
            case "results" -> results(sender);
            case "start" -> start(sender, rest);
            case "stop" -> stop(sender, rest);
            case "give" -> give(sender, rest);
            case "item" -> item(sender, rest);
            case "reload" -> reload(sender);
            case "as" -> as(sender, rest);
            case "track", "tracks" -> track(sender, rest);
            default -> help(sender);
        }
        return true;
    }

    // ---- players -------------------------------------------------------------------------

    private Player player(CommandSender s) {
        if (s instanceof Player p) return p;
        Text.send(s, plugin.messages().component("player-only"));
        return null;
    }

    private boolean allowed(CommandSender s, String node) {
        if (s.hasPermission(node)) return true;
        Text.send(s, plugin.messages().component("no-permission"));
        return false;
    }

    private void join(CommandSender s, String[] a) {
        Player p = player(s);
        if (p == null || !allowed(p, Perms.JOIN)) return;
        Track t = a.length > 0 ? plugin.tracks().get(a[0]) : plugin.races().defaultTrack();
        if (a.length > 0 && t == null) {
            Text.send(p, Messages.text("commands.no-track", "track", a[0]));
            return;
        }
        plugin.races().join(p, t);
    }

    private void leave(CommandSender s) {
        Player p = player(s);
        if (p == null) return;
        if (plugin.races().of(p) == null) {
            Text.send(p, plugin.messages().component("not-in"));
            return;
        }
        plugin.races().leave(p);
        Text.send(p, plugin.messages().component("left"));
    }

    private void colour(CommandSender s, String[] a) {
        Player p = player(s);
        if (p == null || !allowed(p, Perms.COLOUR)) return;
        String list = Arrays.stream(KartColour.values()).map(KartColour::id).collect(Collectors.joining(", "));
        KartColour c = a.length > 0 ? KartColour.parse(a[0]) : null;
        if (c == null) {
            Text.send(p, plugin.messages().component("colour-unknown", "colour", a.length > 0 ? a[0] : "?", "list", list));
            return;
        }
        plugin.colours().put(p.getUniqueId(), c);
        Race r = plugin.races().of(p);
        if (r != null) r.wantColour(p, c);
        Text.send(p, plugin.messages().component("colour-set", "hex", c.hex(), "colour", c.id()));
    }

    private void results(CommandSender s) {
        Player p = player(s);
        if (p == null || !allowed(p, Perms.RESULTS)) return;
        Race r = plugin.races().of(p);
        if (r == null || r.lastResults().isEmpty()) r = plugin.races().lastFinished();
        if (r == null || r.lastResults().isEmpty()) {
            Text.send(p, Messages.text("commands.no-results"));
            return;
        }
        plugin.results().open(p, r);
    }

    // ---- staff -------------------------------------------------------------------------

    private void start(CommandSender s, String[] a) {
        if (!allowed(s, Perms.START)) return;
        // --withBots fills the grid with computer drivers, --withBots=N adds N.
        int bots = 0;
        List<String> kept = new ArrayList<>();
        for (String arg : a) {
            String low = arg.toLowerCase(Locale.ROOT);
            if (low.equals("--withbots") || low.equals("--bots")) {
                bots = -1;
            } else if (low.startsWith("--withbots=") || low.startsWith("--bots=")) {
                try {
                    bots = Math.max(0, Integer.parseInt(arg.substring(arg.indexOf('=') + 1)));
                } catch (NumberFormatException e) {
                    Text.send(s, Messages.text("commands.usage-bots"));
                    return;
                }
            } else {
                kept.add(arg);
            }
        }
        if (bots != 0 && !allowed(s, Perms.START_BOTS)) return;
        if (bots != 0 && !plugin.botsSupported()) {
            Text.send(s, Messages.text("commands.bots-need-engine"));
            return;
        }
        a = kept.toArray(new String[0]);
        Race r = null;
        if (s instanceof Player p) r = plugin.races().of(p);
        if (a.length > 0) {
            Track t = plugin.tracks().get(a[0]);
            if (t == null) {
                Text.send(s, Messages.text("commands.no-track", "track", a[0]));
                return;
            }
            r = plugin.races().existing(t.id());
            if (r == null && s instanceof Player p && plugin.races().of(p) == null) {
                if (!plugin.races().join(p, t)) return;
                r = plugin.races().of(p);
            }
        } else if (r == null && s instanceof Player p) {
            if (!plugin.races().join(p, plugin.races().defaultTrack())) return;
            r = plugin.races().of(p);
        }
        if (r == null) {
            Text.send(s, Messages.text("commands.nobody-waiting"));
            return;
        }
        if (!r.start(bots)) Text.send(s, Messages.text("commands.cannot-start", "phase",
                Messages.markup("commands.phase-" + r.phase().name().toLowerCase(Locale.ROOT))));
    }

    private void stop(CommandSender s, String[] a) {
        if (!allowed(s, Perms.STOP)) return;
        Race r = null;
        if (a.length > 0) {
            Track t = plugin.tracks().get(a[0]);
            r = t == null ? null : plugin.races().existing(t.id());
        } else if (s instanceof Player p) {
            r = plugin.races().of(p);
        }
        if (r == null) {
            Text.send(s, Messages.text("commands.no-race"));
            return;
        }
        plugin.races().stop(r);
        Text.send(s, Messages.text("commands.stopped"));
    }

    /** /kart item <item> [player]: hands a racer an item, as a box would. */
    private void item(CommandSender s, String[] a) {
        if (!allowed(s, Perms.ITEM)) return;
        if (a.length < 1) {
            Text.send(s, Messages.text("commands.usage-item", "items", String.join("|", Race.itemKeys())));
            return;
        }
        Player to = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : player(s);
        if (to == null) {
            if (a.length > 1) Text.send(s, Messages.text("unknown-player", "player", a[1]));
            return;
        }
        Race race = plugin.races().of(to);
        if (race == null || !race.giveItem(to, a[0].toLowerCase(Locale.ROOT))) {
            Text.send(s, Race.itemKeys().contains(a[0].toLowerCase(Locale.ROOT))
                    ? Messages.text("commands.not-racing", "player", to.getName())
                    : Messages.text("commands.no-item", "item", a[0]));
            return;
        }
        Text.send(s, Messages.text("commands.item-given", "player", to.getName(), "item", a[0].toLowerCase(Locale.ROOT)));
    }

    private void give(CommandSender s, String[] a) {
        if (!allowed(s, Perms.GIVE)) return;
        KartColour c = a.length > 0 ? KartColour.parse(a[0]) : KartColour.RED;
        if (c == null) {
            String list = Arrays.stream(KartColour.values()).map(KartColour::id).collect(Collectors.joining(", "));
            Text.send(s, plugin.messages().component("colour-unknown", "colour", a[0], "list", list));
            return;
        }
        Player to;
        if (a.length > 1) {
            if (!allowed(s, Perms.GIVE_OTHERS)) return;
            to = Bukkit.getPlayerExact(a[1]);
            if (to == null) {
                Text.send(s, plugin.messages().component("unknown-player", "player", a[1]));
                return;
            }
        } else {
            to = player(s);
            if (to == null) return;
        }
        ItemStack kart = plugin.content().item(c.item());
        to.getInventory().addItem(kart).values().forEach(left -> to.getWorld().dropItem(to.getLocation(), left));
        Text.send(to, plugin.messages().component("given", "hex", c.hex(), "colour", c.id()));
        if (to != s) {
            Text.send(s, plugin.messages().component("given-other", "player", to.getName(),
                    "hex", c.hex(), "colour", c.id()));
        }
    }

    private void reload(CommandSender s) {
        if (!allowed(s, Perms.RELOAD)) return;
        if (!busy.isEmpty()) {
            Text.send(s, Messages.text("commands.reload-later", "tracks", String.join(", ", busy)));
            return;
        }
        boolean tracks = plugin.reloadSettings();
        Text.send(s, plugin.messages().component("reloaded", "tracks",
                Messages.markup(tracks ? "reloaded-tracks" : "reloaded-not-tracks")));
    }

    /** /kart as <player> <subcommand...>: for NPCs and the console. Checked against the target's permissions. */
    private void as(CommandSender s, String[] a) {
        if (!allowed(s, Perms.AS)) return;
        if (a.length < 2) {
            Text.send(s, Messages.text("commands.usage-as"));
            return;
        }
        Player target = Bukkit.getPlayerExact(a[0]);
        if (target == null) {
            Text.send(s, plugin.messages().component("unknown-player", "player", a[0]));
            return;
        }
        if (a[1].equalsIgnoreCase("as")) return;
        onCommand(target, null, "kart", Arrays.copyOfRange(a, 1, a.length));
    }

    // ---- tracks ---------------------------------------------------------------------------

    private void track(CommandSender s, String[] a) {
        String sub = a.length == 0 ? "list" : a[0].toLowerCase(Locale.ROOT);
        String node = switch (sub) {
            case "generate" -> Perms.TRACK_GENERATE;
            case "undo" -> Perms.TRACK_UNDO;
            case "delete" -> Perms.TRACK_DELETE;
            default -> Perms.TRACK;
        };
        if (!allowed(s, node)) return;
        if (sub.equals("list")) {
            listTracks(s);
            return;
        }
        if (a.length < 2) {
            Text.send(s, Messages.text("commands.usage-track", "subcommand", sub));
            return;
        }
        String id = TrackStore.normalise(a[1]);
        if (!TrackStore.validId(id)) {
            Text.send(s, Messages.text("commands.bad-track-id"));
            return;
        }
        if (sub.equals("generate")) {
            generate(s, id, Arrays.copyOfRange(a, 2, a.length));
            return;
        }
        if (sub.equals("undo")) {
            undo(s, id, Arrays.copyOfRange(a, 2, a.length));
            return;
        }
        if (sub.equals("create")) {
            if (plugin.tracks().get(id) != null) {
                Text.send(s, Messages.text("commands.track-exists", "track", id));
                return;
            }
            Track t = plugin.tracks().create(id);
            if (s instanceof Player p) t.world(p.getWorld());
            plugin.tracks().save();
            Text.send(s, Messages.text("commands.track-created", "track", id));
            return;
        }
        Track t = plugin.tracks().get(id);
        if (t == null) {
            Text.send(s, Messages.text("commands.no-track", "track", id));
            return;
        }
        Location here = s instanceof Player p ? p.getLocation() : null;
        switch (sub) {
            case "setlobby" -> {
                if (here == null) { player(s); return; }
                t.lobby(here);
                done(s, "lobby-set");
            }
            case "addgrid" -> {
                if (here == null) { player(s); return; }
                if (!here.getWorld().getName().equals(t.worldName())) t.world(here.getWorld());
                t.grid().add(here.clone());
                done(s, "grid-added", "slot", t.grid().size());
            }
            case "cleargrid" -> {
                t.grid().clear();
                done(s, "grid-cleared");
            }
            case "addcheckpoint" -> {
                if (here == null) { player(s); return; }
                double radius = a.length > 2 ? parse(a[2], Double.NaN) : 6;
                // A gate nobody can pass sends every racer back to the one before it, for ever.
                if (!(radius >= 1 && radius <= 64)) {
                    Text.send(s, Messages.text("commands.bad-radius", "value", a[2]));
                    return;
                }
                t.checkpoints().add(new Track.Checkpoint(here.getX(), here.getY(), here.getZ(), radius));
                int n = t.checkpoints().size() - 1;
                done(s, n == 0 ? "line-added" : "checkpoint-added", "checkpoint", n, "radius", radius);
            }
            case "clearcheckpoints" -> {
                t.checkpoints().clear();
                done(s, "checkpoints-cleared");
            }
            case "addbox" -> {
                if (here == null) { player(s); return; }
                t.boxes().add(new Vector(here.getX(), here.getY() + 0.9, here.getZ()));
                done(s, "box-added", "box", t.boxes().size());
            }
            case "clearboxes" -> {
                t.boxes().clear();
                done(s, "boxes-cleared");
            }
            case "laps" -> {
                double asked = a.length > 2 ? parse(a[2], Double.NaN) : 0;
                if (Double.isNaN(asked) || asked < 0 || asked > 50) {
                    Text.send(s, Messages.text("commands.bad-laps", "value", a[2]));
                    return;
                }
                int laps = (int) asked;
                t.laps(laps);
                if (laps <= 0) done(s, "laps-default");
                else done(s, "laps-set", "laps", laps);
            }
            case "enable" -> {
                if (!t.missing().isEmpty()) {
                    Text.send(s, Messages.text("commands.track-still-needs", "track", t.id(), "missing", String.join(", ", t.missing())));
                    return;
                }
                t.enabled(true);
                done(s, "track-enabled", "track", t.id());
            }
            case "disable" -> {
                t.enabled(false);
                plugin.races().shut(t);
                done(s, "track-disabled", "track", t.id());
            }
            case "tp" -> {
                Player p = player(s);
                if (p == null) return;
                Location to = t.lobby() != null ? t.lobby() : !t.grid().isEmpty() ? t.grid().get(0) : null;
                if (to == null || t.world() == null) {
                    Text.send(s, Messages.text("commands.nowhere-to-go", "track", t.id()));
                    return;
                }
                to.setWorld(t.world());
                p.teleport(to);
            }
            case "name" -> {
                if (a.length < 3) {
                    Text.send(s, Messages.text("commands.usage-name"));
                    return;
                }
                t.name(String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
                done(s, "track-named", "name", t.name());
            }
            case "delete" -> {
                if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
                    Text.send(s, Messages.text("commands.delete-confirm", "track", id));
                    return;
                }
                plugin.races().shut(t);
                plugin.tracks().delete(id);
                plugin.tracks().save();
                Text.send(s, Messages.text("commands.track-deleted", "track", id));
            }
            default -> help(s);
        }
    }

    /** Saves the tracks and says so, with one of {@code commands}. */
    private void done(CommandSender s, String key, Object... values) {
        plugin.tracks().save();
        Text.send(s, Messages.text("commands." + key, values));
    }

    private void listTracks(CommandSender s) {
        if (plugin.tracks().all().isEmpty()) {
            Text.send(s, Messages.text("commands.no-tracks"));
            return;
        }
        for (Track t : plugin.tracks().all()) {
            List<String> missing = t.missing();
            Object state = !missing.isEmpty() ? Messages.markup("commands.state-needs", "missing", String.join(", ", missing))
                    : t.enabled() ? Messages.markup("commands.state-open") : Messages.markup("commands.state-closed");
            Text.send(s, Messages.text("commands.track-line", "track", t.id(), "name", t.name(), "grid", t.grid().size(),
                    "gates", t.checkpoints().size(), "boxes", t.boxes().size(), "state", state));
        }
    }

    /**
     * /kart track generate <id> [prefab] [name]: one of the four prefab
     * circuits ({@link Prefab#IDS}, Sunny Meadows unless named) in a new world
     * of its own, the default, since it replaces nothing.
     * /kart track generate <id> here confirm [prefab] [name]: where you stand,
     * the start straight running the way you face, replacing what is there.
     * From the console, /kart track generate <id> at <world> <x> <y> <z> <yaw>
     * [prefab] [name] builds in place too. Every one can be taken back with
     * /kart track undo.
     */
    private void generate(CommandSender s, String id, String[] a) {
        if (busy(s, id)) return;
        Location where = null;
        int rest;
        boolean ownWorld = false;
        if (a.length >= 6 && a[0].equalsIgnoreCase("at")) {
            World w = TrackBuilder.world(a[1]);
            if (w == null) {
                Text.send(s, Messages.text("commands.no-world", "world", a[1]));
                return;
            }
            where = new Location(w, parse(a[2], 0), parse(a[3], 64), parse(a[4], 0), (float) parse(a[5], 0), 0);
            rest = 6;
        } else if (a.length >= 1 && a[0].equalsIgnoreCase("here")) {
            Player p = player(s);
            if (p == null) return;
            if (a.length < 2 || !a[1].equalsIgnoreCase("confirm")) {
                Text.send(s, Messages.text("commands.generate-here-confirm", "track", id));
                return;
            }
            where = p.getLocation();
            rest = 2;
        } else {
            // A world of its own. "confirm" is still taken, from before there was a choice.
            rest = a.length >= 1 && a[0].equalsIgnoreCase("confirm") ? 1 : 0;
            ownWorld = true;
        }
        String prefabId = "meadow";
        if (a.length > rest && Prefab.IDS.contains(a[rest].toLowerCase(Locale.ROOT))) prefabId = a[rest++].toLowerCase(Locale.ROOT);
        String name = joined(a, rest);
        Prefab prefab;
        try {
            prefab = Prefab.load(prefabId);
        } catch (java.io.IOException err) {
            Text.send(s, Messages.text("commands.prefab-not-read", "prefab", prefabId, "error", err.getMessage()));
            return;
        }
        if (ownWorld) {
            String worldName = freeWorldName(id);
            Text.send(s, Messages.text("commands.making-world", "theme",
                    Messages.markup("commands.theme-" + prefabId), "world", worldName));
            World w = TrackBuilder.ownWorld(worldName, prefab.theme);
            if (w == null) {
                Text.send(s, Messages.text("commands.world-not-made", "world", worldName));
                return;
            }
            where = TrackBuilder.ownWorldOrigin(w);
        }
        Track existing = plugin.tracks().get(id);
        if (existing != null) plugin.races().shut(existing);
        YamlConfiguration before = TrackUndo.snapshot(existing);
        Track t = existing != null ? existing : plugin.tracks().create(id);
        t.name(name != null ? name : prefab.name);
        t.enabled(false);
        t.ownWorld(ownWorld);
        BlockUndo undo = ownWorld ? null : new BlockUndo(where.getWorld().getName());
        boolean own = ownWorld;
        Location at = where;
        Text.send(s, Messages.text("commands.building", "name", prefab.name, "track", id));
        busy.add(id);
        PrefabBuilder.build(plugin, t, prefab, at, own, undo,
                percent -> Text.send(s, Messages.text("commands.progress", "percent", percent)),
                () -> {
                    busy.remove(id);
                    plugin.tracks().save();
                    plugin.undo().remember(id, own, at.getWorld().getName(), before, undo);
                    Text.send(s, Messages.text("commands.built", "track", id));
                    if (own && s instanceof Player p && p.isOnline() && plugin.races().of(p) == null) p.teleport(t.lobby());
                });
    }

    /**
     * gokarts_<id>, or gokarts_<id>_2 and up when that is taken: generating a
     * track again leaves its old world alone, so undoing goes back to it.
     */
    private static String freeWorldName(String id) {
        String base = TrackBuilder.worldName(id);
        String name = base;
        for (int n = 2; TrackBuilder.worldFolder(name) != null; n++) {
            name = base + "_" + n;
        }
        return name;
    }

    private static String joined(String[] a, int from) {
        return a.length > from ? String.join(" ", Arrays.copyOfRange(a, from, a.length)) : null;
    }

    /**
     * /kart track undo <id> confirm: takes back the last generate. A track in a
     * world of its own takes the world with it; one built in place puts back
     * every block it replaced. The track is then what it was before, or gone.
     */
    private void undo(CommandSender s, String id, String[] a) {
        if (busy(s, id)) return;
        TrackUndo.Entry e = plugin.undo().get(id);
        if (e == null) {
            Text.send(s, Messages.text("commands.nothing-to-undo", "track", id));
            return;
        }
        if (a.length < 1 || !a[0].equalsIgnoreCase("confirm")) {
            Text.send(s, e.ownWorld() ? Messages.text("commands.undo-world", "track", id, "world", e.world())
                    : Messages.text("commands.undo-blocks", "track", id, "world", e.world(), "count", e.blocks()));
            Text.send(s, Messages.text(e.previous() == null ? "commands.undo-forgets" : "commands.undo-restores", "track", id));
            Text.send(s, Messages.text("commands.undo-confirm", "track", id));
            return;
        }
        Track t = plugin.tracks().get(id);
        if (t != null) {
            plugin.races().shut(t);
            // Closed while it is put back: nobody races a half-restored track.
            t.enabled(false);
        }
        Runnable finish = () -> {
            busy.remove(id);
            if (e.previous() != null) plugin.tracks().put(e.previous());
            else plugin.tracks().delete(id);
            plugin.tracks().save();
            plugin.undo().forget(id);
            Text.send(s, Messages.text(e.previous() == null ? "commands.undone-forgotten" : "commands.undone-restored", "track", id));
        };
        if (e.ownWorld()) {
            if (deleteOwnWorld(s, e.world())) finish.run();
            return;
        }
        BlockUndo blocks;
        try {
            blocks = plugin.undo().loadBlocks(id);
        } catch (java.io.IOException err) {
            Text.send(s, Messages.text("commands.undo-not-read", "track", id, "error", err.getMessage()));
            return;
        }
        Text.send(s, Messages.text("commands.undoing", "count", blocks.size()));
        busy.add(id);
        blocks.restore(plugin, percent -> Text.send(s, Messages.text("commands.progress", "percent", percent)), restored -> finish.run());
    }

    /**
     * Unloads and deletes a world this plugin made for a track. Refuses any
     * other name, so an undo can never take a world somebody built.
     */
    private boolean deleteOwnWorld(CommandSender s, String name) {
        if (name == null || !name.startsWith("gokarts_")) {
            Text.send(s, Messages.text("commands.world-not-ours", "world", name));
            return false;
        }
        java.io.File folder = TrackBuilder.worldFolder(name);
        World w = Bukkit.getWorld(name);
        if (w != null) {
            World home = Bukkit.getWorlds().get(0);
            for (Player p : w.getPlayers()) p.teleport(home.getSpawnLocation());
            if (!Bukkit.unloadWorld(w, false)) {
                Text.send(s, Messages.text("commands.world-not-unloaded", "world", name));
                return false;
            }
        }
        // Only a folder named for the world: never the main world's, whatever the layout says.
        if (folder == null || !folder.getName().equals(name)) return true;
        try {
            if (folder.exists()) {
                try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(folder.toPath())) {
                    for (java.nio.file.Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        java.nio.file.Files.delete(p);
                    }
                }
            }
        } catch (java.io.IOException err) {
            Text.send(s, Messages.text("commands.world-not-deleted", "world", name, "error", err.getMessage()));
        }
        return true;
    }

    private static double parse(String s, double fallback) {
        try {
            double value = Double.parseDouble(s);
            return Double.isFinite(value) ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void help(CommandSender s) {
        Text.send(s, Messages.text("commands.help-join"));
        Text.send(s, Messages.text("commands.help-leave"));
        if (s.hasPermission(Perms.COLOUR)) Text.send(s, Messages.text("commands.help-colour"));
        if (s.hasPermission(Perms.RESULTS)) Text.send(s, Messages.text("commands.help-results"));
        if (s.hasPermission(Perms.START)) Text.send(s, Messages.text("commands.help-start"));
        if (s.hasPermission(Perms.START_BOTS)) Text.send(s, Messages.text("commands.help-start-bots"));
        if (s.hasPermission(Perms.STOP)) Text.send(s, Messages.text("commands.help-stop"));
        if (s.hasPermission(Perms.GIVE)) Text.send(s, Messages.text("commands.help-give"));
        if (s.hasPermission(Perms.ITEM)) Text.send(s, Messages.text("commands.help-item"));
        if (s.hasPermission(Perms.TRACK_GENERATE)) Text.send(s, Messages.text("commands.help-track-generate"));
        if (s.hasPermission(Perms.TRACK_UNDO)) Text.send(s, Messages.text("commands.help-track-undo"));
        if (s.hasPermission(Perms.TRACK)) Text.send(s, Messages.text("commands.help-track"));
        if (s.hasPermission(Perms.RELOAD)) Text.send(s, Messages.text("commands.help-reload"));
        if (s.hasPermission(Perms.AS)) Text.send(s, Messages.text("commands.help-as"));
    }

    // ---- tab completion ----------------------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("join", "leave"));
            if (s.hasPermission(Perms.COLOUR)) out.add("colour");
            if (s.hasPermission(Perms.RESULTS)) out.add("results");
            if (s.hasPermission(Perms.START)) out.add("start");
            if (s.hasPermission(Perms.STOP)) out.add("stop");
            if (s.hasPermission(Perms.GIVE)) out.add("give");
            if (s.hasPermission(Perms.ITEM)) out.add("item");
            if (s.hasPermission(Perms.RELOAD)) out.add("reload");
            if (s.hasPermission(Perms.AS)) out.add("as");
            if (s.hasPermission(Perms.TRACK) || s.hasPermission(Perms.TRACK_GENERATE)) out.add("track");
        } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "join", "stop" -> plugin.tracks().all().forEach(t -> out.add(t.id()));
                case "start" -> {
                    plugin.tracks().all().forEach(t -> out.add(t.id()));
                    if (s.hasPermission(Perms.START_BOTS)) out.add("--withBots");
                }
                case "colour", "color", "give" -> Arrays.stream(KartColour.values()).forEach(c -> out.add(c.id()));
                case "track" -> {
                    for (String sub : TRACK_SUBS) {
                        String node = sub.equals("generate") ? Perms.TRACK_GENERATE : sub.equals("undo") ? Perms.TRACK_UNDO
                                : sub.equals("delete") ? Perms.TRACK_DELETE : Perms.TRACK;
                        if (s.hasPermission(node)) out.add(sub);
                    }
                }
                case "as" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                case "item" -> {
                    if (s.hasPermission(Perms.ITEM)) out.addAll(Race.itemKeys());
                }
                default -> {
                }
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("track") && !args[1].equalsIgnoreCase("list")) {
            plugin.tracks().all().forEach(t -> out.add(t.id()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("item") && s.hasPermission(Perms.ITEM)) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("give") && s.hasPermission(Perms.GIVE_OTHERS)) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (args.length == 4 && args[0].equalsIgnoreCase("track")
                && (args[1].equalsIgnoreCase("undo") || args[1].equalsIgnoreCase("delete"))) {
            out.add("confirm");
        } else if (args.length == 4 && args[0].equalsIgnoreCase("track") && args[1].equalsIgnoreCase("generate")) {
            out.add("here");
            out.add("at");
            out.addAll(Prefab.IDS);
        } else if (args.length == 5 && args[0].equalsIgnoreCase("track") && args[1].equalsIgnoreCase("generate")
                && args[3].equalsIgnoreCase("here")) {
            out.add("confirm");
        } else if (args.length == 6 && args[0].equalsIgnoreCase("track") && args[1].equalsIgnoreCase("generate")
                && args[3].equalsIgnoreCase("here")) {
            out.addAll(Prefab.IDS);
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
