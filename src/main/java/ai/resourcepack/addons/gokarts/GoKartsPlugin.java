package ai.resourcepack.addons.gokarts;

import ai.resourcepack.addons.gokarts.command.KartCommand;
import ai.resourcepack.addons.gokarts.config.Messages;
import ai.resourcepack.addons.gokarts.config.Settings;
import ai.resourcepack.addons.gokarts.content.Content;
import ai.resourcepack.addons.gokarts.race.Driving;
import ai.resourcepack.addons.gokarts.race.KartColour;
import ai.resourcepack.addons.gokarts.race.PlayerSnapshot;
import ai.resourcepack.addons.gokarts.race.RaceListener;
import ai.resourcepack.addons.gokarts.race.RaceManager;
import ai.resourcepack.addons.gokarts.race.Records;
import ai.resourcepack.addons.gokarts.track.Track;
import ai.resourcepack.addons.gokarts.track.Theme;
import ai.resourcepack.addons.gokarts.track.TrackBuilder;
import ai.resourcepack.addons.gokarts.track.TrackStore;
import ai.resourcepack.addons.gokarts.track.TrackUndo;
import ai.resourcepack.addons.gokarts.ui.Results;
import ai.resourcepack.engine.RPEnginePlugin;
import ai.resourcepack.engine.api.AddonContent;
import ai.resourcepack.addons.gokarts.command.Perms;
import ai.resourcepack.addons.gokarts.text.Text;
import ai.resourcepack.common.update.UpdateCheck;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Go karts on RP Engine: a circuit it builds for you, eight karts on a grid,
 * three red lights and green, drift boosts, item boxes, bananas and rockets.
 *
 * <p>Every kart is an RP Engine vehicle, so the driving itself (grip, the
 * handbrake slide, the body rolling into corners, karts bumping each other)
 * is the engine's. This plugin is everything on top: the race, and the tricks
 * that make a kart a kart (see {@code race/Driving}).
 *
 * <p>Everything a player sees is an ordinary RP Engine content folder inside
 * this jar, installed into {@code plugins/RPEngine/content/gokarts/} on
 * enable: the kart in eight paints, rigged in ResourcePack AI Studio with its
 * driver's emotes; the item box, banana, nitro and rocket; the sounds; the
 * HUD ({@code huds/hud.json}) and the results screen
 * ({@code dialogs/results.json}). This plugin plays the race and feeds them
 * values.
 */
public final class GoKartsPlugin extends JavaPlugin {
    /**
     * The oldest engine with everything this plugin calls, and the first whose
     * vehicles leave the ground when a jump pad throws them: before 0.2.45 a
     * grounded kart dropped an upward impulse, and every prefab has a jump it
     * cannot be raced without.
     */
    static final String MIN_ENGINE = "0.2.45";

    /** This plugin's SpigotMC resource id: the number in its page's URL. */
    private static final int SPIGOT_RESOURCE = 140138;

    private UpdateCheck updates;

    private RPEnginePlugin engine;
    private Content content;
    private Settings settings;
    private Messages messages;
    private TrackStore tracks;
    private PlayerSnapshot snapshots;
    private RaceManager races;
    private Driving driving;
    private Results results;
    private Records records;
    private TrackUndo undo;
    /** Who asked for which colour, kept for as long as the server runs. */
    private final Map<UUID, KartColour> colours = new HashMap<>();
    /** Ticks since enable: Spigot has no current-tick counter of its own. */
    private long ticks;

    /**
     * Whether version {@code have} is {@code need} or newer, compared number by
     * number; anything after a dash is ignored, and a version that is not
     * numbers passes.
     */
    /** The oldest engine that can drive a kart with nobody in it, and seat a mannequin: /kart start --withBots. */
    static final String BOTS_ENGINE = "0.2.51";

    /** Whether this server's RP Engine can run bots. See {@link #BOTS_ENGINE}. */
    public boolean botsSupported() {
        return engine != null && atLeast(engine.getDescription().getVersion(), BOTS_ENGINE);
    }

    static boolean atLeast(String have, String need) {
        String[] a = have.split("-", 2)[0].split("\\.");
        String[] b = need.split("\\.");
        try {
            for (int i = 0; i < Math.max(a.length, b.length); i++) {
                int x = i < a.length ? Integer.parseInt(a[i].trim()) : 0;
                int y = i < b.length ? Integer.parseInt(b[i].trim()) : 0;
                if (x != y) return x > y;
            }
            return true;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    @Override
    public void onLoad() {
        // Asked before the worlds load, so the answer is back for the startup banner.
        UpdateCheck.early(this, SPIGOT_RESOURCE);
    }

    @Override
    public void onEnable() {
        messages = new Messages(this);
        if (updates != null) updates.stop();
        updates = UpdateCheck.spigot(this, SPIGOT_RESOURCE)
                .name("Go Karts")
                .permission(Perms.UPDATE)
                .enabledWhen(() -> getConfig().getBoolean("update-check", true))
                .player(this::tellUpdate);
        ai.resourcepack.common.banner.StartupBanner banner = ai.resourcepack.common.banner.StartupBanner.begin(this)
                .name("Go Karts")
                .addonOf("RP Engine")
                .tagline(Messages.console("tagline"))
                .docs("https://resourcepack.ai/docs/rp-engine")
                .updates(updates);
        Plugin found = getServer().getPluginManager().getPlugin("RPEngine");
        if (!(found instanceof RPEnginePlugin rp)) {
            getLogger().severe(Messages.console("engine-missing"));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        engine = rp;
        String have = rp.getDescription().getVersion();
        if (!atLeast(have, MIN_ENGINE)) {
            getLogger().severe(Messages.console("engine-too-old", "needed", MIN_ENGINE, "running", have));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            if (AddonContent.install(this, engine, Content.NS)) {
                banner.ok("Content", Messages.console("content-installed"));
                engine.reload();
            }
        } catch (Exception e) {
            getLogger().severe(Messages.console("content-not-installed", "error", e.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        content = new Content(engine);

        saveDefaultConfig();
        addNewOptions();
        settings = new Settings(getConfig(), getLogger());
        getDataFolder().mkdirs();
        tracks = new TrackStore(new File(getDataFolder(), "tracks.yml"), getLogger());
        tracks.load();
        loadOwnWorlds();
        undo = new TrackUndo(new File(getDataFolder(), "undo"), getLogger());
        records = new Records(new File(getDataFolder(), "records.yml"), getLogger());
        records.load();
        snapshots = new PlayerSnapshot(new File(getDataFolder(), "snapshots"), getLogger());
        driving = new Driving(this);
        races = new RaceManager(this);
        results = new Results(this);

        sweepStrays();
        getServer().getPluginManager().registerEvents(new RaceListener(this), this);
        PluginCommand cmd = getCommand("kart");
        if (cmd != null) {
            KartCommand handler = new KartCommand(this);
            cmd.setExecutor(handler);
            cmd.setTabCompleter(handler);
        }
        getServer().getScheduler().runTaskTimer(this, () -> {
            ticks++;
            races.tick();
        }, 1L, 1L);
        int n = tracks.all().size();
        banner.ok("Tracks", n == 0 ? Messages.console("tracks-none") : Messages.console("tracks-ready", "count", n));
        updates.start();
        banner.print();
    }

    /** The nudge: the sentence, then the link as one clickable piece. */
    private void tellUpdate(Player player, UpdateCheck.Update update) {
        BaseComponent line = Text.bungee(messages.component("update",
                "latest", update.latest(), "running", update.running()));
        BaseComponent link = Text.bungee(messages.component("update-link"));
        link.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, update.url()));
        link.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.hover.content.Text(update.url())));
        // Our Discord beside the download: where release notes and help are.
        net.md_5.bungee.api.chat.TextComponent dot = new net.md_5.bungee.api.chat.TextComponent(" · ");
        dot.setColor(net.md_5.bungee.api.ChatColor.DARK_GRAY);
        net.md_5.bungee.api.chat.TextComponent discord = new net.md_5.bungee.api.chat.TextComponent("Discord");
        discord.setColor(net.md_5.bungee.api.ChatColor.of("#8c9eff"));
        discord.setUnderlined(true);
        discord.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL,
                ai.resourcepack.common.banner.StartupBanner.DISCORD));
        discord.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.hover.content.Text(ai.resourcepack.common.banner.StartupBanner.DISCORD)));
        // A deserialised component's extras can't be added to, so all go in a fresh one.
        player.spigot().sendMessage(new net.md_5.bungee.api.chat.TextComponent(line, link, dot, discord));
    }

    @Override
    public void onDisable() {
        if (races != null) races.stopAll();
    }

    /**
     * A track generated into a world of its own needs that world loaded, and
     * the server only loads the worlds it knows about by itself. Loading one
     * Multiverse already loaded is nothing.
     */
    private void loadOwnWorlds() {
        for (Track t : tracks.all()) {
            if (!t.ownWorld() || t.worldName() == null || getServer().getWorld(t.worldName()) != null) continue;
            if (TrackBuilder.worldFolder(t.worldName()) == null) {
                getLogger().warning(Messages.console("track-world-gone", "track", t.id(), "world", t.worldName()));
                continue;
            }
            Theme theme = null;
            try {
                if (t.prefab() != null) theme = ai.resourcepack.addons.gokarts.track.Prefab.load(t.prefab()).theme;
            } catch (java.io.IOException ignored) {
                // A prefab this build no longer has: the world loads as it was saved either way.
            }
            if (TrackBuilder.ownWorld(t.worldName(), theme) == null) {
                getLogger().warning(Messages.console("track-world-not-loaded", "world", t.worldName(), "track", t.id()));
            }
        }
    }

    /** Takes down any item boxes, bananas or rockets a crash left in loaded worlds (they are never saved, but be sure). */
    private void sweepStrays() {
        int n = 0;
        for (World w : getServer().getWorlds()) {
            for (Entity e : w.getEntitiesByClass(Display.class)) {
                if (e.getScoreboardTags().contains("gokarts")) {
                    e.remove();
                    n++;
                }
            }
            // And any bot's mannequin: they are in the world only while their race is.
            for (Entity e : w.getEntities()) {
                if (e.getScoreboardTags().contains("gokarts_bot")) {
                    e.remove();
                    n++;
                }
            }
        }
        if (n > 0) getLogger().info(Messages.console("strays", "count", n));
    }

    /** Re-reads config.yml, and tracks.yml too unless a race is using it. Answers whether tracks were read. */
    public boolean reloadSettings() {
        messages = new Messages(this);
        reloadConfig();
        addNewOptions();
        settings = new Settings(getConfig(), getLogger());
        if (!races.races().isEmpty()) return false;
        tracks.load();
        loadOwnWorlds();
        records.load();
        return true;
    }

    /** Writes any option a newer build added into the server's config.yml, with its default. */
    private void addNewOptions() {
        getConfig().options().copyDefaults(true);
        saveConfig();
    }

    public long ticks() {
        return ticks;
    }

    public Content content() {
        return content;
    }

    public Settings settings() {
        return settings;
    }

    public Messages messages() {
        return messages;
    }

    public TrackStore tracks() {
        return tracks;
    }

    public PlayerSnapshot snapshots() {
        return snapshots;
    }

    public RaceManager races() {
        return races;
    }

    public Driving driving() {
        return driving;
    }

    public Results results() {
        return results;
    }

    public TrackUndo undo() {
        return undo;
    }

    public Records records() {
        return records;
    }

    public Map<UUID, KartColour> colours() {
        return colours;
    }
}
