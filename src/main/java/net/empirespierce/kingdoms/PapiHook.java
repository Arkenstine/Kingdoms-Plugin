package net.empirespierce.kingdoms;

/** Kept in its own class so the plugin loads cleanly when PlaceholderAPI isn't installed. */
final class PapiHook {
    private PapiHook() {}

    static void register(KingdomsPlugin plugin) {
        new KingdomsExpansion(plugin).register();
    }
}
